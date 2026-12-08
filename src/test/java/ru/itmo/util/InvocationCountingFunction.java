package ru.itmo.util;

import java.util.function.Function;

public interface InvocationCountingFunction<T, R> extends Function<T, R> {
    int getInvocationsCountAt(T argument);

    InvocationCountingFunction<T, R> copy();

    default InvocationCountingSupplier<R> at(T point) {
        InvocationCountingFunction<T, R> function = this;
        return new InvocationCountingSupplier<>() {
            @Override
            public int getInvocationsCount() {
                return function.getInvocationsCountAt(point);
            }

            @Override
            public InvocationCountingSupplier<R> copy() {
                return function.at(point);
            }

            @Override
            public R get() {
                return function.apply(point);
            }
        };
    }
}
