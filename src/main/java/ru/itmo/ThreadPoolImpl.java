package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class ThreadPoolImpl implements ThreadPool {
    private final List<Thread> workers;
    private final Queue<LightFutureImpl<?>> queue = new ArrayDeque<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notEmpty = lock.newCondition();
    private volatile boolean isShutdown = false;
    private final AtomicBoolean started = new AtomicBoolean(false);

    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("Number of threads must be positive");
        }
        this.workers = new ArrayList<>(numberOfThreads);
        for (int i = 0; i < numberOfThreads; i++) {
            Thread worker = new Thread(this::workerLoop, "light-pool-worker-" + i);
            workers.add(worker);
        }
    }

    private void workerLoop() {
        while (!isShutdown) {
            LightFutureImpl<?> task;
            lock.lock();
            try {
                while (queue.isEmpty() && !isShutdown) {
                    notEmpty.await();
                }
                if (isShutdown) {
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

    @Override
    public @NonNull <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
        Objects.requireNonNull(supplier, "Supplier must not be null");
        LightFutureImpl<R> task = new LightFutureImpl<>(supplier);
        enqueue(task);
        return task;
    }

    @Override
    public void shutdown() {
        List<LightFutureImpl<?>> remainingTasks;
        lock.lock();
        try {
            if (isShutdown) {
                return;
            }
            isShutdown = true;
            remainingTasks = new ArrayList<>(queue);
            queue.clear();
            for (Thread worker : workers) {
                worker.interrupt();
            }
        } finally {
            lock.unlock();
        }

        for (LightFutureImpl<?> task : remainingTasks) {
            task.completeExceptionally(
                    new IllegalStateException("Task cancelled due to pool shutdown")
            );
        }

        for (Thread worker : workers) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public int getNumberOfThreads() {
        return workers.size();
    }

    private void enqueue(LightFutureImpl<?> task) {
        lock.lock();
        try {
            if (isShutdown) {
                task.completeExceptionally(new IllegalStateException("ThreadPool is shut down"));
                return;
            }
            ensureStarted();
            queue.add(task);
            notEmpty.signal();
        } finally {
            lock.unlock();
        }
    }

    private void ensureStarted() {
        if (started.compareAndSet(false, true)) {
            for (Thread worker : workers) {
                worker.start();
            }
        }
    }

    private class LightFutureImpl<R> implements LightFuture<R> {
        private enum State {
            NEW, SUCCESS, FAILED
        }

        private final Supplier<? extends R> supplier;
        private final ReentrantLock stateLock = new ReentrantLock();
        private final Condition finished = stateLock.newCondition();
        private final List<Runnable> callbacks = new ArrayList<>();

        private LightFutureImpl.State state = LightFutureImpl.State.NEW;
        private @Nullable R result;
        private @Nullable Throwable exception;

        LightFutureImpl(Supplier<? extends R> supplier) {
            this.supplier = supplier;
        }

        void run() {
            stateLock.lock();
            try {
                if (state != State.NEW) {
                    return;
                }
            } finally {
                stateLock.unlock();
            }

            try {
                R value = supplier.get();
                complete(value);
            } catch (UpstreamException e) {
                completeExceptionally(Objects.requireNonNullElse(e.getCause(), e));
            } catch (Throwable t) {
                completeExceptionally(t);
            }
        }

        void completeExceptionally(Throwable t) {
            List<Runnable> toRun;
            stateLock.lock();
            try {
                if (state != LightFutureImpl.State.NEW) {
                    return;
                }
                this.exception = t;
                this.state = LightFutureImpl.State.FAILED;
                finished.signalAll();
                toRun = new ArrayList<>(callbacks);
                callbacks.clear();
            } finally {
                stateLock.unlock();
            }
            for (Runnable callback : toRun) {
                callback.run();
            }
        }


        @Override
        public boolean isReady() {
            stateLock.lock();
            try {
                return state != LightFutureImpl.State.NEW;
            } finally {
                stateLock.unlock();
            }
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            stateLock.lock();
            try {
                while (state == LightFutureImpl.State.NEW) {
                    finished.await();
                }
                if (state == LightFutureImpl.State.FAILED) {
                    throw new LightExecutionException(Objects.requireNonNull(exception));
                }
                return Objects.requireNonNull(result);
            } finally {
                stateLock.unlock();
            }
        }

        @Override
        public @NonNull <R1> LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            Objects.requireNonNull(function, "Function must not be null");

            LightFutureImpl<R1> nextTask = new LightFutureImpl<>(() -> {
                State currentState;
                R currentResult;
                Throwable currentException;
                stateLock.lock();
                try {
                    currentState = state;
                    currentResult = result;
                    currentException = exception;
                } finally {
                    stateLock.unlock();
                }

                if (currentState == State.FAILED) {
                    throw new UpstreamException(Objects.requireNonNull(currentException));
                }
                return function.apply(Objects.requireNonNull(currentResult));
            });
            Runnable scheduleNext = () -> enqueue(nextTask);

            boolean runImmediately = false;
            stateLock.lock();
            try {
                if (state == LightFutureImpl.State.NEW) {
                    callbacks.add(scheduleNext);
                } else {
                    runImmediately = true;
                }
            } finally {
                stateLock.unlock();
            }

            if (runImmediately) {
                scheduleNext.run();
            }

            return nextTask;
        }

        private void complete(@Nullable R value) {
            if (value == null) {
                completeExceptionally(new NullPointerException("Task result must not be null"));
                return;
            }
            List<Runnable> toRun;
            stateLock.lock();
            try {
                if (state != LightFutureImpl.State.NEW) {
                    return;
                }
                this.result = value;
                this.state = LightFutureImpl.State.SUCCESS;
                finished.signalAll();
                toRun = new ArrayList<>(callbacks);
                callbacks.clear();
            } finally {
                stateLock.unlock();
            }
            for (Runnable callback : toRun) {
                callback.run();
            }
        }
    }

    private static final class UpstreamException extends RuntimeException {
        UpstreamException(Throwable cause) {
            super(cause);
        }
    }
}
