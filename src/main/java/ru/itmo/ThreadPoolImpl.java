package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class ThreadPoolImpl implements ThreadPool {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition taskAvailable = lock.newCondition();
    private final Deque<LightFutureImpl<?>> queue = new ArrayDeque<>();
    private final List<Thread> threads = new ArrayList<>();

    private boolean shutdown;

    ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException(
                    "Number of threads must be positive: " + numberOfThreads);
        }
        for (int i = 0; i < numberOfThreads; i++) {
            Thread thread = new Thread(this::workerLoop, "light-pool-" + i);
            threads.add(thread);
            thread.start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(@NonNull Supplier<? extends R> supplier) {
        LightFutureImpl<R> future = new LightFutureImpl<>(supplier, this);
        submitFuture(future);
        return future;
    }

    @Override
    public int getNumberOfThreads() {
        return threads.size();
    }

    @Override
    public void shutdown() {
        List<LightFutureImpl<?>> pending;
        lock.lock();
        try {
            if (shutdown) {
                pending = List.of();
            } else {
                shutdown = true;
                pending = new ArrayList<>(queue);
                queue.clear();
                taskAvailable.signalAll();
                for (Thread thread : threads) {
                    thread.interrupt();
                }
            }
        } finally {
            lock.unlock();
        }

        for (LightFutureImpl<?> task : pending) {
            task.failDueToShutdown();
        }
        joinThreads();
    }

    void submitFuture(@NonNull LightFutureImpl<?> future) {
        lock.lock();
        try {
            if (shutdown) {
                future.failDueToShutdown();
                return;
            }
            queue.addLast(future);
            taskAvailable.signal();
        } finally {
            lock.unlock();
        }
    }

    private void workerLoop() {
        while (true) {
            LightFutureImpl<?> task = takeTask();
            if (task == null) {
                return;
            }
            task.run();
        }
    }

    private @Nullable LightFutureImpl<?> takeTask() {
        lock.lock();
        try {
            while (true) {
                if (shutdown) {
                    return null;
                }
                LightFutureImpl<?> task = queue.pollFirst();
                if (task != null) {
                    return task;
                }
                try {
                    taskAvailable.await();
                } catch (InterruptedException expected) {
                    if (shutdown) {
                        return null;
                    }
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private void joinThreads() {
        boolean interrupted = false;
        for (Thread thread : threads) {
            if (thread == Thread.currentThread()) {
                continue;
            }
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException expected) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
