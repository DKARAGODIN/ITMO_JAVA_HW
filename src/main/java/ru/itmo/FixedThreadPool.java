package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class FixedThreadPool implements ThreadPool {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition workAvailable = lock.newCondition();
    private final ArrayDeque<Task<?>> queue = new ArrayDeque<>();
    private final Thread[] workers;
    private boolean closed;

    public FixedThreadPool(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException();
        }
        workers = new Thread[numberOfThreads];
        for (int i = 0; i < workers.length; ++i) {
            workers[i] = new Thread(this::runWorker);
        }
        for (Thread worker : workers) {
            worker.start();
        }
    }

    @Override
    public <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
        Task<R> task = new Task<>(supplier);
        lock.lock();
        try {
            enqueue(task);
            return task;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return workers.length;
    }

    @Override
    public void shutdown() {
        lock.lock();
        try {
            if (!closed) {
                closed = true;
                for (Thread worker : workers) {
                    worker.interrupt();
                }
                while (!queue.isEmpty()) {
                    fail(queue.removeFirst(), new IllegalStateException());
                }
                workAvailable.signalAll();
            }
        } finally {
            lock.unlock();
        }
        for (Thread worker : workers) {
            if (worker == Thread.currentThread()) {
                return;
            }
        }

        boolean interrupted = false;
        for (Thread worker : workers) {
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException exception) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void runWorker() {
        Task<?> task;
        while (true) {
            lock.lock();
            try {
                while (!closed && queue.isEmpty()) {
                    workAvailable.awaitUninterruptibly();
                }
                if (closed) {
                    return;
                }
                Thread.interrupted();
                task = queue.removeFirst();
            } finally {
                lock.unlock();
            }
            task.execute();
        }
    }

    private void enqueue(Task<?> task) {
        if (closed) {
            fail(task, new IllegalStateException());
            return;
        }
        queue.addLast(task);
        workAvailable.signal();
    }

    private void fail(Task<?> task, Throwable cause) {
        ArrayDeque<Task<?>> remaining = new ArrayDeque<>();
        remaining.addLast(task);
        while (!remaining.isEmpty()) {
            Task<?> failed = remaining.removeFirst();
            failed.computation = null;
            failed.failure = cause;
            remaining.addAll(failed.continuations);
            failed.continuations.clear();
            failed.finished.signalAll();
        }
    }

    private final class Task<R> implements LightFuture<R> {
        private final Condition finished = lock.newCondition();
        private final List<Task<?>> continuations = new ArrayList<>();
        private @Nullable Supplier<? extends R> computation;
        private @Nullable R result;
        private @Nullable Throwable failure;

        private Task(Supplier<? extends R> supplier) {
            computation = supplier;
        }

        @Override
        public boolean isReady() {
            lock.lock();
            try {
                return result != null || failure != null;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            if (!lock.tryLock()) {
                lock.lockInterruptibly();
            }
            try {
                while (result == null && failure == null) {
                    finished.await();
                }
                if (failure != null) {
                    throw new LightExecutionException(failure);
                }
                return Objects.requireNonNull(result);
            } finally {
                lock.unlock();
            }
        }

        @Override
        public <R1> LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            ReentrantLock lock1 = lock; 
            lock1.lock();
            try {
                Task<R1> child = new Task<>(() -> function.apply(Objects.requireNonNull(result)));
                if (result != null) {
                    enqueue(child);
                } else if (failure != null) {
                    fail(child, failure);
                } else {
                    continuations.add(child);
                }
                return child;
            } finally {
                lock1.unlock();
            }
        }

        private void execute() {
            Supplier<? extends R> supplier = Objects.requireNonNull(computation);
            computation = null;
            R value;
            try {
                value = Objects.requireNonNull(supplier.get());
            } catch (Throwable cause) {
                lock.lock();
                try {
                    fail(this, cause);
                } finally {
                    lock.unlock();
                }
                return;
            }

            lock.lock();
            try {
                result = value;
                for (Task<?> continuation : continuations) {
                    enqueue(continuation);
                }
                continuations.clear();
                finished.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }
}
