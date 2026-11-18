package ru.itmo;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.CompilerControl;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@Fork(1)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@State(Scope.Thread)
public class ExceptionBenchmark {
    private static final int ERROR = -1;

    @Param({ "0", "4", "16", "64", "256" })
    public int depth;

    private final BenchmarkException reusedException = new BenchmarkException(false);

    @Benchmark
    public int errorCode() {
        return returnError(depth);
    }

    @Benchmark
    public int freshWithStackTrace() {
        try {
            throwFresh(depth, true);
        } catch (BenchmarkException exc) {
            return ERROR;
        }
        return 0;
    }

    @Benchmark
    public int freshWithoutStackTrace() {
        try {
            throwFresh(depth, false);
        } catch (BenchmarkException exc) {
            return ERROR;
        }
        return 0;
    }

    @Benchmark
    public int reused() {
        try {
            throwReused(depth);
        } catch (BenchmarkException exc) {
            return ERROR;
        }
        return 0;
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private static int returnError(int depth) {
        if (depth > 0) {
            return returnError(depth - 1);
        }
        return ERROR;
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private static void throwFresh(int depth, boolean withStacktrace)
            throws BenchmarkException {
        if (depth > 0) {
            throwFresh(depth - 1, withStacktrace);
        }
        throw new BenchmarkException(withStacktrace);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private void throwReused(int depth) throws BenchmarkException {
        if (depth > 0) {
            throwReused(depth - 1);
        }
        throw reusedException;
    }

    private static final class BenchmarkException extends Exception {
        private BenchmarkException(boolean withStacktrace) {
            super("exception", null, false, withStacktrace);
        }
    }
}
