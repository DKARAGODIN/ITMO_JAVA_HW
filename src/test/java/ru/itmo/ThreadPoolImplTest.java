package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ThreadPoolImplTest {

    private @Nullable ThreadPool pool;

    @AfterEach
    void tearDown() {
        if (pool != null) {
            pool.shutdown();
        }
    }

    @Test
    void testGetNumberOfThreads() {
        pool = new ThreadPoolImpl(4);
        assertEquals(4, pool.getNumberOfThreads());
    }

    @Test
    void testInvalidThreadCount() {
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(0));
        assertThrows(IllegalArgumentException.class, () -> new ThreadPoolImpl(-2));
    }

    @Test
    void testBasicSubmitAndGet() throws Exception {
        pool = new ThreadPoolImpl(2);
        LightFuture<Integer> future = pool.submit(() -> 21 * 2);

        assertEquals(42, future.get());
        assertTrue(future.isReady());
    }

    @Test
    void testParallelExecutionUsesAllThreads() throws Exception {
        int threads = 4;
        pool = new ThreadPoolImpl(threads);
        CountDownLatch allStarted = new CountDownLatch(threads);
        Set<String> threadNames = ConcurrentHashMap.newKeySet();

        List<LightFuture<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                threadNames.add(Thread.currentThread().getName());
                allStarted.countDown();
                try {
                    assertTrue(allStarted.await(2, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                return 1;
            }));
        }

        for (LightFuture<Integer> f : futures) {
            assertEquals(1, f.get());
        }
        assertEquals(threads, threadNames.size());
    }

    @Test
    void testSupplierExceptionWrappedInLightExecutionException() {
        pool = new ThreadPoolImpl(2);
        IllegalArgumentException cause = new IllegalArgumentException();
        LightFuture<String> future = pool.submit(() -> {
            throw cause;
        });

        LightExecutionException thrown = assertThrows(LightExecutionException.class, future::get);
        assertSame(cause, thrown.getCause());
        assertTrue(future.isReady());
    }

    @Test
    void testGetThrowsInterruptedException() throws Exception {
        pool = new ThreadPoolImpl(1);
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);

        LightFuture<String> future = pool.submit(() -> {
            taskStarted.countDown();
            try {
                releaseTask.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return "done";
        });

        assertTrue(taskStarted.await(2, TimeUnit.SECONDS));

        Thread getterThread = new Thread(() -> {
            assertThrows(InterruptedException.class, future::get);
        });
        getterThread.start();
        Thread.sleep(50);
        getterThread.interrupt();
        getterThread.join(1000);
        assertFalse(getterThread.isAlive());

        releaseTask.countDown();
        assertEquals("done", future.get());
    }

    @Test
    void testThenApplyChainAndMultipleSubscribers() throws Exception {
        pool = new ThreadPoolImpl(2);
        LightFuture<Integer> root = pool.submit(() -> 10);

        LightFuture<Integer> branch1 = root.thenApply(x -> x + 5);
        LightFuture<String> branch2 = root.thenApply(x -> "val=" + x);
        LightFuture<Integer> chained = branch1.thenApply(x -> x * 2);

        assertEquals(15, branch1.get());
        assertEquals("val=10", branch2.get());
        assertEquals(30, chained.get());
    }

    @Test
    void testThenApplyDoesNotOccupyWorkerThreadWhileWaiting() throws Exception {
        pool = new ThreadPoolImpl(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch allowFirstToFinish = new CountDownLatch(1);

        LightFuture<Integer> first = pool.submit(() -> {
            firstStarted.countDown();
            try {
                allowFirstToFinish.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return 100;
        });

        assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

        LightFuture<Integer> dependent = first.thenApply(x -> x + 1);

        LightFuture<Integer> independent = pool.submit(() -> 200);

        allowFirstToFinish.countDown();

        assertEquals(101, dependent.get());
        assertEquals(200, independent.get());
    }

    @Test
    void testThenApplyPropagatesException() {
        pool = new ThreadPoolImpl(2);
        RuntimeException rootError = new RuntimeException();

        LightFuture<Integer> root = pool.submit(() -> {
            throw rootError;
        });
        LightFuture<Integer> next = root.thenApply(x -> x + 1);

        LightExecutionException ex = assertThrows(LightExecutionException.class, next::get);
        assertSame(rootError, ex.getCause());
    }

    @Test
    void testShutdownCancelsQueuedTasks() throws Exception {
        pool = new ThreadPoolImpl(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch blockFirst = new CountDownLatch(1);
        AtomicInteger executedCount = new AtomicInteger(0);

        final LightFuture<Integer> running = pool.submit(() -> {
            firstStarted.countDown();
            try {
                blockFirst.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return executedCount.incrementAndGet();
        });

        assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

        LightFuture<Integer> queued1 = pool.submit(executedCount::incrementAndGet);
        LightFuture<Integer> queued2 = pool.submit(executedCount::incrementAndGet);

        pool.shutdown();

        assertThrows(LightExecutionException.class, queued1::get);
        assertThrows(LightExecutionException.class, queued2::get);
        assertEquals(1, executedCount.get());
        assertTrue(running.isReady());
    }

    @Test
    void testThenApplyFunctionThrowsException() {
        pool = new ThreadPoolImpl(2);
        IllegalStateException transformError = new IllegalStateException();

        LightFuture<Integer> root = pool.submit(() -> 42);
        LightFuture<String> next = root.thenApply(x -> {
            throw transformError;
        });

        LightExecutionException ex = assertThrows(LightExecutionException.class, next::get);
        assertSame(transformError, ex.getCause());
        assertTrue(next.isReady());
    }

    @Test
    void testSubmitAndThenApplyAfterShutdown() throws Exception {
        pool = new ThreadPoolImpl(1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        final LightFuture<Integer> running = pool.submit(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 1;
        });

        assertTrue(started.await(2, TimeUnit.SECONDS));
        pool.shutdown();

        LightFuture<Integer> afterShutdown = pool.submit(() -> 2);
        assertThrows(LightExecutionException.class, afterShutdown::get);

        LightFuture<Integer> dependentAfterShutdown = running.thenApply(x -> x + 1);
        assertThrows(LightExecutionException.class, dependentAfterShutdown::get);
    }

    @Test
    void testLongThenApplyChainOnSingleThread() throws Exception {
        pool = new ThreadPoolImpl(1);
        LightFuture<Integer> current = pool.submit(() -> 0);

        for (int i = 0; i < 20; i++) {
            current = current.thenApply(x -> x + 1);
        }

        assertEquals(20, current.get());
    }

    @Test
    void testConcurrentThenApplySubscriptions() throws Exception {
        pool = new ThreadPoolImpl(2);
        CountDownLatch gate = new CountDownLatch(1);

        LightFuture<Integer> root = pool.submit(() -> {
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 10;
        });

        int subscribers = 8;
        CountDownLatch readyToSubscribe = new CountDownLatch(subscribers);
        List<LightFuture<Integer>> results = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();

        for (int i = 0; i < subscribers; i++) {
            int delta = i;
            Thread t = new Thread(() -> {
                readyToSubscribe.countDown();
                results.add(root.thenApply(x -> x + delta));
            });
            threads.add(t);
            t.start();
        }

        assertTrue(readyToSubscribe.await(2, TimeUnit.SECONDS));
        gate.countDown();
        for (Thread t : threads) {
            t.join(1000);
        }

        assertEquals(subscribers, results.size());
        int sum = 0;
        for (LightFuture<Integer> f : results) {
            sum += f.get();
        }
        assertEquals(108, sum);
    }

    @Test
    void testNullResultThrowsLightExecutionException() {
        pool = new ThreadPoolImpl(1);
        LightFuture<Object> future = pool.submit(() -> null);

        LightExecutionException ex = assertThrows(LightExecutionException.class, future::get);
        assertInstanceOf(NullPointerException.class, ex.getCause());
    }


}
