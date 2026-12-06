package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;

public final class ThreadPoolImpl implements ThreadPool {
    private final List<Thread> threads = new ArrayList<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notEmpty = lock.newCondition();
    private final Queue<LightFutureImpl<?>> taskQueue = new ArrayDeque<>();
    private boolean started = false;
    private boolean shutdown = false;

    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("Number of threads must be positive");
        }
        for (int i = 0; i < numberOfThreads; i++) {
            threads.add(new Thread(this::workerLoop));
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        LightFutureImpl<R> task = new LightFutureImpl<>(this, supplier);
        enqueue(task);
        return task;
    }

    @Override
    public void shutdown() {
        List<LightFutureImpl<?>> notStarted = new ArrayList<>();
        lock.lock();
        try {
            if (!shutdown) {
                shutdown = true;
                notStarted.addAll(taskQueue);
                taskQueue.clear();
                notEmpty.signalAll();
            }
        } finally {
            lock.unlock();
        }

        for (LightFutureImpl<?> task : notStarted) {
            task.fail(new InterruptedException("Pool was shut down before the task started"));
        }

        for (Thread thread : threads) {
            thread.interrupt();
        }

        Thread currentThread = Thread.currentThread();
        boolean wasInterrupted = false;
        for (Thread thread : threads) {
            if (thread == currentThread) {
                continue;
            }
            boolean joined = false;
            while (!joined) {
                try {
                    thread.join();
                    joined = true;
                } catch (InterruptedException e) {
                    wasInterrupted = true;
                }
            }
        }

        if (wasInterrupted) {
            currentThread.interrupt();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return threads.size();
    }

    void enqueue(LightFutureImpl<?> task) {
        lock.lock();
        try {
            if (!shutdown) {
                if (!started) {
                    started = true;
                    for (Thread thread : threads) {
                        thread.start();
                    }
                }

                taskQueue.add(task);
                notEmpty.signal();
                return;
            }
        } finally {
            lock.unlock();
        }

        task.fail(new InterruptedException("Pool is shut down"));
    }

    private void workerLoop() {
        while (true) {
            LightFutureImpl<?> task;
            lock.lock();
            try {
                while (taskQueue.isEmpty() && !shutdown) {
                    notEmpty.await();
                }
                if (shutdown && taskQueue.isEmpty()) {
                    return;
                }
                task = taskQueue.remove();
            } catch (InterruptedException e) {
                if (shutdown) {
                    return;
                }
                continue;
            } finally {
                lock.unlock();
            }

            task.run();
        }
    }
}
