package ru.itmo.impl;

import java.util.concurrent.atomic.AtomicLong;
import ru.itmo.Counter;

public class AtomicCounter implements Counter {
    private final AtomicLong count = new AtomicLong(0);

    @Override
    public void increment() {
        count.incrementAndGet();
    }

    @Override
    public long getCounter() {
        return count.get();
    }
}
