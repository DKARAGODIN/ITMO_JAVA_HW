package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class MyThreadPoolTest {
    @Test
    void twoWorkersCanRunAtTheSameTime() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new MyThreadPool(2)) {
            LightFuture<Integer> first = pool.submit(() -> {
                started.countDown();
                await(release);
                return 1;
            });
            LightFuture<Integer> second = pool.submit(() -> {
                started.countDown();
                await(release);
                return 2;
            });
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS));
                assertFalse(first.isReady());
                assertFalse(second.isReady());
            } finally {
                release.countDown();
            }
            assertEquals(1, first.get());
            assertEquals(2, second.get());
        }
    }

    @Test
    void continuationWaitsItsTurnInTheQueue() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean queuedTaskRan = new AtomicBoolean();
        try (ThreadPool pool = new MyThreadPool(1)) {
            LightFuture<Integer> first = pool.submit(() -> {
                await(release);
                return 1;
            });
            LightFuture<Boolean> continuation = first.thenApply(value -> queuedTaskRan.get());
            try {
                pool.submit(() -> {
                    queuedTaskRan.set(true);
                    return 2;
                });
            } finally {
                release.countDown();
            }
            assertTrue(continuation.get());
        }
    }

    @Test
    void failureReachesEndOfLongChain() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        var cause = new IllegalArgumentException("bad value");
        try (ThreadPool pool = new MyThreadPool(1)) {
            LightFuture<Integer> last = pool.submit(() -> {
                await(release);
                throw cause;
            });
            try {
                for (int i = 0; i < 10_000; i++) {
                    last = last.thenApply(value -> value + 1);
                }
            } finally {
                release.countDown();
            }
            assertSame(cause, assertThrows(LightExecutionException.class, last::get).getCause());
        }
    }

    @Test
    void queuedTasksAndContinuationsComplete() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new MyThreadPool(1)) {
            try {
                assertEquals(1, pool.getNumberOfThreads());
                LightFuture<Integer> first = pool.submit(() -> {
                    await(release);
                    return 7;
                });
                LightFuture<Integer> second = first.thenApply(value -> value * 2);
                final LightFuture<Integer> third = first.thenApply(value -> value + 1);
                LightFuture<Integer> queued = pool.submit(() -> 3);
                assertFalse(first.isReady());
                assertFalse(second.isReady());
                assertFalse(queued.isReady());

                release.countDown();
                assertEquals(14, second.get());
                assertEquals(8, third.get());
                assertEquals(3, queued.get());
                assertTrue(first.isReady());
                assertEquals(6, first.thenApply(value -> value - 1).get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void exceptionsReachDependentFutures() throws Exception {
        var cause = new IllegalArgumentException("bad value");
        try (ThreadPool pool = new MyThreadPool(1)) {
            LightFuture<Integer> failed = pool.submit(() -> {
                throw cause;
            });
            AtomicBoolean applied = new AtomicBoolean();
            LightFuture<Integer> dependent = failed.thenApply(value -> {
                applied.set(true);
                return value;
            });
            assertSame(cause, assertThrows(LightExecutionException.class, failed::get).getCause());
            var exception = assertThrows(LightExecutionException.class, dependent::get);
            assertSame(cause, exception.getCause());
            assertFalse(applied.get());

            LightFuture<Integer> broken = pool.submit(() -> 1).thenApply(value -> {
                throw cause;
            });
            assertSame(cause, assertThrows(LightExecutionException.class, broken::get).getCause());
            assertTrue(broken.isReady());
            assertEquals(2, pool.submit(() -> 2).get());
        }
    }

    @Test
    void shutdownInterruptsWorkerAndCancelsQueuedTasks() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean ran = new AtomicBoolean();
        try (ThreadPool pool = new MyThreadPool(1)) {
            LightFuture<Integer> running = pool.submit(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException expected) {
                    interrupted.set(true);
                }
                return 1;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            LightFuture<Boolean> queued = pool.submit(() -> {
                ran.set(true);
                return true;
            });
            final LightFuture<Boolean> dependent = queued.thenApply(value -> value);
            final LightFuture<Integer> afterRunning = running.thenApply(value -> value + 1);

            pool.shutdown();

            assertTrue(interrupted.get());
            assertEquals(1, running.get());
            assertFalse(ran.get());
            assertThrows(LightExecutionException.class, queued::get);
            assertThrows(LightExecutionException.class, dependent::get);
            assertThrows(LightExecutionException.class, afterRunning::get);
            assertThrows(IllegalStateException.class, () -> pool.submit(() -> 2));
        }
    }

    @Test
    void getCanBeInterruptedWhileWaiting() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new MyThreadPool(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                await(release);
                return 1;
            });
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, future::get);
            } finally {
                Thread.interrupted();
                release.countDown();
            }
            assertEquals(1, future.get());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException expected) {
            Thread.currentThread().interrupt();
            throw new AssertionError(expected);
        }
    }
}
