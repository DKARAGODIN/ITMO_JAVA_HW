package ru.itmo;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class MyThreadPool implements ThreadPool {
    private final Object lock = new Object();
    private final ArrayDeque<Task<?>> queue = new ArrayDeque<>();
    private final Thread[] workers;
    private boolean stopped;

    public MyThreadPool(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("The number of threads must be positive");
        }
        workers = new Thread[numberOfThreads];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Thread(this::work, "pool-worker-" + i);
        }
        for (Thread worker : workers) {
            worker.start();
        }
    }

    @Override
    public <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
        Task<R> task = new Task<>(Objects.requireNonNull(supplier));
        synchronized (lock) {
            if (stopped) {
                throw new IllegalStateException("The pool is shut down");
            }
            queue.addLast(task);
            lock.notifyAll();
        }
        return task;
    }

    @Override
    public int getNumberOfThreads() {
        return workers.length;
    }

    @Override
    public void shutdown() {
        synchronized (lock) {
            if (!stopped) {
                stopped = true;
                failTasks(queue, new IllegalStateException("The pool is shut down"));
                for (Thread worker : workers) {
                    worker.interrupt();
                }
                lock.notifyAll();
            }
        }

        for (Thread worker : workers) {
            if (worker == Thread.currentThread()) {
                return;
            }
        }

        boolean interrupted = false;
        for (Thread worker : workers) {
            while (true) {
                try {
                    worker.join();
                    break;
                } catch (InterruptedException expected) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void work() {
        while (true) {
            Task<?> task;
            synchronized (lock) {
                while (queue.isEmpty() && !stopped) {
                    try {
                        lock.wait();
                    } catch (InterruptedException expected) {
                        // Workers stop only on shutdown.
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

    private void failTasks(ArrayDeque<Task<?>> tasks, Throwable cause) {
        while (!tasks.isEmpty()) {
            Task<?> task = tasks.removeFirst();
            task.fail(cause);
            tasks.addAll(task.continuations);
            task.continuations.clear();
        }
    }

    private final class Task<R> implements LightFuture<R> {
        private final ArrayDeque<Task<?>> continuations = new ArrayDeque<>();
        private @Nullable Supplier<? extends R> supplier;
        private @Nullable R result;
        private @Nullable Throwable failure;
        private boolean ready;

        private Task(Supplier<? extends R> supplier) {
            this.supplier = supplier;
        }

        private void fail(Throwable cause) {
            failure = cause;
            supplier = null;
            ready = true;
        }

        private void run() {
            R value;
            try {
                value = Objects.requireNonNull(Objects.requireNonNull(supplier).get());
            } catch (Throwable cause) {
                synchronized (lock) {
                    fail(cause);
                    failTasks(continuations, cause);
                    lock.notifyAll();
                }
                return;
            }

            synchronized (lock) {
                result = value;
                supplier = null;
                ready = true;
                if (stopped) {
                    failTasks(continuations, new IllegalStateException("The pool is shut down"));
                } else {
                    queue.addAll(continuations);
                    continuations.clear();
                }
                lock.notifyAll();
            }
        }

        @Override
        public boolean isReady() {
            synchronized (lock) {
                return ready;
            }
        }

        @Override
        public R get() throws LightExecutionException, InterruptedException {
            synchronized (lock) {
                while (!ready) {
                    lock.wait();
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
            Task<R1> next = new Task<>(() -> function.apply(Objects.requireNonNull(result)));
            synchronized (lock) {
                if (failure != null) {
                    next.fail(failure);
                } else if (stopped) {
                    next.fail(new IllegalStateException("The pool is shut down"));
                } else if (!ready) {
                    continuations.addLast(next);
                } else {
                    queue.addLast(next);
                    lock.notifyAll();
                }
            }
            return next;
        }
    }
}
