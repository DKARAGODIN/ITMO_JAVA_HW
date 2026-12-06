package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;

public class ThreadPoolImpl implements ThreadPool {
    private final List<Thread> threads = new ArrayList<>();
    private final Queue<Runnable> queue = new ArrayDeque<>();
    private final Lock lock = new ReentrantLock();
    private final Condition condition = lock.newCondition();
    private volatile boolean isShutDown = false;
    private boolean isStarted = false;

    public ThreadPoolImpl(int threadCount) {
        for (int i = 0; i < threadCount; ++i) {
            threads.add(new Thread(new Worker()));
        }
    }

    private class Worker implements Runnable {
        @Override
        public void run() {
            while (true) {
                Runnable task;
                lock.lock();
                try {
                    while (queue.isEmpty() && !isShutDown) {
                        condition.await();
                    }
                    if (isShutDown) {
                        return;
                    }
                    task = queue.poll();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } finally {
                    lock.unlock();
                }
                if (task != null) {
                    task.run();
                }
            }
        }
    }

    @Override
    public @NonNull <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
        LightFutureImpl<R> future = new LightFutureImpl<>(this);
        Runnable task = () -> {
            try {
                R result = supplier.get();
                future.complete(result);
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        };
        lock.lock();
        try {
            if (!isStarted) {
                for (Thread t : threads) {
                    t.start();
                }
                isStarted = true;
            }
            queue.add(task);
            condition.signal();
        } finally {
            lock.unlock();
        }
        return future;
    }

    @Override
    public void shutdown() {
        lock.lock();
        try {
            if (isShutDown) {
                return;
            }
            isShutDown = true;
            condition.signalAll();
        } finally {
            lock.unlock();
        }

        for (Thread t : threads) {
            t.interrupt();
        }

        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        lock.lock();
        try {
            queue.clear();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return threads.size();
    }
}