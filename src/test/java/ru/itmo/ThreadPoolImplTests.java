package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(8)
class ThreadPoolImplTests {
    @Test
    void constructsAndSumsABinaryTreeUsingNestedSubmissions() throws Exception {
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            LightFuture<Node> root = buildTree(pool, 1);
            assertEquals(28, sum(root));
        }
    }

    @Test
    void shutdownInterruptsCollatzCycleSearch() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        LightFuture<BigInteger> search;
        try (ThreadPool pool = new ThreadPoolImpl(1)) {
            search = pool.submit(() -> {
                started.countDown();
                return findCollatzCycle();
            });
            started.await();
            Thread.sleep(Duration.ofSeconds(2));
        }
        LightExecutionException failure = assertThrows(LightExecutionException.class, search::get);
        var supplierFailure = assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertInstanceOf(InterruptedException.class, supplierFailure.getCause());
    }

    private static LightFuture<Node> buildTree(ThreadPool pool, int value) {
        return pool.submit(() -> {
            if (value >= 4) {
                return new Node(value, null, null);
            }
            return new Node(value, buildTree(pool, 2 * value), buildTree(pool, 2 * value + 1));
        });
    }

    private static int sum(@Nullable LightFuture<Node> future)
            throws LightExecutionException, InterruptedException {
        if (future == null) {
            return 0;
        }
        Node node = future.get();
        return node.value() + sum(node.left()) + sum(node.right());
    }

    private static BigInteger findCollatzCycle() {
        for (BigInteger start = BigInteger.TWO; ; start = start.add(BigInteger.ONE)) {
            BigInteger slow = start;
            BigInteger fast = start;
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException(new InterruptedException());
                }
                slow = collatzStep(slow);
                fast = collatzStep(fast);
                if (BigInteger.ONE.equals(fast)) {
                    break;
                }
                fast = collatzStep(fast);
                if (BigInteger.ONE.equals(fast)) {
                    break;
                }
                if (slow.equals(fast)) {
                    return start;
                }
            }
        }
    }

    private static BigInteger collatzStep(BigInteger value) {
        if (!value.testBit(0)) {
            return value.shiftRight(1);
        }
        return value.shiftLeft(1).add(value).add(BigInteger.ONE);
    }

    private record Node(int value, LightFuture<Node> left, LightFuture<Node> right) {
    }
}
