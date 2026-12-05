package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class FixedThreadPoolTest {
    @Test
    void shutsDownWithoutTasks() {
        var pool = new FixedThreadPool(2);
        pool.close();
        assertThrows(IllegalStateException.class, () -> pool.submit(() -> 1));
    }

    @Test
    void happyPathNoContinuations() throws Exception {
        var pool = new FixedThreadPool(1);
        var firstRelease = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var secondRelease = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> {
                await(firstRelease);
                return 42;
            });
            final var second = pool.submit(() -> {
                secondStarted.countDown();
                await(secondRelease);
                return 6;
            });
            final var third = pool.submit(() -> 7);
            assertFalse(first.isReady());
            firstRelease.countDown();
            assertEquals(42, first.get());
            await(secondStarted);
            assertTrue(first.isReady());
            assertFalse(second.isReady());
            assertFalse(third.isReady());
            secondRelease.countDown();
            assertEquals(6, second.get());
            assertEquals(7, third.get());
            assertEquals(42, first.get());
        } finally {
            firstRelease.countDown();
            secondRelease.countDown();
            pool.close();
        }
    }

    @Test
    void futureGetInterruptable() throws Exception {
        var pool = new FixedThreadPool(1);
        var release = new CountDownLatch(1);
        var getting = new CountDownLatch(1);
        var check = new FutureTask<>(() -> {
            var future = pool.submit(() -> {
                await(release);
                return 7;
            });
            getting.countDown();
            assertThrows(InterruptedException.class, future::get);
            return future;
        });
        Thread waiter = Thread.ofPlatform().daemon().start(check);
        try {
            await(getting);
            waiter.interrupt();
            var future = check.get();
            assertFalse(future.isReady());
            release.countDown();
            assertEquals(7, future.get());
        } finally {
            waiter.interrupt();
            release.countDown();
            pool.close();
        }
    }

    @Test
    void happyPathContinuation() throws Exception {
        var pool = new FixedThreadPool(2);
        var release = new CountDownLatch(1);
        assertEquals(2, pool.getNumberOfThreads());
        try {
            var root = pool.submit(() -> {
                await(release);
                return 8;
            });
            var first = root.thenApply(value -> value + 1);
            var branch = root.thenApply(Object::toString);
            final var chain = first.thenApply(value -> value * 2);
            var independent = pool.submit(() -> 3);
            assertEquals(3, independent.get());
            assertFalse(first.isReady());
            assertFalse(branch.isReady());
            release.countDown();
            assertEquals(18, chain.get());
            assertEquals("8", branch.get());
            var late = root.thenApply(value -> value + 2);
            assertEquals(10, late.get());
        } finally {
            release.countDown();
            pool.close();
        }
    }

    @Test
    void failuresContinuation() throws Exception {
        var pool = new FixedThreadPool(1);
        var release = new CountDownLatch(1);
        try {
            var cause = new IllegalArgumentException("supplier");
            var root = pool.<Integer>submit(() -> {
                await(release);
                throw cause;
            });
            var child = root.thenApply(FixedThreadPoolTest::mustNotRun);
            release.countDown();
            assertSame(cause, failure(root));
            assertSame(cause, failure(child));
            var late = root.thenApply(FixedThreadPoolTest::mustNotRun);
            assertSame(cause, failure(late));
            var functionCause = new IllegalStateException("function");
            var failed = pool.submit(() -> 1).thenApply(value -> {
                throw functionCause;
            });
            assertSame(functionCause, failure(failed));
            pool.shutdown();
            assertSame(cause, failure(root.thenApply(FixedThreadPoolTest::mustNotRun)));
        } finally {
            release.countDown();
            pool.close();
        }
    }

    @Test
    void interrupts() throws Exception {
        var pool = new FixedThreadPool(1);
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var ran = new AtomicBoolean();
        final var cause = new IllegalArgumentException("running task");
        try {
            var running = pool.<Integer>submit(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    interrupted.countDown();
                    await(release);
                }
                throw cause;
            });
            await(started);
            final var queued = pool.submit(() -> {
                ran.set(true);
                return 2;
            });
            final var dependent = running.thenApply(value -> {
                ran.set(true);
                return value + 1;
            });
            final var descendant = dependent.thenApply(FixedThreadPoolTest::mustNotRun);
            var shutdown = async(() -> {
                Thread.currentThread().interrupt();
                pool.shutdown();
                return Thread.currentThread().isInterrupted();
            });
            await(interrupted);
            assertFalse(shutdown.isDone());
            cancelled(queued);
            cancelled(dependent);
            cancelled(descendant);
            cancelled(queued.thenApply(FixedThreadPoolTest::mustNotRun));
            cancelled(running.thenApply(FixedThreadPoolTest::mustNotRun));
            release.countDown();
            assertTrue(shutdown.get());
            assertFalse(ran.get());
            assertSame(cause, failure(running));
            cancelled(dependent);
            cancelled(descendant);
            assertSame(cause, failure(running.thenApply(FixedThreadPoolTest::mustNotRun)));
            assertThrows(IllegalStateException.class, () -> pool.submit(() -> 3));
        } finally {
            release.countDown();
            pool.close();
        }
    }

    @Test
    void rejectShutdownFromTask() throws Exception {
        var pool = new FixedThreadPool(1);
        try {
            var first = pool.submit(() -> {
                assertThrows(IllegalStateException.class, pool::shutdown);
                assertFalse(Thread.currentThread().isInterrupted());
                return 1;
            });
            assertEquals(1, first.get());
            var next = pool.submit(() -> 3);
            assertEquals(3, next.get());
        } finally {
            pool.close();
        }
    }

    @Test
    void shutdownDoesNotCancelAnExecutingChild() throws Exception {
        var pool = new FixedThreadPool(2);
        var parentRelease = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            var parent = pool.submit(() -> {
                await(parentRelease);
                return 1;
            });
            final var child = parent.thenApply(value -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    interrupted.countDown();
                    await(release);
                }
                return value + 1;
            });
            parentRelease.countDown();
            await(started);
            final var descendant = child.thenApply(FixedThreadPoolTest::mustNotRun);
            final var shutdown = async(() -> {
                pool.shutdown();
                return true;
            });
            await(interrupted);
            cancelled(descendant);
            assertFalse(child.isReady());
            release.countDown();
            shutdown.get();
            assertEquals(2, child.get());
        } finally {
            parentRelease.countDown();
            release.countDown();
            pool.close();
        }
    }

    private static <R> FutureTask<R> async(Callable<R> action) {
        var task = new FutureTask<>(action);
        Thread.ofPlatform().daemon().start(task);
        return task;
    }

    private static void cancelled(LightFuture<?> future) {
        assertThrows(InterruptedException.class, future::get);
        assertTrue(future.isReady());
    }

    private static @Nullable Throwable failure(LightFuture<?> future) {
        return assertThrows(LightExecutionException.class, future::get).getCause();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private static int mustNotRun(int value) {
        throw new AssertionError("continuation must not run");
    }
}
