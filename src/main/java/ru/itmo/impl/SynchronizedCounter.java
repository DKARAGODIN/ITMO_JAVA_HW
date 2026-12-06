package ru.itmo.impl;

import ru.itmo.Counter;

public class SynchronizedCounter implements Counter {
    private long count = 0;

    @Override
    public synchronized void increment() {
        count++;
    }

    @Override
    public synchronized long getCounter() {
        return count;
    }
}
