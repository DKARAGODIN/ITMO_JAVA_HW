package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ThenApplyTest {

    private static final long WAIT_SECONDS = 10;

    private static void await(final CountDownLatch latch) {
        try {
            latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    @Test
    void thenApplyTransformsResult() throws Exception {
        final ThreadPool pool = new ThreadPoolImpl(2);
        try {
            final LightFuture<Integer> source = pool.submit(() -> 21);
            final LightFuture<Integer> dependent = source.thenApply(value -> value * 2);
            assertEquals(42, dependent.get());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void chainOfThenApplyCalls() throws Exception {
        final ThreadPool pool = new ThreadPoolImpl(2);
        try {
            final LightFuture<Integer> source = pool.submit(() -> 1);
            final LightFuture<Integer> first = source.thenApply(value -> value + 1);
            final LightFuture<Integer> second = first.thenApply(value -> value * 10);
            final LightFuture<String> third = second.thenApply(value -> "result=" + value);
            assertEquals("result=20", third.get());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void thenApplyDoesNotOccupyPoolThreadWhileSourceIsBlocked() throws Exception {
        final ThreadPool pool = new ThreadPoolImpl(2);
        final CountDownLatch blockLatch = new CountDownLatch(1);
        try {
            final LightFuture<Integer> blocked = pool.submit(() -> {
                await(blockLatch);
                return 1;
            });
            final LightFuture<Integer> dependent = blocked.thenApply(value -> value + 1);

            final LightFuture<Integer> independent = pool.submit(() -> 100);
            assertEquals(100, independent.get());

            assertFalse(dependent.isReady());

            blockLatch.countDown();
            assertEquals(2, dependent.get());
        } finally {
            blockLatch.countDown();
            pool.shutdown();
        }
    }

    @Test
    void sourceFailurePropagatesWithoutInvokingFunction() throws Exception {
        final ThreadPool pool = new ThreadPoolImpl(2);
        try {
            final AtomicBoolean functionCalled = new AtomicBoolean(false);
            final LightFuture<Integer> source = pool.submit(() -> {
                throw new RuntimeException("source failure");
            });
            final LightFuture<Integer> dependent = source.thenApply(value -> {
                functionCalled.set(true);
                return value + 1;
            });

            assertThrows(LightExecutionException.class, dependent::get);
            assertFalse(functionCalled.get());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void functionFailureCausesDependentGetToThrow() throws Exception {
        final ThreadPool pool = new ThreadPoolImpl(2);
        try {
            final LightFuture<Integer> source = pool.submit(() -> 10);
            final LightFuture<Integer> dependent = source.thenApply(value -> {
                throw new RuntimeException("transform failure");
            });

            assertThrows(LightExecutionException.class, dependent::get);
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void thenApplyCalledTwiceOnCompletedFuture() throws Exception {
        final ThreadPool pool = new ThreadPoolImpl(2);
        try {
            final LightFuture<Integer> source = pool.submit(() -> 5);
            assertEquals(5, source.get());
            assertTrue(source.isReady());

            final LightFuture<Integer> first = source.thenApply(value -> value + 1);
            final LightFuture<Integer> second = source.thenApply(value -> value * 3);

            assertEquals(6, first.get());
            assertEquals(15, second.get());
        } finally {
            pool.shutdown();
        }
    }
}
