package ru.itmo;

import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(3)
@Warmup(iterations = 4, time = 400, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 6, time = 400, timeUnit = TimeUnit.MILLISECONDS)
public class ArraySearchBenchmark {
    @Param({"8", "32", "64", "128", "256", "1024", "16384"})
    public int size;

    @Param({"true", "false"})
    public boolean keyPresent;

    private int[] values;
    private final int[] queries = new int[65_536];
    private int cursor;

    @Setup
    public void prepare() {
        values = new int[size];
        for (int i = 0; i < size; i++) {
            values[i] = 2 * i;
        }

        SplittableRandom random = new SplittableRandom(20261206L);
        int offset = keyPresent ? 0 : 1;
        for (int i = 0; i < queries.length; i++) {
            queries[i] = values[random.nextInt(size)] + offset;
        }
        cursor = 0;
    }

    private int nextKey() {
        if (cursor == queries.length) {
            cursor = 0;
        }
        return queries[cursor++];
    }

    @Benchmark
    public boolean linearSearch() {
        int key = nextKey();
        for (int value : values) {
            if (value >= key) {
                return value == key;
            }
        }
        return false;
    }

    @Benchmark
    public boolean binarySearch() {
        return Arrays.binarySearch(values, nextKey()) >= 0;
    }
}
