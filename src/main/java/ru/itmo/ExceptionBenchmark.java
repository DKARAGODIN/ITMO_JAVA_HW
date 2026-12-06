package ru.itmo;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.CompilerControl;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ExceptionBenchmark {
    @Param({"0", "1", "8", "32", "128"})
    public int depth;
    private Failure cachedFull;
    private Failure cachedStackless;

    static final class Failure extends Exception {
        private static final long serialVersionUID = 1L;

        Failure(boolean writableStackTrace) {
            super(null, null, false, writableStackTrace);
        }
    }

    @Setup
    public void setup() {
        cachedFull = new Failure(true);
        cachedStackless = new Failure(false);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    static int returnAtDepth(int remaining) {
        if (remaining == 0) {
            return -1;
        }
        return returnAtDepth(remaining - 1);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    static int throwFresh(int remaining, boolean writableStackTrace) throws Failure {
        if (remaining > 0) {
            return throwFresh(remaining - 1, writableStackTrace);
        }
        throw new Failure(writableStackTrace);
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    static int throwCached(int remaining, Failure failure) throws Failure {
        if (remaining > 0) {
            return throwCached(remaining - 1, failure);
        }
        throw failure;
    }

    @Benchmark
    public int returnCode() {
        return returnAtDepth(depth);
    }

    @Benchmark
    public int freshFull() {
        try {
            return throwFresh(depth, true);
        } catch (Failure expected) {
            return -1;
        }
    }

    @Benchmark
    public int freshStackless() {
        try {
            return throwFresh(depth, false);
        } catch (Failure expected) {
            return -1;
        }
    }

    @Benchmark
    public int reusedFull() {
        try {
            return throwCached(depth, cachedFull);
        } catch (Failure expected) {
            return -1;
        }
    }

    @Benchmark
    public int reusedStackless() {
        try {
            return throwCached(depth, cachedStackless);
        } catch (Failure expected) {
            return -1;
        }
    }
}
