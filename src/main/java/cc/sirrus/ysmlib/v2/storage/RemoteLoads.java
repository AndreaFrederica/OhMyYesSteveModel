package cc.sirrus.ysmlib.v2.storage;

import cc.sirrus.ysmlib.v2.sync.SharedTransfers;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** A model stays pinned across verified cache hits, shared transfer and final consumption.
 * Transfer, verification and cache publication are shared. Each consumer constructs and owns its own value. */
public final class RemoteLoads<K, V> implements AutoCloseable {
    @FunctionalInterface public interface Probe<D> {
        List<D> missing(BooleanSupplier retired) throws IOException;
    }
    @FunctionalInterface public interface Verify<D, V> {
        /** Runs once on a worker for this exact transfer, never bound to an individual ticket. */
        void publish(List<D> missing, V batch, BooleanSupplier abandoned) throws IOException;
    }
    @FunctionalInterface public interface Consume<D, V, T> {
        /** A cache hit supplies an empty list and no network batch. */
        T load(List<D> missing, V batch, BooleanSupplier retired) throws IOException;
    }

    private final RemoteCacheBudget budget;
    private final SharedTransfers<K, V> transfers = new SharedTransfers<>();
    private final Set<CompletableFuture<?>> subscriptions = new HashSet<>();
    private volatile boolean closed;

    public RemoteLoads(RemoteCacheBudget budget) { this.budget = Objects.requireNonNull(budget); }

    public <D, T> CompletableFuture<T> load(String model, Executor workers, BooleanSupplier cancelled,
            Probe<D> probe, Function<List<D>, K> key, Function<List<D>, CompletableFuture<V>> fetch,
            Consume<D, V, T> consume, Consumer<T> discard) {
        return load(model, workers, cancelled, probe, key, fetch, null, consume, discard);
    }

    public <D, T> CompletableFuture<T> load(String model, Executor workers, BooleanSupplier cancelled,
            Probe<D> probe, Function<List<D>, K> key, Function<List<D>, CompletableFuture<V>> fetch,
            Verify<D, V> verify, Consume<D, V, T> consume, Consumer<T> discard) {
        var result = new CompletableFuture<T>();
        synchronized (subscriptions) {
            if (closed) return CompletableFuture.failedFuture(new CancellationException("Remote loads closed"));
            subscriptions.add(result);
        }
        result.whenComplete((value, error) -> {
            synchronized (subscriptions) { subscriptions.remove(result); }
        });
        BooleanSupplier retired = () -> closed || result.isCancelled() || cancelled.getAsBoolean();
        // Never cancel the producer: it can be inside a file read or returning an owned value.
        Runnable begin = () -> {
            final RemoteCacheBudget.Pin pin;
            try {
                check(retired);
                pin = budget.pin(model);
            } catch (IOException | RuntimeException | Error failure) {
                result.completeExceptionally(failure);
                return;
            }
            final CompletableFuture<T> producer;
            try {
                check(retired);
                var missing = List.copyOf(probe.missing(retired));
                check(retired);
                if (missing.isEmpty()) {
                    producer = CompletableFuture.completedFuture(run(consume, missing, null, retired));
                } else {
                    var ticket = transfers.request(key.apply(missing), () -> {
                        var source = Objects.requireNonNull(fetch.apply(missing));
                        return verify == null ? source : verified(model, source, missing, workers, verify);
                    });
                    // Exactly one side claims the pending handoff. A queued task can be dropped by
                    // executor shutdown. A running consumer must retain the pin and dispose its result.
                    var claimed = new java.util.concurrent.atomic.AtomicBoolean();
                    producer = ticket.thenApplyAsync(batch -> {
                        if (!claimed.compareAndSet(false, true)) throw new CancellationException();
                        return run(consume, missing, Objects.requireNonNull(batch), retired);
                    }, workers);
                    result.whenComplete((ignored, failure) -> {
                        if (!result.isCancelled()) return;
                        ticket.cancel(false);
                        if (claimed.compareAndSet(false, true)) producer.cancel(false);
                    });
                }
            } catch (IOException | RuntimeException | Error failure) {
                pin.close();
                result.completeExceptionally(failure);
                budget.afterConsumption(workers);
                return;
            }
            producer.whenComplete((value, failure) -> {
                pin.close();
                try {
                    if (failure != null) result.completeExceptionally(failure);
                    else {
                        boolean delivered = false;
                        try {
                            if (retired.getAsBoolean()) result.cancel(false);
                            else delivered = result.complete(value);
                        } catch (RuntimeException | Error error) {
                            result.completeExceptionally(error);
                        } finally {
                            if (!delivered) discard.accept(value);
                        }
                    }
                } finally {
                    budget.afterConsumption(workers);
                }
            });
        };
        try { workers.execute(begin); }
        catch (RuntimeException stopped) { result.completeExceptionally(stopped); }
        return result;
    }

    private <D> CompletableFuture<V> verified(String model, CompletableFuture<V> source, List<D> missing,
                                               Executor workers, Verify<D, V> verify) {
        var abandoned = new java.util.concurrent.atomic.AtomicBoolean();
        BooleanSupplier retired = () -> closed || abandoned.get();
        var ready = source.thenApplyAsync(batch -> {
            check(retired);
            // Cancelling the last ticket can release its pin while this worker
            // is still inside a validator. Keep the group pinned until it exits.
            try (var pin = budget.pin(model)) {
                check(retired);
                verify.publish(missing, Objects.requireNonNull(batch), retired);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            } finally {
                budget.afterConsumption(workers);
            }
            check(retired);
            return batch;
        }, workers);
        ready.whenComplete((value, failure) -> {
            if (ready.isCancelled()) {
                abandoned.set(true);
                source.cancel(false);
            }
        });
        return ready;
    }

    private static void check(BooleanSupplier retired) {
        if (retired.getAsBoolean()) throw new CancellationException("Remote load retired");
    }

    private static <D, V, T> T run(Consume<D, V, T> consume, List<D> missing, V batch, BooleanSupplier retired) {
        check(retired);
        try { return Objects.requireNonNull(consume.load(missing, batch, retired)); }
        catch (IOException failure) { throw new CompletionException(failure); }
    }

    @Override public void close() {
        final List<CompletableFuture<?>> waiting;
        synchronized (subscriptions) {
            if (closed) return;
            closed = true;
            waiting = List.copyOf(subscriptions);
            subscriptions.clear();
        }
        // Queue shutdown can discard unstarted reads. Wake callers without interrupting running owners.
        waiting.forEach(result -> result.cancel(false));
        transfers.close();
    }
}
