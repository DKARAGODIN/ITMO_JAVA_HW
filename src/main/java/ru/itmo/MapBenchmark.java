package ru.itmo;

import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@State(Scope.Thread)
@Threads(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms512m", "-Xmx512m", "-XX:+UseG1GC"})
public class MapBenchmark {
    private static final int BATCH_SIZE = 100;
    private static final int BATCH_COUNT = 4096;
    private static final int FIRST_KEY = 1024;

    @Param({"HashMap", "ConcurrentHashMap", "ConcurrentSkipListMap"})
    public String implementation;

    @Param({"1", "256", "1024", "16384", "262144"})
    public int size;

    @Param({"100", "75", "50", "25", "0"})
    public int getPercent;

    @Param({"HIT", "MISS"})
    public String lookup;

    private Map<Integer, Integer> map;
    private Integer[] keys;
    private boolean[] writes;
    private int nextOperation;

    @Setup(Level.Trial)
    public void setup() {
        map = switch (implementation) {
            case "ConcurrentHashMap" -> new ConcurrentHashMap<>(size);
            case "ConcurrentSkipListMap" -> new ConcurrentSkipListMap<>();
            default -> HashMap.newHashMap(size);
        };

        Integer[] presentKeys = new Integer[size];
        Integer[] absentKeys = new Integer[size];
        for (int i = 0; i < size; i++) {
            int key = FIRST_KEY + 2 * i;
            map.put(key, 0);
            presentKeys[i] = key;
            absentKeys[i] = key + 1;
        }

        Integer[] readKeys = "HIT".equals(lookup) ? presentKeys : absentKeys;
        SplittableRandom random = new SplittableRandom(42);
        keys = new Integer[BATCH_COUNT * BATCH_SIZE];
        writes = new boolean[keys.length];
        for (int i = 0; i < keys.length; i++) {
            boolean write = random.nextInt(100) >= getPercent;
            writes[i] = write;
            keys[i] = (write ? presentKeys : readKeys)[random.nextInt(size)];
        }
        nextOperation = 0;
    }

    @Benchmark
    @OperationsPerInvocation(BATCH_SIZE)
    public void access(Blackhole blackhole) {
        int end = nextOperation + BATCH_SIZE;
        for (int i = nextOperation; i < end; i++) {
            Integer key = keys[i];
            blackhole.consume(writes[i] ? map.put(key, 1) : map.get(key));
        }
        nextOperation = end == keys.length ? 0 : end;
    }
}
