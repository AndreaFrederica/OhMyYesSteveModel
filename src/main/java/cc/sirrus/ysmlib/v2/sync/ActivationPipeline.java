package cc.sirrus.ysmlib.v2.sync;

import cc.sirrus.ysmlib.v2.CanonicalAssetIdentity;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** One connection's activation work. Collection-only revisions share entry futures, not
 * the resulting snapshot. PublicationSession still fences the final commit by ticket. */
public final class ActivationPipeline<K,E,P,S,A,B> implements AutoCloseable {
    public interface Backend<E,S,B> {
        /** Null means the entry needs metadata from the authority. */
        S probe(E entry, BooleanSupplier cancelled) throws Exception;
        CompletableFuture<B> fetch(List<E> missing);
        S resolve(E entry, B batch, BooleanSupplier cancelled) throws Exception;
        S failure(E entry, Throwable cause);
    }

    private final class Work {
        final K key;
        final E entry;
        final CompletableFuture<S> result = new CompletableFuture<>();
        volatile boolean retired;
        int subscribers; // guarded by the pipeline lock
        Work(K key, E entry) {
            this.key = key;
            this.entry = entry;
            // A completed work item is only an in-flight coordination record;
            // the authoritative terminal state lives in the caller's
            // ActivationSnapshot.  Do not retain one record per model for the
            // lifetime of a connection after the last subscriber is gone.
            result.whenComplete((ignored, failure) -> discardCompleted(this));
        }
        boolean cancelled() { return retired || result.isDone(); }
        void finish(S state) {
            if (!retired) result.complete(Objects.requireNonNull(state));
        }
        void fail(Throwable cause) {
            if (cancelled()) return;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                    && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof Error) { result.completeExceptionally(cause); return; }
            try { finish(backend.failure(entry, cause)); }
            catch (Throwable error) { result.completeExceptionally(error); }
        }
    }

    private final PublicationSession.Adapter<K,E,P,S,A> adapter;
    private final Backend<E,S,B> backend;
    private final Executor workers;
    private final BiPredicate<E,E> equivalent;
    private final Map<K,Work> pending = new LinkedHashMap<>();
    private final Map<CompletableFuture<B>,List<Work>> actions = new IdentityHashMap<>();
    private Map<K,E> authority = Map.of();
    private boolean closed;

    private synchronized void discardCompleted(Work work) {
        if (work.subscribers == 0 && pending.get(work.key) == work) {
            pending.remove(work.key);
        }
    }

    public ActivationPipeline(PublicationSession.Adapter<K,E,P,S,A> adapter, Backend<E,S,B> backend,
                              Executor workers) {
        this(adapter, backend, workers, Objects::equals);
    }
    /**
     * Construct with the authority's content-equivalence policy. Revision
     * changes normally retain the in-flight transfer; content changes retire
     * it. The predicate is never used to authorize a publication.
     */
    public ActivationPipeline(PublicationSession.Adapter<K,E,P,S,A> adapter, Backend<E,S,B> backend,
                              Executor workers, BiPredicate<E,E> equivalent) {
        this.adapter = Objects.requireNonNull(adapter);
        this.backend = Objects.requireNonNull(backend);
        this.workers = Objects.requireNonNull(workers);
        this.equivalent = Objects.requireNonNull(equivalent);
    }
    /** Content-aware policy for entries carrying V2 canonical identities. */
    public static <E> BiPredicate<E,E> canonicalContent(Function<E,CanonicalAssetIdentity> identity) {
        Objects.requireNonNull(identity);
        return (left,right) -> {
            if (left == right) return true;
            if (left == null || right == null) return false;
            var a=identity.apply(left);var b=identity.apply(right);
            return a != null && a.sameContent(b);
        };
    }

    public CompletableFuture<A> activate(A base) {
        return activate(base, () -> true);
    }

    /**
     * Activate under a host-owned lifetime fence.  The predicate is intentionally
     * evaluated only at the subscription boundary and before publishing the
     * resulting snapshot: a stale world/entity/owner subscription must never
     * commit its result, while another subscriber may continue using the shared
     * work item.
     */
    public CompletableFuture<A> activate(A base, BooleanSupplier current) {
        Objects.requireNonNull(current, "current");
        if (!current.getAsBoolean()) {
            return CompletableFuture.failedFuture(new CancellationException("Activation context is stale"));
        }
        var publication = adapter.publication(base);
        // Publication adapters are host code.  Freeze the maps before any
        // asynchronous work starts so a mutable DTO cannot rewrite the
        // authority or the result set after the revision fence was captured.
        var entries = Map.copyOf(adapter.entries(publication));
        var states = Map.copyOf(adapter.states(base));
        var starts = new ArrayList<Work>();
        var interests = new LinkedHashMap<K,Work>();
        var results = new LinkedHashMap<K,CompletableFuture<S>>();
        var retired = new Retirement();
        synchronized (this) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Activation closed"));
            // The caller may have expired while waiting for the pipeline
            // monitor.  Do not let that stale invocation replace shared
            // authority or retire work belonging to a newer subscriber.
            if (!current.getAsBoolean()) {
                return CompletableFuture.failedFuture(new CancellationException("Activation context is stale"));
            }
            authority = Map.copyOf(entries);
            // A publication replacement only invalidates work whose own
            // entry changed or disappeared.  Unchanged entries deliberately
            // keep their shared transfer: replacing the catalogue must not
            // redownload every model or cancel an activation that another
            // subscriber is still waiting for.
            retired.removeIf(key -> {
                var work = pending.get(key);
                return work != null && (!entries.containsKey(key)
                        || !equivalent.test(work.entry, entries.get(key))
                        || adapter.terminal(states.get(key)));
            });
            entries.forEach((key, entry) -> {
                var state = states.get(key);
                if (adapter.terminal(state)) results.put(key, CompletableFuture.completedFuture(state));
                else {
                    var work = pending.computeIfAbsent(key, ignored -> {
                        var created = new Work(key, entry);
                        starts.add(created);
                        return created;
                    });
                    work.subscribers++;
                    interests.put(key, work);
                    results.put(key, work.result);
                }
            });
        }
        retired.cancel();
        var batch = CompletableFuture.allOf(results.values().toArray(CompletableFuture[]::new)).thenApply(done -> {
            if (!current.getAsBoolean()) {
                throw new CancellationException("Activation context is stale");
            }
            var resolved = new LinkedHashMap<K,S>();
            results.forEach((key, future) -> resolved.put(key, future.join()));
            return adapter.snapshot(publication, resolved);
        });
        // Return a real per-context subscription.  Cancelling this wrapper
        // releases only this subscriber; shared work is retired only when its
        // last subscriber disappears.
        var subscription = new CompletableFuture<A>();
        batch.whenComplete((value, error) -> {
            if (!current.getAsBoolean()) {
                subscription.cancel(false);
            } else if (error != null) {
                subscription.completeExceptionally(error);
            } else {
                subscription.complete(value);
            }
        });
        subscription.whenComplete((value, error) -> release(interests, subscription.isCancelled()));
        if (!starts.isEmpty()) probe(starts);
        return subscription;
    }

    private void release(Map<K,Work> interests, boolean cancelled) {
        var retired = new Retirement();
        synchronized (this) {
            for (var work : interests.values()) work.subscribers--;
            interests.values().forEach(this::discardCompleted);
            if (!cancelled) return;
            // Restart may already have installed a different work item under this key.
            retired.removeIf(key -> {
                var work = interests.get(key);
                return work != null && work == pending.get(key) && work.subscribers == 0
                        && !work.result.isDone();
            });
        }
        retired.cancel();
    }

    private void probe(List<Work> starts) {
        var lookups = new ArrayList<CompletableFuture<?>>();
        for (var item : starts) {
            if (item.cancelled()) continue;
            try {
                lookups.add(CompletableFuture.runAsync(() -> {
                    if (item.cancelled()) return;
                    try {
                        var hit = backend.probe(item.entry, item::cancelled);
                        if (hit != null) item.finish(hit);
                    } catch (Throwable failure) { item.fail(failure); }
                }, workers));
            } catch (RuntimeException rejected) { item.fail(rejected); }
        }
        CompletableFuture.allOf(lookups.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) -> {
            if (error != null) starts.forEach(item -> item.fail(error));
            else fetch(starts.stream().filter(item -> !item.cancelled()).toList());
        });
    }

    private void fetch(List<Work> missing) {
        if (missing.isEmpty()) return;
        final CompletableFuture<B> action;
        try { action = Objects.requireNonNull(backend.fetch(missing.stream().map(item -> item.entry).toList())); }
        catch (Throwable error) { missing.forEach(item -> item.fail(error)); return; }
        synchronized (this) {
            if (missing.stream().anyMatch(item -> !item.cancelled())) actions.put(action, missing);
        }
        if (missing.stream().allMatch(Work::cancelled)) action.cancel(false);
        action.whenComplete((batch, failure) -> {
            synchronized (this) { actions.remove(action); }
            if (failure != null) { missing.forEach(item -> item.fail(failure)); return; }
            if (missing.stream().allMatch(Work::cancelled)) return;
            try {
                workers.execute(() -> {
                    for (var item : missing) {
                        if (item.cancelled()) continue;
                        try { item.finish(backend.resolve(item.entry, batch, item::cancelled)); }
                        catch (Throwable error) { item.fail(error); }
                    }
                });
            } catch (RuntimeException rejected) { missing.forEach(item -> item.fail(rejected)); }
        });
    }

    /** Mark under the registry lock; run arbitrary future callbacks only after unlocking. */
    private final class Retirement {
        final List<CompletableFuture<?>> futures = new ArrayList<>();
        void removeIf(java.util.function.Predicate<K> remove) {
            pending.entrySet().removeIf(entry -> {
                if (!remove.test(entry.getKey())) return false;
                entry.getValue().retired = true;
                futures.add(entry.getValue().result);
                return true;
            });
            actions.entrySet().removeIf(entry -> {
                if (!entry.getValue().stream().allMatch(Work::cancelled)) return false;
                futures.add(entry.getKey());
                return true;
            });
        }
        void cancel() { futures.forEach(future -> future.cancel(false)); }
    }

    public void restart(Set<K> keys) {
        var retired = new Retirement();
        synchronized (this) { retired.removeIf(keys::contains); }
        retired.cancel();
    }

    @Override public void close() {
        var retired = new Retirement();
        synchronized (this) {
            closed = true;
            authority = Map.of();
            retired.removeIf(key -> true);
        }
        retired.cancel();
    }
}
