package ru.itmo;

import java.util.HashMap;
import java.util.Map;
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
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 2, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@Threads(1)
public class MapBenchmark {
    @Param({"HashMap", "ConcurrentHashMap", "ConcurrentSkipListMap"})
    public String mapType;

    @Param({"100", "10000"})
    public int mapSize;

    @Param({"0", "50", "90", "100"})
    public int getPercent;

    @Param({"existing", "missing"})
    public String lookupType;

    private Map<Integer, Integer> map;
    private Integer existingKey;
    private Integer lookupKey;
    private int operationIndex;

    @Setup(Level.Trial)
    public void setUp() {
        map = switch (mapType) {
            case "HashMap" -> new HashMap<>();
            case "ConcurrentHashMap" -> new ConcurrentHashMap<>();
            case "ConcurrentSkipListMap" -> new ConcurrentSkipListMap<>();
            default -> throw new IllegalArgumentException("Unknown map type: " + mapType);
        };
        for (int key = 0; key < mapSize; key++) {
            map.put(key, key);
        }
        existingKey = mapSize / 2;
        lookupKey = "existing".equals(lookupType) ? existingKey : mapSize;
    }

    @Benchmark
    public Integer getOrPut() {
        int currentOperation = operationIndex;
        operationIndex = (operationIndex + 1) % 100;
        if (currentOperation < getPercent) {
            return map.get(lookupKey);
        }
        return map.put(existingKey, 1);
    }
}