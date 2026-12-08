package ru.itmo.util;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public class CountingFunction<T, R> implements InvocationCountingFunction<T, R> {
    public static final RuntimeException EXCEPTION = new RuntimeException();

    private final Map<T, Integer> invocations = new ConcurrentHashMap<>();
    private final Function<T, R> function;

    public CountingFunction(Function<T, R> function) {
        this.function = function;
    }

    public static CountingFunction<Integer, Integer> trivialInversion() {
        return new CountingFunction<>(argument -> -argument);
    }

    public static CountingFunction<Integer, Integer> inversionNullAtZero() {
        return new CountingFunction<>(argument -> argument == 0 ? null : -argument);
    }

    public static CountingFunction<Integer, Integer> inversionThrowAtZero() {
        return new CountingFunction<>(argument -> {
            if (argument == 0) {
                throw EXCEPTION;
            }
            return -argument;
        });
    }

    @Override
    public int getInvocationsCountAt(T argument) {
        return invocations.getOrDefault(argument, 0);
    }

    @Override
    public R apply(T argument) {
        invocations.merge(argument, 1, Integer::sum);
        return function.apply(argument);
    }

    @Override
    public InvocationCountingFunction<T, R> copy() {
        return new CountingFunction<>(function);
    }
}
