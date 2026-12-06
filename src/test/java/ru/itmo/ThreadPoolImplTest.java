package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class ThreadPoolImplTest {
    @Test
    void executesTasksAndAppliesChainedFunctions() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> 5);
            LightFuture<String> chained = future.thenApply(value -> "value=" + (value * 2));

            assertEquals("value=10", chained.get());
            assertTrue(future.isReady());
            assertTrue(chained.isReady());
        }
    }

    @Test
    void failedTaskAndItsDependentPreserveOriginalCause() throws Exception {
        RuntimeException cause = new RuntimeException("failure");
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> failed = pool.submit(() -> {
                throw cause;
            });
            LightFuture<Integer> dependent = failed.thenApply(value -> value + 1);

            LightExecutionException taskException =
                    assertThrows(LightExecutionException.class, failed::get);
            LightExecutionException dependentException =
                    assertThrows(LightExecutionException.class, dependent::get);
            assertEquals(cause, taskException.getCause());
            assertEquals(cause, dependentException.getCause());
        }
    }

    @Test
    void getPropagatesInterruptionOfWaitingThread() throws Exception {
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch waiterStarted = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Integer> future = pool.submit(() -> {
                taskStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException exception) {
                    throw new IllegalStateException(exception);
                }
                return 1;
            });
            assertTrue(taskStarted.await(5, TimeUnit.SECONDS));
            Thread waiter = new Thread(() -> {
                waiterStarted.countDown();
                try {
                    future.get();
                } catch (InterruptedException exception) {
                    interrupted.set(true);
                } catch (LightExecutionException exception) {
                    throw new AssertionError(exception);
                }
            });
            waiter.start();

            assertTrue(waiterStarted.await(5, TimeUnit.SECONDS));
            waiter.interrupt();
            waiter.join(5000);

            assertFalse(waiter.isAlive());
            assertTrue(interrupted.get());
        }
    }

    @Test
    void shutdownFailsTasksThatHaveNotStarted() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean queuedTaskRan = new AtomicBoolean();
        ThreadPool pool = new ThreadPoolImpl(1);
        pool.submit(() -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException exception) {
                throw new IllegalStateException(exception);
            }
            return 1;
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        LightFuture<Integer> queued = pool.submit(() -> {
            queuedTaskRan.set(true);
            return 2;
        });

        pool.shutdown();

        assertFalse(queuedTaskRan.get());
        assertNotNull(assertThrows(LightExecutionException.class, queued::get).getCause());
    }
}
