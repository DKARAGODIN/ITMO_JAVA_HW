package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 10, unit = TimeUnit.SECONDS)
class ThreadPoolTest {

    @Test
    void testGetNumberOfThreadsAndInvalidSize() {
        assertThrows(IllegalArgumentException.class, () -> ThreadPoolImpl.create(0));
        assertThrows(IllegalArgumentException.class, () -> ThreadPoolImpl.create(-3));

        try (ThreadPool pool = ThreadPoolImpl.create(4)) {
            assertEquals(4, pool.getNumberOfThreads());
        }
    }

    @Test
    void testSubmitAndGetResult() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            CountDownLatch allowFinish = new CountDownLatch(1);
            LightFuture<Integer> future =
                    pool.submit(
                            () -> {
                                awaitUnchecked(allowFinish);
                                return 42;
                            });

            assertFalse(future.isReady());
            allowFinish.countDown();

            assertEquals(42, future.get());
            assertTrue(future.isReady());
            assertEquals(42, future.get());
        }
    }

    @Test
    void testParallelExecutionAcrossAllThreads() throws Exception {
        int threads = 4;
        try (ThreadPool pool = ThreadPoolImpl.create(threads)) {
            CountDownLatch allStarted = new CountDownLatch(threads);
            CountDownLatch release = new CountDownLatch(1);
            List<LightFuture<Integer>> futures = new ArrayList<>();

            for (int i = 0; i < threads; i++) {
                final int value = i;
                futures.add(
                        pool.submit(
                                () -> {
                                    allStarted.countDown();
                                    awaitUnchecked(release);
                                    return value * 10;
                                }));
            }

            assertTrue(allStarted.await(5, TimeUnit.SECONDS));
            release.countDown();

            for (int i = 0; i < threads; i++) {
                assertEquals(i * 10, futures.get(i).get());
            }
        }
    }

    @Test
    void testExceptionInSupplierWrappedInLightExecutionException() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            IllegalStateException original = new IllegalStateException("boom");
            LightFuture<String> future =
                    pool.submit(
                            () -> {
                                throw original;
                            });

            LightExecutionException thrown =
                    assertThrows(LightExecutionException.class, future::get);
            assertSame(original, thrown.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void testGetThrowsInterruptedExceptionWhenCallerInterrupted() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(1)) {
            CountDownLatch blockTask = new CountDownLatch(1);
            LightFuture<String> future =
                    pool.submit(
                            () -> {
                                awaitUnchecked(blockTask);
                                return "done";
                            });

            AtomicReference<Throwable> caught = new AtomicReference<>();
            CountDownLatch waiterStarted = new CountDownLatch(1);

            Thread waiter =
                    new Thread(
                            () -> {
                                waiterStarted.countDown();
                                try {
                                    future.get();
                                } catch (Throwable t) {
                                    caught.set(t);
                                }
                            });
            waiter.start();
            assertTrue(waiterStarted.await(5, TimeUnit.SECONDS));
            Thread.sleep(50);

            waiter.interrupt();
            waiter.join(5000);
            assertFalse(waiter.isAlive());
            assertInstanceOf(InterruptedException.class, caught.get());

            blockTask.countDown();
            assertEquals("done", future.get());
        }
    }

    @Test
    void testShutdownInterruptsWorkersAndCancelsQueuedTasks() throws Exception {
        ThreadPool pool = ThreadPoolImpl.create(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        AtomicBoolean workerInterrupted = new AtomicBoolean(false);
        AtomicBoolean queuedExecuted = new AtomicBoolean(false);

        final LightFuture<Integer> runningTask =
                pool.submit(
                        () -> {
                            firstStarted.countDown();
                            try {
                                Thread.sleep(60_000);
                            } catch (InterruptedException e) {
                                workerInterrupted.set(true);
                                Thread.currentThread().interrupt();
                            }
                            return 1;
                        });

        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

        final LightFuture<Integer> queuedTask =
                pool.submit(
                        () -> {
                            queuedExecuted.set(true);
                            return 2;
                        });

        pool.shutdown();

        assertTrue(workerInterrupted.get());
        assertFalse(queuedExecuted.get());
        assertTrue(queuedTask.isReady());
        assertThrows(LightExecutionException.class, queuedTask::get);
        assertEquals(1, runningTask.get());

        LightFuture<Integer> rejectedAfterShutdown = pool.submit(() -> 3);
        assertTrue(rejectedAfterShutdown.isReady());
        assertThrows(LightExecutionException.class, rejectedAfterShutdown::get);
    }

    @Test
    void testThenApplyChainingAndMultipleSubscribers() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            CountDownLatch startX = new CountDownLatch(1);
            LightFuture<Integer> x =
                    pool.submit(
                            () -> {
                                awaitUnchecked(startX);
                                return 5;
                            });

            LightFuture<Integer> y1 = x.thenApply(val -> val + 3);
            LightFuture<String> y2 = x.thenApply(val -> "val=" + val);
            final LightFuture<Integer> z = y1.thenApply(val -> val * 2);

            startX.countDown();

            assertEquals(8, y1.get());
            assertEquals("val=5", y2.get());
            assertEquals(16, z.get());

            LightFuture<Integer> afterReady = x.thenApply(val -> val + 100);
            assertEquals(105, afterReady.get());
        }
    }

    @Test
    void testThenApplyDoesNotOccupyThreadWhileWaitingForParent() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(1)) {
            CountDownLatch parentStarted = new CountDownLatch(1);
            CountDownLatch allowParentFinish = new CountDownLatch(1);

            LightFuture<Integer> parent =
                    pool.submit(
                            () -> {
                                parentStarted.countDown();
                                awaitUnchecked(allowParentFinish);
                                return 10;
                            });

            assertTrue(parentStarted.await(5, TimeUnit.SECONDS));

            LightFuture<Integer> child = parent.thenApply(v -> v * 3);
            LightFuture<Integer> grandChild = child.thenApply(v -> v + 1);

            allowParentFinish.countDown();
            assertEquals(31, grandChild.get());
        }
    }

    @Test
    void testThenApplyPropagatesExceptions() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            RuntimeException parentError = new RuntimeException("parent failed");
            LightFuture<Integer> failedParent =
                    pool.submit(
                            () -> {
                                throw parentError;
                            });

            AtomicInteger functionCalls = new AtomicInteger(0);
            LightFuture<Integer> dependent =
                    failedParent.thenApply(
                            v -> {
                                functionCalls.incrementAndGet();
                                return v + 1;
                            });

            LightExecutionException exFromParent =
                    assertThrows(LightExecutionException.class, dependent::get);
            assertSame(parentError, exFromParent.getCause());
            assertEquals(0, functionCalls.get());

            LightFuture<Integer> okParent = pool.submit(() -> 10);
            IllegalArgumentException fnError = new IllegalArgumentException("bad fn");
            LightFuture<Integer> failedFn =
                    okParent.thenApply(
                            v -> {
                                throw fnError;
                            });

            LightExecutionException exFromFn =
                    assertThrows(LightExecutionException.class, failedFn::get);
            assertSame(fnError, exFromFn.getCause());
        }
    }

    private static void awaitUnchecked(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
