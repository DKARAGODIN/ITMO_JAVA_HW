package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ExceptionBenchmarkTest {
    @Test
    void freshTracesReflectDepthAndConfiguration() {
        for (int depth : new int[]{0, 8}) {
            var full = assertThrows(ExceptionBenchmark.Failure.class,
                    () -> ExceptionBenchmark.throwFresh(depth, true));
            String className = ExceptionBenchmark.class.getName();
            long frames = Arrays.stream(full.getStackTrace())
                    .filter(frame -> frame.getClassName().equals(className))
                    .filter(frame -> frame.getMethodName().equals("throwFresh"))
                    .count();
            assertEquals(depth + 1, frames);
            var light = assertThrows(ExceptionBenchmark.Failure.class,
                    () -> ExceptionBenchmark.throwFresh(depth, false));
            assertEquals(0, light.getStackTrace().length);
        }
    }

    @Test
    void cachedThrowsPreserveIdentityAndTrace() {
        for (boolean writable : new boolean[]{true, false}) {
            var cached = new ExceptionBenchmark.Failure(writable);
            var trace = cached.getStackTrace();
            for (int depth : new int[]{0, 8}) {
                var caught = assertThrows(ExceptionBenchmark.Failure.class,
                        () -> ExceptionBenchmark.throwCached(depth, cached));
                assertSame(cached, caught);
                assertArrayEquals(trace, caught.getStackTrace());
            }
        }
    }

    @Test
    void benchmarksReportSameError() {
        var bench = new ExceptionBenchmark();
        bench.setup();
        for (int depth : new int[]{0, 8}) {
            bench.depth = depth;
            assertEquals(-1, bench.returnCode());
            assertEquals(-1, bench.freshFull());
            assertEquals(-1, bench.freshStackless());
            assertEquals(-1, bench.reusedFull());
            assertEquals(-1, bench.reusedStackless());
        }
    }
}
