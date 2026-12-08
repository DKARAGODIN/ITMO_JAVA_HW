package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import ru.itmo.util.CountingSupplier;
import ru.itmo.util.InvocationCountingSupplier;

public class LazyValueTests extends AbstractLazyValueTest {
    @Test
    public void testTrivialGet() throws Exception {
        doTest(new CountingSupplier<>(() -> 42), 42);
    }

    @Test
    public void testNullReturn() throws Exception {
        doTest(new CountingSupplier<>(() -> null), null);
    }

    @Test
    public void testThrowingSupplier() throws Exception {
        RuntimeException fail = new RuntimeException("Fail");
        InvocationCountingSupplier<Object> supplier = new CountingSupplier<>(() -> {
            throw fail;
        });
        LazyValue<Object> lazyValue = new LazyValue<>(supplier);
        stressTest(lazyValue::get, lazyValue::isReady, supplier, fail);
    }

    @Test
    public void testRecursionWithoutHandler() {
        @SuppressWarnings("unchecked")
        LazyValue<Object>[] referenceToLazyValue = (LazyValue<Object>[]) new LazyValue<?>[1];
        Object[] innerResult = new Object[1];
        CountingSupplier<Object> recursiveSupplier = new CountingSupplier<>(() -> {
            innerResult[0] = getResult(referenceToLazyValue[0]::get);
            // Even though we return null, it should never be cached and observed
            return null;
        });
        LazyValue<Object> lazyValue = new LazyValue<>(recursiveSupplier);
        referenceToLazyValue[0] = lazyValue;

        assertThrows(RecursiveComputationException.class, lazyValue::get);
        assertInstanceOf(RecursiveComputationException.class, innerResult[0]);
        assertTrue(lazyValue.isReady());
        // The outcome is cached like any other result: no recomputation on the next call
        assertThrows(RecursiveComputationException.class, lazyValue::get);
        assertEquals(1, recursiveSupplier.getInvocationsCount());
    }

    @Test
    public void testRecursionWithHandler() throws Exception {
        doTestWithRecursiveSupplier(42, new CountingSupplier<>(() -> 42));
    }

    @Test
    public void testRecursionWithNullReturningHandler() throws Exception {
        doTestWithRecursiveSupplier(null, new CountingSupplier<>(() -> null));
    }

    @Test
    public void testRecursionWithThrowingHandler() throws Exception {
        RuntimeException runtimeException = new RuntimeException();
        doTestWithRecursiveSupplier(runtimeException, new CountingSupplier<>(() -> {
            throw runtimeException;
        }));
    }

    @Test
    public void testConcurrentFirstGet() throws Exception {
        for (int i = 0; i < ITERATIONS_COUNT; i++) {
            CountingSupplier<Object> supplier = new CountingSupplier<>(() -> {
                // Widens the window for a race between threads
                LockSupport.parkNanos(100_000);
                return new Object();
            });
            LazyValue<Object> lazyValue = new LazyValue<>(supplier);

            List<Object> results =
                    runConcurrently(Collections.nCopies(WORKERS_COUNT, lazyValue::get));

            assertEquals(1, supplier.getInvocationsCount());
            assertFalse(results.get(0) instanceof Throwable, () -> "get threw " + results.get(0));
            for (Object result : results) {
                assertSame(results.get(0), result);
            }
        }
    }
}
