package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.v2.storage.AtomicObjectStore;
import cc.sirrus.ysmlib.v2.storage.DerivedCache;
import cc.sirrus.ysmlib.v2.storage.RemoteCacheBudget;
import cc.sirrus.ysmlib.v2.storage.RemoteLoads;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import cc.sirrus.ysmlib.v2.sync.FragmentAssembly;
import cc.sirrus.ysmlib.v2.sync.PublicationStream;
import cc.sirrus.ysmlib.v2.sync.RevisionToken;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SyncAndCacheTest {
    @Test void closeWakesDroppedTasksAndReleasesQueuedConsumptionPin(@TempDir java.nio.file.Path root) throws Exception {
        var tasks = new java.util.ArrayDeque<Runnable>();
        var budget = new RemoteCacheBudget(root, 1);
        var loads = new RemoteLoads<String,String>(budget);
        var model = "e".repeat(64);
        var path = budget.chunkPath(model, "f".repeat(64), false);
        Files.createDirectories(path.getParent());
        Files.write(path, new byte[4]);
        var waiting = loads.<String,String>load(model, tasks::add, () -> false, ignored -> List.of("chunk"),
                ignored -> "key", ignored -> CompletableFuture.completedFuture("data"),
                (items, bytes, retired) -> fail("queued consumer must not start"), ignored -> fail());
        tasks.remove().run();
        var unstarted = loads.<String,String>load(model, tasks::add, () -> false, ignored -> fail(),
                ignored -> fail(), ignored -> fail(), (items, bytes, retired) -> fail(), ignored -> fail());
        budget.published(4);
        assertTrue(Files.exists(path));
        loads.close();
        assertTrue(waiting.isCancelled());
        assertTrue(unstarted.isCancelled());
        tasks.clear();
        budget.published(4);
        assertFalse(Files.exists(path));
    }

    @Test void partialMetadataAndChunkBatchesHaveDifferentCommitRules() throws Exception {
        var batch = cc.sirrus.ysmlib.v2.storage.RemoteBatch.<String,String,String>fetch(
                List.of("one","two"), value -> value, java.io.IOException::new, receiver -> {
                    try {
                        receiver.accept("one", () -> "payload");
                        assertThrows(java.io.IOException.class,
                                () -> receiver.accept("one", () -> fail("duplicate copied")));
                    } catch (java.io.IOException failure) { return CompletableFuture.failedFuture(failure); }
                    return CompletableFuture.completedFuture(null);
                }).join();
        assertEquals("payload", batch.find("one"));
        assertNull(batch.find("two"));
        assertThrows(java.io.IOException.class, () -> batch.verifyAndPublish(List.of("one","two"),
                value -> value, () -> false, (id, data) -> {}, (id, data) -> fail("partial publish")));
    }

    @Test void remoteLoadSharesOnlyNetworkAndReleasesAnUndeliverableHit(@TempDir java.nio.file.Path root) throws Exception {
        var budget = new RemoteCacheBudget(root, 4);
        String model = "c".repeat(64);
        var incoming = new CompletableFuture<String>();
        var starts = new AtomicInteger();
        var disposals = new AtomicInteger();
        try (var loads = new RemoteLoads<String, String>(budget)) {
            java.util.function.Supplier<CompletableFuture<String>> start = () -> loads.<String, String>load(
                    model, Runnable::run, () -> false, retired -> List.of("texture"), items -> "session-key",
                    items -> { starts.incrementAndGet(); return incoming; }, (items, data, retired) -> data,
                    ignored -> disposals.incrementAndGet());
            var first = start.get();
            var second = start.get();
            first.cancel(false);
            assertFalse(incoming.isCancelled());
            incoming.complete("verified");
            assertEquals("verified", second.join());
            assertEquals(1, starts.get());
            var stale = new AtomicBoolean();
            var hit = loads.<String, String>load(model, Runnable::run, stale::get, retired -> List.of(),
                    items -> fail("no key for a cache hit"), items -> fail("no network for a cache hit"),
                    (items, data, retired) -> { stale.set(true); return "superseded"; },
                    value -> { assertEquals("superseded", value); disposals.incrementAndGet(); });
            assertTrue(hit.isCancelled());
            assertEquals(1, disposals.get());
        }
    }

    @Test void remoteVerificationIsSharedUntilCommitAndLastTicketCancelsNetwork(@TempDir java.nio.file.Path root) throws Exception {
        var tasks = new java.util.ArrayDeque<Runnable>();
        var incoming = new CompletableFuture<String>();
        var starts = new AtomicInteger();
        var commits = new AtomicInteger();
        var consumed = new AtomicInteger();
        try (var loads = new RemoteLoads<String, String>(new RemoteCacheBudget(root, 1024))) {
            java.util.function.Supplier<CompletableFuture<Integer>> start = () -> loads.<String, Integer>load(
                    "d".repeat(64), tasks::add, () -> false, retired -> List.of("blob"), items -> "session-key",
                    items -> { starts.incrementAndGet(); return incoming; },
                    (items, data, abandoned) -> { assertFalse(abandoned.getAsBoolean()); commits.incrementAndGet(); },
                    (items, data, retired) -> { assertEquals(1, commits.get()); return consumed.incrementAndGet(); },
                    value -> fail("unexpected discard"));
            var first = start.get();
            var second = start.get();
            var third = start.get();
            tasks.remove().run();
            incoming.complete("bytes");
            tasks.remove().run();
            tasks.remove().run();
            first.cancel(false);
            assertEquals(0, commits.get());
            while (!tasks.isEmpty()) tasks.remove().run();
            assertEquals(1, starts.get());
            assertEquals(1, commits.get());
            assertNotEquals(second.join(), third.join());
            var pending = new CompletableFuture<String>();
            var last = loads.<String, String>load("d".repeat(64), Runnable::run, () -> false,
                    retired -> List.of("blob"), items -> "other", items -> pending,
                    (items, data, abandoned) -> fail("cancelled batch"), (items, data, retired) -> data, ignored -> {});
            last.cancel(false);
            assertTrue(pending.isCancelled());
        }
    }

    @Test void publicationStreamBoundsRetransmissionsAndFencesTheFirstBaseline() throws Exception {
        var stream = new PublicationStream<Object, String>(3, 8, 2, 1);
        assertTrue(stream.accept(true, 1, 1, true, 4, 0, 1, "B", null).isEmpty());
        assertTrue(stream.accept(true, 1, 1, true, 4, 0, 1, "B", null).isEmpty());
        var full = stream.accept(true, 1, 0, false, 4, 0, 1, "A", null).orElseThrow();
        assertEquals(java.util.List.of("A", "B"), full.operations());
        var before = new Object();
        assertTrue(stream.accept(false, 2, 2, true, 1, 0, 1, "C", before).isEmpty());
        assertTrue(stream.accept(false, 2, 0, false, 1, 0, 1, "A", new Object()).isEmpty());
        var delta = stream.accept(false, 2, 1, false, 1, 1, 1, "B", before).orElseThrow();
        assertSame(before, delta.baseline());
        assertTrue(delta.drifted());
        assertThrows(java.io.IOException.class, () -> stream.accept(false, 3, 0, true, 9, 0, 1, "A", before));
        assertThrows(java.io.IOException.class, () -> stream.accept(false, 3, 0, true, 1, 0, 1, "A", before));
        assertThrows(java.io.IOException.class, () -> stream.accept(false, 4, 0, true, 1, 1, 2, "A", before));
    }

    @Test void overBudgetCacheRetriesAfterLastConsumerUnpins(@TempDir java.nio.file.Path root) throws Exception {
        var budget = new RemoteCacheBudget(root, 4);
        String model = "a".repeat(64);
        var dir = Files.createDirectory(root.resolve(model));
        var object = dir.resolve("b".repeat(64) + ".bin");
        var unrelated = Files.write(dir.resolve("keep.txt"), new byte[8]);
        try (var pin = budget.pin(model); var peer = budget.pin(model)) {
            Files.write(object, new byte[8]);
            org.junit.jupiter.api.Assumptions.assumeTrue(Files.readAttributes(object,
                    java.nio.file.attribute.BasicFileAttributes.class).fileKey() != null);
            budget.published(8);
            assertTrue(Files.exists(object));
            pin.close();
            budget.afterConsumption(Runnable::run);
            assertTrue(Files.exists(object));
        }
        budget.afterConsumption(Runnable::run);
        assertFalse(Files.exists(object));
        assertTrue(Files.exists(unrelated));
    }
    @Test void revisionFenceIsMonotonic() {
        var first = new RevisionToken();
        var second = first.next();
        assertTrue(second.value() > first.value());
        assertTrue(second.matches(new RevisionToken(1)));
        assertFalse(first.matches(second));
    }

    @Test void byteFragmentsAssembleOutOfOrderAndRejectOverlap() {
        var assembly = new FragmentAssembly(FragmentAssembly.Address.BYTE_OFFSET, 4, 6, true);
        assertTrue(assembly.accept(3, true, ByteBuffer.wrap(new byte[] {'d','e','f'}), 6));
        assertTrue(assembly.accept(0, false, ByteBuffer.wrap(new byte[] {'a','b','c'}), 3));
        assertTrue(assembly.complete());
        assertArrayEquals(new byte[] {'a','b','c','d','e','f'}, assembly.assemble());
        assertFalse(assembly.accept(2, false, ByteBuffer.wrap(new byte[] {'x'}), 0));
    }

    @Test void derivedCacheBindsSourceAndTreatsCorruptionAsMiss() throws Exception {
        var root = Files.createTempDirectory("omysm-v2-cache");
        var objects = new AtomicObjectStore(root.resolve("objects"));
        var cache = new DerivedCache(objects, "test.derived", 1, "profile", 1024);
        var file = root.resolve("objects").resolve("preview.spc");
        byte[] payload = "payload".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        cache.replace(file, "source-a", payload);
        assertArrayEquals(payload, cache.load(file, "source-a").orElseThrow());
        assertTrue(cache.load(file, "source-b").isEmpty());
        Files.write(file, new byte[] {1, 2, 3});
        assertTrue(cache.load(file, "source-a").isEmpty());
    }
}
