package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class FixedThreadPoolTest {
    private static final int WAIT_SECONDS = 5;

    @Test
    void runsAtMostTheConfiguredNumberOfTasks() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new FixedThreadPool(0));
        try (ThreadPool pool = new FixedThreadPool(2)) {
            assertEquals(2, pool.getNumberOfThreads());
            var started = new CountDownLatch(2);
            var release = new CountDownLatch(1);
            try {
                var first = pool.submit(() -> {
                    started.countDown();
                    await(release);
                    return 1;
                });
                var second = pool.submit(() -> {
                    started.countDown();
                    await(release);
                    return 2;
                });
                assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));
                var queued = pool.submit(() -> 3);
                assertFalse(first.isReady());
                assertFalse(second.isReady());
                assertFalse(queued.isReady());

                release.countDown();
                assertEquals(1, first.get());
                assertEquals(2, second.get());
                assertEquals(3, queued.get());
                assertTrue(queued.isReady());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void idleWorkerWaitsAndTerminatesOnShutdown() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var worker = pool.submit(Thread::currentThread).get();
            awaitWaiting(worker);
            pool.shutdown();
            assertFalse(worker.isAlive());
        }
    }

    @Test
    void continuationsUseTheSameWorkerAndQueue() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var worker = pool.submit(Thread::currentThread).get();
            var events = new ArrayList<String>();
            var release = new CountDownLatch(1);
            try {
                var source = pool.submit(() -> {
                    await(release);
                    events.add("source");
                    return 20;
                });
                var doubled = source.thenApply(value -> {
                    assertSame(worker, Thread.currentThread());
                    events.add("double");
                    return value * 2;
                });
                final var text = doubled.thenApply(value -> {
                    events.add("format");
                    return value.toString();
                });
                final var incremented = source.thenApply(value -> {
                    events.add("increment");
                    return value + 1;
                });
                var queued = pool.submit(() -> events.add("queued"));
                assertFalse(doubled.isReady());
                release.countDown();

                assertTrue(queued.get());
                assertEquals(21, incremented.get());
                assertEquals("40", text.get());
                assertEquals(List.of("source", "queued", "double", "increment", "format"), events);
                assertEquals("20", source.thenApply(Object::toString).get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void pendingContinuationsLeaveAWorkerForIndependentTasks() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(2)) {
            var release = new CountDownLatch(1);
            try {
                var parent = pool.submit(() -> {
                    await(release);
                    return 20;
                });
                var child = parent.thenApply(value -> value * 2);
                var independent = pool.submit(() -> 42);
                assertEquals(42, independent.get());
                assertFalse(parent.isReady());
                assertFalse(child.isReady());

                release.countDown();
                assertEquals(40, child.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void getWaitsAndOnlyTheInterruptedWaiterFails() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var release = new CountDownLatch(1);
            try {
                var future = pool.submit(() -> {
                    await(release);
                    return 42;
                });
                var interruptedGet = new FutureTask<>(future::get);
                var successfulGet = new FutureTask<>(future::get);
                var interruptedWaiter = Thread.ofPlatform().daemon().start(interruptedGet);
                var successfulWaiter = Thread.ofPlatform().daemon().start(successfulGet);
                awaitWaiting(interruptedWaiter);
                awaitWaiting(successfulWaiter);

                interruptedWaiter.interrupt();
                var failure = assertThrows(ExecutionException.class,
                        () -> interruptedGet.get(WAIT_SECONDS, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertFalse(future.isReady());
                assertFalse(successfulGet.isDone());

                release.countDown();
                assertEquals(42, successfulGet.get(WAIT_SECONDS, TimeUnit.SECONDS));
                assertEquals(42, future.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void readyGetPreservesTheCallersInterruptStatus() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var success = pool.submit(() -> 42);
            var cause = new IllegalStateException("supplier failed");
            var failure = pool.submit(() -> {
                throw cause;
            });
            assertEquals(42, success.get());
            assertThrows(LightExecutionException.class, failure::get);

            Thread.currentThread().interrupt();
            try {
                assertEquals(42, success.get());
                var exception = assertThrows(LightExecutionException.class, failure::get);
                assertSame(cause, exception.getCause());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test
    void propagatesOriginalFailuresAndKeepsTheWorkerRunning() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var supplierError = new IllegalArgumentException("supplier failed");
            var failedSource = pool.<Integer>submit(() -> {
                throw supplierError;
            });
            assertSame(supplierError, assertThrows(LightExecutionException.class,
                    failedSource::get).getCause());
            assertTrue(failedSource.isReady());
            var skipped = failedSource.thenApply(value -> fail("Function ran after a failure"));
            assertSame(supplierError, assertThrows(LightExecutionException.class,
                    skipped::get).getCause());

            var functionError = new AssertionError("function failed");
            var failedContinuation = pool.submit(() -> 1).thenApply(value -> {
                throw functionError;
            });
            assertSame(functionError, assertThrows(LightExecutionException.class,
                    failedContinuation::get).getCause());
            assertTrue(failedContinuation.isReady());
            assertEquals(2, pool.submit(() -> 2).get());
        }
    }

    @Test
    void propagatesFailureThroughALongChain() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var release = new CountDownLatch(1);
            var cause = new IllegalStateException("source failed");
            try {
                var source = pool.<Integer>submit(() -> {
                    await(release);
                    throw cause;
                });
                var tail = source;
                for (int index = 0; index < 10_000; index++) {
                    tail = tail.thenApply(value -> fail("Function ran after a failure"));
                }
                release.countDown();
                var failure = assertThrows(LightExecutionException.class, tail::get);
                assertSame(cause, failure.getCause());
                assertTrue(tail.isReady());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void registersContinuationsConcurrentlyWithCompletion() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(2);
                var callers = Executors.newFixedThreadPool(4)) {
            var start = new CountDownLatch(1);
            var source = pool.submit(() -> {
                await(start);
                return 1;
            });
            var registrations = new ArrayList<Future<LightFuture<Integer>>>();
            for (int index = 0; index < 100; index++) {
                int offset = index;
                registrations.add(callers.submit(() -> {
                    await(start);
                    return source.thenApply(value -> value + offset);
                }));
            }
            start.countDown();
            for (int index = 0; index < registrations.size(); index++) {
                var future = registrations.get(index).get(WAIT_SECONDS, TimeUnit.SECONDS);
                assertEquals(index + 1, future.get());
            }
        }
    }

    @Test
    void shutdownInterruptsRunningWorkCancelsQueuedWorkAndWaitsForWorkers() throws Exception {
        try (ThreadPool pool = new FixedThreadPool(1)) {
            var started = new CountDownLatch(1);
            var interrupted = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            try {
                var running = pool.submit(() -> {
                    started.countDown();
                    try {
                        awaitInterrupt();
                    } catch (InterruptedException exception) {
                        interrupted.countDown();
                    }
                    await(release);
                    return 1;
                });
                assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));
                var queued = pool.submit(() -> 2);
                final var afterQueued = queued.thenApply(value -> value + 1);
                final var afterRunning = running.thenApply(value -> value + 1);
                final var tail = afterRunning.thenApply(Object::toString);
                var shutdown = new FutureTask<>(() -> {
                    Thread.currentThread().interrupt();
                    pool.shutdown();
                    return Thread.currentThread().isInterrupted();
                });
                Thread.ofPlatform().daemon().start(shutdown);

                assertTrue(interrupted.await(WAIT_SECONDS, TimeUnit.SECONDS));
                assertFalse(shutdown.isDone());
                assertThrows(LightExecutionException.class, queued::get);
                assertThrows(LightExecutionException.class, afterQueued::get);
                assertTrue(queued.isReady());
                assertThrows(IllegalStateException.class, () -> pool.submit(() -> 3));
                assertFalse(running.isReady());
                assertTrue(afterRunning.isReady());
                assertThrows(LightExecutionException.class, tail::get);
                var late = running.thenApply(value -> value + 1);
                assertTrue(late.isReady());
                assertThrows(LightExecutionException.class, late::get);

                release.countDown();
                assertTrue(shutdown.get(WAIT_SECONDS, TimeUnit.SECONDS));
                assertEquals(1, running.get());
                assertThrows(LightExecutionException.class, afterRunning::get);
                pool.shutdown();
            } finally {
                release.countDown();
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "Latch was not released");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for a test latch", exception);
        }
    }

    private static void awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (thread.getState() != Thread.State.WAITING) {
            assertTrue(System.nanoTime() - deadline < 0,
                    () -> thread.getName() + " did not enter WAITING");
            Thread.sleep(1);
        }
    }

    private static void awaitInterrupt() throws InterruptedException {
        var latch = new CountDownLatch(1);
        if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
            fail("The worker was not interrupted by shutdown");
        }
    }
}
