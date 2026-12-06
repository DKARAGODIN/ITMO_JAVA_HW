package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class ThreadPoolImplSimpleTest {
    @Test
    void returnsTheResultOfATask() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> 2 + 3);
            assertEquals(5, future.get());
        }
    }

    @Test
    void runsMultipleSubmittedTasks() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(2)) {
            LightFuture<String> first = pool.submit(() -> "first");
            LightFuture<String> second = pool.submit(() -> "second");
            assertEquals("first", first.get());
            assertEquals("second", second.get());
        }
    }

    @Test
    void appliesAFunctionToTheResult() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> result = pool.submit(() -> 3).thenApply(value -> value * 2);
            assertEquals(6, result.get());
        }
    }

    @Test
    void runsALongerChainOnOneWorker() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<String> result = pool.submit(() -> 2)
                    .thenApply(value -> value + 3)
                    .thenApply(value -> value * 4)
                    .thenApply(value -> value - 1)
                    .thenApply(value -> "result: " + value);
            assertEquals("result: 19", result.get());
        }
    }

    @Test
    void shutdownInterruptsASleepingTask() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        LightFuture<Integer> future;
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            future = pool.submit(() -> {
                started.countDown();
                try {
                    Thread.sleep(Duration.ofSeconds(3));
                    return 1;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            });
            started.await();
        }
        LightExecutionException failure = assertThrows(LightExecutionException.class, future::get);
        var supplierFailure = assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertInstanceOf(InterruptedException.class, supplierFailure.getCause());
    }
}
