package ru.itmo;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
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
import org.openjdk.jmh.infra.ThreadParams;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@State(Scope.Benchmark)
public class CounterBenchmark {
    private final Object monitor = new Object();
    private final Lock lock = new ReentrantLock();
    private final AtomicLong atomic = new AtomicLong();
    private final LongAdder adder = new LongAdder();
    private long synchronizedValue;
    private long lockedValue;

    @State(Scope.Thread)
    public static class Workload {
        @Param({"0", "10", "50", "90", "100"})
        public int writePercent;

        private int phase;

        @Setup
        public void setup(ThreadParams threads) {
            phase = 100 * threads.getThreadIndex() / threads.getThreadCount();
        }

        private boolean shouldWrite() {
            phase += writePercent;
            if (phase >= 100) {
                phase -= 100;
                return true;
            }
            return false;
        }
    }

    @Benchmark
    public long synchronizedCounter(Workload workload) {
        boolean write = workload.shouldWrite();
        synchronized (monitor) {
            if (write) {
                synchronizedValue++;
                return 0;
            }
            return synchronizedValue;
        }
    }

    @Benchmark
    public long lockCounter(Workload workload) {
        boolean write = workload.shouldWrite();
        lock.lock();
        try {
            if (write) {
                lockedValue++;
                return 0;
            }
            return lockedValue;
        } finally {
            lock.unlock();
        }
    }

    @Benchmark
    public long atomicLongCounter(Workload workload) {
        if (workload.shouldWrite()) {
            atomic.getAndIncrement();
            return 0;
        }
        return atomic.get();
    }

    @Benchmark
    public long longAdderCounter(Workload workload) {
        if (workload.shouldWrite()) {
            adder.increment();
            return 0;
        }
        return adder.sum();
    }
}
