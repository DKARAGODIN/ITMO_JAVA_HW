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
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class MapBenchmark {
    /** Map implementations under test. */
    public enum MapKind {
        HASH_MAP,
        CONCURRENT_HASH_MAP,
        CONCURRENT_SKIP_LIST_MAP
    }

    private static final int GOLDEN_RATIO = 0x9E3779B9;
    private static final int DECISION_BITS = 10;
    private static final int DECISION_BUCKETS = 1 << DECISION_BITS;

    /** Per-thread fixture: a pre-populated map and pre-boxed key/value pools. */
    static final class Fixture {
        static final int DECISION_BUCKETS = MapBenchmark.DECISION_BUCKETS;

        final Map<Integer, Integer> map;
        final Integer[] presentKeys;
        final Integer[] absentKeys;
        final Integer[] writeValues;
        int keyCursor;
        int decisionCursor;
        int getThreshold;

        Fixture(MapKind kind, int size) {
            map = createMap(kind, size);
            presentKeys = new Integer[size];
            absentKeys = new Integer[size];
            writeValues = new Integer[size];
            for (int i = 0; i < size; i++) {
                presentKeys[i] = i;
                absentKeys[i] = size + i;
                writeValues[i] = i + 1;
                map.put(presentKeys[i], i);
            }
        }

        int nextIndex() {
            int index = keyCursor & (presentKeys.length - 1);
            keyCursor += GOLDEN_RATIO;
            return index;
        }

        boolean shouldGet() {
            int decision = decisionCursor >>> (Integer.SIZE - DECISION_BITS);
            decisionCursor += GOLDEN_RATIO;
            return decision < getThreshold;
        }
    }

    /** State for single-operation benchmarks: get and put. */
    @State(Scope.Thread)
    public static class LookupState {
        @Param({"HASH_MAP", "CONCURRENT_HASH_MAP", "CONCURRENT_SKIP_LIST_MAP"})
        public MapKind kind;

        @Param({"16", "1024", "65536"})
        public int size;

        Fixture fixture;

        @Setup(Level.Trial)
        public void setup() {
            fixture = new Fixture(kind, size);
        }
    }

    /** State for the mixed get/put benchmark. */
    @State(Scope.Thread)
    public static class MixedState {
        @Param({"HASH_MAP", "CONCURRENT_HASH_MAP", "CONCURRENT_SKIP_LIST_MAP"})
        public MapKind kind;

        @Param({"16", "1024", "65536"})
        public int size;

        @Param({"10", "50", "90"})
        public int getPercent;

        Fixture fixture;

        @Setup(Level.Trial)
        public void setup() {
            fixture = new Fixture(kind, size);
            fixture.getThreshold = getPercent * Fixture.DECISION_BUCKETS / 100;
        }
    }

    /** Measure get for a key that exists in the map. */
    @Benchmark
    public void getPresent(LookupState state, Blackhole bh) {
        Fixture fixture = state.fixture;
        bh.consume(fixture.map.get(fixture.presentKeys[fixture.nextIndex()]));
    }

    /** Measure get for a key that is never present in the map. */
    @Benchmark
    public void getAbsent(LookupState state, Blackhole bh) {
        Fixture fixture = state.fixture;
        bh.consume(fixture.map.get(fixture.absentKeys[fixture.nextIndex()]));
    }

    /** Measure put that replaces a value for an existing key. */
    @Benchmark
    public void putExisting(LookupState state, Blackhole bh) {
        Fixture fixture = state.fixture;
        int index = fixture.nextIndex();
        bh.consume(fixture.map.put(fixture.presentKeys[index], fixture.writeValues[index]));
    }

    /** Measure a mix of get (existing keys) and put according to getPercent. */
    @Benchmark
    public void mixed(MixedState state, Blackhole bh) {
        Fixture fixture = state.fixture;
        int index = fixture.nextIndex();
        if (fixture.shouldGet()) {
            bh.consume(fixture.map.get(fixture.presentKeys[index]));
        } else {
            bh.consume(fixture.map.put(fixture.presentKeys[index], fixture.writeValues[index]));
        }
    }

    private static Map<Integer, Integer> createMap(MapKind kind, int size) {
        int capacity = (int) (size / 0.75f) + 1;
        return switch (kind) {
            case HASH_MAP -> new HashMap<>(capacity);
            case CONCURRENT_HASH_MAP -> new ConcurrentHashMap<>(capacity);
            case CONCURRENT_SKIP_LIST_MAP -> new ConcurrentSkipListMap<>();
            default -> throw new IllegalArgumentException("Unknown map kind: " + kind);
        };
    }
}
