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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ThreadPoolTest {
    private static final int WAIT_SECONDS = 10;

    @Test
    void submitReturnsComputedValue() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> future = pool.submit(() -> 42);
            assertEquals(42, future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    void getNumberOfThreadsReturnsPoolSize() {
        try (ThreadPool pool = new ThreadPoolImpl(3)) {
            assertEquals(3, pool.getNumberOfThreads());
        }
    }

    @Test
    void submitDoesNotWaitForTaskCompletion() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<String> future = pool.submit(() -> {
                await(release);
                return "done";
            });
            assertFalse(future.isReady());
            release.countDown();
            assertEquals("done", future.get());
        }
    }

    @Test
    void allThreadsExecuteTasksConcurrently() throws Exception {
        int numberOfThreads = 4;
        CountDownLatch started = new CountDownLatch(numberOfThreads);
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new ThreadPoolImpl(numberOfThreads)) {
            List<LightFuture<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < numberOfThreads; i++) {
                futures.add(pool.submit(() -> {
                    started.countDown();
                    await(release);
                    return 1;
                }));
            }
            assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));
            release.countDown();
            for (LightFuture<Integer> future : futures) {
                assertEquals(1, future.get());
            }
        }
    }

    @Test
    void taskWaitsWhenAllThreadsAreBusy() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger secondRuns = new AtomicInteger();
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> first = pool.submit(() -> {
                firstStarted.countDown();
                await(releaseFirst);
                return 1;
            });
            assertTrue(firstStarted.await(WAIT_SECONDS, TimeUnit.SECONDS));
            LightFuture<Integer> second = pool.submit(secondRuns::incrementAndGet);
            Thread.sleep(100);
            assertFalse(second.isReady());
            assertEquals(0, secondRuns.get());
            releaseFirst.countDown();
            assertEquals(1, first.get());
            assertEquals(1, second.get());
        }
    }

    @Test
    void supplierFailureIsReportedByGet() {
        RuntimeException failure = new RuntimeException("boom");
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                throw failure;
            });
            LightExecutionException thrown =
                    assertThrows(LightExecutionException.class, future::get);
            assertSame(failure, thrown.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void getThrowsInterruptedExceptionWhenWaitingThreadIsInterrupted() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ThreadPool pool = new ThreadPoolImpl(1);
        try {
            LightFuture<Integer> future = pool.submit(() -> {
                started.countDown();
                await(release);
                return 1;
            });
            assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));
            Throwable[] caught = new Throwable[1];
            Thread waiter = new Thread(() -> {
                try {
                    future.get();
                } catch (Throwable throwable) {
                    caught[0] = throwable;
                }
            });
            waiter.start();
            Thread.sleep(100);
            waiter.interrupt();
            waiter.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            assertFalse(waiter.isAlive());
            assertInstanceOf(InterruptedException.class, caught[0]);
        } finally {
            release.countDown();
            pool.shutdown();
        }
    }

    @Test
    void shutdownInterruptsRunningTasksAndCancelsQueuedOnes() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> running = pool.submit(() -> {
                started.countDown();
                try {
                    Thread.sleep(TimeUnit.MINUTES.toMillis(1));
                } catch (InterruptedException expected) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            });
            assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));
            LightFuture<Integer> queued = pool.submit(() -> 2);
            pool.shutdown();
            assertEquals(1, running.get());
            assertThrows(LightExecutionException.class, queued::get);
        }
    }

    @Test
    void submitAfterShutdownFails() {
        ThreadPool pool = new ThreadPoolImpl(1);
        pool.shutdown();
        LightFuture<Integer> future = pool.submit(() -> 1);
        assertThrows(LightExecutionException.class, future::get);
    }

    @Test
    void shutdownCanBeCalledTwice() {
        ThreadPool pool = new ThreadPoolImpl(2);
        pool.shutdown();
        pool.shutdown();
        assertEquals(2, pool.getNumberOfThreads());
    }

    @Test
    void allTasksSubmittedFromManyThreadsAreExecuted() throws Exception {
        int submitters = 4;
        int tasksPerSubmitter = 50;
        AtomicInteger executed = new AtomicInteger();
        try (ThreadPool pool = new ThreadPoolImpl(4)) {
            List<List<LightFuture<Integer>>> buckets = new ArrayList<>();
            List<Thread> submitterThreads = new ArrayList<>();
            for (int i = 0; i < submitters; i++) {
                List<LightFuture<Integer>> bucket = new ArrayList<>();
                buckets.add(bucket);
                submitterThreads.add(new Thread(() -> {
                    for (int j = 0; j < tasksPerSubmitter; j++) {
                        synchronized (bucket) {
                            bucket.add(pool.submit(executed::incrementAndGet));
                        }
                    }
                }));
            }
            for (Thread thread : submitterThreads) {
                thread.start();
            }
            for (Thread thread : submitterThreads) {
                thread.join();
            }
            for (List<LightFuture<Integer>> bucket : buckets) {
                for (LightFuture<Integer> future : bucket) {
                    assertTrue(future.get() > 0);
                }
            }
            assertEquals(submitters * tasksPerSubmitter, executed.get());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
