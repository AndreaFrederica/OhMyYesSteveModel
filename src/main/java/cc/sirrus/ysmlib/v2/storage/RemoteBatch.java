package cc.sirrus.ysmlib.v2.storage;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** One bounded transfer. Each source value must be detached from transport buffers before returning. */
public final class RemoteBatch<K, D, V> {
    @FunctionalInterface public interface Receive<D, V> {
        void accept(D descriptor, Supplier<V> snapshot) throws IOException;
    }
    @FunctionalInterface public interface Check<T, V> {
        void apply(T item, V value) throws IOException;
    }
    private final Map<K, D> expected;
    private final Map<K, V> values;
    private final Function<D, K> key;
    private final Function<String, IOException> invalid;

    private RemoteBatch(Map<K, D> expected, Map<K, V> values, Function<D, K> key, Function<String, IOException> invalid) {
        this.expected = expected;
        this.values = values;
        this.key = key;
        this.invalid = invalid;
    }

    public static <K,D,V> CompletableFuture<RemoteBatch<K,D,V>> fetch(
            List<D> descriptors, Function<D,K> key, Function<String,IOException> invalid,
            Function<Receive<D,V>,CompletableFuture<Void>> start) {
        var expected = new LinkedHashMap<K,D>();
        for (var descriptor : descriptors) {
            K id = Objects.requireNonNull(key.apply(descriptor));
            if (expected.putIfAbsent(id, descriptor) != null)
                return CompletableFuture.failedFuture(invalid.apply("Duplicate requested object: " + id));
        }
        var received = new ConcurrentHashMap<K,V>();
        var claimed = ConcurrentHashMap.<K>newKeySet();
        var network = Objects.requireNonNull(start.apply((descriptor,snapshot) -> {
            K id = key.apply(descriptor);
            if (id == null || !descriptor.equals(expected.get(id)))
                throw invalid.apply("Unexpected remote object: " + id);
            if (!claimed.add(id)) throw invalid.apply("Duplicate remote object: " + id);
            received.put(id, Objects.requireNonNull(snapshot.get()));
        }));
        var result = network.thenApply(ignored -> {
            // Activation resolves prefixes independently. Chunk users require the entire set below.
            return new RemoteBatch<>(Map.copyOf(expected), Map.copyOf(received), key, invalid);
        });
        result.whenComplete((value, failure) -> {
            if (result.isCancelled()) network.cancel(false);
        });
        return result;
    }

    public V find(D descriptor) throws IOException {
        K id = key.apply(descriptor);
        if (!expected.containsKey(id)) return null;
        if (!descriptor.equals(expected.get(id))) throw invalid.apply("Remote descriptor changed: " + id);
        return values.get(id);
    }

    /** Validate all members before attempting any writes. The publisher controls disk error policy. */
    public <T> void verifyAndPublish(List<T> items, Function<T,D> descriptor, BooleanSupplier retired,
                                     Check<T,V> verify, Check<T,V> publish) throws IOException {
        if (items.size() != expected.size() || values.size() != expected.size()) throw invalid.apply("Changed remote batch size");
        var remaining = new HashSet<>(expected.keySet());
        var checked = new ArrayList<V>(items.size());
        for (var item : items) {
            if (retired.getAsBoolean()) throw new CancellationException();
            var d = descriptor.apply(item);
            if (!remaining.remove(key.apply(d))) throw invalid.apply("Changed remote batch");
            V value = find(d);
            verify.apply(item, value);
            checked.add(value);
        }
        for (int i = 0; i < checked.size(); i++) {
            if (retired.getAsBoolean()) throw new CancellationException();
            publish.apply(items.get(i), checked.get(i));
        }
    }
}
