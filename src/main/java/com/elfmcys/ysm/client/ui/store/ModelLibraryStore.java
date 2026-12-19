package com.elfmcys.ysm.client.ui.store;

import com.elfmcys.ysm.model.catalog.client.entry.ClientCatalogEntry;
import com.elfmcys.ysm.model.catalog.client.entry.ClientFailedCatalogEntry;
import com.elfmcys.ysm.model.catalog.client.ClientCatalogSnapshot;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor.LocalizedText;
import com.elfmcys.ysm.model.domain.ModelPath;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** One browser per panel. No screen, renderer or global navigation state. */
public final class ModelLibraryStore {
    public static final int DEFAULT_PAGE_SIZE = 10;
    private int pageSize;

    public ModelLibraryStore() { this(DEFAULT_PAGE_SIZE); }

    public ModelLibraryStore(int pageSize) {
        if (pageSize <= 0) throw new IllegalArgumentException("pageSize must be positive");
        this.pageSize = pageSize;
    }

    public sealed interface Card permits Pack, Model, Failure {}
    public record Pack(String hierarchy, @Nullable ModelPackDescriptor descriptor) implements Card {
        public LocalizedText labels(String locale) {
            if (descriptor == null) {
                int end = hierarchy.length() - 1;
                return new LocalizedText(hierarchy.substring(hierarchy.lastIndexOf('/', end - 1) + 1, end), "");
            }
            var translations = descriptor.translations();
            var text = translations.getOrDefault(locale, translations.get("en_us"));
            return text != null ? text : new LocalizedText(descriptor.name(), descriptor.description());
        }
    }
    public record Model(ClientCatalogEntry entry) implements Card {}
    public record Failure(ClientFailedCatalogEntry entry) implements Card {}

    public List<Card> cards() {
        var cards = new ArrayList<Card>();
        int first = page() * pageSize;
        int count = packs.size() + models.size() + failed.size();
        for (int i = first; i < count && cards.size() < pageSize; i++) {
            if (i < packs.size()) {
                cards.add(packs.get(i));
            } else if (i < packs.size() + models.size()) {
                cards.add(new Model(models.get(i - packs.size())));
            } else {
                cards.add(new Failure(failed.get(i - packs.size() - models.size())));
            }
        }
        return List.copyOf(cards);
    }

    /** Ignore transient content handles when deciding whether to invalidate previews. */
    public List<?> pageIdentity() {
        return cards().stream().map(card -> switch (card) {
            case Pack pack -> pack;
            case Model model -> List.of(model.entry().entry(), model.entry().origin(),
                    model.entry().displayRepresentation().identity());
            case Failure failure -> failure.entry();
        }).toList();
    }

    private static final String AUTHOR_SEARCH_PREFIX = "@";
    private static final String PACK_SEARCH_PREFIX = "#";
    private final Object2IntMap<String> pageByPack = new Object2IntOpenHashMap<>();
    private String currentPack = "";

    private final Map<String, Pack> allPacks = new LinkedHashMap<>();
    private ClientCatalogSnapshot catalog;
    private List<ClientCatalogEntry> models = List.of();
    private List<ClientFailedCatalogEntry> failed = List.of();
    private List<Pack> packs = List.of();
    private Category category = Category.ALL;
    private int maxPage;

    public void rebuild(ClientCatalogSnapshot next) {
        catalog = next;
        allPacks.clear();
        next.packs().forEach(pack -> allPacks.putIfAbsent(pack.hierarchy(), new Pack(pack.hierarchy(), pack)));
        next.packs().forEach(pack -> addSyntheticPacks(pack.hierarchy()));
        next.models().values().forEach(entry ->
                addSyntheticPacks(new ModelPath(entry.displayPath()).parentHierarchy()));
        next.failed().forEach(entry ->
                addSyntheticPacks(new ModelPath(entry.displayPath()).parentHierarchy()));
        pageByPack.keySet().removeIf(key -> !key.isEmpty() && !allPacks.containsKey(key));
        if (!currentPack.isBlank() && !allPacks.containsKey(currentPack)) {
            currentPack = "";
        }
    }

    public void filter(String query, String locale, Set<String> hiddenPaths,
                Predicate<Hash256> authorized, Predicate<Hash256> starred) {
        var allModels = new ArrayList<>(catalog.models().values());
        var search = query.strip().toLowerCase(Locale.ENGLISH);
        allModels.removeIf(entry -> !isVisible(entry, search, locale, hiddenPaths, authorized, starred));
        allModels.sort(Comparator.comparing(ClientCatalogEntry::displayPath));
        models = List.copyOf(allModels);

        var allFailed = new ArrayList<>(catalog.failed());
        allFailed.removeIf(entry -> !isVisible(entry, search, hiddenPaths, starred));
        allFailed.sort(Comparator.comparing(ClientFailedCatalogEntry::displayPath));
        failed = List.copyOf(allFailed);

        if (category != Category.ALL || (!search.isBlank() && !search.startsWith(PACK_SEARCH_PREFIX))) {
            packs = List.of();
        } else {
            var packSearch = search.startsWith(PACK_SEARCH_PREFIX) ? search.substring(1) : search;
            packs = allPacks.values().stream()
                    .filter(pack -> search.isBlank() ? directChild(currentPack, pack.hierarchy())
                            : matches(pack, packSearch, locale))
                    .sorted(Comparator.comparing(Pack::hierarchy))
                    .toList();
        }
        updatePageLimit();
    }

    public void resizePage(int size) {
        if (size <= 0) throw new IllegalArgumentException("pageSize must be positive");
        if (size == pageSize) return;
        for (var entry : pageByPack.object2IntEntrySet()) {
            entry.setValue((int) ((long) entry.getIntValue() * pageSize / size));
        }
        pageSize = size;
        updatePageLimit();
    }

    private void updatePageLimit() {
        maxPage = Math.max(0, (models.size() + failed.size() + packs.size() - 1) / pageSize);
        if (page() > maxPage) {
            resetPage();
        }
    }

    private boolean isVisible(ClientFailedCatalogEntry entry, String search,
                              Set<String> hiddenPaths, Predicate<Hash256> starred) {
        if (hiddenPaths.contains(entry.displayPath()) || !category.matchesStar(entry.modelId(), starred)) {
            return false;
        }
        if (category == Category.AUTH
                && entry.access() != CatalogAccess.AUTHORIZED) {
            return false;
        }
        if (search.isBlank()) {
            return category != Category.ALL
                    || new ModelPath(entry.displayPath()).parentHierarchy().equals(currentPack);
        }
        return !search.startsWith(PACK_SEARCH_PREFIX)
                && !search.startsWith(AUTHOR_SEARCH_PREFIX)
                && entry.displayPath().toLowerCase(Locale.ENGLISH).contains(search);
    }

    private boolean isVisible(ClientCatalogEntry entry, String search, String locale,
                              Set<String> hiddenPaths, Predicate<Hash256> authorized,
                              Predicate<Hash256> starred) {
        if (hiddenPaths.contains(entry.displayPath())) {
            return false;
        }
        if (category == Category.AUTH && entry.authorizationRequired() && !authorized.test(entry.modelHash())) {
            return false;
        }
        if (!category.matchesStar(entry.modelHash(), starred)) {
            return false;
        }
        if (search.isBlank()) {
            return category != Category.ALL
                    || new ModelPath(entry.displayPath()).parentHierarchy().equals(currentPack);
        }
        return matches(entry, search, locale);
    }

    private static boolean matches(ClientCatalogEntry entry, String search, String locale) {
        if (search.startsWith(PACK_SEARCH_PREFIX)) {
            return false;
        }
        var info = entry.info();
        var modelMetadata = info.getMetadata();
        if (search.startsWith(AUTHOR_SEARCH_PREFIX)) {
            if (modelMetadata == null) {
                return false;
            }
            var authorSearch = search.substring(1);
            for (var index = 0; index < modelMetadata.authors().size(); index++) {
                var author = modelMetadata.authors().get(index);
                if (entry.localized(locale, "metadata.authors.%d.name".formatted(index), author.name())
                        .toLowerCase(Locale.ENGLISH).contains(authorSearch)) {
                    return true;
                }
            }
            return false;
        }
        if (entry.displayPath().toLowerCase(Locale.ENGLISH).contains(search)) {
            return true;
        }
        if (modelMetadata == null) {
            return false;
        }
        if (entry.localized(locale, "metadata.name", modelMetadata.name())
                .toLowerCase(Locale.ENGLISH).contains(search)
                || entry.localized(locale, "metadata.tips", modelMetadata.tips().orElse(""))
                .toLowerCase(Locale.ENGLISH).contains(search)) {
            return true;
        }
        for (var index = 0; index < modelMetadata.authors().size(); index++) {
            var author = modelMetadata.authors().get(index);
            if (entry.localized(locale, "metadata.authors.%d.name".formatted(index), author.name())
                    .toLowerCase(Locale.ENGLISH).contains(search)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(Pack pack, String search, String locale) {
        var labels = pack.labels(locale);
        return pack.hierarchy().toLowerCase(Locale.ENGLISH).contains(search)
                || labels.name().toLowerCase(Locale.ENGLISH).contains(search)
                || labels.description().toLowerCase(Locale.ENGLISH).contains(search);
    }

    public ClientCatalogSnapshot catalog() {
        return catalog;
    }

    public String currentPack() {
        return currentPack;
    }

    public void enterPack(String hierarchy) {
        currentPack = hierarchy;
        resetPage();
    }

    public void backToParent() {
        var trimmed = currentPack.endsWith("/")
                ? currentPack.substring(0, currentPack.length() - 1) : currentPack;
        var slash = trimmed.lastIndexOf('/');
        var previous = currentPack;
        currentPack = slash < 0 ? "" : trimmed.substring(0, slash + 1);
        pageByPack.removeInt(previous);
    }

    public Category category() {
        return category;
    }

    public void category(Category category) {
        this.category = category;
        resetPage();
    }

    public int page() {
        return pageByPack.getOrDefault(currentPack, 0);
    }

    public void page(int page) {
        pageByPack.put(currentPack, Math.clamp(page, 0, maxPage));
    }

    public void resetPage() {
        page(0);
    }

    public int maxPage() {
        return maxPage;
    }

    private void addSyntheticPacks(String hierarchy) {
        var current = new StringBuilder();
        for (var part : hierarchy.split("/")) {
            if (part.isBlank()) {
                continue;
            }
            current.append(part).append('/');
            var value = current.toString();
            allPacks.putIfAbsent(value, new Pack(value, null));
        }
    }

    private static boolean directChild(String parent, String candidate) {
        if (parent.equals(candidate) || !candidate.startsWith(parent)) {
            return false;
        }
        var remainder = candidate.substring(parent.length());
        return remainder.indexOf('/') == remainder.length() - 1;
    }

    public enum Category {
        ALL,
        AUTH,
        STAR,
        NOT_STAR;

        boolean matchesStar(Hash256 model, Predicate<Hash256> starred) {
            return switch (this) {
                case STAR -> starred.test(model);
                case NOT_STAR -> !starred.test(model);
                default -> true;
            };
        }
    }
}
