package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.function.Function;
import ru.itmo.util.InvocationCountingFunction;

public abstract class AbstractMemoizedFunctionTest extends AbstractLazyValueTest {
    protected <T, R> void doTest(
            InvocationCountingFunction<T, R> basicFunction,
            List<T> points,
            List<Object> expectedResults)
            throws Exception {
        for (int i = 0; i < ITERATIONS_COUNT; i++) {
            InvocationCountingFunction<T, R> function = basicFunction.copy();
            MemoizedFunction<T, R> memoizedFunction = new MemoizedFunction<>(function);
            for (int j = 0; j < points.size(); j++) {
                T point = points.get(j);
                stressTest(
                        () -> memoizedFunction.apply(point),
                        () -> memoizedFunction.isComputedAt(point),
                        function.at(point),
                        expectedResults.get(j));
            }
        }
    }

    protected <T, R> void doTestWithRecursiveFunction(
            InvocationCountingFunction<T, R> onRecursion,
            List<T> points,
            List<Object> expectedResults)
            throws Exception {
        @SuppressWarnings("unchecked")
        MemoizedFunction<T, R>[] referenceToMemoizedFunction =
                (MemoizedFunction<T, R>[]) new MemoizedFunction<?, ?>[1];
        Object[] referenceToResult = new Object[1];

        Function<T, R> recursiveFunction = argument -> {
            try {
                referenceToResult[0] = referenceToMemoizedFunction[0].apply(argument);
            } catch (Throwable e) {
                referenceToResult[0] = e;
            }
            // Even though we return null, it should never be cached and observed
            return null;
        };

        MemoizedFunction<T, R> memoizedFunction =
                new MemoizedFunction<>(recursiveFunction, onRecursion);
        referenceToMemoizedFunction[0] = memoizedFunction;

        for (int i = 0; i < points.size(); i++) {
            T point = points.get(i);
            stressTest(
                    () -> memoizedFunction.apply(point),
                    () -> memoizedFunction.isComputedAt(point),
                    onRecursion.at(point),
                    expectedResults.get(i));
            // The inner call (the one that led to recursion) must return the same value
            assertSame(expectedResults.get(i), referenceToResult[0]);
        }
    }
}
