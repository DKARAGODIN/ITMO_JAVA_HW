package ru.itmo;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class ThreadPoolImpl implements ThreadPool {
    private final ArrayDeque<Task<?>> queue = new ArrayDeque<>();
    private final Thread[] workers;
    private boolean stopped;

    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("Number of threads must be positive");
        }
        workers = new Thread[numberOfThreads];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Thread(this::work, "light-threadpool-worker-" + i);
        }
        for (Thread worker : workers) {
            worker.start();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return workers.length;
    }

    @Override
    public synchronized <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        Task<R> task = new Task<>(this, Objects.requireNonNull(supplier));
        enqueue(task);
        notifyAll();
        return task;
    }

    @Override
    public void shutdown() {
        for (Thread worker : workers) {
            if (worker == Thread.currentThread()) {
                throw new IllegalStateException("A worker thread cannot issue a shutdown");
            }
        }
        stopWorkers();
        joinWorkers();
    }

    private synchronized void stopWorkers() {
        if (stopped) {
            return;
        }
        stopped = true;
        for (Thread worker : workers) {
            worker.interrupt();
        }
        while (!queue.isEmpty()) {
            fail(queue.removeFirst(), shutdownFailure());
        }
        notifyAll();
    }

    private boolean joinWorker(Thread worker) {
        while (true) {
            try {
                worker.join();
                return false;
            } catch (InterruptedException exception) {
                return true;
            }
        }
    }

    private void joinWorkers() {
        boolean interrupted = false;
        for (Thread worker : workers) {
            interrupted |= joinWorker(worker);
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void work() {
        while (true) {
            Task<?> task;
            synchronized (this) {
                while (queue.isEmpty() && !stopped) {
                    try {
                        wait();
                    } catch (InterruptedException ignored) {
                        continue;
                    }
                }
                if (stopped) {
                    return;
                }
                Thread.interrupted();
                task = queue.removeFirst();
            }
            task.run();
        }
    }

    private void enqueue(Task<?> task) {
        if (stopped) {
            fail(task, shutdownFailure());
            return;
        }
        queue.addLast(task);
    }

    private static IllegalStateException shutdownFailure() {
        return new IllegalStateException("Thread pool is shut down");
    }

    private void fail(Task<?> task, Throwable failure) {
        ArrayDeque<Task<?>> pending = task.markFailed(failure);
        if (pending == null) {
            return;
        }
        while (!pending.isEmpty()) {
            ArrayDeque<Task<?>> children = pending.removeFirst().markFailed(failure);
            if (children != null) {
                pending.addAll(children);
            }
        }
    }

    private static final class Task<R> implements LightFuture<R> {
        private final ThreadPoolImpl pool;
        private @Nullable Supplier<? extends R> supplier;
        private @Nullable R result;
        private @Nullable Throwable failure;
        private @Nullable ArrayDeque<Task<?>> children;
        private boolean ready;

        private Task(ThreadPoolImpl pool, Supplier<? extends R> supplier) {
            this.pool = pool;
            this.supplier = supplier;
        }

        private void run() {
            R value;
            try {
                value = Objects.requireNonNull(Objects.requireNonNull(supplier).get());
            } catch (Throwable exception) {
                synchronized (pool) {
                    pool.fail(this, exception);
                    pool.notifyAll();
                }
                return;
            }
            synchronized (pool) {
                supplier = null;
                result = value;
                ready = true;
                ArrayDeque<Task<?>> dependents = children;
                children = null;
                pool.notifyAll();
                if (dependents == null) {
                    return;
                }
                for (Task<?> dependent : dependents) {
                    pool.enqueue(dependent);
                }
            }
        }

        private @Nullable ArrayDeque<Task<?>> markFailed(Throwable exception) {
            supplier = null;
            failure = exception;
            ready = true;
            ArrayDeque<Task<?>> dependents = children;
            children = null;
            return dependents;
        }

        @Override
        public boolean isReady() {
            synchronized (pool) {
                return ready;
            }
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            synchronized (pool) {
                while (!ready) {
                    pool.wait();
                }
                if (failure != null) {
                    throw new LightExecutionException(failure);
                }
                return Objects.requireNonNull(result);
            }
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            Objects.requireNonNull(function);
            Task<R1> child = new Task<>(pool, () -> function.apply(Objects.requireNonNull(result)));
            synchronized (pool) {
                if (failure != null) {
                    pool.fail(child, failure);
                    return child;
                }
                if (ready || pool.stopped) {
                    pool.enqueue(child);
                    pool.notifyAll();
                    return child;
                }
                if (children == null) {
                    children = new ArrayDeque<>();
                }
                children.addLast(child);
                return child;
            }
        }
    }
}
