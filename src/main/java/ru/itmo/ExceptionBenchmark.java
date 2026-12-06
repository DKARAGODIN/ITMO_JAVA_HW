package ru.itmo;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Benchmark)
public class ExceptionBenchmark {
    @Param({"0", "1", "8", "64"})
    public int depth;

    private final IllegalStateException reusedException = new IllegalStateException("error");
    private final NoStackTraceException reusedNoStackException = new NoStackTraceException("error");

    @Benchmark
    public int errorCode() {
        return errorCode(depth);
    }

    private int errorCode(int remainingDepth) {
        if (remainingDepth == 0) {
            return -1;
        }
        return errorCode(remainingDepth - 1);
    }

    @Benchmark
    public int newException() {
        try {
            throwNewException(depth);
            return 0;
        } catch (IllegalStateException expected) {
            return -1;
        }
    }

    // Recursion depth is bounded by the benchmark parameter
    @SuppressWarnings("InfiniteRecursion")
    private void throwNewException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw new IllegalStateException("error");
        }
        throwNewException(remainingDepth - 1);
    }

    @Benchmark
    public int newNoStackException() {
        try {
            throwNewNoStackException(depth);
            return 0;
        } catch (NoStackTraceException expected) {
            return -1;
        }
    }

    @SuppressWarnings("InfiniteRecursion")
    private void throwNewNoStackException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw new NoStackTraceException("error");
        }
        throwNewNoStackException(remainingDepth - 1);
    }

    @Benchmark
    public int reusedException() {
        try {
            throwReusedException(depth);
            return 0;
        } catch (IllegalStateException expected) {
            return -1;
        }
    }

    @SuppressWarnings("InfiniteRecursion")
    private void throwReusedException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw reusedException;
        }
        throwReusedException(remainingDepth - 1);
    }

    @Benchmark
    public int reusedNoStackException() {
        try {
            throwReusedNoStackException(depth);
            return 0;
        } catch (NoStackTraceException expected) {
            return -1;
        }
    }

    @SuppressWarnings("InfiniteRecursion")
    private void throwReusedNoStackException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw reusedNoStackException;
        }
        throwReusedNoStackException(remainingDepth - 1);
    }

    private static final class NoStackTraceException extends RuntimeException {
        private NoStackTraceException(String message) {
            super(message, null, false, false);
        }
    }
}