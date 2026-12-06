package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import ru.itmo.impl.ThreadPoolImpl;

public class ThreadPoolTests {
    @Test
    void tests() throws LightExecutionException, InterruptedException {
        stressTest(3, 3, 1000);
        stressTest(1, 3, 1000);
        stressTest(10, 2, 1000);
    }

    void stressTest(int threadCount, int taskCount, int waitTime)
            throws LightExecutionException, InterruptedException {
        Supplier<Integer> wait2s = () -> {
            try {
                Thread.sleep(waitTime);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return waitTime;
        };

        try (ThreadPool pool = new ThreadPoolImpl(threadCount)) {
            long startTime = System.currentTimeMillis();
            List<LightFuture<Integer>> futures = new ArrayList<>(taskCount);
            for (int i = 0; i < taskCount; ++i) {
                futures.add(pool.submit(wait2s));
            }

            for (int i = 0; i < taskCount; ++i) {
                assert (futures.get(i).get() == waitTime);
            }

            long actualTime = (System.currentTimeMillis() - startTime) / 1000L;
            long expectedTime = (long) taskCount * waitTime
                    / (1000L * Math.min(taskCount, threadCount));
            assert (expectedTime == actualTime);
        }
    }

    @Test
    void continuationsDoNotOccupyWorkers() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            var release = new CountDownLatch(1);
            var parent = pool.submit(() -> {
                try {
                    release.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return 4;
            });
            final var first = parent.thenApply(x -> x + 1);
            var second = parent.thenApply(x -> x * 2);
            assertFalse(second.isReady());
            assertEquals(7, pool.submit(() -> 7).get());
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, parent::get);
            release.countDown();
            assertEquals(5, first.get());
            assertEquals(8, second.get());
            assertEquals(9, second.thenApply(x -> x + 1).get());
        }
    }

    @Test
    void taskAndFunctionFailures() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            var error = new AssertionError();
            var failed = pool.submit(() -> {
                throw error;
            });
            assertSame(error, assertThrows(LightExecutionException.class, failed::get).getCause());
            assertThrows(LightExecutionException.class, failed.thenApply(x -> 1)::get);
            var child = pool.submit(() -> 1).thenApply(x -> {
                throw error;
            });
            assertSame(error, assertThrows(LightExecutionException.class, child::get).getCause());
        }
    }

    @Test
    void taskInterruptDoesNotAffectNextTask() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            pool.submit(() -> {
                Thread.currentThread().interrupt();
                return 1;
            }).get();
            assertFalse(pool.submit(() -> Thread.currentThread().isInterrupted()).get());
        }
    }

    @Test
    void shutdownInterruptsWorkerAndCancelsQueue() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            var started = new CountDownLatch(1);
            final var running = pool.submit(() -> {
                started.countDown();
                try {
                    Thread.sleep(5000);
                    return false;
                } catch (InterruptedException expected) {
                    return true;
                }
            });
            started.await();
            var queued = pool.submit(() -> 1);
            final var child = queued.thenApply(x -> x + 1);
            Thread.currentThread().interrupt();
            pool.shutdown();
            assertTrue(Thread.interrupted());
            assertTrue(running.get());
            assertThrows(LightExecutionException.class, queued::get);
            assertThrows(LightExecutionException.class, child::get);
        }
    }
}
