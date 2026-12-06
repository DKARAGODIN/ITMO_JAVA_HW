package ru.itmo.impl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import ru.itmo.LightExecutionException;
import ru.itmo.LightFuture;
import ru.itmo.ThreadPool;

public final class ThreadPoolImpl implements ThreadPool {
    private final Object monitor = new Object();
    private final ArrayDeque<Task<?>> tasks = new ArrayDeque<>();
    private final List<Thread> workers = new ArrayList<>();
    private final int numberOfThreads;
    private boolean isShutdown;

    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException();
        }
        this.numberOfThreads = numberOfThreads;

        for (int i = 0; i < numberOfThreads; i++) {
            Thread worker = new Thread(this::workerLoop);
            worker.start();
            workers.add(worker);
        }
    }

    @Override
    public int getNumberOfThreads() {
        return numberOfThreads;
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        Task<R> task = new Task<>(supplier);
        enqueue(task);
        return task;
    }

    @Override
    public void shutdown() {
        List<Task<?>> tasksToCancel;
        synchronized (monitor) {
            isShutdown = true;
            tasksToCancel = new ArrayList<>(tasks);
            tasks.clear();

            for (Thread worker : workers) {
                worker.interrupt();
            }
        }

        for (Task<?> task : tasksToCancel) {
            task.fail(new InterruptedException("Thread pool was shut down"));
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

    private void workerLoop() {
        while (true) {
            Task<?> task;
            synchronized (monitor) {
                while (tasks.isEmpty() && !isShutdown) {
                    try {
                        monitor.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (isShutdown) {
                    return;
                }
                task = tasks.removeFirst();
            }
            task.run();
        }
    }

    private void enqueue(Task<?> task) {
        synchronized (monitor) {
            if (!isShutdown) {
                tasks.addLast(task);
                monitor.notify();
                return;
            }
        }
        task.fail(new IllegalStateException("Thread pool was shut down"));
    }

    private final class Task<R> implements Runnable, LightFuture<R> {
        private final Object taskMonitor = new Object();
        private final Supplier<? extends R> supplier;
        private @Nullable R result;
        private @Nullable Throwable failure;
        private boolean ready;
        private final List<Task<?>> continuations = new ArrayList<>();

        Task(Supplier<? extends R> supplier) {
            this.supplier = supplier;
        }

        @Override
        public void run() {
            R taskResult = null;
            Throwable taskFailure = null;
            try {
                taskResult = Objects.requireNonNull(supplier.get());
            } catch (Throwable e) {
                taskFailure = e;
            }

            complete(taskResult, taskFailure);
        }

        @Override
        public boolean isReady() {
            synchronized (taskMonitor) {
                return ready;
            }
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            synchronized (taskMonitor) {
                while (!ready) {
                    taskMonitor.wait();
                }
                if (failure != null) {
                    throw new LightExecutionException(failure);
                }
                return Objects.requireNonNull(result);
            }
        }

        private void fail(Throwable cause) {
            complete(null, cause);
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(
                Function<? super R, ? extends R1> function) {
            Task<R1> continuation = new Task<>(
                    () -> function.apply(Objects.requireNonNull(result))
            );

            Throwable previousFailure;
            synchronized (taskMonitor) {
                if (!ready) {
                    continuations.add(continuation);
                    return continuation;
                }
                previousFailure = failure;
            }
            if (previousFailure == null) {
                enqueue(continuation);
            } else  {
                continuation.fail(previousFailure);
            }
            return continuation;
        }

        private void complete(@Nullable R taskResult, @Nullable Throwable taskFailure) {
            List<Task<?>> tasksToContinue;
            synchronized (taskMonitor) {
                if (ready) {
                    return;
                }
                result = taskResult;
                failure = taskFailure;
                ready = true;
                tasksToContinue = new ArrayList<>(continuations);
                continuations.clear();
                taskMonitor.notifyAll();
            }
            for (Task<?> continuation : tasksToContinue) {
                if (taskFailure == null) {
                    enqueue(continuation);
                } else {
                    continuation.fail(taskFailure);
                }
            }
        }
    }
}