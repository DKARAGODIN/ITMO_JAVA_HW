package ru.itmo;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.CompilerControl;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
@State(Scope.Benchmark)
@SuppressWarnings("InfiniteRecursion")
public class ExceptionBenchmark {
    private static final int ERROR_CODE = -1;
    private static final String MESSAGE = "failure";
    private final BenchmarkException cachedException = new BenchmarkException();
    private final BenchmarkException cachedStacklessException = new BenchmarkException(false);

    @Param({"0", "1", "10", "100", "1000"})
    public int depth;

    @Benchmark
    public int errorCode() {
        return failWithErrorCode(depth);
    }

    @Benchmark
    public int newException() {
        try {
            return failWithNewException(depth);
        } catch (BenchmarkException expected) {
            return ERROR_CODE;
        }
    }

    @Benchmark
    public int newStacklessException() {
        try {
            return failWithNewStacklessException(depth);
        } catch (BenchmarkException expected) {
            return ERROR_CODE;
        }
    }

    @Benchmark
    public int cachedException() {
        try {
            return failWithCachedException(depth);
        } catch (BenchmarkException expected) {
            return ERROR_CODE;
        }
    }

    @Benchmark
    public int cachedStacklessException() {
        try {
            return failWithCachedStacklessException(depth);
        } catch (BenchmarkException expected) {
            return ERROR_CODE;
        }
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private int failWithErrorCode(int remainingDepth) {
        if (remainingDepth == 0) {
            return ERROR_CODE;
        }
        return failWithErrorCode(remainingDepth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private int failWithNewException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw new BenchmarkException();
        }
        return failWithNewException(remainingDepth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private int failWithNewStacklessException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw new BenchmarkException(false);
        }
        return failWithNewStacklessException(remainingDepth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private int failWithCachedException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw cachedException;
        }
        return failWithCachedException(remainingDepth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private int failWithCachedStacklessException(int remainingDepth) {
        if (remainingDepth == 0) {
            throw cachedStacklessException;
        }
        return failWithCachedStacklessException(remainingDepth - 1);
    }

    private static final class BenchmarkException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private BenchmarkException() {
            super(MESSAGE);
        }

        private BenchmarkException(boolean writableStackTrace) {
            super(MESSAGE, null, false, writableStackTrace);
        }
    }
}
