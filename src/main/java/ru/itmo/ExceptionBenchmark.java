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
import org.openjdk.jmh.infra.Blackhole;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class ExceptionBenchmark {

    @Param({"1", "10", "50", "100"})
    private int stackDepth;

    private boolean shouldFail = true;

    private static final CustomException CACHED_EXCEPTION =
            new NoStackTraceException("Cached error");

    @Benchmark
    public void returnErrorCode(Blackhole bh) {
        int result = recurseReturnCode(stackDepth);
        bh.consume(result);
    }

    @Benchmark
    public void throwWithStackTrace(Blackhole bh) {
        try {
            recurseWithStackTrace(stackDepth);
        } catch (CustomException e) {
            bh.consume(e);
        }
    }

    @Benchmark
    public void throwWithoutStackTrace(Blackhole bh) {
        try {
            recurseWithoutStackTrace(stackDepth);
        } catch (NoStackTraceException e) {
            bh.consume(e);
        }
    }

    @Benchmark
    public void throwCachedException(Blackhole bh) {
        try {
            recurseCachedException(stackDepth);
        } catch (CustomException e) {
            bh.consume(e);
        }
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private int recurseReturnCode(int depth) {
        if (depth <= 1) {
            return shouldFail ? -1 : 0;
        }
        return recurseReturnCode(depth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private void recurseWithStackTrace(int depth) throws CustomException {
        if (depth <= 1) {
            if (shouldFail) {
                throw new CustomException("Error occurred");
            }
            return;
        }
        recurseWithStackTrace(depth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private void recurseWithoutStackTrace(int depth) throws NoStackTraceException {
        if (depth <= 1) {
            if (shouldFail) {
                throw new NoStackTraceException("Error occurred without stacktrace");
            }
            return;
        }
        recurseWithoutStackTrace(depth - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private void recurseCachedException(int depth) throws CustomException {
        if (depth <= 1) {
            if (shouldFail) {
                throw CACHED_EXCEPTION;
            }
            return;
        }
        recurseCachedException(depth - 1);
    }

    public static class CustomException extends Exception {
        public CustomException(String message) {
            super(message);
        }
        
        protected CustomException(
                String message,
                Throwable cause,
                boolean enableSuppression,
                boolean writableStackTrace) {
            super(message, cause, enableSuppression, writableStackTrace);
        }
    }

    public static class NoStackTraceException extends CustomException {
        public NoStackTraceException(String message) {            
            super(message, null, false, false);
        }
    }
}
