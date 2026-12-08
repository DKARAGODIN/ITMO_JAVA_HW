package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ThreadPoolImplTest {

    @Test
    void invalidThreadCountThrowsException() {
        assertThrows(IllegalArgumentException.class, () -> ThreadPoolImpl.create(0));
        assertThrows(IllegalArgumentException.class, () -> ThreadPoolImpl.create(-3));
    }

    @Test
    void returnsConfiguredNumberOfThreads() {
        try (ThreadPool pool = ThreadPoolImpl.create(4)) {
            assertEquals(4, pool.getNumberOfThreads());
        }
    }

    @Test
    void executesTasksInParallel() throws Exception {
        int threads = 4;
        CountDownLatch allStarted = new CountDownLatch(threads);
        CountDownLatch release = new CountDownLatch(1);

        try (ThreadPool pool = ThreadPoolImpl.create(threads)) {
            List<LightFuture<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int id = i;
                futures.add(pool.submit(() -> {
                    allStarted.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return id * 10;
                }));
            }
            assertTrue(
                    allStarted.await(5, TimeUnit.SECONDS),
                    "All threads should run concurrently");
            release.countDown();

            for (int i = 0; i < threads; i++) {
                assertEquals(i * 10, futures.get(i).get());
                assertTrue(futures.get(i).isReady());
            }
        }
    }

    @Test
    void isReadyReflectsTaskState() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);

        try (ThreadPool pool = ThreadPoolImpl.create(1)) {
            LightFuture<String> future = pool.submit(() -> {
                started.countDown();
                try {
                    finish.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "done";
            });

            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(future.isReady());

            finish.countDown();
            assertEquals("done", future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    void wrapsSupplierExceptionInLightExecutionException() {
        RuntimeException cause = new IllegalStateException("boom");
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            LightFuture<Integer> future = pool.submit(() -> {
                throw cause;
            });
            LightExecutionException thrown =
                    assertThrows(LightExecutionException.class, future::get);
            assertSame(cause, thrown.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void getThrowsInterruptedExceptionWhenWaitingThreadIsInterrupted() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);

        try (ThreadPool pool = ThreadPoolImpl.create(1)) {
            LightFuture<String> future = pool.submit(() -> {
                started.countDown();
                try {
                    unblock.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "ok";
            });

            assertTrue(started.await(5, TimeUnit.SECONDS));

            Thread waiter = new Thread(() -> assertThrows(InterruptedException.class, future::get));
            waiter.start();
            Thread.sleep(50);
            waiter.interrupt();
            waiter.join(5000);
            assertFalse(waiter.isAlive());

            unblock.countDown();
        }
    }

    @Test
    void thenApplyChainsAndBranchesCorrectly() throws Exception {
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            LightFuture<Integer> base = pool.submit(() -> 5);
            LightFuture<Integer> doubled = base.thenApply(x -> x * 2);
            LightFuture<String> formatted = doubled.thenApply(x -> "val=" + x);
            LightFuture<Integer> squared = base.thenApply(x -> x * x);

            assertEquals("val=10", formatted.get());
            assertEquals(25, squared.get());
        }
    }

    @Test
    void thenApplyDoesNotOccupyPoolThreadWhileWaitingForParent() throws Exception {
        CountDownLatch releaseParent = new CountDownLatch(1);

        try (ThreadPool pool = ThreadPoolImpl.create(1)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                try {
                    releaseParent.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 21;
            });

            LightFuture<Integer> child = parent.thenApply(x -> x * 2);
            assertFalse(child.isReady());

            releaseParent.countDown();
            assertEquals(42, child.get());
        }
    }

    @Test
    void thenApplyPropagatesParentAndFunctionExceptions() {
        try (ThreadPool pool = ThreadPoolImpl.create(2)) {
            LightFuture<Integer> failedParent = pool.submit(() -> {
                throw new RuntimeException("parent failed");
            });
            LightFuture<Integer> childOfFailed = failedParent.thenApply(x -> x + 1);
            assertThrows(LightExecutionException.class, childOfFailed::get);

            LightFuture<Integer> okParent = pool.submit(() -> 10);
            LightFuture<Integer> failedChild = okParent.thenApply(x -> {
                throw new IllegalArgumentException("function failed");
            });
            LightExecutionException ex = 
                    assertThrows(LightExecutionException.class, failedChild::get);
            assertTrue(ex.getCause() instanceof IllegalArgumentException);
        }
    }

    @Test
    void shutdownFailsQueuedTasksAndRejectsNewSubmissions() throws Exception {
        CountDownLatch runningStarted = new CountDownLatch(1);
        AtomicInteger executedCount = new AtomicInteger(0);

        ThreadPool pool = ThreadPoolImpl.create(1);
        pool.submit(() -> {
            runningStarted.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "interrupted";
        });

        assertTrue(runningStarted.await(5, TimeUnit.SECONDS));

        LightFuture<Integer> queuedTask = pool.submit(() -> {
            executedCount.incrementAndGet();
            return 1;
        });
        final LightFuture<Integer> chainedTask = queuedTask.thenApply(x -> x + 1);

        pool.shutdown();

        assertEquals(0, executedCount.get());
        assertThrows(LightExecutionException.class, queuedTask::get);
        assertThrows(LightExecutionException.class, chainedTask::get);

        LightFuture<String> afterShutdown = pool.submit(() -> "never");
        assertTrue(afterShutdown.isReady());
        assertThrows(LightExecutionException.class, afterShutdown::get);
    }
}
