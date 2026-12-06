package ru.itmo;

import java.util.concurrent.ThreadLocalRandom;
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
import ru.itmo.impl.AdderCounter;
import ru.itmo.impl.AtomicCounter;
import ru.itmo.impl.LockCounter;
import ru.itmo.impl.RWLockCounter;
import ru.itmo.impl.SingleThreadCounter;
import ru.itmo.impl.SynchronizedCounter;
import ru.itmo.impl.VolatileSynchronizedCounter;

@BenchmarkMode({Mode.Throughput})
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class CounterBenchmark {

    private static final int BUFFER_SIZE = 1024;
    private static final int BUFFER_MASK = BUFFER_SIZE - 1;
    private static final int MAX_PERCENT = 100;

    @Param({"RWLOCK", "ATOMIC", "ADDER", "VOLATILE_SYNCHRONIZED"})
    private String type;

    @Param({"100", "99", "50", "20", "1"})
    private int writePercentage;

    private Counter counter;

    @Setup(Level.Iteration)
    public void setup() {
        switch (type) {
            case "SYNCHRONIZED" -> counter = new SynchronizedCounter();
            case "LOCK" -> counter = new LockCounter();
            case "ATOMIC" -> counter = new AtomicCounter();
            case "ADDER" -> counter = new AdderCounter();
            case "VOLATILE_SYNCHRONIZED" -> counter = new VolatileSynchronizedCounter();
            case "RWLOCK" -> counter = new RWLockCounter();
            case "SINGLE" -> counter = new SingleThreadCounter();
            default -> throw new IllegalArgumentException("Unknown type: " + type);
        }
    }

    @State(Scope.Thread)
    public static class ThreadState {
        private final boolean[] isWrite = new boolean[BUFFER_SIZE];
        private int index;

        @Setup(Level.Trial)
        public void init(CounterBenchmark benchmark) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < BUFFER_SIZE; i++) {
                isWrite[i] = random.nextInt(MAX_PERCENT) < benchmark.writePercentage;
            }
            index = random.nextInt(BUFFER_SIZE);
        }

        public boolean nextIsWrite() {
            boolean result = isWrite[index];
            index = (index + 1) & BUFFER_MASK;
            return result;
        }
    }

    private long counting(ThreadState state) {
        if (state.nextIsWrite()) {
            counter.increment();
            return 0L;
        }
        return counter.getCounter();
    }

    @Benchmark
    @Threads(2)
    public long threads2(ThreadState state) {
        return counting(state);
    }

    @Benchmark
    @Threads(4)
    public long threads4(ThreadState state) {
        return counting(state);
    }

    @Benchmark
    @Threads(8)
    public long threads8(ThreadState state) {
        return counting(state);
    }
}
