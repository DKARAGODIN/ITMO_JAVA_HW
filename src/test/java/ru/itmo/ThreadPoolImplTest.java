package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class ThreadPoolImplTest {
    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void submitsTasksAndReportsThreadCount() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            assertEquals(2, pool.getNumberOfThreads());
            LightFuture<Integer> first = pool.submit(() -> 2 + 3);
            LightFuture<String> second = pool.submit(() -> "done");
            assertEquals(5, first.get());
            assertEquals("done", second.get());
            assertTrue(first.isReady());
            assertTrue(second.isReady());
        }
    }

    @Test
    void rejectsNonPositiveThreadCount() {
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(0));
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(-1));
    }

    @Test
    void getWaitsForResult() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                await(release);
                return 42;
            });
            assertFalse(future.isReady());
            release.countDown();
            assertEquals(42, future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    void supplierExceptionBecomesCauseOfLightExecutionException() throws Exception {
        IllegalArgumentException expected = new IllegalArgumentException("boom");
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                throw expected;
            });
            LightExecutionException thrown = assertThrows(LightExecutionException.class,
                    future::get);
            assertSame(expected, thrown.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void interruptedWaiterGetsInterruptedException() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch waiterStarted = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                await(release);
                return 1;
            });
            Thread waiter = new Thread(() -> {
                waiterStarted.countDown();
                try {
                    future.get();
                } catch (Throwable t) {
                    thrown.set(t);
                }
            });
            waiter.start();
            assertTrue(waiterStarted.await(5, TimeUnit.SECONDS));
            waiter.interrupt();
            waiter.join(5000);
            assertFalse(waiter.isAlive());
            assertInstanceOf(InterruptedException.class, thrown.get());
            release.countDown();
        }
    }

    @Test
    void shutdownCancelsQueuedTasks() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean secondStarted = new AtomicBoolean();
        ThreadPool pool = new ThreadPoolImpl(1);
        final LightFuture<Integer> first = pool.submit(() -> {
            started.countDown();
            await(release);
            return 1;
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        final LightFuture<Integer> second = pool.submit(() -> {
            secondStarted.set(true);
            return 2;
        });

        pool.shutdown();
        assertTrue(first.isReady());
        assertThrows(LightExecutionException.class, second::get);
        assertFalse(secondStarted.get());
    }

    @Test
    void shutdownInterruptsWorkers() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        ThreadPool pool = new ThreadPoolImpl(2);
        final LightFuture<Void> task = pool.submit(() -> {
            started.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
            return null;
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(interrupted.get());
        assertTrue(task.isReady());
        pool.shutdown();
    }

    @Test
    void chainedThenApplyRunsOnSingleWorker() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<String> result = pool.submit(() -> 2)
                    .thenApply(value -> value + 3)
                    .thenApply(value -> value * 4)
                    .thenApply(value -> value - 1)
                    .thenApply(value -> "result: " + value);
            assertEquals("result: 19", result.get());
        }
    }

    @Test
    void thenApplyCanBeCalledMultipleTimes() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> parent = pool.submit(() -> 10);
            LightFuture<Integer> doubled = parent.thenApply(value -> value * 2);
            LightFuture<String> text = parent.thenApply(value -> "value=" + value);
            assertEquals(20, doubled.get());
            assertEquals("value=10", text.get());
            assertEquals(10, parent.get());
        }
    }

    @Test
    void thenApplyOnAlreadyCompletedFuture() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> parent = pool.submit(() -> 7);
            assertEquals(7, parent.get());
            assertEquals(14, parent.thenApply(value -> value * 2).get());
        }
    }

    @Test
    void thenApplyPropagatesParentFailure() throws Exception {
        IllegalStateException expected = new IllegalStateException("parent failed");
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                throw expected;
            });
            LightFuture<Integer> dependent = parent.thenApply(value -> value * 2);
            LightExecutionException thrown = assertThrows(LightExecutionException.class,
                    dependent::get);
            assertSame(expected, thrown.getCause());
            assertTrue(dependent.isReady());
        }
    }

    @Test
    void thenApplyWrapsFunctionFailure() throws Exception {
        ArithmeticException expected = new ArithmeticException("divide by zero");
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> dependent = pool.submit(() -> 1)
                    .thenApply(value -> {
                        throw expected;
                    });
            LightExecutionException thrown = assertThrows(LightExecutionException.class,
                    dependent::get);
            assertSame(expected, thrown.getCause());
        }
    }

    @Test
    void submitAfterShutdownReturnsCancelledFuture() {
        ThreadPool pool = new ThreadPoolImpl(1);
        pool.shutdown();
        LightFuture<Integer> future = pool.submit(() -> 1);
        assertTrue(future.isReady());
        assertThrows(LightExecutionException.class, future::get);
    }

    @Test
    void shutdownCancelsDependentOfUnfinishedTask() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ThreadPool pool = new ThreadPoolImpl(1);
        LightFuture<Integer> parent = pool.submit(() -> {
            await(release);
            return 1;
        });
        final LightFuture<Integer> dependent = parent.thenApply(value -> value * 2);
        pool.shutdown();
        assertThrows(LightExecutionException.class, dependent::get);
    }

    @Test
    void handlesManyConcurrentSubmissions() throws Exception {
        int producers = 4;
        int tasksPerProducer = 50;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        List<LightFuture<Integer>> futures = Collections.synchronizedList(new ArrayList<>());
        try (ThreadPool pool = new ThreadPoolImpl(3)) {
            for (int p = 0; p < producers; p++) {
                Thread producer = new Thread(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    for (int i = 0; i < tasksPerProducer; i++) {
                        int value = i;
                        futures.add(pool.submit(() -> value * 2));
                    }
                });
                threads.add(producer);
                producer.start();
            }
            start.countDown();
            for (Thread thread : threads) {
                thread.join(5000);
                assertFalse(thread.isAlive());
            }
            assertEquals(producers * tasksPerProducer, futures.size());
            for (LightFuture<Integer> future : futures) {
                assertTrue(future.get() % 2 == 0);
            }
        }
    }
}
