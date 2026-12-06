package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ThreadPoolCppScenariosTest {
    private static final int WAIT_SECONDS = 5;
    private static final long CPU_LIMIT_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private final List<ThreadPool> pools = new ArrayList<>();

    @AfterEach
    void closePools() throws Exception {
        for (ThreadPool pool : pools) {
            final FutureTask<Boolean> closing = new FutureTask<>(() -> {
                pool.shutdown();
                return true;
            });
            Thread.ofPlatform().daemon().start(closing);
            assertTrue(closing.get(WAIT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void reverseOrderGetNeverExecutesTasksOnCallingThread() throws Exception {
        final ThreadPool pool = createPool(3);
        final Thread caller = Thread.currentThread();
        final List<LightFuture<Thread>> futures = new ArrayList<>();
        for (int index = 0; index < 60; index++) {
            futures.add(pool.submit(Thread::currentThread));
        }
        final Set<Thread> workers = new HashSet<>();
        for (int index = futures.size() - 1; index >= 0; index--) {
            final Thread worker = futures.get(index).get();
            assertNotSame(caller, worker);
            workers.add(worker);
        }
        assertTrue(workers.size() <= pool.getNumberOfThreads());
    }

    @Test
    void waitingGetDoesNotBurnCpu() throws Exception {
        final ThreadMXBean bean = cpuClock();
        final ThreadPool pool = createPool(1);
        final CountDownLatch release = new CountDownLatch(1);
        final LightFuture<Integer> future = pool.submit(() -> {
            await(release);
            return 42;
        });
        final CountDownLatch entered = new CountDownLatch(1);
        final FutureTask<Integer> getter = new FutureTask<>(() -> {
            entered.countDown();
            return future.get();
        });
        final Thread thread = Thread.ofPlatform().daemon().start(getter);
        try {
            await(entered);
            final long before = bean.getThreadCpuTime(thread.threadId());
            assertTrue(before >= 0);
            assertThrows(TimeoutException.class, () -> getter.get(400, TimeUnit.MILLISECONDS));
            final long after = bean.getThreadCpuTime(thread.threadId());
            assertTrue(after >= before);
            assertTrue(after - before < CPU_LIMIT_NANOS, "get is consuming CPU while waiting");
            release.countDown();
            assertEquals(42, getter.get(WAIT_SECONDS, TimeUnit.SECONDS).intValue());
        } finally {
            release.countDown();
            getter.cancel(true);
        }
    }

    @Test
    void idleWorkerDoesNotBurnCpuAndAcceptsNextTask() throws Exception {
        final ThreadMXBean bean = cpuClock();
        final ThreadPool pool = createPool(1);
        final Thread worker = pool.submit(Thread::currentThread).get();
        final long before = bean.getThreadCpuTime(worker.threadId());
        assertTrue(before >= 0);
        final CountDownLatch observation = new CountDownLatch(1);
        assertFalse(observation.await(400, TimeUnit.MILLISECONDS));
        final long after = bean.getThreadCpuTime(worker.threadId());
        assertTrue(after >= before, "Idle worker terminated unexpectedly");
        assertTrue(after - before < CPU_LIMIT_NANOS, "Idle worker is consuming CPU");
        assertSame(worker, pool.submit(Thread::currentThread).get());
    }

    @Test
    void repeatedFailuresDoNotExhaustWorkersOrBlockLaterTasks() throws Exception {
        final ThreadPool pool = createPool(2);
        final List<LightFuture<Integer>> failures = new ArrayList<>();
        final IllegalArgumentException cause = new IllegalArgumentException("expected failure");
        for (int index = 0; index < 40; index++) {
            failures.add(pool.submit(() -> {
                throw cause;
            }));
        }
        final LightFuture<Integer> success = pool.submit(() -> 42);
        for (LightFuture<Integer> failure : failures) {
            final LightExecutionException error =
                    assertThrows(LightExecutionException.class, failure::get);
            assertSame(cause, error.getCause());
            assertTrue(failure.isReady());
        }
        assertEquals(42, success.get().intValue());
        assertEquals(43, pool.submit(() -> 43).get().intValue());
    }

    @Test
    void repeatedPoolCreationDoesNotLoseTaskNotifications() throws Exception {
        for (int iteration = 0; iteration < 50; iteration++) {
            try (ThreadPool pool = new ThreadPoolImpl(1)) {
                final LightFuture<Thread> first = pool.submit(Thread::currentThread);
                final Thread worker = first.get();
                assertNotSame(Thread.currentThread(), worker);
                assertSame(worker, pool.submit(Thread::currentThread).get());
            }
        }
    }

    @Test
    void twoWorkersCanWaitForOneRunningDependency() throws Exception {
        final ThreadPool pool = createPool(3);
        final CountDownLatch sourceEntered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final LightFuture<Integer> source = pool.submit(() -> {
            sourceEntered.countDown();
            await(release);
            return 42;
        });
        try {
            await(sourceEntered);
            final CountDownLatch dependentsEntered = new CountDownLatch(2);
            final LightFuture<Integer> first = pool.submit(() -> {
                dependentsEntered.countDown();
                return resultOf(source);
            });
            final LightFuture<Integer> second = pool.submit(() -> {
                dependentsEntered.countDown();
                return resultOf(source);
            });
            await(dependentsEntered);
            assertFalse(first.isReady());
            assertFalse(second.isReady());
            release.countDown();
            assertEquals(42, first.get().intValue());
            assertEquals(42, second.get().intValue());
        } finally {
            release.countDown();
        }
    }

    @Test
    void independentDependencyGroupsDoNotInterfere() throws Exception {
        final ThreadPool pool = createPool(4);
        final CountDownLatch sourcesEntered = new CountDownLatch(2);
        final CountDownLatch firstRelease = new CountDownLatch(1);
        final CountDownLatch secondRelease = new CountDownLatch(1);
        final LightFuture<Integer> firstSource = pool.submit(() -> {
            sourcesEntered.countDown();
            await(firstRelease);
            return 42;
        });
        final LightFuture<Integer> secondSource = pool.submit(() -> {
            sourcesEntered.countDown();
            await(secondRelease);
            return 24;
        });
        try {
            await(sourcesEntered);
            final CountDownLatch dependentsEntered = new CountDownLatch(2);
            final LightFuture<Integer> first = pool.submit(() -> {
                dependentsEntered.countDown();
                return resultOf(firstSource);
            });
            final LightFuture<Integer> second = pool.submit(() -> {
                dependentsEntered.countDown();
                return resultOf(secondSource);
            });
            await(dependentsEntered);
            firstRelease.countDown();
            assertEquals(42, first.get().intValue());
            assertFalse(second.isReady());
            secondRelease.countDown();
            assertEquals(24, second.get().intValue());
        } finally {
            firstRelease.countDown();
            secondRelease.countDown();
        }
    }

    @Test
    void nestedSubmissionsWorkWhenEnoughWorkersAreAvailable() throws Exception {
        final ThreadPool pool = createPool(3);
        final Thread caller = Thread.currentThread();
        final LightFuture<Integer> outer = pool.submit(() -> {
            final Thread outerWorker = Thread.currentThread();
            assertNotSame(caller, outerWorker);
            final LightFuture<Integer> middle = pool.submit(() -> {
                final Thread middleWorker = Thread.currentThread();
                assertNotSame(outerWorker, middleWorker);
                final LightFuture<Integer> inner = pool.submit(() -> {
                    assertNotSame(outerWorker, Thread.currentThread());
                    assertNotSame(middleWorker, Thread.currentThread());
                    return 42;
                });
                return resultOf(inner);
            });
            return resultOf(middle);
        });
        assertEquals(42, outer.get().intValue());
    }

    private ThreadPool createPool(int count) {
        final ThreadPool pool = new ThreadPoolImpl(count);
        pools.add(pool);
        return pool;
    }

    private static ThreadMXBean cpuClock() {
        final ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        assumeTrue(bean.isThreadCpuTimeSupported(), "Thread CPU timing is unsupported");
        assumeTrue(bean.isThreadCpuTimeEnabled(), "Thread CPU timing is disabled");
        return bean;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "Latch timed out");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting test latch", error);
        }
    }

    private static <T> T resultOf(LightFuture<T> future) {
        try {
            return future.get();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Dependency wait was interrupted", error);
        } catch (LightExecutionException error) {
            throw new IllegalStateException("Dependency failed", error);
        }
    }
}
