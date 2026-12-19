package com.elfmcys.ysm.client.ui.services;

import com.elfmcys.ysm.capability.AuthModelsCapabilityProvider;
import com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider;
import com.elfmcys.ysm.capability.StarModelsCapabilityProvider;
import com.elfmcys.ysm.client.ui.store.ModelLibraryStore;
import com.elfmcys.ysm.config.ServerConfig;
import com.elfmcys.ysm.model.catalog.client.entry.ClientCatalogEntry;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.model.resource.client.asset.ClientAssetBatch;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.model.session.client.ClientModelSession;
import com.elfmcys.ysm.network.NetworkHandler;
import com.elfmcys.ysm.network.forge.ClientProtocolGateway;
import com.elfmcys.ysm.network.forge.ClientSessionRuntime;
import net.minecraft.client.Minecraft;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Session boundary shared by the catalog and texture picker. Never retain a player across worlds. */
public final class ModelPanelController {
    private final ClientModelService models = ClientModelService.instance();
    private final ModelLibraryStore store;
    private Access access;

    public ModelPanelController(ModelLibraryStore store) {
        this.store = store;
        ClientSessionRuntime.reopenCatalog();
    }

    record Access(Set<Hash256> grants, Set<Hash256> stars, Set<String> hidden, String locale) {
        Access {
            grants = Set.copyOf(grants);
            stars = Set.copyOf(stars);
            hidden = Set.copyOf(hidden);
        }
    }

    private static Set<Hash256> grants() {
        return ClientSessionRuntime.authoritativeGrants().orElseGet(() -> {
            var player = Minecraft.getMinecraft().player;
            var auth = player == null ? null : player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP, null);
            return auth == null ? Set.of() : auth.getAuthModels();
        });
    }

    private static Access currentAccess() {
        var mc = Minecraft.getMinecraft();
        var stars = mc.player == null ? null : mc.player.getCapability(StarModelsCapabilityProvider.STAR_MODELS_CAP, null);
        return new Access(grants(), stars == null ? Set.of() : stars.getStarModels(),
                NetworkHandler.isRemoteChannelPresent() ? Set.copyOf(Arrays.asList(ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS)) : Set.of(),
                mc.getLanguageManager().getCurrentLanguage().getLanguageCode());
    }

    /** Refilter on changes to permissions/favorites even if the catalog instance did not change. */
    public boolean refresh(String query, boolean force) {
        var next = currentAccess();
        var catalog = models.catalog();
        boolean accessChanged = !next.equals(access);
        if (!force && !accessChanged && catalog == store.catalog()) return false;
        var before = store.pageIdentity();
        if (catalog != store.catalog()) store.rebuild(catalog);
        access = next;
        store.filter(query, next.locale(), next.hidden(), next.grants()::contains, next.stars()::contains);
        return accessChanged || !before.equals(store.pageIdentity());
    }

    public String locale() { return access.locale(); }

    public boolean locked(ClientCatalogEntry entry) {
        return entry.authorizationRequired() && !access.grants().contains(entry.modelHash());
    }

    public ClientAssetBatch createAssetBatch() { return models.createAssetBatch(); }
    public int loadingCount() { return models.loadingCount(); }
    public String displayPath(Hash256 hash) { return models.displayPath(hash); }

    public static List<String> textures(ClientCatalogEntry entry) {
        var view = entry.displayRepresentation().view();
        return List.copyOf(view.playerVariants());
    }

    public static String adjacentTexture(List<String> textures, String current, int step) {
        if (textures.isEmpty()) return current;
        int index = textures.indexOf(current);
        return textures.get(index < 0 ? 0 : Math.floorMod(index + step, textures.size()));
    }

    enum Selection { NONE, LOCAL, REQUEST }

    static Selection selection(ClientModelSession.State state, boolean allowed) {
        if (!allowed) return Selection.NONE;
        return switch (state) {
            case LOCAL -> Selection.LOCAL;
            case ACTIVE -> Selection.REQUEST;
            case NEGOTIATING, INTRINSIC_DEFAULT_ONLY, CLOSED -> Selection.NONE;
        };
    }

    public static ClientCatalogEntry accessibleEntry(Hash256 hash) {
        if (hash == null) return null;
        var entry = ClientModelService.instance().catalog().find(hash).orElse(null);
        if (entry == null || entry.authorizationRequired() && !grants().contains(hash)) return null;
        if (NetworkHandler.isRemoteChannelPresent()
                && Arrays.asList(ServerConfig.CLIENT_NOT_DISPLAY_MODEL_PATHS).contains(entry.displayPath())) return null;
        return entry;
    }

    public static boolean accessible(ModelFileIdentity identity) {
        var entry = accessibleEntry(identity.modelId());
        return entry != null && identity.equals(entry.displayRepresentation().identity());
    }

    public static void select(Hash256 hash, String texture) {
        var player = Minecraft.getMinecraft().player;
        if (player == null) return;
        var capability = player.getCapability(PlayerAnimatableCapabilityProvider.CAP, null);
        if (capability == null) return;
        // Recheck at dispatch: a permission update may have raced a click on an old card.
        var entry = accessibleEntry(hash);
        if (entry == null) return;
        var view = entry.displayRepresentation().view();
        if (texture == null || texture.isBlank()) {
            texture = view.defaultPlayerVariant();
        } else if (!view.playerVariants().contains(texture)) return;
        boolean remote = NetworkHandler.isRemoteChannelPresent();
        var state = ClientSessionRuntime.state().orElse(remote ? ClientModelSession.State.CLOSED : ClientModelSession.State.LOCAL);
        var action = selection(state, !remote || ServerConfig.CAN_SWITCH_MODEL);
        if (action == Selection.LOCAL) {
            capability.updateModelAndTexture(hash, texture);
        }
        if (action == Selection.REQUEST) {
            ClientProtocolGateway.selectModel(hash, texture);
        }
    }
}
