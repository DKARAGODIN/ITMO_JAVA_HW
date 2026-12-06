package ru.itmo;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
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
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Fork(3)
@Warmup(iterations = 3, time = 250, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 4, time = 250, timeUnit = TimeUnit.MILLISECONDS)
public class CounterBenchmark {
    private static final int OPERATIONS = 4;

    @Param({"SYNCHRONIZED", "LOCK", "ATOMIC_LONG", "LONG_ADDER"})
    public Implementation implementation;

    @Param({"0", "1", "2", "3", "4"})
    public int reads;

    private Counter counter;

    @Setup(Level.Iteration)
    public void setUp() {
        counter = switch (implementation) {
            case SYNCHRONIZED -> new MonitorCounter();
            case LOCK -> new LockCounter();
            case ATOMIC_LONG -> new AtomicCounter();
            case LONG_ADDER -> new AdderCounter();
        };
    }

    @Benchmark
    @OperationsPerInvocation(OPERATIONS)
    public long mixedOperations() {
        for (int i = reads; i < OPERATIONS; i++) {
            counter.increment();
        }

        long sum = 0;
        for (int i = 0; i < reads; i++) {
            sum += counter.read();
        }
        return sum;
    }

    public enum Implementation {
        SYNCHRONIZED,
        LOCK,
        ATOMIC_LONG,
        LONG_ADDER
    }

    private interface Counter {
        void increment();

        long read();
    }

    private static final class MonitorCounter implements Counter {
        private long value;

        @Override
        public synchronized void increment() {
            value++;
        }

        @Override
        public synchronized long read() {
            return value;
        }
    }

    private static final class LockCounter implements Counter {
        private final Lock lock = new ReentrantLock();
        private long value;

        @Override
        public void increment() {
            lock.lock();
            try {
                value++;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public long read() {
            lock.lock();
            try {
                return value;
            } finally {
                lock.unlock();
            }
        }
    }

    private static final class AtomicCounter implements Counter {
        private final AtomicLong value = new AtomicLong();

        @Override
        public void increment() {
            value.incrementAndGet();
        }

        @Override
        public long read() {
            return value.get();
        }
    }

    private static final class AdderCounter implements Counter {
        private final LongAdder value = new LongAdder();

        @Override
        public void increment() {
            value.increment();
        }

        @Override
        public long read() {
            return value.sum();
        }
    }
}
