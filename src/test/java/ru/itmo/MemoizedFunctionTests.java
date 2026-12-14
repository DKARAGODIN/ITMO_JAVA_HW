package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import ru.itmo.util.CountingFunction;

public class MemoizedFunctionTests extends AbstractMemoizedFunctionTest {
    private static final int PARALLEL_WAIT_SECONDS = 2;

    @Test
    public void testTrivialGet() throws Exception {
        doTest(
                CountingFunction.trivialInversion(),
                Arrays.asList(42, 0, -123),
                Arrays.asList(-42, 0, 123));
    }

    @Test
    public void testNullReturn() throws Exception {
        doTest(
                CountingFunction.inversionNullAtZero(),
                Arrays.asList(42, 0, -123),
                Arrays.asList(-42, null, 123));
    }

    @Test
    public void testThrow() throws Exception {
        doTest(
                CountingFunction.inversionThrowAtZero(),
                Arrays.asList(42, 0, -123),
                Arrays.asList(-42, CountingFunction.EXCEPTION, 123));
    }

    @Test
    public void testRecursionWithoutHandler() {
        @SuppressWarnings("unchecked")
        MemoizedFunction<Integer, Integer>[] referenceToMemoizedFunction =
                (MemoizedFunction<Integer, Integer>[]) new MemoizedFunction<?, ?>[1];
        Object[] innerResult = new Object[1];

        CountingFunction<Integer, Integer> recursiveFunction = new CountingFunction<>(argument -> {
            innerResult[0] = getResult(() -> referenceToMemoizedFunction[0].apply(argument));
            // Even though we return null, it should never be cached and observed
            return null;
        });

        MemoizedFunction<Integer, Integer> memoizedFunction =
                new MemoizedFunction<>(recursiveFunction);
        referenceToMemoizedFunction[0] = memoizedFunction;

        assertThrows(RecursiveComputationException.class, () -> memoizedFunction.apply(42));
        assertInstanceOf(RecursiveComputationException.class, innerResult[0]);
        assertTrue(memoizedFunction.isComputedAt(42));
        // The outcome is cached like any other result: no recomputation on the next call
        assertThrows(RecursiveComputationException.class, () -> memoizedFunction.apply(42));
        assertEquals(1, recursiveFunction.getInvocationsCountAt(42));
    }

    @Test
    public void testCallsAtOtherPointsWithoutHandler() throws Exception {
        testFibonacci(false);
    }

    @Test
    public void testCallsAtOtherPointsWithHandler() throws Exception {
        testFibonacci(true);
    }

    /**
     * Вычисление в точке n вызывает функцию в точках n - 1 и n - 2. Это не рекурсия в смысле
     * задания 3, поэтому {@code onRecursion} не должен вызываться ни разу.
     */
    private void testFibonacci(boolean withHandler) throws Exception {
        @SuppressWarnings("unchecked")
        MemoizedFunction<Integer, Long>[] referenceToMemoizedFunction =
                (MemoizedFunction<Integer, Long>[]) new MemoizedFunction<?, ?>[1];

        CountingFunction<Integer, Long> onRecursion = new CountingFunction<>(argument -> -1L);
        CountingFunction<Integer, Long> fibonacci = new CountingFunction<>(n -> {
            if (n < 2) {
                return (long) n;
            }
            try {
                return referenceToMemoizedFunction[0].apply(n - 1)
                        + referenceToMemoizedFunction[0].apply(n - 2);
            } catch (RecursiveComputationException | InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });

        MemoizedFunction<Integer, Long> memoizedFunction = withHandler
                ? new MemoizedFunction<>(fibonacci, onRecursion)
                : new MemoizedFunction<>(fibonacci);
        referenceToMemoizedFunction[0] = memoizedFunction;

        int n = 30;
        assertEquals(832_040L, memoizedFunction.apply(n));
        for (int point = 0; point <= n; point++) {
            assertEquals(1, fibonacci.getInvocationsCountAt(point));
            assertEquals(0, onRecursion.getInvocationsCountAt(point));
        }
    }

    @Test
    public void testRecursionWithHandler() throws Exception {
        doTestWithRecursiveFunction(
                CountingFunction.trivialInversion(),
                Arrays.asList(-42, 0, 42),
                Arrays.asList(42, 0, -42));
    }

    @Test
    public void testRecursionWithNullReturningHandler() throws Exception {
        doTestWithRecursiveFunction(
                CountingFunction.inversionNullAtZero(),
                Arrays.asList(-42, 0, 123),
                Arrays.asList(42, null, -123));
    }

    @Test
    public void testRecursionWithThrowingHandler() throws Exception {
        doTestWithRecursiveFunction(
                CountingFunction.inversionThrowAtZero(),
                Arrays.asList(-42, 0, 99),
                Arrays.asList(42, CountingFunction.EXCEPTION, -99));
    }

    @Test
    public void testConcurrentFirstApply() throws Exception {
        int pointsCount = 4;
        for (int i = 0; i < ITERATIONS_COUNT; i++) {
            CountingFunction<Integer, Object> function = new CountingFunction<>(argument -> {
                // Widens the window for a race between threads
                LockSupport.parkNanos(100_000);
                return new Object();
            });
            MemoizedFunction<Integer, Object> memoizedFunction = new MemoizedFunction<>(function);

            List<Callable<?>> tasks = new ArrayList<>();
            for (int j = 0; j < WORKERS_COUNT; j++) {
                int point = j % pointsCount;
                tasks.add(() -> memoizedFunction.apply(point));
            }
            List<Object> results = runConcurrently(tasks);

            for (int point = 0; point < pointsCount; point++) {
                assertEquals(1, function.getInvocationsCountAt(point));
                Object first = results.get(point);
                assertFalse(first instanceof Throwable, () -> "apply threw " + first);
                for (int j = point; j < WORKERS_COUNT; j += pointsCount) {
                    assertSame(first, results.get(j));
                }
                for (int other = 0; other < point; other++) {
                    assertNotSame(results.get(other), first);
                }
            }
        }
    }

    @Test
    public void testParallelComputationAtDifferentPoints() throws Exception {
        // Each computation waits until the other one starts, so both succeed only in parallel.
        // The wait is shorter than TIMEOUT_SECONDS, so a sequential solution gets [false, true].
        CountDownLatch bothStarted = new CountDownLatch(2);
        MemoizedFunction<Integer, Boolean> memoizedFunction = new MemoizedFunction<>(argument -> {
            bothStarted.countDown();
            try {
                return bothStarted.await(PARALLEL_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });

        List<Object> results = runConcurrently(List.of(
                () -> memoizedFunction.apply(1),
                () -> memoizedFunction.apply(2)));

        assertEquals(List.of(true, true), results);
    }
}