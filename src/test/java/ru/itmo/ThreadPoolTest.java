package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

public class ThreadPoolTest {

    @Test
    public void testSubmitAndGet() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> future = pool.submit(() -> 42);
            assertEquals(42, future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    public void testIsReady() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            CountDownLatch latch = new CountDownLatch(1);
            LightFuture<Integer> future = pool.submit(() -> {
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 42;
            });

            assertFalse(future.isReady());
            latch.countDown();
            assertEquals(42, future.get());
            assertTrue(future.isReady());
        }
    }

    @Test
    public void testExceptionHandling() {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                throw new RuntimeException("Test error");
            });

            LightExecutionException ex = assertThrows(LightExecutionException.class, future::get);
            assertInstanceOf(RuntimeException.class, ex.getCause());
            assertEquals("Test error", ex.getCause().getMessage());
        }
    }

    @Test
    public void testThenApply() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> step1 = pool.submit(() -> 5);
            LightFuture<Integer> step2 = step1.thenApply(x -> x * 2);
            LightFuture<Integer> step3 = step2.thenApply(x -> x + 1);
            assertEquals(11, step3.get());
        }
    }

    @Test
    public void testThenApplyOnFailedFuture() {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> parent = pool.submit(() -> {
                throw new RuntimeException("Original error");
            });
            LightFuture<Integer> future = parent.thenApply(x -> x * 2);
            LightExecutionException ex = assertThrows(LightExecutionException.class, future::get);
            assertInstanceOf(RuntimeException.class, ex.getCause());
            assertEquals("Original error", ex.getCause().getMessage());
        }
    }

    @Test
    public void testMultipleThenApply() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            LightFuture<Integer> base = pool.submit(() -> 10);
            LightFuture<Integer> branch1 = base.thenApply(x -> x + 1);
            LightFuture<Integer> branch2 = base.thenApply(x -> x * 10);
            assertEquals(11, branch1.get());
            assertEquals(100, branch2.get());
        }
    }

    @Test
    public void testGetNumberOfThreads() {
        try (ThreadPool pool = new ThreadPoolImpl(4)) {
            assertEquals(4, pool.getNumberOfThreads());
        }
    }

    @Test
    public void testGetBlocksUntilReady() {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 99;
            });
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                assertEquals(99, future.get());
            });
        }
    }

    @Test
    public void testThenApplyDoesNotBlockPool() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            CountDownLatch latch = new CountDownLatch(1);
            LightFuture<Integer> parent = pool.submit(() -> {
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            });
            LightFuture<Integer> next = parent.thenApply(x -> x + 1);
            latch.countDown();
            assertEquals(2, next.get());
        }
    }
}