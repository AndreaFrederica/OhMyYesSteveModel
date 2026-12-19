package com.elfmcys.ysm.model.catalog;

import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.model.catalog.builtin.BuiltinModelCatalog;
import com.elfmcys.ysm.model.catalog.content.CatalogContentBinding;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogCandidate;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogIndexEntry;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogIndexSnapshot;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogRecord;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogSnapshot;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogTransition;
import com.elfmcys.ysm.model.catalog.source.CatalogBuildException;
import com.elfmcys.ysm.model.catalog.source.CatalogModelLocation;
import com.elfmcys.ysm.model.catalog.source.CatalogRootKind;
import com.elfmcys.ysm.model.catalog.source.ModelCatalogSource;
import com.elfmcys.ysm.model.catalog.source.ModelDirectoryWatcher;
import com.elfmcys.ysm.model.catalog.source.ModelSourceResolver;
import com.elfmcys.ysm.model.catalog.source.SourceChangeSet;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import com.elfmcys.ysm.model.domain.ModelScanError;
import com.elfmcys.ysm.model.domain.ModelScanReport;
import com.elfmcys.ysm.model.domain.ModelScanWarning;
import com.elfmcys.ysm.model.storage.ConvertedCacheCoordinator;
import com.elfmcys.ysm.model.storage.ConvertedSourceIndex;
import com.elfmcys.ysm.model.storage.ModelStorageInfra;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Process catalog authority with one incremental, owner-tick-committed scan at a time. */
public final class ReloadableModelCatalog implements AutoCloseable {
    private static final int MAX_INPUTS = 100_000;
    private static final int DISPOSITIONS_PER_TICK = 32;

    /** Unreachable converted root of a composition that owns no converted storage. */
    private static final Path DETACHED_CONVERTED_ROOT = Path.of(".").toAbsolutePath().normalize()
            .resolve("never-converted");

    private final List<ModelCatalogSource> roots;
    private final CatalogReconciler reconciler;
    private final Path convertedRoot;
    private final Pruner pruner;
    private final CopyOnWriteArrayList<Consumer<CatalogTransition>> listeners =
            new CopyOnWriteArrayList<>();
    private final AtomicBoolean watcherReloadRequested = new AtomicBoolean();

    private volatile CatalogCandidate current;
    private ModelDirectoryWatcher watcher;
    private ActiveScan active;
    private boolean scanningEnabled;
    private boolean firstScan = true;
    private boolean closed;
    private long scanSequence;

    public ReloadableModelCatalog(ModelStorageInfra storage,
                                  List<ModelCatalogSource> roots,
                                  BuiltinModelCatalog builtins) {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(builtins, "builtins");
        this.roots = List.copyOf(roots);
        reconciler = new CatalogReconciler(this.roots,
                new ModelSourceResolver(new RawModelImporter(builtins.contract()),
                        storage.indexes(), storage.objects()),
                builtins.contract(), builtins.defaultContent());
        try {
            current = reconciler.materializeBuiltins();
        } catch (CatalogBuildException failure) {
            throw new UncheckedIOException(
                    "Failed to materialize the builtin catalog", failure);
        }
        convertedRoot = storage.convertedRoot().toAbsolutePath().normalize();
        pruner = storage.convertedConsumers()::pruneOnce;
    }

    ReloadableModelCatalog(CatalogReconciler reconciler, CatalogCandidate initial) {
        roots = List.of();
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
        current = Objects.requireNonNull(initial, "initial");
        convertedRoot = DETACHED_CONVERTED_ROOT;
        pruner = ignored -> ConvertedCacheCoordinator.PruneResult.SKIPPED_ACTIVE_CONSUMER;
    }

    public CatalogSnapshot current() {
        return current.snapshot();
    }

    public CatalogIndexSnapshot index() {
        return current.index();
    }

    public CatalogCandidate currentCandidate() {
        return current;
    }

    /** Enables watcher/scan only after converted consumer registration has completed. */
    public CompletableFuture<ReloadResult> startScanning() {
        synchronized (this) {
            if (closed) {
                return completedFailure("Catalog owner is closed");
            }
            if (!scanningEnabled) {
                try {
                    watcher = roots.isEmpty() ? null
                            : new ModelDirectoryWatcher(roots, this::watcherChanged);
                } catch (IOException failure) {
                    return completedFailure("Failed to start model directory watcher: "
                            + failure.getMessage());
                }
                scanningEnabled = true;
            }
        }
        return reload();
    }

    public CompletableFuture<ReloadResult> reload() {
        final ActiveScan scan;
        synchronized (this) {
            if (closed) {
                return completedFailure("Catalog owner is closed");
            }
            if (!scanningEnabled) {
                return completedFailure("Catalog scanning has not been activated");
            }
            if (active != null) {
                return CompletableFuture.completedFuture(result(
                        ReloadStatus.BUSY, "Catalog scan is already in progress"));
            }
            scan = new ActiveScan(++scanSequence, current, firstScan);
            firstScan = false;
            active = scan;
        }
        scan.start();
        return scan.completion;
    }

    public Subscription subscribe(Consumer<CatalogTransition> listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Catalog owner is closed");
            }
            listeners.add(listener);
            // Deliver the baseline while the registration lock is held.  If
            // this were deferred until after leaving the lock, a concurrent
            // publish could reach the new listener first and then the
            // baseline callback would arrive out of order, allowing a client
            // activation to regress to an older snapshot.
            var value = current;
            var empty = CatalogCandidate.empty();
            notifyObserver(listener, new CatalogTransition(
                    empty.index(), empty.snapshot(),
                    value.index(), value.snapshot()));
        }
        return new Subscription(listener);
    }

    public void tick() {
        if (watcherReloadRequested.getAndSet(false)) {
            reload();
        }
        final ActiveScan scan;
        synchronized (this) {
            scan = active;
        }
        if (scan != null) {
            scan.tick();
        }
    }

    public synchronized boolean busy() {
        return active != null;
    }

    void watcherChanged(SourceChangeSet ignored) {
        watcherReloadRequested.set(true);
    }

    private void publish(CatalogCandidate candidate) {
        final CatalogTransition transition;
        final CatalogSnapshot retained;
        synchronized (this) {
            if (closed) {
                // Keep the last authoritative snapshot alive until the
                // active scan has drained.  A late worker projection may
                // share records with it; retain that baseline while disposing
                // only content newly created by the rejected candidate.
                transition = null;
                retained = current.snapshot();
            } else {
                retained = null;
                var previous = current;
                current = candidate;
                transition = new CatalogTransition(previous.index(), previous.snapshot(),
                        candidate.index(), candidate.snapshot());
            }
        }
        if (transition == null) {
            candidate.snapshot().closeContentsReplacedBy(CatalogSnapshot.empty(), retained);
            return;
        }
        listeners.forEach(listener -> notifyObserver(listener, transition));
        // The transition is now observable. Release only content that was not
        // carried into the new authoritative snapshot.
        transition.previous().closeContentsReplacedBy(transition.current());
    }

    private void finish(ActiveScan scan, ReloadStatus status, String message) {
        synchronized (this) {
            if (closed || active != scan) {
                return;
            }
            active = null;
        }
        scan.completion.complete(result(status, message));
    }

    private CompletableFuture<ReloadResult> completedFailure(String message) {
        return CompletableFuture.completedFuture(result(ReloadStatus.FAILED, message));
    }

    private ReloadResult result(ReloadStatus status, String message) {
        var snapshot = current.snapshot();
        return new ReloadResult(status, snapshot.byModelId().size(),
                snapshot.report().errorCount(), message, snapshot.report().warnings());
    }

    @Override
    public void close() {
        final ActiveScan scan;
        final ModelDirectoryWatcher currentWatcher;
        final CatalogCandidate previous;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            previous = current;
            scan = active;
            active = null;
            currentWatcher = watcher;
            watcher = null;
            listeners.clear();
            watcherReloadRequested.set(false);
        }
        if (scan != null) {
            scan.cancelAndAwait();
            scan.completion.complete(new ReloadResult(
                    ReloadStatus.FAILED, 0, 0, "Catalog owner is closed"));
        }
        if (currentWatcher != null) {
            currentWatcher.close();
        }
        // No successor remains after owner shutdown.
        previous.snapshot().closeContentsReplacedBy(CatalogSnapshot.empty());
        synchronized (this) {
            // publish() is fenced by closed, so this is still the snapshot
            // whose contents were just released.  Clear it only after all
            // worker projections have drained to keep rejected projections
            // from double-closing shared representations.
            current = CatalogCandidate.empty();
        }
    }

    private static void notifyObserver(Consumer<CatalogTransition> observer,
                                       CatalogTransition transition) {
        try {
            observer.accept(transition);
        } catch (Throwable failure) {
            YesSteveModel.LOGGER.error("Catalog observer failed after publication", failure);
        }
    }

    private final class ActiveScan {
        private final CatalogCandidate previous;
        private final boolean pruneOpportunity;
        private final CompletableFuture<ReloadResult> completion = new CompletableFuture<>();
        private final ExecutorService executor;
        private final List<ConvertedSourceIndex> convertedIndexes = new ArrayList<>();
        private final Set<Path> retainedConverted = new LinkedHashSet<>();
        private final ConcurrentLinkedQueue<Object> outcomes =
                new ConcurrentLinkedQueue<>();
        private final AtomicInteger completedOutcomes = new AtomicInteger();
        private final Map<CatalogModelLocation, CatalogRecord> effectiveRecords =
                new LinkedHashMap<>();
        private final Map<CatalogModelLocation, CatalogIndexEntry> effectiveIndex =
                new LinkedHashMap<>();
        private final Map<PackKey, ModelPackDescriptor> effectivePacks =
                new LinkedHashMap<>();
        private final List<ModelScanError> errors = new ArrayList<>();
        private final List<ModelScanWarning> warnings = new ArrayList<>();
        private final List<CatalogModelLocation> acceptedOrder = new ArrayList<>();
        private final Set<CatalogModelLocation> acceptedLocations =
                new HashSet<>();
        private final Set<Hash256> acceptedModelIds = new HashSet<>();
        private final Set<String> acceptedPaths = new HashSet<>();

        private volatile CatalogReconciler.ScanDiscovery discovery;
        private volatile Throwable discoveryFailure;
        private volatile FinalOutcome finalOutcome;
        private volatile int expectedOutcomes = -1;
        private int disposedOutcomes;
        private int publishedOutcomes = -1;
        private boolean discoveryApplied;
        private boolean finalizerScheduled;

        private ActiveScan(long sequence, CatalogCandidate previous,
                           boolean pruneOpportunity) {
            this.previous = previous;
            this.pruneOpportunity = pruneOpportunity;
            executor = Executors.newFixedThreadPool(Math.max(2,
                    Runtime.getRuntime().availableProcessors() / 2), runnable -> {
                var thread = new Thread(runnable, "YSM Catalog Scan " + sequence);
                thread.setDaemon(true);
                thread.setPriority(Math.max(Thread.MIN_PRIORITY,
                        Thread.NORM_PRIORITY - 1));
                return thread;
            });
        }

        private void start() {
            executor.execute(this::discover);
        }

        private void discover() {
            try {
                var value = reconciler.discoverIncremental();
                var count = Math.addExact(value.sources().size(), value.packs().size());
                if (count > MAX_INPUTS) {
                    throw new IllegalStateException("Catalog scan input capacity exceeded");
                }
                expectedOutcomes = count;
                discovery = value;
                for (var source : value.sources()) {
                    executor.execute(() -> resolve(() ->
                            reconciler.resolveIncremental(source)));
                }
                for (var pack : value.packs()) {
                    executor.execute(() -> resolve(() ->
                            reconciler.resolveIncremental(pack)));
                }
            } catch (Throwable failure) {
                fail(failure);
            }
        }

        private void resolve(Supplier<Object> operation) {
            try {
                outcomes.add(operation.get());
            } catch (Throwable failure) {
                fail(failure);
            } finally {
                completedOutcomes.incrementAndGet();
            }
        }

        private synchronized void fail(Throwable failure) {
            if (discoveryFailure == null) {
                discoveryFailure = failure;
                executor.shutdownNow();
            }
        }

        private void tick() {
            if (discoveryFailure != null) {
                if (executor.isTerminated()) {
                    disposePendingOutcomes();
                    finish(this, ReloadStatus.FAILED, message(discoveryFailure));
                }
                return;
            }
            var discovered = discovery;
            if (discovered == null) {
                return;
            }
            if (!discoveryApplied) {
                applyDiscovery(discovered);
                discoveryApplied = true;
                if (!errors.isEmpty()) {
                    publishProjection(discovered.startedAt());
                }
                publishedOutcomes = 0;
            }
            for (var disposed = 0; disposed < DISPOSITIONS_PER_TICK; disposed++) {
                var outcome = outcomes.poll();
                if (outcome == null) {
                    break;
                }
                if (outcome instanceof CatalogReconciler.ResolvedSource source) {
                    applySource(source);
                } else if (outcome instanceof CatalogReconciler.ResolvedPack pack) {
                    applyPack(pack);
                } else {
                    fail(new IllegalStateException(
                            "Catalog worker returned an unsupported outcome"));
                    break;
                }
                disposedOutcomes++;
            }
            if (disposedOutcomes != publishedOutcomes) {
                publishProjection(discovered.startedAt());
                publishedOutcomes = disposedOutcomes;
            }
            if (expectedOutcomes >= 0
                    && completedOutcomes.get() == expectedOutcomes
                    && disposedOutcomes == expectedOutcomes
                    && !finalizerScheduled) {
                finalizerScheduled = true;
                executor.execute(() -> finalizeScan(discovered));
            }
            var terminal = finalOutcome;
            if (terminal != null && executor.isTerminated()) {
                if (terminal.failure != null) {
                    errors.add(ModelScanError.infrastructure(
                            CatalogRootKind.CUSTOM, convertedRoot.toString(),
                            "CATALOG_FINALIZATION_FAILED",
                            terminal.failure instanceof IOException io
                                    ? io : new IOException(terminal.failure)));
                    publishProjection(discovered.startedAt());
                    finish(this, ReloadStatus.FAILED, message(terminal.failure));
                } else {
                    if (applyConfirmedDeletions(discovered)) {
                        publishProjection(discovered.startedAt());
                    }
                    if (terminal.prune == ConvertedCacheCoordinator.PruneResult.FAILED) {
                        errors.add(ModelScanError.infrastructure(
                                CatalogRootKind.CUSTOM, convertedRoot.toString(),
                                "CONVERTED_PRUNE_FAILED",
                                new IOException("Converted prune failed")));
                        publishProjection(discovered.startedAt());
                    }
                    finish(this, ReloadStatus.COMMITTED, "");
                }
            }
        }

        private void applyDiscovery(CatalogReconciler.ScanDiscovery value) {
            previous.snapshot().byModelId().values().forEach(record ->
                    effectiveRecords.put(record.location(), record));
            previous.index().entries().forEach(entry ->
                    effectiveIndex.put(entry.location(), entry));
            previous.snapshot().packs().forEach(pack ->
                    effectivePacks.put(new PackKey(pack.rootKind(), pack.hierarchy()), pack));
            errors.addAll(value.errors());
        }

        private void applySource(CatalogReconciler.ResolvedSource outcome) {
            if (outcome.error() != null) {
                errors.add(outcome.error());
                return;
            }
            var entry = outcome.entry();
            var location = entry.location();
            retainConverted(entry.backingFile());
            var path = location.path().value();
            if (acceptedModelIds.contains(entry.modelId())
                    || acceptedPaths.contains(path)
                    || conflictsWithIntrinsicDefault(entry)) {
                errors.add(ModelScanError.from(location.rootKind(), path,
                        new IllegalArgumentException(
                                "Catalog source conflicts with an accepted model")));
                outcome.content().representation().close();
                return;
            }
            effectiveIndex.put(location, entry);
            outcome.convertedIndex().ifPresent(convertedIndexes::add);
            warnings.addAll(outcome.warnings());
            effectiveRecords.remove(location);
            acceptedModelIds.add(entry.modelId());
            acceptedPaths.add(path);
            acceptedLocations.add(location);
            effectiveRecords.put(location, new CatalogRecord(location,
                    new CatalogContentBinding(entry.modelId(), outcome.content())));
            acceptedOrder.add(location);
        }

        private void applyPack(CatalogReconciler.ResolvedPack outcome) {
            if (outcome.error() != null) {
                errors.add(outcome.error());
                return;
            }
            outcome.pack().ifPresent(pack -> effectivePacks.put(
                    new PackKey(pack.rootKind(), pack.hierarchy()), pack));
        }

        private void publishProjection(Instant startedAt) {
            var selected = selectRecords(
                    effectiveRecords, acceptedOrder, acceptedLocations);
            var packs = effectivePacks.values().stream().sorted().toList();
            var report = new ModelScanReport(startedAt, Instant.now(),
                    concat(errors, selected.conflicts), warnings);
            var selectedIdentities = selected.records.values().stream()
                    .collect(Collectors.toUnmodifiableMap(
                            CatalogRecord::location,
                            record -> record.binding().content()
                                    .representation().identity()));
            var indexEntries = effectiveIndex.values().stream()
                    .filter(entry -> entry.identity().equals(
                            selectedIdentities.get(entry.location())))
                    .sorted(Comparator
                            .comparingInt((CatalogIndexEntry entry) ->
                                    rootPriority(entry.location().rootKind()))
                            .thenComparing(entry -> entry.location().path().value()))
                    .toList();
            var candidate = new CatalogCandidate(
                    new CatalogIndexSnapshot(indexEntries, packs, report),
                    new CatalogSnapshot(selected.records, packs, report));
            publish(candidate);
            if (pruneOpportunity) {
                candidate.index().entries().stream()
                        .map(CatalogIndexEntry::backingFile)
                        .forEach(this::retainConverted);
            }
        }

        private boolean conflictsWithIntrinsicDefault(CatalogIndexEntry entry) {
            return effectiveRecords.values().stream()
                    .filter(record -> isIntrinsicDefault(record.location()))
                    .anyMatch(record -> record.binding().modelId().equals(entry.modelId())
                            || record.location().path().value().equals(
                            entry.location().path().value()));
        }

        private void retainConverted(Path path) {
            if (!pruneOpportunity) {
                return;
            }
            var checked = path.toAbsolutePath().normalize();
            if (checked.startsWith(convertedRoot)) {
                retainedConverted.add(checked);
            }
        }

        private boolean applyConfirmedDeletions(
                CatalogReconciler.ScanDiscovery value) {
            var observed = value.sources().stream()
                    .map(source -> new CatalogModelLocation(
                            source.key().root().rootKind(),
                            source.key().relativePath()))
                    .collect(Collectors.toUnmodifiableSet());
            var observedPacks = value.packs().stream()
                    .map(pack -> new PackKey(
                            pack.key().root().rootKind(), pack.key().hierarchy()))
                    .collect(Collectors.toUnmodifiableSet());
            var completeRoots = value.completeRoots().keySet();
            var changed = effectiveRecords.entrySet().removeIf(entry ->
                    completeRoots.contains(entry.getKey().rootKind())
                            && !isIntrinsicDefault(entry.getKey())
                            && !observed.contains(entry.getKey()));
            changed |= effectiveIndex.entrySet().removeIf(entry ->
                    completeRoots.contains(entry.getKey().rootKind())
                            && !observed.contains(entry.getKey()));
            changed |= effectivePacks.entrySet().removeIf(entry ->
                    completeRoots.contains(entry.getKey().root())
                            && !observedPacks.contains(entry.getKey()));
            return changed;
        }

        private void finalizeScan(CatalogReconciler.ScanDiscovery discovered) {
            ConvertedCacheCoordinator.PruneResult prune = null;
            Throwable failure = null;
            try {
                reconciler.verifyDiscovery(discovered);
                var scopes = discovered.completeRoots().keySet().stream()
                        .map(CatalogRootKind::namespace)
                        .collect(Collectors.toUnmodifiableSet());
                reconciler.replaceIncrementalIndex(scopes, convertedIndexes);
                if (pruneOpportunity) {
                    prune = pruner.prune(retainedConverted);
                }
            } catch (Throwable error) {
                failure = error;
            } finally {
                finalOutcome = new FinalOutcome(prune, failure);
                executor.shutdown();
            }
        }

        private void cancelAndAwait() {
            executor.shutdownNow();
            var interrupted = false;
            while (!executor.isTerminated()) {
                try {
                    executor.awaitTermination(1, TimeUnit.DAYS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                    executor.shutdownNow();
                }
            }
            disposePendingOutcomes();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void disposePendingOutcomes() {
            for (Object outcome; (outcome = outcomes.poll()) != null;) {
                if (outcome instanceof CatalogReconciler.ResolvedSource source
                        && source.error() == null) {
                    try {
                        source.content().representation().close();
                    } catch (Throwable failure) {
                        YesSteveModel.LOGGER.error(
                                "Failed to dispose unpublished catalog content", failure);
                    }
                }
            }
        }
    }

    private static Selection selectRecords(
            Map<CatalogModelLocation, CatalogRecord> source,
            List<CatalogModelLocation> acceptedOrder,
            Set<CatalogModelLocation> acceptedLocations) {
        var baseline = new ArrayList<>(source.values());
        baseline.sort(Comparator
                .comparingInt((CatalogRecord record) ->
                        rootPriority(record.location().rootKind()))
                .thenComparing(record -> record.location().path().value()));
        var ordered = new ArrayList<CatalogRecord>(baseline.size());
        baseline.stream().filter(record -> isIntrinsicDefault(record.location()))
                .forEach(ordered::add);
        acceptedOrder.stream().map(source::get).filter(Objects::nonNull)
                .forEach(ordered::add);
        baseline.stream().filter(record -> !isIntrinsicDefault(record.location())
                        && !acceptedLocations.contains(record.location()))
                .forEach(ordered::add);
        var records = new LinkedHashMap<Hash256, CatalogRecord>();
        var paths = new LinkedHashMap<String, CatalogRecord>();
        var conflicts = new ArrayList<ModelScanError>();
        for (var record : ordered) {
            var path = record.location().path().value();
            if (paths.containsKey(path) || records.containsKey(record.binding().modelId())) {
                conflicts.add(ModelScanError.from(record.location().rootKind(), path,
                        new IllegalArgumentException(
                                "Catalog source conflicts with a selected model")));
                continue;
            }
            paths.put(path, record);
            records.put(record.binding().modelId(), record);
        }
        return new Selection(records, conflicts);
    }

    private static int rootPriority(CatalogRootKind root) {
        return switch (root) {
            case BUILTIN -> 0;
            case AUTH -> 1;
            case CUSTOM -> 2;
        };
    }

    private static boolean isIntrinsicDefault(CatalogModelLocation location) {
        return location.rootKind() == CatalogRootKind.BUILTIN
                && location.path().value().equals("default");
    }

    private static List<ModelScanError> concat(
            List<ModelScanError> errors, List<ModelScanError> conflicts) {
        var result = new ArrayList<ModelScanError>(errors.size() + conflicts.size());
        result.addAll(errors);
        result.addAll(conflicts);
        return result;
    }

    private static String message(Throwable failure) {
        return Objects.requireNonNullElse(
                failure.getMessage(), failure.getClass().getSimpleName());
    }

    private record Selection(Map<Hash256, CatalogRecord> records,
                             List<ModelScanError> conflicts) {
    }

    private record PackKey(CatalogRootKind root, String hierarchy) {
    }

    private record FinalOutcome(ConvertedCacheCoordinator.PruneResult prune,
                                Throwable failure) {
    }

    @FunctionalInterface
    private interface Pruner {
        ConvertedCacheCoordinator.PruneResult prune(Set<Path> retained);
    }

    public final class Subscription implements AutoCloseable {
        private final Consumer<CatalogTransition> listener;
        private boolean subscriptionClosed;

        private Subscription(Consumer<CatalogTransition> listener) {
            this.listener = listener;
        }

        @Override
        public void close() {
            synchronized (ReloadableModelCatalog.this) {
                if (!subscriptionClosed) {
                    subscriptionClosed = true;
                    listeners.remove(listener);
                }
            }
        }
    }
}
