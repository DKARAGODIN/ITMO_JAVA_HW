package ru.itmo;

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
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import ru.itmo.counter.AtomicCounter;
import ru.itmo.counter.Counter;
import ru.itmo.counter.LockCounter;
import ru.itmo.counter.LongAdderCounter;
import ru.itmo.counter.SynchronizedCounter;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
@State(Scope.Benchmark)
public class CountersBenchmark {

    @Param({"SYNCHRONIZED", "LOCK", "ATOMIC", "LONG_ADDER"})
    private String counterType;

    @Param({"100", "50", "10", "1"})
    private int writePercent;

    private Counter counter;

    @Setup
    public void setup() {
        counter = switch (counterType) {
            case "SYNCHRONIZED" -> new SynchronizedCounter();
            case "LOCK" -> new LockCounter();
            case "ATOMIC" -> new AtomicCounter();
            case "LONG_ADDER" -> new LongAdderCounter();
            default -> throw new IllegalArgumentException("Unknown counter: " + counterType);
        };
    }

    @Benchmark
    @Threads(1)
    public void threads01(Blackhole bh) {
        runMixed(bh);
    }

    @Benchmark
    @Threads(2)
    public void threads02(Blackhole bh) {
        runMixed(bh);
    }

    @Benchmark
    @Threads(4)
    public void threads04(Blackhole bh) {
        runMixed(bh);
    }

    @Benchmark
    @Threads(8)
    public void threads08(Blackhole bh) {
        runMixed(bh);
    }

    private void runMixed(Blackhole bh) {
        for (int i = 0; i < 100; i++) {
            if (i < writePercent) {
                counter.increment();
            } else {
                bh.consume(counter.get());
            }
        }
    }
}