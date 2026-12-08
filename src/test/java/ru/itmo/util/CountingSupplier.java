package ru.itmo.util;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class CountingSupplier<T> implements InvocationCountingSupplier<T> {
    private final AtomicInteger invocations = new AtomicInteger();
    private final Supplier<T> supplier;

    public CountingSupplier(Supplier<T> supplier) {
        this.supplier = supplier;
    }

    @Override
    public T get() {
        invocations.incrementAndGet();
        return supplier.get();
    }

    @Override
    public int getInvocationsCount() {
        return invocations.get();
    }

    @Override
    public InvocationCountingSupplier<T> copy() {
        return new CountingSupplier<>(supplier);
    }
}
