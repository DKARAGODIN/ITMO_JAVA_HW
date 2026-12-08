package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class ThreadPoolImpl implements ThreadPool {
    private final Thread[] workers;
    private final Queue<Task<?>> taskQueue = new ArrayDeque<>();
    private final ReentrantLock poolLock = new ReentrantLock();
    private final Condition notEmpty = poolLock.newCondition();
    private boolean isShutdown = false;

    private ThreadPoolImpl(int numberOfThreads) {
        this.workers = new Thread[numberOfThreads];
        for (int i = 0; i < numberOfThreads; i++) {
            workers[i] = new Thread(this::workerLoop, "thread-pool-worker-" + i);
        }
    }

    public static ThreadPoolImpl create(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException(
                    "Number of threads must be positive: " + numberOfThreads);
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
        Objects.requireNonNull(supplier, "supplier must not be null");
        Task<R> task = new Task<>(supplier);
        enqueue(task);
        return task;
    }

    @Override
    public void shutdown() {
        List<Task<?>> pendingTasks;
        poolLock.lock();
        try {
            if (isShutdown) {
                return;
            }
            isShutdown = true;
            pendingTasks = new ArrayList<>(taskQueue);
            taskQueue.clear();
            notEmpty.signalAll();
        } finally {
            poolLock.unlock();
        }

        for (Thread worker : workers) {
            worker.interrupt();
        }

        for (Task<?> task : pendingTasks) {
            task.fail(new LightExecutionException("ThreadPool was shut down before task started"));
        }

        boolean interrupted = false;
        for (Thread worker : workers) {
            while (true) {
                try {
                    worker.join();
                    break;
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

    private void enqueue(Task<?> task) {
        boolean rejected = false;
        poolLock.lock();
        try {
            if (isShutdown) {
                rejected = true;
            } else {
                taskQueue.add(task);
                notEmpty.signal();
            }
        } finally {
            poolLock.unlock();
        }

        if (rejected) {
            task.fail(new LightExecutionException("ThreadPool is already shut down"));
        }
    }

    private void workerLoop() {
        while (true) {
            Task<?> task;
            poolLock.lock();
            try {
                while (taskQueue.isEmpty() && !isShutdown) {
                    notEmpty.await();
                }
                if (isShutdown) {
                    return;
                }
                task = taskQueue.poll();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                poolLock.unlock();
            }

            if (task != null) {
                task.execute();
            }
        }
    }

    private final class Task<R> implements LightFuture<R> {
        private final Supplier<? extends R> supplier;
        private final ReentrantLock taskLock = new ReentrantLock();
        private final Condition doneCondition = taskLock.newCondition();
        private final List<Runnable> continuations = new ArrayList<>();

        private boolean ready = false;
        private @Nullable R result;
        private @Nullable LightExecutionException exception;

        private Task(Supplier<? extends R> supplier) {
            this.supplier = supplier;
        }

        @Override
        public boolean isReady() {
            taskLock.lock();
            try {
                return ready;
            } finally {
                taskLock.unlock();
            }
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            taskLock.lock();
            try {
                while (!ready) {
                    doneCondition.await();
                }
                if (exception != null) {
                    throw exception;
                }
                if (result == null) {
                    throw new LightExecutionException("Task completed with null result");
                }
                return result;
            } finally {
                taskLock.unlock();
            }
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            Objects.requireNonNull(function, "function must not be null");
            Task<R1> nextTask = new Task<>(() -> {
                R parentResult = getCompletedResult();
                return function.apply(parentResult);
            });

            Runnable trigger = () -> {
                LightExecutionException parentError = getCompletedException();
                if (parentError != null) {
                    nextTask.fail(parentError);
                } else {
                    enqueue(nextTask);
                }
            };

            boolean alreadyReady;
            taskLock.lock();
            try {
                if (ready) {
                    alreadyReady = true;
                } else {
                    continuations.add(trigger);
                    alreadyReady = false;
                }
            } finally {
                taskLock.unlock();
            }

            if (alreadyReady) {
                trigger.run();
            }
            return nextTask;
        }

        private void execute() {
            try {
                R value = supplier.get();
                if (value == null) {
                    fail(new LightExecutionException(
                            new NullPointerException("Task supplier returned null")));
                } else {             
                    complete(value);
                }
            } catch (RuntimeException e) {
                fail(new LightExecutionException(e));
            }
        }

        private void complete(@NonNull R value) {
            List<Runnable> toRun;
            taskLock.lock();
            try {
                if (ready) {
                    return;
                }
                this.result = value;
                this.ready = true;
                doneCondition.signalAll();
                toRun = new ArrayList<>(continuations);
                continuations.clear();
            } finally {
                taskLock.unlock();
            }

            for (Runnable continuation : toRun) {
                continuation.run();
            }
        }

        private void fail(LightExecutionException error) {
            List<Runnable> toRun;
            taskLock.lock();
            try {
                if (ready) {
                    return;
                }
                this.exception = error;
                this.ready = true;
                doneCondition.signalAll();
                toRun = new ArrayList<>(continuations);
                continuations.clear();
            } finally {
                taskLock.unlock();
            }

            for (Runnable continuation : toRun) {
                continuation.run();
            }
        }

        private @NonNull R getCompletedResult() {
            taskLock.lock();
            try {
                if (result == null) {
                    throw new IllegalStateException("Result is not available");
                }
                return result;
            } finally {
                taskLock.unlock();
            }
        }

        private @Nullable LightExecutionException getCompletedException() {
            taskLock.lock();
            try {
                return exception;
            } finally {
                taskLock.unlock();
            }
        }
    }
}
