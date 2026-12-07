package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 20, unit = TimeUnit.SECONDS)
class ThreadPoolImplTest {

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitWaiting(Thread thread) throws InterruptedException {
        while (thread.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
    }

    // ---------- базовое ----------

    @Test
    void constructorRejectsNonPositiveThreadCount() {
        assertThrows(IllegalArgumentException.class, () -> ThreadPoolImpl.create(0));
        assertThrows(IllegalArgumentException.class, () -> ThreadPoolImpl.create(-1));
    }

    @Test
    void reportsNumberOfThreads() {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(3)) {
            assertEquals(3, pool.getNumberOfThreads());
        }
    }

    @Test
    void submitAndGet() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            LightFuture<Integer> future = pool.submit(() -> 42);
            assertEquals(42, future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    void isReadyChangesAfterCompletion() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<String> future = pool.submit(() -> {
                awaitLatch(gate);
                return "done";
            });
            assertFalse(future.isReady());
            gate.countDown();
            assertEquals("done", future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    void submitReturnsWithoutWaitingForTask() {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> future = pool.submit(() -> {
                awaitLatch(gate);
                return 1;
            });
            assertFalse(future.isReady());
            gate.countDown();
        }
    }

    // ---------- исключения ----------

    @Test
    void supplierExceptionBecomesCause() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            IllegalStateException boom = new IllegalStateException("boom");
            LightFuture<Integer> future = pool.submit(() -> {
                throw boom;
            });
            LightExecutionException e = assertThrows(LightExecutionException.class, future::get);
            assertSame(boom, e.getCause());
            assertTrue(future.isReady());
        }
    }

    @Test
    void repeatedGetThrowsSameFailure() {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            RuntimeException boom = new RuntimeException("boom");
            LightFuture<Integer> future = pool.submit(() -> {
                throw boom;
            });
            LightExecutionException first =
                    assertThrows(LightExecutionException.class, future::get);
            LightExecutionException second =
                    assertThrows(LightExecutionException.class, future::get);
            assertSame(boom, first.getCause());
            assertSame(boom, second.getCause());
        }
    }

    @Test
    void supplierReturningNullFails() {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            LightFuture<Object> future = pool.submit(() -> null);
            assertThrows(LightExecutionException.class, future::get);
            assertTrue(future.isReady());
        }
    }

    @Test
    void poolSurvivesFailingTask() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            LightFuture<Integer> bad = pool.submit(() -> {
                throw new IllegalStateException("bad");
            });
            assertThrows(LightExecutionException.class, bad::get);
            assertEquals(5, pool.submit(() -> 5).get());
        }
    }

    // ---------- параллелизм ----------

    @Test
    void allThreadsRunTasksConcurrently() throws Exception {
        int n = 4;
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(n)) {
            CountDownLatch allStarted = new CountDownLatch(n);
            List<LightFuture<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int value = i;
                futures.add(pool.submit(() -> {
                    allStarted.countDown();
                    awaitLatch(allStarted);
                    return value;
                }));
            }
            for (int i = 0; i < n; i++) {
                assertEquals(i, futures.get(i).get());
            }
        }
    }

    @Test
    void manyTasks() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(4)) {
            List<LightFuture<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                int value = i;
                futures.add(pool.submit(() -> value * 2));
            }
            for (int i = 0; i < 1000; i++) {
                assertEquals(i * 2, futures.get(i).get());
            }
        }
    }

    @Test
    void submitFromManyThreads() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(3)) {
            AtomicInteger sum = new AtomicInteger();
            AtomicInteger failures = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                Thread thread = new Thread(() -> {
                    for (int i = 1; i <= 100; i++) {
                        int value = i;
                        try {
                            sum.addAndGet(pool.submit(() -> value).get());
                        } catch (LightExecutionException | InterruptedException e) {
                            failures.incrementAndGet();
                        }
                    }
                });
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
            assertEquals(0, failures.get());
            assertEquals(8 * 5050, sum.get());
        }
    }

    @Test
    void severalThreadsWaitOnOneFuture() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> future = pool.submit(() -> {
                awaitLatch(gate);
                return 7;
            });
            AtomicInteger sum = new AtomicInteger();
            AtomicInteger failures = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                Thread thread = new Thread(() -> {
                    try {
                        sum.addAndGet(future.get());
                    } catch (LightExecutionException | InterruptedException e) {
                        failures.incrementAndGet();
                    }
                });
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                awaitWaiting(thread);
            }
            gate.countDown();
            for (Thread thread : threads) {
                thread.join();
            }
            assertEquals(0, failures.get());
            assertEquals(35, sum.get());
        }
    }

    @Test
    void getBlocksUntilResultIsReady() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> future = pool.submit(() -> {
                awaitLatch(gate);
                return 1;
            });
            AtomicReference<Integer> got = new AtomicReference<>();
            Thread waiter = new Thread(() -> {
                try {
                    got.set(future.get());
                } catch (LightExecutionException | InterruptedException e) {
                    got.set(-1);
                }
            });
            waiter.start();
            awaitWaiting(waiter);
            assertTrue(waiter.isAlive());
            assertEquals(null, got.get());
            gate.countDown();
            waiter.join();
            assertEquals(1, got.get());
        }
    }

    @Test
    void interruptedWaiterGetsInterruptedException() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> future = pool.submit(() -> {
                awaitLatch(gate);
                return 1;
            });
            AtomicReference<Throwable> caught = new AtomicReference<>();
            Thread waiter = new Thread(() -> {
                try {
                    future.get();
                } catch (LightExecutionException | InterruptedException e) {
                    caught.set(e);
                }
            });
            waiter.start();
            awaitWaiting(waiter);
            waiter.interrupt();
            waiter.join();
            assertInstanceOf(InterruptedException.class, caught.get());
            gate.countDown();
            assertEquals(1, future.get());
        }
    }

    @Test
    void idleThreadsDoNotBlockShutdown() {
        ThreadPoolImpl pool = ThreadPoolImpl.create(8);
        pool.shutdown();
    }

    // ---------- thenApply ----------

    @Test
    void thenApplyBeforeSourceIsReady() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> x = pool.submit(() -> {
                awaitLatch(gate);
                return 10;
            });
            LightFuture<String> y = x.thenApply(v -> "v=" + v);
            assertFalse(y.isReady());
            gate.countDown();
            assertEquals("v=10", y.get());
        }
    }

    @Test
    void thenApplyAfterSourceIsReady() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            LightFuture<Integer> x = pool.submit(() -> 10);
            assertEquals(10, x.get());
            LightFuture<Integer> y = x.thenApply(v -> v + 1);
            assertEquals(11, y.get());
        }
    }

    @Test
    void severalThenApplyOnOneFuture() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> x = pool.submit(() -> {
                awaitLatch(gate);
                return 1;
            });
            List<LightFuture<Integer>> ys = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                int add = i;
                ys.add(x.thenApply(v -> v + add));
            }
            gate.countDown();
            for (int i = 0; i < 10; i++) {
                assertEquals(1 + i, ys.get(i).get());
            }
            LightFuture<Integer> late = x.thenApply(v -> v * 100);
            assertEquals(100, late.get());
        }
    }

    @Test
    void chainOfThenApply() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            LightFuture<Integer> f = pool.submit(() -> 0);
            for (int i = 0; i < 100; i++) {
                f = f.thenApply(v -> v + 1);
            }
            assertEquals(100, f.get());
        }
    }

    @Test
    void thenApplyChangesType() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(1)) {
            LightFuture<String> s = pool.submit(() -> "hello").thenApply(String::length)
                    .thenApply(n -> "len=" + n);
            assertEquals("len=5", s.get());
        }
    }

    @Test
    void sourceFailureFailsDependentWithoutCallingFunction() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            RuntimeException boom = new RuntimeException("boom");
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> x = pool.submit(() -> {
                awaitLatch(gate);
                throw boom;
            });
            AtomicInteger calls = new AtomicInteger();
            LightFuture<Integer> beforeFail = x.thenApply(v -> {
                calls.incrementAndGet();
                return v;
            });
            gate.countDown();
            LightExecutionException e1 = assertThrows(LightExecutionException.class,
                    beforeFail::get);
            assertSame(boom, e1.getCause());

            LightFuture<Integer> afterFail = x.thenApply(v -> {
                calls.incrementAndGet();
                return v;
            });
            LightExecutionException e2 = assertThrows(LightExecutionException.class,
                    afterFail::get);
            assertSame(boom, e2.getCause());
            assertEquals(0, calls.get());
        }
    }

    @Test
    void failureIsPropagatedAlongChain() {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            RuntimeException boom = new RuntimeException("boom");
            LightFuture<Integer> end = pool.<Integer>submit(() -> {
                throw boom;
            }).thenApply(v -> v + 1).thenApply(v -> v + 1);
            LightExecutionException e = assertThrows(LightExecutionException.class, end::get);
            assertSame(boom, e.getCause());
        }
    }

    @Test
    void functionExceptionFailsDependent() {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            IllegalArgumentException boom = new IllegalArgumentException("boom");
            LightFuture<Integer> y = pool.submit(() -> 1).thenApply(v -> {
                throw boom;
            });
            LightExecutionException e = assertThrows(LightExecutionException.class, y::get);
            assertSame(boom, e.getCause());
            assertTrue(y.isReady());
        }
    }

    @Test
    void dependentDoesNotOccupyThreadWhileSourceIsRunning() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(2)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> x = pool.submit(() -> {
                awaitLatch(gate);
                return 1;
            });
            List<LightFuture<Integer>> ys = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                ys.add(x.thenApply(v -> v + 1));
            }
            // Если бы зависимые задачи занимали потоки, свободного потока для z не нашлось бы.
            LightFuture<Integer> z = pool.submit(() -> 99);
            assertEquals(99, z.get());
            for (LightFuture<Integer> y : ys) {
                assertFalse(y.isReady());
            }
            gate.countDown();
            for (LightFuture<Integer> y : ys) {
                assertEquals(2, y.get());
            }
        }
    }

    @Test
    void thenApplyFromManyThreads() throws Exception {
        try (ThreadPoolImpl pool = ThreadPoolImpl.create(4)) {
            CountDownLatch gate = new CountDownLatch(1);
            LightFuture<Integer> x = pool.submit(() -> {
                awaitLatch(gate);
                return 1;
            });
            AtomicInteger sum = new AtomicInteger();
            AtomicInteger failures = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                Thread thread = new Thread(() -> {
                    for (int i = 0; i < 50; i++) {
                        try {
                            sum.addAndGet(x.thenApply(v -> v + 1).get());
                        } catch (LightExecutionException | InterruptedException e) {
                            failures.incrementAndGet();
                        }
                    }
                });
                threads.add(thread);
                thread.start();
            }
            gate.countDown();
            for (Thread thread : threads) {
                thread.join();
            }
            assertEquals(0, failures.get());
            assertEquals(8 * 50 * 2, sum.get());
        }
    }

    // ---------- shutdown ----------

    @Test
    void shutdownCancelsQueuedTasks() throws Exception {
        ThreadPoolImpl pool = ThreadPoolImpl.create(1);
        CountDownLatch started = new CountDownLatch(1);
        final LightFuture<Integer> running = pool.submit(() -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                return 0;
            }
            return 1;
        });
        started.await();
        AtomicInteger executed = new AtomicInteger();
        List<LightFuture<Integer>> queued = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            queued.add(pool.submit(() -> {
                executed.incrementAndGet();
                return 1;
            }));
        }
        pool.shutdown();
        assertEquals(0, running.get());
        for (LightFuture<Integer> future : queued) {
            assertTrue(future.isReady());
            assertThrows(LightExecutionException.class, future::get);
        }
        assertEquals(0, executed.get());
    }

    @Test
    void shutdownWaitsForThreadsToFinish() throws Exception {
        ThreadPoolImpl pool = ThreadPoolImpl.create(2);
        CountDownLatch started = new CountDownLatch(2);
        AtomicInteger finished = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                started.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    finished.incrementAndGet();
                }
                return 1;
            });
        }
        started.await();
        pool.shutdown();
        assertEquals(2, finished.get());
    }

    @Test
    void submitAfterShutdownFails() {
        ThreadPoolImpl pool = ThreadPoolImpl.create(2);
        pool.shutdown();
        LightFuture<Integer> future = pool.submit(() -> 1);
        assertTrue(future.isReady());
        assertThrows(LightExecutionException.class, future::get);
    }

    @Test
    void shutdownTwiceIsSafe() {
        ThreadPoolImpl pool = ThreadPoolImpl.create(2);
        pool.shutdown();
        pool.shutdown();
        pool.close();
    }

    @Test
    void concurrentShutdownCalls() throws Exception {
        ThreadPoolImpl pool = ThreadPoolImpl.create(4);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread thread = new Thread(pool::shutdown);
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
    }

    @Test
    void thenApplyOnCancelledSourceFails() throws Exception {
        ThreadPoolImpl pool = ThreadPoolImpl.create(1);
        CountDownLatch started = new CountDownLatch(1);
        pool.submit(() -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                return 0;
            }
            return 1;
        });
        started.await();
        LightFuture<Integer> x = pool.submit(() -> 1);
        LightFuture<Integer> y = x.thenApply(v -> v + 1);
        pool.shutdown();
        assertThrows(LightExecutionException.class, x::get);
        assertThrows(LightExecutionException.class, y::get);
        LightFuture<Integer> late = x.thenApply(v -> v + 1);
        assertThrows(LightExecutionException.class, late::get);
    }

    @Test
    void thenApplyAfterShutdownFails() throws Exception {
        ThreadPoolImpl pool = ThreadPoolImpl.create(1);
        LightFuture<Integer> x = pool.submit(() -> 1);
        assertEquals(1, x.get());
        pool.shutdown();
        LightFuture<Integer> y = x.thenApply(v -> v + 1);
        assertThrows(LightExecutionException.class, y::get);
    }

    @Test
    void shutdownFromWorkerThreadDoesNotHang() throws Exception {
        ThreadPoolImpl pool = ThreadPoolImpl.create(2);
        LightFuture<Integer> future = pool.submit(() -> {
            pool.shutdown();
            return 1;
        });
        assertEquals(1, future.get());
        pool.shutdown();
        assertNotNull(future);
    }
}