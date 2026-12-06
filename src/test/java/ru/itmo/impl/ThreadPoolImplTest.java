package ru.itmo.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import ru.itmo.LightExecutionException;
import ru.itmo.LightFuture;

class ThreadPoolImplTest {
    @Test
    void submitsTasksAndReturnsResults() throws LightExecutionException, InterruptedException {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            List<LightFuture<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                int value = i;
                futures.add(pool.submit(() -> value));
            }

            assertEquals(2, pool.getNumberOfThreads());
            for (int i = 0; i < futures.size(); i++) {
                LightFuture<Integer> future = futures.get(i);
                assertEquals(i, future.get().intValue());
                assertTrue(future.isReady());
            }
        }
    }

    @Test
    void reportsSupplierFailure() {
        RuntimeException expected = new RuntimeException("Expected failure");
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                throw expected;
            });

            LightExecutionException exception = assertThrows(
                    LightExecutionException.class,
                    future::get
            );
            assertSame(expected, exception.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void chainsAndBranchesContinuations() throws LightExecutionException, InterruptedException {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> parent = pool.submit(() -> 10);
            LightFuture<Integer> sum = parent.thenApply(value -> value + 5);
            LightFuture<Integer> product = parent.thenApply(value -> value * 2);
            final LightFuture<String> string = sum.thenApply(value -> value.toString());

            assertEquals(10, parent.get().intValue());
            assertEquals(15, sum.get().intValue());
            assertEquals(20, product.get().intValue());
            assertEquals("15", string.get());
        }
    }

    @Test
    void continuationDoesNotRunAfterParentFailure() {
        RuntimeException expected = new RuntimeException("Expected failure");
        AtomicBoolean functionCalled = new AtomicBoolean();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                throw expected;
            });
            LightFuture<Integer> continuation = parent.thenApply(value -> {
                functionCalled.set(true);
                return value + 1;
            });

            LightExecutionException exception = assertThrows(
                    LightExecutionException.class,
                    continuation::get
            );
            assertSame(expected, exception.getCause());
            assertTrue(continuation.isReady());
            assertFalse(functionCalled.get());
        }
    }

    @Test
    void getCanBeInterrupted() throws InterruptedException {
        final CountDownLatch taskStarted = new CountDownLatch(1);
        final CountDownLatch blocker = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> future = pool.submit(() -> {
                taskStarted.countDown();
                try {
                    blocker.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            });
            assertTrue(taskStarted.await(5, TimeUnit.SECONDS));

            final AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread waiter = new Thread(() -> {
                try {
                    future.get();
                    failure.set(new AssertionError("get() should have been interrupted"));
                } catch (LightExecutionException e) {
                    failure.set(e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            waiter.start();
            waiter.interrupt();
            waiter.join(5000);

            assertFalse(waiter.isAlive());
            assertNull(failure.get());
        }
    }

    @Test
    void continuationDoesNotOccupyWorker() throws LightExecutionException, InterruptedException {
        final CountDownLatch parentStarted = new CountDownLatch(1);
        final CountDownLatch releaseParent = new CountDownLatch(1);
        ThreadPoolImpl pool = new ThreadPoolImpl(2);
        try {
            final LightFuture<Integer> parent = pool.submit(() -> {
                parentStarted.countDown();
                try {
                    releaseParent.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 10;
            });
            assertTrue(parentStarted.await(5, TimeUnit.SECONDS));

            final LightFuture<Integer> continuation = parent.thenApply(value -> value + 1);
            final LightFuture<Integer> independent = pool.submit(() -> 42);
            assertTimeoutPreemptively(
                    Duration.ofSeconds(5),
                    () -> assertEquals(42, independent.get().intValue())
            );
            assertFalse(continuation.isReady());

            releaseParent.countDown();
            assertEquals(11, continuation.get().intValue());
        } finally {
            releaseParent.countDown();
            pool.shutdown();
        }
    }

    @Test
    void shutdownCancelsQueuedTasks() throws LightExecutionException, InterruptedException {
        final CountDownLatch taskStarted = new CountDownLatch(1);
        final CountDownLatch releaseTask = new CountDownLatch(1);
        ThreadPoolImpl pool = new ThreadPoolImpl(1);
        try {
            final LightFuture<Integer> running = pool.submit(() -> {
                taskStarted.countDown();
                try {
                    releaseTask.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            });
            assertTrue(taskStarted.await(5, TimeUnit.SECONDS));

            final LightFuture<Integer> queued = pool.submit(() -> 2);
            final LightFuture<Integer> continuation = queued.thenApply(value -> value + 1);
            pool.shutdown();

            assertEquals(1, running.get().intValue());
            assertThrows(LightExecutionException.class, queued::get);
            assertThrows(LightExecutionException.class, continuation::get);
            assertTrue(queued.isReady());
            assertTrue(continuation.isReady());
        } finally {
            releaseTask.countDown();
            pool.shutdown();
        }
    }
}