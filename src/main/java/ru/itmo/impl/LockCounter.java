package ru.itmo.impl;

import java.util.concurrent.locks.ReentrantLock;
import ru.itmo.Counter;

public class LockCounter implements Counter {
    private long count = 0;
    private final ReentrantLock lock = new ReentrantLock();

    @Override
    public void increment() {
        lock.lock();
        try {
            count++;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long getCounter() {
        lock.lock();
        try {
            return count;
        } finally {
            lock.unlock();
        }
    }
}
