package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class ThreadPoolImpl implements ThreadPool {
    private final Object queueMonitor = new Object();
    private final ArrayDeque<FutureTask<?>> tasks = new ArrayDeque<>();
    private final Thread[] workers;
    private boolean shutdown;

    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("The number of threads must be positive");
        }
        workers = new Thread[numberOfThreads];
        for (int i = 0; i < numberOfThreads; i++) {
            workers[i] = new Thread(this::work);
            workers[i].start();
        }
    }

    @Override
    public <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
        Objects.requireNonNull(supplier);
        FutureTask<R> task = new FutureTask<>(this, supplier::get);
        enqueue(task);
        return task;
    }

    @Override
    public int getNumberOfThreads() {
        return workers.length;
    }

    @Override
    public void shutdown() {
        List<FutureTask<?>> pendingTasks;
        synchronized (queueMonitor) {
            shutdown = true;
            pendingTasks = new ArrayList<>(tasks);
            tasks.clear();
            queueMonitor.notifyAll();
        }
        for (FutureTask<?> task : pendingTasks) {
            task.fail(new IllegalStateException("The task was not started before shutdown"));
        }
        for (Thread worker : workers) {
            worker.interrupt();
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

    private void enqueue(FutureTask<?> task) {
        boolean rejected;
        synchronized (queueMonitor) {
            rejected = shutdown;
            if (!rejected) {
                tasks.addLast(task);
                queueMonitor.notify();
            }
        }
        if (rejected) {
            task.fail(new IllegalStateException("The thread pool is shut down"));
        }
    }

    private void work() {
        while (true) {
            FutureTask<?> task;
            synchronized (queueMonitor) {
                while (tasks.isEmpty() && !shutdown) {
                    try {
                        queueMonitor.wait();
                    } catch (InterruptedException exception) {
                        if (shutdown) {
                            return;
                        }
                    }
                }
                if (shutdown) {
                    return;
                }
                task = tasks.removeFirst();
            }
            task.execute();
        }
    }

    @FunctionalInterface
    private interface Computation<R> {
        R run() throws Throwable;
    }

    private static final class FutureTask<R> implements LightFuture<R> {
        private final ThreadPoolImpl pool;
        private final Computation<? extends R> computation;
        private final Object resultMonitor = new Object();
        private final List<Runnable> dependents = new ArrayList<>();
        private boolean ready;
        private @Nullable R result;
        private @Nullable Throwable failure;

        private FutureTask(ThreadPoolImpl pool, Computation<? extends R> computation) {
            this.pool = pool;
            this.computation = computation;
        }

        @Override
        public boolean isReady() {
            synchronized (resultMonitor) {
                return ready;
            }
        }

        @Override
        public R get() throws LightExecutionException, InterruptedException {
            synchronized (resultMonitor) {
                while (!ready) {
                    resultMonitor.wait();
                }
                if (failure != null) {
                    throw new LightExecutionException(failure);
                }
                return Objects.requireNonNull(result);
            }
        }

        @Override
        public <R1> LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            Objects.requireNonNull(function);
            FutureTask<R1> dependent = new FutureTask<>(pool, () -> {
                R value;
                synchronized (resultMonitor) {
                    if (failure != null) {
                        throw failure;
                    }
                    value = Objects.requireNonNull(result);
                }
                return Objects.requireNonNull(function.apply(value));
            });
            whenReady(() -> pool.enqueue(dependent));
            return dependent;
        }

        private void execute() {
            try {
                complete(Objects.requireNonNull(computation.run()), null);
            } catch (Throwable exception) {
                complete(null, exception);
            }
        }

        private void fail(Throwable exception) {
            complete(null, exception);
        }

        private void complete(@Nullable R value, @Nullable Throwable exception) {
            List<Runnable> callbacks;
            synchronized (resultMonitor) {
                if (ready) {
                    return;
                }
                result = value;
                failure = exception;
                ready = true;
                callbacks = new ArrayList<>(dependents);
                dependents.clear();
                resultMonitor.notifyAll();
            }
            for (Runnable callback : callbacks) {
                callback.run();
            }
        }

        private void whenReady(Runnable callback) {
            boolean executeImmediately;
            synchronized (resultMonitor) {
                executeImmediately = ready;
                if (!executeImmediately) {
                    dependents.add(callback);
                }
            }
            if (executeImmediately) {
                callback.run();
            }
        }
    }
}
