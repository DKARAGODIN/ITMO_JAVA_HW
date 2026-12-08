package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import ru.itmo.util.InvocationCountingSupplier;

public abstract class AbstractLazyValueTest {
    protected static final ExecutorService threadPool = Executors.newWorkStealingPool();
    protected static final int WORKERS_COUNT = 16;
    protected static final int ITERATIONS_COUNT = 100;
    protected static final int TIMEOUT_SECONDS = 5;

    protected <T> void doTest(InvocationCountingSupplier<T> supplier, Object expected)
            throws Exception {
        for (int i = 0; i < ITERATIONS_COUNT; i++) {
            InvocationCountingSupplier<T> copiedSupplier = supplier.copy();
            LazyValue<T> lazyValue = new LazyValue<>(copiedSupplier);
            stressTest(lazyValue::get, lazyValue::isReady, copiedSupplier, expected);
        }
    }

    /**
     * Проверяет вычисление из нескольких потоков.
     *
     * @param get запрашивает значение у тестируемого объекта
     * @param isReady проверяет, вычислено ли значение
     * @param supplier вычисление, которое должно быть вызвано ровно один раз
     */
    protected void stressTest(
            Callable<?> get,
            BooleanSupplier isReady,
            InvocationCountingSupplier<?> supplier,
            Object expectedResult)
            throws ExecutionException, InterruptedException {
        assertEquals(0, supplier.getInvocationsCount());
        assertFalse(isReady.getAsBoolean());

        Object firstResult = getResult(get);

        assertEquals(1, supplier.getInvocationsCount());
        assertTrue(isReady.getAsBoolean());

        Future<?>[] futures = new Future<?>[WORKERS_COUNT];

        for (int i = 0; i < WORKERS_COUNT; i++) {
            futures[i] = threadPool.submit(() -> {
                assertSame(firstResult, getResult(get));
                assertEquals(1, supplier.getInvocationsCount());
                assertTrue(isReady.getAsBoolean());
            });
        }

        assertSame(expectedResult, firstResult);

        for (Future<?> future : futures) {
            future.get();
        }
    }

    protected <T> void doTestWithRecursiveSupplier(
            Object expectedResult, InvocationCountingSupplier<T> onRecursion)
            throws Exception {
        @SuppressWarnings("unchecked")
        LazyValue<T>[] referenceToLazyValue = (LazyValue<T>[]) new LazyValue<?>[1];
        Object[] referenceToResult = new Object[1];

        Supplier<T> recursiveSupplier = () -> {
            try {
                referenceToResult[0] = referenceToLazyValue[0].get();
            } catch (Throwable e) {
                referenceToResult[0] = e;
            }
            // Even though we return null, it should never be cached and observed
            return null;
        };

        LazyValue<T> lazyValue = new LazyValue<>(recursiveSupplier, onRecursion);
        referenceToLazyValue[0] = lazyValue;

        stressTest(lazyValue::get, lazyValue::isReady, onRecursion, expectedResult);

        // All outer calls to lazyValue.get returned expectedResult. We still have to check that
        // the inner call (the one that led to recursion) returned the same value.
        assertSame(expectedResult, referenceToResult[0]);
    }

    /**
     * Запускает задачи одновременно, каждую в своём потоке.
     *
     * @return результаты задач или брошенные ими исключения, в порядке задач
     */
    protected List<Object> runConcurrently(List<Callable<?>> tasks)
            throws InterruptedException, ExecutionException, TimeoutException {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<?> task : tasks) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return getResult(task);
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    protected Object getResult(Callable<?> get) {
        try {
            return get.call();
        } catch (Throwable e) {
            return e;
        }
    }
}
