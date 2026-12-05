package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class ThreadPoolImplTest {
    @Test
    void constructorRejectsNonPositiveNumberOfThreads() {
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(0));
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(-1));
    }

    @Test
    void returnsConfiguredNumberOfThreads() {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(3)) {
            assertEquals(3, pool.getNumberOfThreads());
        }
    }

    @Test
    void submitReturnsBeforeTaskCompletes() throws Exception {
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> future = pool.submit(() -> {
                taskStarted.countDown();
                await(releaseTask);
                return 42;
            });

            assertTrue(taskStarted.await(2, TimeUnit.SECONDS));
            assertFalse(future.isReady());
            releaseTask.countDown();
            assertEquals(42, future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    void taskWaitsInQueueUntilWorkerIsFree() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicBoolean secondExecuted = new AtomicBoolean();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> first = pool.submit(() -> {
                firstStarted.countDown();
                await(releaseFirst);
                return 1;
            });
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

            final LightFuture<Integer> second = pool.submit(() -> {
                secondExecuted.set(true);
                return 2;
            });

            assertFalse(second.isReady());
            assertFalse(secondExecuted.get());
            releaseFirst.countDown();
            assertEquals(1, first.get());
            assertEquals(2, second.get());
            assertTrue(secondExecuted.get());
        }
    }

    @Test
    void concurrentSubmitsReturnTheirOwnResults() throws Exception {
        final int submitterCount = 4;
        final int tasksPerSubmitter = 50;
        final CountDownLatch start = new CountDownLatch(1);
        final List<LightFuture<Integer>> futures =
                Collections.synchronizedList(new ArrayList<>());
        final List<Thread> submitters = new ArrayList<>();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(4)) {
            for (int submitter = 0; submitter < submitterCount; submitter++) {
                int base = submitter * tasksPerSubmitter;
                Thread thread = new Thread(() -> {
                    await(start);
                    for (int i = 0; i < tasksPerSubmitter; i++) {
                        int value = base + i;
                        futures.add(pool.submit(() -> value));
                    }
                });
                thread.setDaemon(true);
                submitters.add(thread);
                thread.start();
            }

            start.countDown();
            for (Thread submitter : submitters) {
                submitter.join(2_000);
                assertFalse(submitter.isAlive());
            }

            assertEquals(submitterCount * tasksPerSubmitter, futures.size());
            Set<Integer> results = new HashSet<>();
            for (LightFuture<Integer> future : futures) {
                assertTrue(results.add(future.get()));
            }
            for (int i = 0; i < submitterCount * tasksPerSubmitter; i++) {
                assertTrue(results.contains(i));
            }
        }
    }

    @Test
    void shutdownInterruptsWorkersAndFailsQueuedTasks() throws Exception {
        CountDownLatch runningStarted = new CountDownLatch(1);
        AtomicBoolean runningInterrupted = new AtomicBoolean();
        AtomicBoolean queuedExecuted = new AtomicBoolean();
        AtomicReference<Thread> worker = new AtomicReference<>();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> running = pool.submit(() -> {
                worker.set(Thread.currentThread());
                runningStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    runningInterrupted.set(true);
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return 1;
            });
            final LightFuture<Integer> queued = pool.submit(() -> {
                queuedExecuted.set(true);
                return 2;
            });
            assertTrue(runningStarted.await(2, TimeUnit.SECONDS));

            pool.shutdown();

            assertTrue(runningInterrupted.get());
            assertFalse(queuedExecuted.get());
            assertFalse(Objects.requireNonNull(worker.get()).isAlive());
            assertThrows(LightExecutionException.class, running::get);
            assertThrows(LightExecutionException.class, queued::get);
            assertTrue(queued.isReady());
        }
    }

    @Test
    void concurrentShutdownCallsWaitForWorker() throws Exception {
        final CountDownLatch runningStarted = new CountDownLatch(1);
        final CountDownLatch workerInterrupted = new CountDownLatch(1);
        final CountDownLatch allowWorkerToFinish = new CountDownLatch(1);
        final CountDownLatch firstShutdownReturned = new CountDownLatch(1);
        final CountDownLatch secondShutdownReturned = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> running = pool.submit(() -> {
                runningStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    workerInterrupted.countDown();
                }
                awaitUninterruptibly(allowWorkerToFinish);
                return 1;
            });
            assertTrue(runningStarted.await(2, TimeUnit.SECONDS));
            Thread firstShutdown = new Thread(() -> {
                pool.shutdown();
                firstShutdownReturned.countDown();
            });
            firstShutdown.setDaemon(true);
            firstShutdown.start();
            assertTrue(workerInterrupted.await(2, TimeUnit.SECONDS));
            Thread secondShutdown = new Thread(() -> {
                pool.shutdown();
                secondShutdownReturned.countDown();
            });
            secondShutdown.setDaemon(true);
            secondShutdown.start();

            try {
                assertFalse(secondShutdownReturned.await(200, TimeUnit.MILLISECONDS));
                assertTrue(firstShutdown.isAlive());
                assertTrue(secondShutdown.isAlive());
            } finally {
                allowWorkerToFinish.countDown();
            }

            assertTrue(firstShutdownReturned.await(2, TimeUnit.SECONDS));
            assertTrue(secondShutdownReturned.await(2, TimeUnit.SECONDS));
            assertEquals(1, running.get());
        }
    }

    @Test
    void interruptedShutdownCallerStillWaitsForWorker() throws Exception {
        final CountDownLatch runningStarted = new CountDownLatch(1);
        final CountDownLatch workerInterrupted = new CountDownLatch(1);
        final CountDownLatch allowWorkerToFinish = new CountDownLatch(1);
        final CountDownLatch shutdownReturned = new CountDownLatch(1);
        final AtomicBoolean shutdownCallerInterrupted = new AtomicBoolean();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> running = pool.submit(() -> {
                runningStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    workerInterrupted.countDown();
                }
                awaitUninterruptibly(allowWorkerToFinish);
                return 1;
            });
            assertTrue(runningStarted.await(2, TimeUnit.SECONDS));
            Thread shutdownThread = new Thread(() -> {
                pool.shutdown();
                shutdownCallerInterrupted.set(Thread.currentThread().isInterrupted());
                shutdownReturned.countDown();
            });
            shutdownThread.setDaemon(true);
            shutdownThread.start();
            assertTrue(workerInterrupted.await(2, TimeUnit.SECONDS));

            shutdownThread.interrupt();
            try {
                assertFalse(shutdownReturned.await(200, TimeUnit.MILLISECONDS));
            } finally {
                allowWorkerToFinish.countDown();
            }

            assertTrue(shutdownReturned.await(2, TimeUnit.SECONDS));
            assertTrue(shutdownCallerInterrupted.get());
            assertEquals(1, running.get());
        }
    }

    @Test
    void shutdownCanBeCalledFromPoolTask() throws Exception {
        ThreadPoolImpl pool = new ThreadPoolImpl(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        final LightFuture<Integer> future = pool.submit(() -> {
            worker.set(Thread.currentThread());
            pool.shutdown();
            return 42;
        });

        try {
            assertEquals(42, assertTimeoutPreemptively(
                    Duration.ofSeconds(2), future::get));
        } finally {
            Thread workerThread = worker.get();
            if (workerThread != null) {
                workerThread.interrupt();
            }
            pool.shutdown();
        }
    }

    @Test
    void submitAfterShutdownReturnsFailedFuture() throws Exception {
        ThreadPoolImpl pool = new ThreadPoolImpl(1);
        pool.shutdown();

        final LightFuture<Integer> future = pool.submit(() -> 42);

        assertTrue(future.isReady());
        assertThrows(LightExecutionException.class, future::get);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean wasInterrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException e) {
                wasInterrupted = true;
            }
        }
        if (wasInterrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
