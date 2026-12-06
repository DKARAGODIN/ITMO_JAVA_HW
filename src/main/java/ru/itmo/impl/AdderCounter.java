package ru.itmo.impl;

import java.util.concurrent.atomic.LongAdder;
import ru.itmo.Counter;

public class AdderCounter implements Counter {
    private final LongAdder count = new LongAdder();

    @Override
    public void increment() {
        count.increment();
    }

    @Override
    public long getCounter() {
        return count.longValue();
    }
}
