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

public class ThreadPoolImpl implements ThreadPool {
    private final Collection<Thread> pool;
    private final Queue<Task<?>> taskQueue = new ArrayDeque<>();
    private final Lock lock = new ReentrantLock();
    private final Condition freeTask = lock.newCondition();
    private boolean isAlive = true;

    public ThreadPoolImpl(int threadsCount) {
        Runnable worker = () -> {
            try {
                while (isAlive) {
                    lock.lock();
                    while (taskQueue.isEmpty()) {
                        freeTask.await();
                    }
                    Task<?> task = taskQueue.poll();
                    lock.unlock();
                    try {
                        runTask(task);
                    } catch (Exception e) {
                        task.future.setError(e);
                    }
                }
            } catch (InterruptedException e) {
                lock.unlock();
            }
        };

        pool = new ArrayList<>(threadsCount);
        for (int i = 0; i < threadsCount; ++i) {
            Thread t = new Thread(worker);
            t.start();
            pool.add(t);
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        var future = new LightFutureImpl<R>(this);
        enqueue(supplier, future);
        return future;
    }

    <R> void enqueue(Supplier<? extends R> supplier, LightFutureImpl<R> future) {
        lock.lock();
        try {
            if (!isAlive) {
                future.setError(new LightExecutionException("Thread pool has been shutdown"));
                return;
            }
            taskQueue.add(new Task<>(supplier, future));
            freeTask.signal();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void shutdown() {
        lock.lock();
        for (Task<?> task: taskQueue) {
            task.future.setError(new LightExecutionException("Thread pool has been shutdown"));
        }
        isAlive = false;
        taskQueue.clear();
        lock.unlock();
        for (Thread thread: pool) {
            thread.interrupt();
        }
        for (Thread thread: pool) {
            try {
                thread.join();
            } catch (Exception _) {}
        }
    }

    @Override
    public int getNumberOfThreads() {
        return pool.size();
    }

    private <R> void runTask(Task<R> task) {
        R result = task.supplier.get();
        task.future.setValue(result);
    }

    private record Task<T>(Supplier<? extends T> supplier, LightFutureImpl<T> future) { }
}
