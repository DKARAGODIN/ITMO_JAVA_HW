package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ThreadPoolImplTest {
    @Test
    void executesTasksAndReturnsResults() throws Exception {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(3)) {
            LightFuture<Integer> first = pool.submit(() -> 20);
            LightFuture<Integer> second = pool.submit(() -> 22);

            assertEquals(3, pool.getNumberOfThreads());
            assertEquals(20, first.get());
            assertEquals(22, second.get());
            assertTrue(first.isReady());
            assertTrue(second.isReady());
        }
    }

    @Test
    void waitsForTaskCompletion() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            LightFuture<String> future = pool.submit(() -> {
                await(release);
                return "done";
            });

            assertFalse(future.isReady());
            release.countDown();
            assertEquals("done", future.get());
            assertTrue(future.isReady());
        } finally {
            release.countDown();
        }
    }

    @Test
    void propagatesSupplierException() {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            RuntimeException exception = new RuntimeException("failure");
            LightFuture<Integer> future = pool.submit(() -> {
                throw exception;
            });

            LightExecutionException thrown = assertThrows(
                    LightExecutionException.class, future::get);
            assertEquals(exception, thrown.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void executesContinuationsAfterParent() throws Exception {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> parent = pool.submit(() -> 10);
            LightFuture<Integer> first = parent.thenApply(value -> value + 1);
            LightFuture<String> second = parent.thenApply(value -> "value=" + value);
            LightFuture<Integer> chained = first.thenApply(value -> value * 2);

            assertEquals(11, first.get());
            assertEquals("value=10", second.get());
            assertEquals(22, chained.get());
        }
    }

    @Test
    void continuationDoesNotOccupyWorkerWhileParentIsRunning() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch independentTaskRan = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                await(release);
                return 5;
            });
            LightFuture<Integer> continuation = parent.thenApply(value -> value + 1);
            pool.submit(() -> {
                independentTaskRan.countDown();
                return 0;
            });

            assertTrue(independentTaskRan.await(2, TimeUnit.SECONDS));
            assertFalse(continuation.isReady());
            release.countDown();
            assertEquals(6, continuation.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void propagatesFailureThroughContinuation() {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            RuntimeException exception = new RuntimeException("parent failure");
            LightFuture<Integer> parent = pool.submit(() -> {
                throw exception;
            });
            LightFuture<Integer> continuation = parent.thenApply(value -> value + 1);

            LightExecutionException thrown = assertThrows(
                    LightExecutionException.class, continuation::get);
            assertEquals(exception, thrown.getCause());
        }
    }

    @Test
    void interruptsThreadWaitingInGet() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch waiterStarted = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                await(release);
                return 1;
            });
            Thread waiter = new Thread(() -> {
                waiterStarted.countDown();
                try {
                    future.get();
                } catch (Throwable throwable) {
                    thrown.set(throwable);
                }
            });
            waiter.start();

            assertTrue(waiterStarted.await(2, TimeUnit.SECONDS));
            waiter.interrupt();
            waiter.join(2000);
            assertFalse(waiter.isAlive());
            assertInstanceOf(InterruptedException.class, thrown.get());
            release.countDown();
            assertEquals(1, future.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void shutdownCancelsQueuedTasksAndRejectsNewTasks() throws Exception {
        CountDownLatch runningTaskStarted = new CountDownLatch(1);
        ThreadPoolImpl pool = new ThreadPoolImpl(1);
        final LightFuture<Integer> running = pool.submit(() -> {
            runningTaskStarted.countDown();
            try {
                Thread.sleep(Long.MAX_VALUE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
            return 1;
        });
        final LightFuture<Integer> queued = pool.submit(() -> 2);

        assertTrue(runningTaskStarted.await(2, TimeUnit.SECONDS));
        pool.shutdown();
        pool.shutdown();

        assertTrue(running.isReady());
        assertTrue(queued.isReady());
        assertThrows(LightExecutionException.class, running::get);
        assertThrows(LightExecutionException.class, queued::get);
        assertThrows(IllegalStateException.class, () -> pool.submit(() -> 3));
    }

    @Test
    void rejectsNonPositiveNumberOfThreads() {
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(0));
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(-1));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }
}
