package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;

public final class ThreadPoolImpl implements ThreadPool {
    private final Object lock = new Object();
    private final Deque<LightFutureImpl<?>> queue = new ArrayDeque<>();
    private final List<Thread> workers = new ArrayList<>();
    private final int numberOfThreads;

    private boolean shutdown;

    /** Creates a pool with a fixed number of worker threads. */
    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException(
                    "Number of threads must be positive: " + numberOfThreads);
        }
        this.numberOfThreads = numberOfThreads;
        for (int i = 0; i < numberOfThreads; i++) {
            Thread worker = new Thread(this::workerLoop, "light-pool-" + i);
            workers.add(worker);
            worker.start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(@NonNull Supplier<? extends R> supplier) {
        LightFutureImpl<R> future = new LightFutureImpl<>(supplier, this);
        if (!enqueue(future)) {
            future.cancel("Pool was shut down before the task started");
        }
        return future;
    }

    @Override
    public void shutdown() {
        List<LightFutureImpl<?>> pending;
        synchronized (lock) {
            shutdown = true;
            pending = new ArrayList<>(queue);
            queue.clear();
            lock.notifyAll();
        }
        for (LightFutureImpl<?> future : pending) {
            future.cancel("Task was not started before shutdown");
        }
        for (Thread worker : workers) {
            if (worker != Thread.currentThread()) {
                worker.interrupt();
            }
        }
        boolean interrupted = false;
        for (Thread worker : workers) {
            while (worker.isAlive() && worker != Thread.currentThread()) {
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
        return numberOfThreads;
    }

    boolean enqueue(@NonNull LightFutureImpl<?> future) {
        synchronized (lock) {
            if (shutdown) {
                return false;
            }
            queue.addLast(future);
            lock.notifyAll();
            return true;
        }
    }

    private void workerLoop() {
        while (true) {
            LightFutureImpl<?> task;
            synchronized (lock) {
                while (queue.isEmpty() && !shutdown) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (shutdown) {
                    return;
                }
                task = queue.removeFirst();
            }
            task.run();
        }
    }
}
