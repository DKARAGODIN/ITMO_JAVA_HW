package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class FixedThreadPoolTest {
    @Test
    void runsAtMostTheConfiguredNumberOfTasksAtOnce() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new FixedThreadPool(2)) {
            assertEquals(2, pool.getNumberOfThreads());
            final LightFuture<Thread> first = pool.submit(() -> {
                started.countDown();
                await(release);
                return Thread.currentThread();
            });
            final LightFuture<Thread> second = pool.submit(() -> {
                started.countDown();
                await(release);
                return Thread.currentThread();
            });
            LightFuture<Integer> queued = pool.submit(() -> 42);
            await(started);
            assertFalse(queued.isReady());
            release.countDown();

            assertNotSame(first.get(), second.get());
            assertEquals(42, queued.get());
        }
    }

    @Test
    void idleWorkerWaitsAndStopsWhenShutdownIsCalledFromTheTestThread() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            Thread worker = pool.submit(Thread::currentThread).get();
            awaitWaiting(worker);

            pool.shutdown();

            assertFalse(worker.isAlive());
        }
    }

    @Test
    void queuesBranchesAndChainsBehindAlreadySubmittedWork() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        List<String> order = new ArrayList<>();
        AtomicReference<Thread> parentWorker = new AtomicReference<>();
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                parentWorker.set(Thread.currentThread());
                await(release);
                order.add("parent");
                return 7;
            });
            LightFuture<Integer> first = parent.thenApply(value -> {
                assertSame(parentWorker.get(), Thread.currentThread());
                order.add("first");
                return value * 3;
            });
            LightFuture<String> chain = first.thenApply(value -> {
                order.add("chain");
                return value.toString();
            });
            final LightFuture<Integer> sibling = parent.thenApply(value -> {
                order.add("sibling");
                return value + 1;
            });
            final LightFuture<Thread> ordinary = pool.submit(() -> {
                order.add("ordinary");
                return Thread.currentThread();
            });
            release.countDown();

            assertEquals("21", chain.get());
            assertEquals(8, sibling.get());
            assertEquals(List.of("parent", "ordinary", "first", "sibling", "chain"), order);
            assertSame(ordinary.get(), parent.thenApply(value -> Thread.currentThread()).get());
        }
    }

    @Test
    void pendingContinuationLeavesAWorkerAvailableForOtherTasks() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new FixedThreadPool(2)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                await(release);
                return 10;
            });
            LightFuture<Integer> child = parent.thenApply(value -> value * 2);
            assertEquals(42, pool.submit(() -> 42).get());
            assertFalse(child.isReady());
            release.countDown();
            assertEquals(20, child.get());
            assertTrue(parent.isReady());
        }
    }

    @Test
    void preservesSupplierFailureForParentAndContinuations() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        var cause = new IllegalArgumentException("supplier");
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                await(release);
                throw cause;
            });
            LightFuture<Integer> child = parent.thenApply(FixedThreadPoolTest::unexpectedFunction);
            LightFuture<Integer> descendant = child;
            for (int index = 0; index < 20_000; index++) {
                descendant = descendant.thenApply(FixedThreadPoolTest::unexpectedFunction);
            }
            release.countDown();
            pool.submit(Thread::currentThread).get();

            assertTrue(parent.isReady());
            assertTrue(child.isReady());
            assertSame(cause, failureCause(parent));
            assertSame(cause, failureCause(child));
            assertSame(cause, failureCause(descendant));
            var lateChild = parent.thenApply(FixedThreadPoolTest::unexpectedFunction);
            assertSame(cause, failureCause(lateChild));
        }
    }

    @Test
    void preservesFunctionFailureWithoutStoppingTheWorker() throws Exception {
        var cause = new AssertionError("function");
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Integer> success = pool.submit(() -> 42);
            LightFuture<Integer> failed = success.thenApply(value -> {
                throw cause;
            });
            assertSame(cause, failureCause(failed));
            assertEquals(43, pool.submit(() -> 43).get());
        }
    }

    @Test
    void getWaitsForAnUnfinishedResultAndWakesAllCallers() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Integer> result = pool.submit(() -> {
                await(release);
                return 42;
            });
            assertFalse(result.isReady());
            var first = new FutureTask<>(result::get);
            var second = new FutureTask<>(result::get);
            awaitWaiting(Thread.ofVirtual().start(first));
            awaitWaiting(Thread.ofVirtual().start(second));
            release.countDown();

            assertEquals(42, first.get(5, TimeUnit.SECONDS));
            assertEquals(42, second.get(5, TimeUnit.SECONDS));
            assertTrue(result.isReady());
            assertEquals(42, result.get());
        }
    }

    @Test
    void interruptsAWaitingGetWithoutCancellingTheTask() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Integer> result = pool.submit(() -> {
                await(release);
                return 42;
            });
            var interrupted = new FutureTask<>(
                    () -> assertThrows(InterruptedException.class, result::get));
            Thread waiter = Thread.ofVirtual().start(interrupted);
            awaitWaiting(waiter);
            waiter.interrupt();
            interrupted.get(5, TimeUnit.SECONDS);
            assertFalse(result.isReady());

            release.countDown();
            assertEquals(42, result.get());
        }
    }

    @Test
    void clearsInterruptStatusBetweenTasks() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Boolean> first = pool.submit(() -> {
                Thread.currentThread().interrupt();
                return Thread.currentThread().isInterrupted();
            });
            LightFuture<Boolean> next = pool.submit(() -> Thread.currentThread().isInterrupted());

            assertTrue(first.get());
            assertFalse(next.get());
        }
    }

    @Test
    void concurrentCallersCanSubmitTasksAndAttachContinuations() throws Exception {
        int callerCount = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch callersReady = new CountDownLatch(callerCount);
        List<FutureTask<Integer>> callers = new ArrayList<>();
        try (ThreadPool pool = new FixedThreadPool(2)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                await(start);
                return 100;
            });
            for (int index = 0; index < callerCount; index++) {
                int input = index;
                var caller = new FutureTask<>(() -> {
                    callersReady.countDown();
                    await(start);
                    LightFuture<Integer> child = parent.thenApply(value -> value + input);
                    assertEquals(input, pool.submit(() -> input).get());
                    return child.get();
                });
                callers.add(caller);
                Thread.ofVirtual().start(caller);
            }
            await(callersReady);
            start.countDown();

            for (int index = 0; index < callerCount; index++) {
                assertEquals(100 + index, callers.get(index).get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void externalShutdownInterruptsWorkerWaitsForExitAndRejectsWork() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        AtomicBoolean queuedRan = new AtomicBoolean();
        try (ThreadPool pool = new FixedThreadPool(1)) {
            LightFuture<Thread> running = pool.submit(() -> {
                started.countDown();
                try {
                    finish.await(5, TimeUnit.SECONDS);
                    throw new AssertionError("Worker was not interrupted");
                } catch (InterruptedException exception) {
                    workerInterrupted.countDown();
                    await(finish);
                    return Thread.currentThread();
                }
            });
            await(started);
            LightFuture<Integer> queued = pool.submit(() -> {
                queuedRan.set(true);
                return 1;
            });
            LightFuture<Integer> descendant = queued.thenApply(value -> value + 1);
            final LightFuture<Thread> continuation = running.thenApply(thread -> thread);
            var shutdown = new FutureTask<>(() -> {
                Thread.currentThread().interrupt();
                pool.shutdown();
                return Thread.currentThread().isInterrupted();
            });
            Thread shutdownCaller = Thread.ofVirtual().start(shutdown);
            try {
                await(workerInterrupted);
                awaitWaiting(shutdownCaller);
                assertSame(rejectionCause(queued), failureCause(descendant));
                assertFalse(shutdown.isDone());
                rejectionCause(pool.submit(() -> 0));
            } finally {
                finish.countDown();
            }

            assertTrue(shutdown.get(5, TimeUnit.SECONDS));
            assertFalse(running.get().isAlive());
            assertFalse(queuedRan.get());
            rejectionCause(continuation);
            rejectionCause(running.thenApply(thread -> thread));
        }
    }

    @Test
    void workerShutdownInterruptsBothWorkersAndRejectsQueuedWork() throws Exception {
        CountDownLatch peerStarted = new CountDownLatch(1);
        CountDownLatch beginShutdown = new CountDownLatch(1);
        CountDownLatch releasePeer = new CountDownLatch(1);
        try (ThreadPool pool = new FixedThreadPool(2)) {
            LightFuture<Integer> peer = pool.submit(() -> {
                peerStarted.countDown();
                try {
                    releasePeer.await(5, TimeUnit.SECONDS);
                    throw new AssertionError("Worker was not interrupted");
                } catch (InterruptedException exception) {
                    throw new IllegalStateException(exception);
                }
            });
            LightFuture<Boolean> initiator = pool.submit(() -> {
                await(beginShutdown);
                pool.shutdown();
                return Thread.currentThread().isInterrupted();
            });
            try {
                await(peerStarted);
                LightFuture<Integer> queued = pool.submit(() -> 0);
                beginShutdown.countDown();

                assertTrue(initiator.get());
                rejectionCause(queued);
                var cause = assertInstanceOf(IllegalStateException.class, failureCause(peer));
                assertInstanceOf(InterruptedException.class, cause.getCause());
            } finally {
                releasePeer.countDown();
            }
        }
    }

    @Test
    void rejectsInvalidThreadCounts() {
        assertThrows(IllegalArgumentException.class, () -> new FixedThreadPool(0));
        assertThrows(IllegalArgumentException.class, () -> new FixedThreadPool(-1));
    }

    private static Integer unexpectedFunction(Integer value) {
        throw new AssertionError("Function ran after parent failure");
    }

    private static @Nullable Throwable failureCause(LightFuture<?> future) {
        return assertThrows(LightExecutionException.class, future::get).getCause();
    }

    private static IllegalStateException rejectionCause(LightFuture<?> future) {
        return assertInstanceOf(IllegalStateException.class, failureCause(future));
    }

    private static void awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Thread.State state = thread.getState();
        while (state != Thread.State.WAITING && state != Thread.State.TIMED_WAITING) {
            assertTrue(thread.isAlive() && System.nanoTime() < deadline,
                    "Thread did not enter a waiting state");
            Thread.sleep(1);
            state = thread.getState();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for the latch");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for the latch", exception);
        }
    }
}
