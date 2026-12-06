package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 15, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ThreadPoolImplTest {
    private static final int WAIT_SECONDS = 5;

    private final List<ThreadPool> pools = new ArrayList<>();

    @AfterEach
    void closePools() throws Exception {
        for (ThreadPool pool : pools) {
            FutureTask<Boolean> closing = asynchronously(() -> {
                pool.shutdown();
                return true;
            });
            closing.get(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void reportsConfiguredThreadCount() {
        assertEquals(1, createPool(1).getNumberOfThreads());
        assertEquals(4, createPool(4).getNumberOfThreads());
    }

    @Test
    void returnsSameResultOnRepeatedGetAndComputesOnlyOnce() throws Exception {
        ThreadPool pool = createPool(2);
        AtomicInteger calls = new AtomicInteger();
        Object expected = new Object();
        LightFuture<Object> future = pool.submit(() -> {
            calls.incrementAndGet();
            return expected;
        });

        assertSame(expected, future.get());
        assertSame(expected, future.get());
        assertTrue(future.isReady());
        assertEquals(1, calls.get());
    }

    @Test
    void submitReturnsBeforeComputationFinishes() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FutureTask<LightFuture<Integer>> submission = asynchronously(() -> pool.submit(() -> {
            entered.countDown();
            await(release);
            return 42;
        }));

        try {
            LightFuture<Integer> future = submission.get(WAIT_SECONDS, TimeUnit.SECONDS);
            await(entered);
            assertFalse(future.isReady());
            release.countDown();
            assertEquals(42, future.get().intValue());
        } finally {
            release.countDown();
        }
    }

    @Test
    void getWaitsForResult() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> future = pool.submit(() -> {
            await(release);
            return 7;
        });
        CountDownLatch getterEntered = new CountDownLatch(1);
        FutureTask<Integer> getter = asynchronously(() -> {
            getterEntered.countDown();
            return future.get();
        });

        try {
            await(getterEntered);
            assertThrows(TimeoutException.class, () -> getter.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals(7, getter.get(WAIT_SECONDS, TimeUnit.SECONDS).intValue());
        } finally {
            release.countDown();
            getter.cancel(true);
        }
    }

    @Test
    void wakesAllGetters() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> future = pool.submit(() -> {
            await(release);
            return 19;
        });
        List<FutureTask<Integer>> getters = new ArrayList<>();
        CountDownLatch entered = new CountDownLatch(8);
        try {
            for (int index = 0; index < 8; index++) {
                getters.add(asynchronously(() -> {
                    entered.countDown();
                    return future.get();
                }));
            }
            await(entered);
            release.countDown();
            for (FutureTask<Integer> getter : getters) {
                assertEquals(19, getter.get(WAIT_SECONDS, TimeUnit.SECONDS).intValue());
            }
        } finally {
            release.countDown();
            for (FutureTask<Integer> getter : getters) {
                getter.cancel(true);
            }
        }
    }

    @Test
    void getRespondsToInterruptionWithoutCancellingComputation() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> future = pool.submit(() -> {
            await(release);
            return 23;
        });
        CountDownLatch getterEntered = new CountDownLatch(1);
        FutureTask<Boolean> getter = new FutureTask<>(() -> {
            getterEntered.countDown();
            assertThrows(InterruptedException.class, future::get);
            return true;
        });
        Thread thread = Thread.ofPlatform().daemon().unstarted(getter);
        try {
            thread.start();
            await(getterEntered);
            thread.interrupt();
            assertTrue(getter.get(WAIT_SECONDS, TimeUnit.SECONDS));
            assertFalse(future.isReady());
            release.countDown();
            assertEquals(23, future.get().intValue());
        } finally {
            release.countDown();
            getter.cancel(true);
        }
    }

    @Test
    void preservesSupplierExceptionAndKeepsWorkerAlive() throws Exception {
        ThreadPool pool = createPool(1);
        IllegalStateException cause = new IllegalStateException("supplier failure");
        LightFuture<Integer> failed = pool.submit(() -> {
            throw cause;
        });

        assertSame(cause, assertThrows(LightExecutionException.class, failed::get).getCause());
        assertTrue(failed.isReady());
        assertSame(cause, assertThrows(LightExecutionException.class, failed::get).getCause());
        assertEquals(11, pool.submit(() -> 11).get().intValue());
    }

    @Test
    void runsConfiguredNumberOfTasksConcurrentlyAndQueuesTheRest() throws Exception {
        ThreadPool pool = createPool(3);
        CountDownLatch entered = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        Set<Thread> workers = ConcurrentHashMap.newKeySet();
        List<LightFuture<Integer>> running = new ArrayList<>();
        try {
            for (int index = 0; index < 3; index++) {
                running.add(pool.submit(() -> {
                    workers.add(Thread.currentThread());
                    entered.countDown();
                    await(release);
                    return 1;
                }));
            }
            await(entered);
            assertEquals(3, workers.size());
            AtomicInteger queuedCalls = new AtomicInteger();
            LightFuture<Integer> queued = pool.submit(queuedCalls::incrementAndGet);
            assertFalse(queued.isReady());
            assertEquals(0, queuedCalls.get());
            release.countDown();
            for (LightFuture<Integer> future : running) {
                assertEquals(1, future.get().intValue());
            }
            assertEquals(1, queued.get().intValue());
        } finally {
            release.countDown();
        }
    }

    @Test
    void continuationsWaitForParentAndDoNotOccupyWorkers() throws Exception {
        ThreadPool pool = createPool(2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        LightFuture<Integer> parent = pool.submit(() -> {
            entered.countDown();
            await(release);
            return 10;
        });
        try {
            await(entered);
            LightFuture<Integer> child = parent.thenApply(value -> {
                calls.incrementAndGet();
                return value + 1;
            });
            // A second worker must remain available while the parent is blocked.
            assertEquals(99, pool.submit(() -> 99).get().intValue());
            assertFalse(child.isReady());
            assertEquals(0, calls.get());
            release.countDown();
            assertEquals(11, child.get().intValue());
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void supportsBranchingAndChainingWithOneWorker() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> parent = pool.submit(() -> {
            await(release);
            return 5;
        });
        try {
            LightFuture<Integer> first = parent.thenApply(value -> value + 2);
            LightFuture<Integer> second = parent.thenApply(value -> value * 3);
            final LightFuture<String> third = first.thenApply(value -> "result=" + value);
            release.countDown();
            assertEquals(7, first.get().intValue());
            assertEquals(15, second.get().intValue());
            assertEquals("result=7", third.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void continuationOfReadyParentRunsOnTheSamePool() throws Exception {
        ThreadPool pool = createPool(1);
        Thread worker = pool.submit(Thread::currentThread).get();
        LightFuture<Integer> parent = pool.submit(() -> 6);
        assertEquals(6, parent.get().intValue());
        Thread continuationWorker = parent.thenApply(value -> Thread.currentThread()).get();
        assertSame(worker, continuationWorker);
    }

    @Test
    void parentFailureCompletesAllDescendantsWithoutCallingFunctions() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        IllegalArgumentException cause = new IllegalArgumentException("parent failure");
        LightFuture<Integer> parent = pool.submit(() -> {
            await(release);
            throw cause;
        });
        try {
            LightFuture<Integer> child = parent.thenApply(value -> calls.incrementAndGet());
            LightFuture<Integer> grandchild = child.thenApply(value -> calls.incrementAndGet());
            LightFuture<Integer> sibling = parent.thenApply(value -> calls.incrementAndGet());
            release.countDown();
            for (LightFuture<Integer> future : List.of(parent, child, grandchild, sibling)) {
                assertThrows(LightExecutionException.class, future::get);
                assertTrue(future.isReady());
            }
            assertEquals(0, calls.get());
            assertSame(cause, assertThrows(LightExecutionException.class, parent::get).getCause());
            LightFuture<Integer> late = parent.thenApply(value -> calls.incrementAndGet());
            assertThrows(LightExecutionException.class, late::get);
            assertEquals(0, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void functionFailureDoesNotAffectSiblingOrParent() throws Exception {
        ThreadPool pool = createPool(1);
        LightFuture<Integer> parent = pool.submit(() -> 8);
        IllegalStateException cause = new IllegalStateException("function failure");
        LightFuture<Integer> failed = parent.thenApply(value -> {
            throw cause;
        });
        AtomicInteger calls = new AtomicInteger();
        LightFuture<Integer> descendant = failed.thenApply(value -> calls.incrementAndGet());
        final LightFuture<Integer> sibling = parent.thenApply(value -> value * 2);

        assertSame(cause, assertThrows(LightExecutionException.class, failed::get).getCause());
        assertThrows(LightExecutionException.class, descendant::get);
        assertEquals(0, calls.get());
        assertEquals(8, parent.get().intValue());
        assertEquals(16, sibling.get().intValue());
    }

    @Test
    void concurrentSubmissionsExecuteExactlyOnce() throws Exception {
        ThreadPool pool = createPool(4);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        List<FutureTask<List<LightFuture<Integer>>>> producers = new ArrayList<>();
        try {
            for (int producer = 0; producer < 8; producer++) {
                producers.add(asynchronously(() -> {
                    await(start);
                    List<LightFuture<Integer>> submitted = new ArrayList<>();
                    for (int index = 0; index < 25; index++) {
                        submitted.add(pool.submit(calls::incrementAndGet));
                    }
                    return submitted;
                }));
            }
            start.countDown();
            Set<Integer> results = ConcurrentHashMap.newKeySet();
            for (FutureTask<List<LightFuture<Integer>>> producer : producers) {
                for (LightFuture<Integer> future : producer.get(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    assertTrue(results.add(future.get()));
                }
            }
            assertEquals(200, results.size());
            assertEquals(200, calls.get());
        } finally {
            start.countDown();
            for (FutureTask<List<LightFuture<Integer>>> producer : producers) {
                producer.cancel(true);
            }
        }
    }

    @Test
    void registrationRacingWithCompletionDoesNotLoseContinuations() throws Exception {
        ThreadPool pool = createPool(3);
        for (int attempt = 0; attempt < 50; attempt++) {
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            LightFuture<Integer> parent = pool.submit(() -> {
                await(release);
                return 10;
            });
            FutureTask<List<LightFuture<Integer>>> registration = asynchronously(() -> {
                await(release);
                List<LightFuture<Integer>> children = new ArrayList<>();
                for (int index = 0; index < 10; index++) {
                    children.add(parent.thenApply(value -> {
                        calls.incrementAndGet();
                        return value + 1;
                    }));
                }
                return children;
            });
            try {
                release.countDown();
                List<LightFuture<Integer>> children =
                        registration.get(WAIT_SECONDS, TimeUnit.SECONDS);
                for (LightFuture<Integer> child : children) {
                    assertEquals(11, child.get().intValue());
                }
                assertEquals(10, calls.get());
            } finally {
                release.countDown();
                registration.cancel(true);
            }
        }
    }

    @Test
    void shutdownInterruptsEveryWorkerAndWaitsForTheirExit() throws Exception {
        ThreadPool pool = createPool(3);
        CountDownLatch entered = new CountDownLatch(3);
        CountDownLatch interrupted = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch neverReleased = new CountDownLatch(1);
        List<LightFuture<Integer>> running = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            running.add(pool.submit(() -> {
                entered.countDown();
                try {
                    neverReleased.await();
                    throw new AssertionError("Expected interruption");
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                    await(release);
                    return 1;
                }
            }));
        }
        try {
            await(entered);
            FutureTask<Boolean> closing = asynchronously(() -> {
                pool.shutdown();
                return true;
            });
            await(interrupted);
            assertThrows(TimeoutException.class, () -> closing.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            assertTrue(closing.get(WAIT_SECONDS, TimeUnit.SECONDS));
            for (LightFuture<Integer> future : running) {
                assertTrue(future.isReady());
            }
        } finally {
            neverReleased.countDown();
            release.countDown();
        }
    }

    @Test
    void shutdownFailsQueuedTasksAndTheirDescendants() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> running = pool.submit(() -> {
            entered.countDown();
            await(release);
            return 1;
        });
        try {
            await(entered);
            AtomicInteger calls = new AtomicInteger();
            LightFuture<Integer> queued = pool.submit(calls::incrementAndGet);
            LightFuture<Integer> child = queued.thenApply(value -> calls.incrementAndGet());
            LightFuture<Integer> grandchild = child.thenApply(value -> calls.incrementAndGet());
            LightFuture<Integer> runningChild =
                    running.thenApply(value -> calls.incrementAndGet());
            List<FutureTask<Boolean>> getters = new ArrayList<>();
            try {
                CountDownLatch waiting = new CountDownLatch(4);
                List<LightFuture<Integer>> cancelled =
                        List.of(queued, child, grandchild, runningChild);
                for (LightFuture<Integer> future : cancelled) {
                    getters.add(asynchronously(() -> {
                        waiting.countDown();
                        assertThrows(LightExecutionException.class, future::get);
                        return true;
                    }));
                }
                await(waiting);
                pool.shutdown();
                for (FutureTask<Boolean> getter : getters) {
                    assertTrue(getter.get(WAIT_SECONDS, TimeUnit.SECONDS));
                }
                assertEquals(0, calls.get());
                assertTrue(queued.isReady());
                assertTrue(child.isReady());
                assertTrue(grandchild.isReady());
                assertTrue(runningChild.isReady());
            } finally {
                for (FutureTask<Boolean> getter : getters) {
                    getter.cancel(true);
                }
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    void shutdownPreservesAlreadyCompletedResults() throws Exception {
        ThreadPool pool = createPool(1);
        LightFuture<Integer> success = pool.submit(() -> 31);
        IllegalStateException cause = new IllegalStateException("failure");
        LightFuture<Integer> failure = pool.submit(() -> {
            throw cause;
        });
        assertEquals(31, success.get().intValue());
        assertThrows(LightExecutionException.class, failure::get);

        pool.shutdown();

        assertEquals(31, success.get().intValue());
        assertSame(cause, assertThrows(LightExecutionException.class, failure::get).getCause());
    }

    @Test
    void closeAndRepeatedShutdownAreSupported() throws Exception {
        ThreadPool pool = createPool(2);
        assertEquals(1, pool.submit(() -> 1).get().intValue());
        pool.close();
        pool.shutdown();
        pool.close();
    }

    @Test
    void readyParentContinuationWaitsForAvailableWorker() throws Exception {
        ThreadPool pool = createPool(1);
        LightFuture<Integer> parent = pool.submit(() -> 12);
        assertEquals(12, parent.get().intValue());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        final LightFuture<Integer> blocker = pool.submit(() -> {
            entered.countDown();
            await(release);
            return 1;
        });
        try {
            await(entered);
            AtomicInteger calls = new AtomicInteger();
            LightFuture<Integer> child = parent.thenApply(value -> {
                calls.incrementAndGet();
                return value * 2;
            });
            assertFalse(child.isReady());
            assertEquals(0, calls.get());
            release.countDown();
            assertEquals(24, child.get().intValue());
            assertEquals(1, blocker.get().intValue());
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void concurrentThenApplyCallsRegisterEveryChild() throws Exception {
        ThreadPool pool = createPool(4);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> parent = pool.submit(() -> {
            await(release);
            return 100;
        });
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        List<FutureTask<List<LightFuture<Integer>>>> registrars = new ArrayList<>();
        try {
            for (int index = 0; index < 8; index++) {
                registrars.add(asynchronously(() -> {
                    await(start);
                    List<LightFuture<Integer>> children = new ArrayList<>();
                    for (int child = 0; child < 20; child++) {
                        children.add(parent.thenApply(value -> {
                            calls.incrementAndGet();
                            return value + 1;
                        }));
                    }
                    return children;
                }));
            }
            start.countDown();
            List<LightFuture<Integer>> children = new ArrayList<>();
            for (FutureTask<List<LightFuture<Integer>>> registrar : registrars) {
                children.addAll(registrar.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            assertEquals(0, calls.get());
            release.countDown();
            for (LightFuture<Integer> child : children) {
                assertEquals(101, child.get().intValue());
            }
            assertEquals(160, calls.get());
        } finally {
            start.countDown();
            release.countDown();
            for (FutureTask<List<LightFuture<Integer>>> registrar : registrars) {
                registrar.cancel(true);
            }
        }
    }

    @Test
    void supplierFailureWakesEveryBlockedGetter() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        IllegalStateException cause = new IllegalStateException("wake all on failure");
        LightFuture<Integer> future = pool.submit(() -> {
            await(release);
            throw cause;
        });
        List<FutureTask<Boolean>> getters = new ArrayList<>();
        try {
            for (int index = 0; index < 6; index++) {
                FutureTask<Boolean> getter = new FutureTask<>(() -> {
                    LightExecutionException error =
                            assertThrows(LightExecutionException.class, future::get);
                    assertSame(cause, error.getCause());
                    return true;
                });
                getters.add(getter);
                Thread thread = Thread.ofPlatform().daemon().start(getter);
                awaitWaiting(thread);
            }
            release.countDown();
            for (FutureTask<Boolean> getter : getters) {
                assertTrue(getter.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            assertTrue(future.isReady());
        } finally {
            release.countDown();
            for (FutureTask<Boolean> getter : getters) {
                getter.cancel(true);
            }
        }
    }

    @Test
    void longChainMakesProgressWithOneWorker() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> tail = pool.submit(() -> {
            await(release);
            return 0;
        });
        AtomicInteger calls = new AtomicInteger();
        try {
            for (int index = 0; index < 500; index++) {
                tail = tail.thenApply(value -> {
                    calls.incrementAndGet();
                    return value + 1;
                });
            }
            assertFalse(tail.isReady());
            release.countDown();
            assertEquals(500, tail.get().intValue());
            assertEquals(500, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void shutdownTerminatesWorkersThatHaveFinishedTheirTasks() throws Exception {
        ThreadPool pool = createPool(3);
        CountDownLatch entered = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        List<LightFuture<Thread>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < 3; index++) {
                futures.add(pool.submit(() -> {
                    entered.countDown();
                    await(release);
                    return Thread.currentThread();
                }));
            }
            await(entered);
            release.countDown();
            Set<Thread> workers = ConcurrentHashMap.newKeySet();
            for (LightFuture<Thread> future : futures) {
                workers.add(future.get());
            }
            assertEquals(3, workers.size());
            pool.shutdown();
            for (Thread worker : workers) {
                assertFalse(worker.isAlive());
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    void concurrentShutdownCallersBothWaitForWorkerTermination() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        final LightFuture<Thread> running = pool.submit(() -> {
            entered.countDown();
            awaitIgnoringInterrupts(release, interrupted);
            return Thread.currentThread();
        });
        List<FutureTask<Boolean>> closers = new ArrayList<>();
        try {
            await(entered);
            CountDownLatch closingEntered = new CountDownLatch(2);
            for (int index = 0; index < 2; index++) {
                closers.add(asynchronously(() -> {
                    closingEntered.countDown();
                    pool.shutdown();
                    return true;
                }));
            }
            await(closingEntered);
            await(interrupted);
            for (FutureTask<Boolean> closer : closers) {
                assertThrows(TimeoutException.class, () -> closer.get(100, TimeUnit.MILLISECONDS));
            }
            release.countDown();
            for (FutureTask<Boolean> closer : closers) {
                assertTrue(closer.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            assertFalse(running.get().isAlive());
        } finally {
            release.countDown();
            for (FutureTask<Boolean> closer : closers) {
                closer.cancel(true);
            }
        }
    }

    @Test
    void shutdownCancelsQueuedContinuationOfSuccessfulParent() throws Exception {
        ThreadPool pool = createPool(1);
        LightFuture<Integer> parent = pool.submit(() -> 9);
        assertEquals(9, parent.get().intValue());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        pool.submit(() -> {
            entered.countDown();
            await(release);
            return 1;
        });
        try {
            await(entered);
            AtomicInteger calls = new AtomicInteger();
            LightFuture<Integer> child = parent.thenApply(value -> calls.incrementAndGet());
            final LightFuture<Integer> grandchild =
                    child.thenApply(value -> calls.incrementAndGet());
            assertFalse(child.isReady());
            pool.shutdown();
            assertThrows(LightExecutionException.class, child::get);
            assertThrows(LightExecutionException.class, grandchild::get);
            assertEquals(0, calls.get());
            assertEquals(9, parent.get().intValue());
        } finally {
            release.countDown();
        }
    }

    @Test
    void interruptedSupplierPublishesItsFailureToFutureAndChild() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        IllegalStateException cause = new IllegalStateException("supplier interrupted");
        LightFuture<Integer> running = pool.submit(() -> {
            entered.countDown();
            try {
                release.await();
                return 1;
            } catch (InterruptedException error) {
                throw cause;
            }
        });
        try {
            await(entered);
            AtomicInteger calls = new AtomicInteger();
            final LightFuture<Integer> child = running.thenApply(value -> calls.incrementAndGet());
            pool.shutdown();
            assertSame(cause, assertThrows(LightExecutionException.class, running::get).getCause());
            assertThrows(LightExecutionException.class, child::get);
            assertTrue(running.isReady());
            assertTrue(child.isReady());
            assertEquals(0, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void interruptingOneGetterDoesNotDisturbAnotherGetter() throws Exception {
        ThreadPool pool = createPool(1);
        CountDownLatch release = new CountDownLatch(1);
        LightFuture<Integer> future = pool.submit(() -> {
            await(release);
            return 17;
        });
        FutureTask<Boolean> interruptedGetter = new FutureTask<>(() -> {
            assertThrows(InterruptedException.class, future::get);
            return true;
        });
        FutureTask<Integer> otherGetter = new FutureTask<>(future::get);
        Thread interruptedThread = Thread.ofPlatform().daemon().start(interruptedGetter);
        Thread otherThread = Thread.ofPlatform().daemon().start(otherGetter);
        try {
            awaitWaiting(interruptedThread);
            awaitWaiting(otherThread);
            interruptedThread.interrupt();
            assertTrue(interruptedGetter.get(WAIT_SECONDS, TimeUnit.SECONDS));
            assertFalse(otherGetter.isDone());
            assertFalse(future.isReady());
            release.countDown();
            assertEquals(17, otherGetter.get(WAIT_SECONDS, TimeUnit.SECONDS).intValue());
        } finally {
            release.countDown();
            interruptedGetter.cancel(true);
            otherGetter.cancel(true);
        }
    }

    @Test
    void siblingContinuationsCanUseAllWorkersInParallel() throws Exception {
        ThreadPool pool = createPool(3);
        CountDownLatch parentRelease = new CountDownLatch(1);
        LightFuture<Integer> parent = pool.submit(() -> {
            await(parentRelease);
            return 4;
        });
        CountDownLatch childrenEntered = new CountDownLatch(3);
        CountDownLatch childrenRelease = new CountDownLatch(1);
        Set<Thread> workers = ConcurrentHashMap.newKeySet();
        List<LightFuture<Integer>> children = new ArrayList<>();
        try {
            for (int index = 0; index < 3; index++) {
                children.add(parent.thenApply(value -> {
                    workers.add(Thread.currentThread());
                    childrenEntered.countDown();
                    await(childrenRelease);
                    return value + 1;
                }));
            }
            parentRelease.countDown();
            await(childrenEntered);
            assertEquals(3, workers.size());
            childrenRelease.countDown();
            for (LightFuture<Integer> child : children) {
                assertEquals(5, child.get().intValue());
            }
        } finally {
            parentRelease.countDown();
            childrenRelease.countDown();
        }
    }

    @Test
    void concurrentChildGettersDoNotRepeatFunctionExecution() throws Exception {
        ThreadPool pool = createPool(2);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Object expected = new Object();
        final LightFuture<Object> child = pool.submit(() -> 1).thenApply(value -> {
            calls.incrementAndGet();
            entered.countDown();
            await(release);
            return expected;
        });
        List<FutureTask<Object>> getters = new ArrayList<>();
        try {
            await(entered);
            for (int index = 0; index < 8; index++) {
                FutureTask<Object> getter = new FutureTask<>(child::get);
                getters.add(getter);
                Thread thread = Thread.ofPlatform().daemon().start(getter);
                awaitWaiting(thread);
            }
            release.countDown();
            for (FutureTask<Object> getter : getters) {
                assertSame(expected, getter.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            assertSame(expected, child.get());
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            for (FutureTask<Object> getter : getters) {
                getter.cancel(true);
            }
        }
    }

    private static void awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (thread.getState() != Thread.State.WAITING
                && thread.getState() != Thread.State.TIMED_WAITING) {
            assertTrue(thread.isAlive(), "Getter terminated before waiting");
            assertTrue(System.nanoTime() < deadline, "Getter did not start waiting");
            thread.join(1);
        }
    }

    private static void awaitIgnoringInterrupts(
            CountDownLatch release, CountDownLatch interrupted) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        boolean restoreInterrupt = false;
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                assertTrue(remaining > 0, "Worker was not released");
                try {
                    assertTrue(release.await(remaining, TimeUnit.NANOSECONDS), "Release timed out");
                    return;
                } catch (InterruptedException expected) {
                    restoreInterrupt = true;
                    interrupted.countDown();
                }
            }
        } finally {
            if (restoreInterrupt) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private ThreadPool createPool(int count) {
        ThreadPool pool = new ThreadPoolImpl(count);
        pools.add(pool);
        return pool;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "Latch timed out");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting test latch", error);
        }
    }

    private static <T> FutureTask<T> asynchronously(Callable<T> action) {
        FutureTask<T> future = new FutureTask<>(action);
        Thread.ofPlatform().daemon().start(future);
        return future;
    }
}
