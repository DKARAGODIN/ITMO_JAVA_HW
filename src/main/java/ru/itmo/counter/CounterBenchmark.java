package ru.itmo.counter;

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

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class CounterBenchmark {

    @Param({"0", "4", "16"})
    public int readsPerWrite;

    private Counter synchronizedCounter;
    private Counter lockCounter;
    private Counter atomicCounter;
    private Counter longAdderCounter;

    @Setup(Level.Iteration)
    public void setUp() {
        synchronizedCounter = new SynchronizedCounter();
        lockCounter = new LockCounter();
        atomicCounter = new AtomicCounter();
        longAdderCounter = new LongAdderCounter();
    }

    private void runOperation(Counter counter, Blackhole blackhole) {
        counter.increment();
        for (int i = 0; i < readsPerWrite; i++) {
            blackhole.consume(counter.get());
        }
    }

    @Benchmark
    public void synchronizedCounter(Blackhole blackhole) {
        runOperation(synchronizedCounter, blackhole);
    }

    @Benchmark
    public void lockCounter(Blackhole blackhole) {
        runOperation(lockCounter, blackhole);
    }

    @Benchmark
    public void atomicCounter(Blackhole blackhole) {
        runOperation(atomicCounter, blackhole);
    }

    @Benchmark
    public void longAdderCounter(Blackhole blackhole) {
        runOperation(longAdderCounter, blackhole);
    }
}
