package ru.itmo.impl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Queue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import ru.itmo.LightExecutionException;
import ru.itmo.LightFuture;
import ru.itmo.ThreadPool;

public final class ThreadPoolImpl implements ThreadPool {
    private final Collection<Thread> pool;
    private final Queue<Task> taskQueue = new ArrayDeque<>();
    private final Lock lock = new ReentrantLock();
    private final Condition freeTask = lock.newCondition();
    private volatile boolean isAlive = true;

    public ThreadPoolImpl(int threadsCount) {
        Runnable worker = () -> {
            while (isAlive) {
                Task task;
                try {
                    lock.lockInterruptibly();
                    try {
                        while (taskQueue.isEmpty()) {
                            freeTask.await();
                        }
                        task = taskQueue.remove();
                    } finally {
                        lock.unlock();
                    }
                } catch (InterruptedException ex) {
                    continue;
                }
                try {
                    task.action.run();
                } catch (Throwable ex) {
                    task.future.setError(ex);
                }
            }
        };

        pool = new ArrayList<>(threadsCount);
        for (int i = 0; i < threadsCount; ++i) {
            Thread t = new Thread(worker);
            pool.add(t);
            t.start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        var future = new LightFutureImpl<R>(this);
        enqueue(() -> future.setValue(supplier.get()), future);
        return future;
    }

    void enqueue(Runnable action, LightFutureImpl<?> future) {
        lock.lock();
        try {
            taskQueue.add(new Task(action, future));
            if (isAlive) {
                freeTask.signal();
            } else if (taskQueue.size() == 1) {
                cancelQueued();
            }
        } finally {
            lock.unlock();
        }
    }

    private void cancelQueued() {
        while (!taskQueue.isEmpty()) {
            var task = taskQueue.element();
            task.future.setError(new LightExecutionException("Thread pool has been shutdown"));
            taskQueue.remove();
        }
    }

    @Override
    public void shutdown() {
        lock.lock();
        try {
            isAlive = false;
            cancelQueued();
        } finally {
            lock.unlock();
        }
        for (Thread thread : pool) {
            thread.interrupt();
        }
        if (pool.contains(Thread.currentThread())) {
            return;
        }
        boolean interrupted = false;
        for (Thread thread : pool) {
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return pool.size();
    }

    private record Task(Runnable action, LightFutureImpl<?> future) {
    }
}
