package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class FixedThreadPool implements ThreadPool {
    private static final String SHUTDOWN_MESSAGE = "The thread pool is shut down";

    private final WorkQueue workQueue = new WorkQueue();
    private final Thread[] workers;

    public FixedThreadPool(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("The number of threads must be positive");
        }
        workers = new Thread[numberOfThreads];
        for (int index = 0; index < workers.length; index++) {
            workers[index] = new Thread(workQueue::runWorker, "fixed-thread-pool-" + index);
        }
        try {
            for (Thread worker : workers) {
                worker.start();
            }
        } catch (RuntimeException | Error failure) {
            shutdown();
            throw failure;
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        return workQueue.submit(Objects.requireNonNull(supplier));
    }

    @Override
    public int getNumberOfThreads() {
        return workers.length;
    }

    @Override
    public void shutdown() {
        if (workQueue.stop()) {
            for (Thread worker : workers) {
                worker.interrupt();
            }
        }
        Thread caller = Thread.currentThread();
        for (Thread worker : workers) {
            if (worker == caller) {
                return;
            }
        }

        boolean interrupted = false;
        for (Thread worker : workers) {
            while (true) {
                try {
                    worker.join();
                    break;
                } catch (InterruptedException exception) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            caller.interrupt();
        }
    }

    private static final class WorkQueue {
        private final ReentrantLock lock = new ReentrantLock();
        private final Condition workAvailable = lock.newCondition();
        private final Deque<Task<?>> tasks = new ArrayDeque<>();
        private final Set<PoolFuture<?>> running = new HashSet<>();
        private @Nullable IllegalStateException shutdownCause;

        private <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
            lock.lock();
            try {
                if (shutdownCause != null) {
                    throw new IllegalStateException(SHUTDOWN_MESSAGE);
                }
                var future = new PoolFuture<R>(this);
                enqueue(future, supplier);
                return future;
            } finally {
                lock.unlock();
            }
        }

        private <R> void enqueue(PoolFuture<R> future, Supplier<? extends R> supplier) {
            tasks.addLast(new Task<>(future, supplier));
            workAvailable.signal();
        }

        private @Nullable Task<?> take() {
            lock.lock();
            try {
                while (tasks.isEmpty() && shutdownCause == null) {
                    workAvailable.awaitUninterruptibly();
                }
                if (shutdownCause != null) {
                    return null;
                }
                Thread.interrupted();
                var task = tasks.removeFirst();
                running.add(task.future());
                return task;
            } finally {
                lock.unlock();
            }
        }

        private void runWorker() {
            while (true) {
                var task = take();
                if (task == null) {
                    return;
                }
                task.run();
            }
        }

        private boolean stop() {
            lock.lock();
            try {
                if (shutdownCause != null) {
                    return false;
                }
                var cause = new IllegalStateException(SHUTDOWN_MESSAGE);
                shutdownCause = cause;
                Deque<PoolFuture<?>> pending = new ArrayDeque<>();
                for (var task : tasks) {
                    pending.addLast(task.future());
                }
                tasks.clear();
                for (var parent : running) {
                    parent.detachContinuations(pending);
                }
                PoolFuture.failAll(pending, cause);
                workAvailable.signalAll();
                return true;
            } finally {
                lock.unlock();
            }
        }
    }

    private record Task<R>(PoolFuture<R> future, Supplier<? extends R> supplier) {
        private void run() {
            future.compute(supplier);
        }
    }

    private record Continuation<R, U>(PoolFuture<U> future, Function<? super R, ? extends U> fn) {
        private void enqueue(WorkQueue workQueue, R value) {
            workQueue.enqueue(future, () -> fn.apply(value));
        }
    }

    private static final class PoolFuture<R> implements LightFuture<R> {
        private final WorkQueue workQueue;
        private final Condition completed;
        private final List<Continuation<R, ?>> continuations = new ArrayList<>();
        private @Nullable R result;
        private @Nullable Throwable failure;
        private volatile boolean ready;

        private PoolFuture(WorkQueue workQueue) {
            this.workQueue = workQueue;
            completed = workQueue.lock.newCondition();
        }

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            if (!ready) {
                var lock = workQueue.lock;
                lock.lockInterruptibly();
                try {
                    while (!ready) {
                        completed.await();
                    }
                } finally {
                    lock.unlock();
                }
            }
            var cause = failure;
            if (cause != null) {
                throw new LightExecutionException("The task failed", cause);
            }
            return Objects.requireNonNull(result);
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            var future = new PoolFuture<R1>(workQueue);
            var continuation = new Continuation<R, R1>(future, Objects.requireNonNull(function));
            var lock = workQueue.lock;
            lock.lock();
            try {
                var cause = failure != null ? failure : workQueue.shutdownCause;
                var value = result;
                if (cause != null) {
                    future.failure = cause;
                    future.markReady();
                } else if (value != null) {
                    continuation.enqueue(workQueue, value);
                } else {
                    continuations.add(continuation);
                }
            } finally {
                lock.unlock();
            }
            return future;
        }

        private void compute(Supplier<? extends R> supplier) {
            R value;
            try {
                value = Objects.requireNonNull(supplier.get());
            } catch (Throwable cause) {
                var lock = workQueue.lock;
                lock.lock();
                try {
                    Deque<PoolFuture<?>> pending = new ArrayDeque<>();
                    pending.addLast(this);
                    failAll(pending, cause);
                } finally {
                    lock.unlock();
                }
                return;
            }

            workQueue.lock.lock();
            try {
                result = value;
                markReady();
                for (var continuation : continuations) {
                    continuation.enqueue(workQueue, value);
                }
                continuations.clear();
            } finally {
                workQueue.lock.unlock();
            }
        }

        private void markReady() {
            workQueue.running.remove(this);
            ready = true;
            completed.signalAll();
        }

        private void detachContinuations(Deque<PoolFuture<?>> pending) {
            for (var continuation : continuations) {
                pending.addLast(continuation.future());
            }
            continuations.clear();
        }

        private static void failAll(Deque<PoolFuture<?>> pending, Throwable cause) {
            while (!pending.isEmpty()) {
                var future = pending.removeFirst();
                future.failure = cause;
                future.markReady();
                future.detachContinuations(pending);
            }
        }
    }
}
