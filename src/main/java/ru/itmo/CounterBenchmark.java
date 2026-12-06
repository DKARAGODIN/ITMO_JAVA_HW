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
import ru.itmo.impl.SynchronizedCounter;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class HelloWorld {

    @Param({"SYNCHRONIZED", "LOCK", "ATOMIC", "ADDER"})
    private String type;

    @Param({"100", "50", "20"})
    private int writePercantage;

    private Counter counter;

    @Setup(Level.Iteration)
    public void setup() {
        switch (type) {
            case "SYNCHRONIZED" -> counter = new SynchronizedCounter();
            case "LOCK" -> counter = new LockCounter();
            case "ATOMIC" -> counter = new AtomicCounter();
            case "ADDER" -> counter = new AdderCounter();
            default -> throw new IllegalArgumentException("Unknown type: " + type);
        }
    }

    private long counting() {
        if (ThreadLocalRandom.current().nextInt(100) < writePercantage) {
            counter.increment();
            return 0L;
        } else {
            return counter.getCounter();
        }
    }

    @Benchmark
    @Threads(1)
    public long threads1() {
        return counting();
    }

    @Benchmark
    @Threads(2)
    public long threads2() {
        return counting();
    }

    @Benchmark
    @Threads(4)
    public long threads4() {
        return counting();
    }

    @Benchmark
    @Threads(8)
    public long threads8() {
        return counting();
    }

    @Benchmark
    @Threads(16)
    public long threads16() {
        return counting();
    }
}
