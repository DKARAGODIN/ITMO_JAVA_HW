package ru.itmo.impl;

import ru.itmo.Counter;

public class VolatileSynchronizedCounter implements Counter {
    private volatile long count = 0;

    @Override
    public synchronized void increment() {
        count++;
    }

    @Override
    public long getCounter() {
        return count;
    }
}
