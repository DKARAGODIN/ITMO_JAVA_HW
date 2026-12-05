package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class LightFutureImplTest {
    @Test
    void getCanBeInterruptedWhileWaiting() throws Exception {
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);
        AtomicReference<Throwable> getOutcome = new AtomicReference<>();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> future = pool.submit(() -> {
                taskStarted.countDown();
                await(releaseTask);
                return 42;
            });
            assertTrue(taskStarted.await(2, TimeUnit.SECONDS));
            Thread waiter = new Thread(() -> {
                try {
                    future.get();
                    getOutcome.set(new AssertionError("get returned before interruption"));
                } catch (Throwable throwable) {
                    getOutcome.set(throwable);
                }
            });
            waiter.setDaemon(true);

            try {
                waiter.start();
                waiter.interrupt();
                waiter.join(2_000);
                assertFalse(waiter.isAlive());
                assertInstanceOf(InterruptedException.class, getOutcome.get());
            } finally {
                releaseTask.countDown();
            }
        }
    }

    @Test
    void supplierExceptionIsWrappedAndMarksFutureReady() throws Exception {
        IllegalStateException failure = new IllegalStateException("expected");
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> future = pool.submit(() -> {
                throw failure;
            });

            LightExecutionException exception =
                    assertThrows(LightExecutionException.class, future::get);
            assertSame(failure, exception.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void thenApplyFormsChainInSingleThreadPool() throws Exception {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> first = pool.submit(() -> 2);
            final LightFuture<Integer> second = first.thenApply(value -> value + 3);
            LightFuture<String> third = second.thenApply(value -> "result=" + value * 2);

            assertEquals("result=10", third.get());
            assertEquals(2, first.get());
            assertEquals(5, second.get());
        }
    }

    @Test
    void thenApplyAfterParentCompletionReturnsNewResult() throws Exception {
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> parent = pool.submit(() -> 4);
            assertEquals(4, parent.get());

            final LightFuture<Integer> child = parent.thenApply(value -> value * 2);

            assertEquals(8, child.get());
        }
    }

    @Test
    void thenApplyAfterParentFailurePropagatesError() throws Exception {
        IllegalStateException failure = new IllegalStateException("expected");
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> parent = pool.submit(() -> {
                throw failure;
            });
            assertThrows(LightExecutionException.class, parent::get);

            final LightFuture<Integer> child = parent.thenApply(value -> value + 1);

            LightExecutionException exception =
                    assertThrows(LightExecutionException.class, child::get);
            assertSame(failure, exception.getCause());
            assertTrue(child.isReady());
        }
    }

    @Test
    void thenApplySupportsSeveralContinuations() throws Exception {
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            final LightFuture<Integer> parent = pool.submit(() -> {
                taskStarted.countDown();
                await(releaseTask);
                return 10;
            });
            assertTrue(taskStarted.await(2, TimeUnit.SECONDS));
            final LightFuture<Integer> firstChild = parent.thenApply(value -> value + 1);
            final LightFuture<Integer> secondChild = parent.thenApply(value -> value * 2);

            releaseTask.countDown();

            assertEquals(11, firstChild.get());
            assertEquals(20, secondChild.get());
        }
    }

    @Test
    void concurrentThenApplyRegistrationsComplete() throws Exception {
        final int continuationCount = 20;
        final CountDownLatch parentStarted = new CountDownLatch(1);
        final CountDownLatch releaseParent = new CountDownLatch(1);
        final CountDownLatch startRegistration = new CountDownLatch(1);
        final List<LightFuture<Integer>> children =
                Collections.synchronizedList(new ArrayList<>());
        final List<Thread> registrars = new ArrayList<>();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            final LightFuture<Integer> parent = pool.submit(() -> {
                parentStarted.countDown();
                await(releaseParent);
                return 0;
            });
            assertTrue(parentStarted.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < continuationCount; i++) {
                int increment = i + 1;
                Thread registrar = new Thread(() -> {
                    await(startRegistration);
                    children.add(parent.thenApply(value -> value + increment));
                });
                registrar.setDaemon(true);
                registrars.add(registrar);
                registrar.start();
            }

            startRegistration.countDown();
            releaseParent.countDown();
            for (Thread registrar : registrars) {
                registrar.join(2_000);
                assertFalse(registrar.isAlive());
            }

            assertEquals(continuationCount, children.size());
            Set<Integer> results = new HashSet<>();
            for (LightFuture<Integer> child : children) {
                assertTrue(results.add(child.get()));
            }
            for (int i = 1; i <= continuationCount; i++) {
                assertTrue(results.contains(i));
            }
        }
    }

    @Test
    void pendingContinuationDoesNotOccupyWorker() throws Exception {
        CountDownLatch workersStarted = new CountDownLatch(2);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        CountDownLatch releaseParent = new CountDownLatch(1);
        try (ThreadPoolImpl pool = new ThreadPoolImpl(2)) {
            final LightFuture<Integer> blocker = pool.submit(() -> {
                workersStarted.countDown();
                await(releaseBlocker);
                return 0;
            });
            final LightFuture<Integer> parent = pool.submit(() -> {
                workersStarted.countDown();
                await(releaseParent);
                return 20;
            });
            assertTrue(workersStarted.await(2, TimeUnit.SECONDS));
            final LightFuture<Integer> child = parent.thenApply(value -> value + 1);

            releaseBlocker.countDown();
            assertEquals(0, blocker.get());
            LightFuture<String> independent = pool.submit(() -> "independent");

            assertEquals("independent", assertTimeoutPreemptively(
                    Duration.ofSeconds(2), independent::get));
            assertFalse(child.isReady());
            releaseParent.countDown();
            assertEquals(21, child.get());
        }
    }

    @Test
    void thenApplyPropagatesParentFailureWithoutCallingFunction() throws Exception {
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);
        IllegalArgumentException failure = new IllegalArgumentException("expected");
        AtomicBoolean functionCalled = new AtomicBoolean();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> parent = pool.submit(() -> {
                taskStarted.countDown();
                await(releaseTask);
                throw failure;
            });
            assertTrue(taskStarted.await(2, TimeUnit.SECONDS));
            final LightFuture<Integer> child = parent.thenApply(value -> {
                functionCalled.set(true);
                return value + 1;
            });

            releaseTask.countDown();

            LightExecutionException exception =
                    assertThrows(LightExecutionException.class, child::get);
            assertSame(failure, exception.getCause());
            assertFalse(functionCalled.get());
            assertTrue(child.isReady());
        }
    }

    @Test
    void thenApplyWrapsFunctionFailure() throws Exception {
        IllegalStateException failure = new IllegalStateException("expected");
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> parent = pool.submit(() -> 42);
            final LightFuture<Integer> child = parent.thenApply(value -> {
                throw failure;
            });

            LightExecutionException exception =
                    assertThrows(LightExecutionException.class, child::get);
            assertSame(failure, exception.getCause());
            assertEquals(42, parent.get());
            assertTrue(child.isReady());
        }
    }

    @Test
    void shutdownFailsQueuedParentAndItsContinuation() throws Exception {
        final CountDownLatch blockerStarted = new CountDownLatch(1);
        final CountDownLatch blockForever = new CountDownLatch(1);
        final AtomicBoolean functionCalled = new AtomicBoolean();
        try (ThreadPoolImpl pool = new ThreadPoolImpl(1)) {
            final LightFuture<Integer> blocker = pool.submit(() -> {
                blockerStarted.countDown();
                await(blockForever);
                return 0;
            });
            assertTrue(blockerStarted.await(2, TimeUnit.SECONDS));
            final LightFuture<Integer> parent = pool.submit(() -> 10);
            final LightFuture<Integer> child = parent.thenApply(value -> {
                functionCalled.set(true);
                return value + 1;
            });

            pool.shutdown();

            assertThrows(LightExecutionException.class, blocker::get);
            assertThrows(LightExecutionException.class, parent::get);
            assertThrows(LightExecutionException.class, child::get);
            assertTrue(child.isReady());
            assertFalse(functionCalled.get());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
