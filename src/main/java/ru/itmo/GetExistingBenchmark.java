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

public class GetExistingBenchmark {

    private static final long KEY_SEED = 42L;
    private static final int KEY_STEP = 2;

    @Param({"HashMap", "ConcurrentHashMap", "ConcurrentSkipListMap"})
    private String mapType = "HashMap";

    @Param({"100", "10000", "1000000"})
    private int size = 100;

    private Map<Integer, Integer> map;
    private Integer[] existingKeys;
    private int keyIndex;

    @Setup(Level.Trial)
    public void setup() {
        map = switch (mapType) {
            case "HashMap" -> new HashMap<>();
            case "ConcurrentHashMap" -> new ConcurrentHashMap<>();
            case "ConcurrentSkipListMap" -> new ConcurrentSkipListMap<>();
            default -> throw new IllegalArgumentException("Unknown map type: " + mapType);
        };

        existingKeys = new Integer[size];
        for (int i = 0; i < size; i++) {
            int evenKey = i * KEY_STEP;
            existingKeys[i] = evenKey;
            map.put(evenKey, i);
        }

        SplittableRandom random = new SplittableRandom(KEY_SEED);
        shuffle(existingKeys, random);
        keyIndex = 0;
    }

    @Benchmark
    public Integer getExisting() {
        return map.get(existingKeys[nextKeyIndex()]);
    }

    private int nextKeyIndex() {
        int idx = keyIndex++;
        if (idx >= size) {
            idx = 0;
            keyIndex = 1;
        }
        return idx;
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
