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
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(2)
public class MixedGetPutBenchmark {

    private static final long KEY_SEED = 42L;
    private static final long OP_SEED = 12345L;
    private static final int KEY_STEP = 2;
    private static final int OP_BUFFER_SIZE = 1024;
    private static final int OP_MASK = OP_BUFFER_SIZE - 1;
    private static final int PERCENT_SCALE = 100;

    @Param({"HashMap", "ConcurrentHashMap", "ConcurrentSkipListMap"})
    private String mapType = "HashMap";

    @Param({"100", "10000", "1000000"})
    private int size = 100;

    @Param({"10", "50", "90", "100"})
    private int putPercent = 50;

    private Map<Integer, Integer> map;
    private Integer[] existingKeys;
    private Integer[] values;
    private boolean[] isPut;
    private int keyIndex;
    private int opIndex;

    @Setup(Level.Trial)
    public void setup() {
        map = switch (mapType) {
            case "HashMap" -> new HashMap<>();
            case "ConcurrentHashMap" -> new ConcurrentHashMap<>();
            case "ConcurrentSkipListMap" -> new ConcurrentSkipListMap<>();
            default -> throw new IllegalArgumentException("Unknown map type: " + mapType);
        };

        existingKeys = new Integer[size];
        values = new Integer[size];
        for (int i = 0; i < size; i++) {
            int evenKey = i * KEY_STEP;
            existingKeys[i] = evenKey;
            values[i] = i;
            map.put(existingKeys[i], values[i]);
        }

        SplittableRandom keyRandom = new SplittableRandom(KEY_SEED);
        shuffle(existingKeys, keyRandom);
        shuffle(values, keyRandom);

        isPut = new boolean[OP_BUFFER_SIZE];
        int putCount = (OP_BUFFER_SIZE * putPercent) / PERCENT_SCALE;
        for (int i = 0; i < putCount; i++) {
            isPut[i] = true;
        }
        SplittableRandom opRandom = new SplittableRandom(OP_SEED);
        for (int i = isPut.length - 1; i > 0; i--) {
            int j = opRandom.nextInt(i + 1);
            boolean tmp = isPut[i];
            isPut[i] = isPut[j];
            isPut[j] = tmp;
        }

        keyIndex = 0;
        opIndex = 0;
    }

    @Benchmark
    public Integer mixedGetPut() {
        int idx = nextKeyIndex();
        if (nextIsPut()) {
            return map.put(existingKeys[idx], values[idx]);
        }
        return map.get(existingKeys[idx]);
    }

    private int nextKeyIndex() {
        int idx = keyIndex++;
        if (idx >= size) {
            idx = 0;
            keyIndex = 1;
        }
        return idx;
    }

    private boolean nextIsPut() {
        int idx = opIndex;
        opIndex = (opIndex + 1) & OP_MASK;
        return isPut[idx];
    }

    private static void shuffle(final Integer[] array, final SplittableRandom random) {
        for (int i = array.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            Integer tmp = array[i];
            array[i] = array[j];
            array[j] = tmp;
        }
    }
}
