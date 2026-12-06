package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;

public final class ThreadPoolImpl implements ThreadPool {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notEmpty = lock.newCondition();
    private final Deque<LightFutureImpl<?>> taskQueue = new ArrayDeque<>();
    private final Thread[] workers;
    private boolean isShutdown;

    private ThreadPoolImpl(int numberOfThreads) {
        this.workers = new Thread[numberOfThreads];
        for (int i = 0; i < numberOfThreads; i++) {
            workers[i] = new Thread(this::workerLoop, "light-pool-worker-" + i);
        }
    }

    public static @NonNull ThreadPool create(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("Number of threads must be positive");
        }
        ThreadPoolImpl pool = new ThreadPoolImpl(numberOfThreads);
        pool.startWorkers();
        return pool;
    }

    private void startWorkers() {
        for (Thread worker : workers) {
            worker.start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        if (supplier == null) {
            throw new IllegalArgumentException("Supplier must not be null");
        }
        LightFutureImpl<R> future = new LightFutureImpl<>(this, supplier);
        submitInternal(future);
        return future;
    }

    void submitInternal(LightFutureImpl<?> future) {
        boolean rejected = false;
        lock.lock();
        try {
            if (isShutdown) {
                rejected = true;
            } else {
                taskQueue.addLast(future);
                notEmpty.signal();
            }
        } finally {
            lock.unlock();
        }

        if (rejected) {
            future.cancelBecauseShutdown();
        }
    }

    @Override
    public void shutdown() {
        List<LightFutureImpl<?>> unstartedTasks = new ArrayList<>();
        lock.lock();
        try {
            if (!isShutdown) {
                isShutdown = true;
                while (!taskQueue.isEmpty()) {
                    unstartedTasks.add(taskQueue.removeFirst());
                }
                notEmpty.signalAll();
            }
        } finally {
            lock.unlock();
        }

        for (LightFutureImpl<?> task : unstartedTasks) {
            task.cancelBecauseShutdown();
        }

        for (Thread worker : workers) {
            worker.interrupt();
        }

        boolean interrupted = false;
        for (Thread worker : workers) {
            if (worker == Thread.currentThread()) {
                continue;
            }
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException e) {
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
        return workers.length;
    }

    private void workerLoop() {
        while (true) {
            LightFutureImpl<?> task;
            lock.lock();
            try {
                while (taskQueue.isEmpty() && !isShutdown) {
                    notEmpty.await();
                }
                if (isShutdown) {
                    return;
                }
                task = taskQueue.removeFirst();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                lock.unlock();
            }

            task.run();
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
        }
    }
}
