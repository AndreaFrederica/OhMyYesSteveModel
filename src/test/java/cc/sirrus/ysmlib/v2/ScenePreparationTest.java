package cc.sirrus.ysmlib.v2;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ScenePreparationTest {
    @Test void cancelledWaiterNeverReadsPackageAndFailureReleasesGate() throws Exception {
        var owner = Executors.newSingleThreadExecutor();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            var task = owner.submit(() -> ScenePreparation.exclusive(() -> false, () -> {
                entered.countDown();
                try {
                    return release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var checked = new AtomicBoolean();
            assertThrows(CancellationException.class, () -> ScenePreparation.prepare(
                    () -> fail("A cancelled waiter must not expand the source"), null,
                    () -> checked.getAndSet(true), null, event -> {}, null));
            release.countDown();
            assertTrue(task.get(3, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> ScenePreparation.exclusive(() -> false,
                    () -> { throw new IOException("decode failed"); }));
            assertEquals("ready", ScenePreparation.exclusive(() -> false, () -> "ready"));
        } finally {
            release.countDown();
            owner.shutdownNow();
        }
    }
}
