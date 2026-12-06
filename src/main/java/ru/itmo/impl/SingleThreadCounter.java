package ru.itmo.impl;

import ru.itmo.Counter;

public class SingleThreadCounter implements Counter {
    private long count;

    @Override
    public void increment() {
        count++;
    }

    @Override
    public long getCounter() {
        return count;
    }
}
