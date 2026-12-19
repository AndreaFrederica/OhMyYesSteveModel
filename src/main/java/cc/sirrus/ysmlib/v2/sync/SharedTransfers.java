package cc.sirrus.ysmlib.v2.sync;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** One in-flight operation per exact key, scoped to a connection. Values must be shareable
 * and GC-owned; each consumer owns only its ticket. No callbacks run under the registry lock. */
public final class SharedTransfers<K,V> implements AutoCloseable {
    private final Map<K,Flight<V>> active = new HashMap<>();
    private boolean closed;

    private static final class Flight<V> {
        final Set<CompletableFuture<V>> tickets = new LinkedHashSet<>();
        CompletableFuture<V> source;
    }

    public CompletableFuture<V> request(K key, Supplier<CompletableFuture<V>> start) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(start);
        var ticket = new CompletableFuture<V>();
        final Flight<V> flight;
        final boolean first;
        synchronized (this) {
            if (closed) return CompletableFuture.failedFuture(new CancellationException("Transfers closed"));
            flight = active.computeIfAbsent(key, ignored -> new Flight<>());
            first = flight.tickets.isEmpty();
            flight.tickets.add(ticket);
        }
        ticket.whenComplete((value, error) -> release(key, flight, ticket));
        if (first) {
            final CompletableFuture<V> source;
            try {
                source = Objects.requireNonNull(start.get());
            } catch (RuntimeException | Error failure) {
                finish(key, flight, null, failure);
                if (failure instanceof Error fatal) throw fatal;
                return ticket;
            }
            boolean abandoned;
            synchronized (this) {
                abandoned = active.get(key) != flight;
                if (!abandoned) flight.source = source;
            }
            if (abandoned) source.cancel(false);
            else source.whenComplete((value, failure) -> finish(key, flight, value, failure));
        }
        return ticket;
    }

    private void release(K key, Flight<V> flight, CompletableFuture<V> ticket) {
        CompletableFuture<V> cancel;
        synchronized (this) {
            if (!flight.tickets.remove(ticket) || !flight.tickets.isEmpty() || !active.remove(key, flight)) return;
            cancel = flight.source;
        }
        if (cancel != null) cancel.cancel(false);
    }

    private void finish(K key, Flight<V> flight, V value, Throwable failure) {
        final List<CompletableFuture<V>> tickets;
        synchronized (this) {
            if (!active.remove(key, flight)) return;
            tickets = List.copyOf(flight.tickets);
            flight.tickets.clear();
        }
        for (var ticket : tickets) {
            if (failure == null) ticket.complete(value);
            else ticket.completeExceptionally(failure);
        }
    }

    @Override public void close() {
        var pending = new ArrayList<CompletableFuture<?>>();
        synchronized (this) {
            closed = true;
            for (var flight : active.values()) {
                pending.addAll(flight.tickets);
                flight.tickets.clear();
                if (flight.source != null) pending.add(flight.source);
            }
            active.clear();
        }
        pending.forEach(future -> future.cancel(false));
    }
}
