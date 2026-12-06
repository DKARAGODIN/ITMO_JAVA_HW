package ru.itmo;

import java.util.ArrayDeque;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class FixedThreadPool implements ThreadPool {

    private final Thread[] fixedWorkers;
    private final ArrayDeque<PoolTask<?>> tasks = new ArrayDeque<>();
    private boolean stopped;


    public FixedThreadPool(int numbersOfThreads) {

        this.fixedWorkers = new Thread[numbersOfThreads];

        for (int i = 0; i < numbersOfThreads; i++) {
            fixedWorkers[i] = new Thread(() -> runWorker());
            fixedWorkers[i].start();
        }
    }


    public void runWorker() {
        while (true) {
            Runnable task;
            synchronized (tasks) {
                while (tasks.isEmpty() && !stopped) {
                    try {
                        tasks.wait();
                    } catch (InterruptedException e) {
                        return;
                    }

                }
                if (stopped) {
                    return;
                }
                task = tasks.removeFirst();
            }
            task.run();

        }
    }


    private class PoolTask<R> implements Runnable, LightFuture<R> {
        private final Supplier<? extends R> supplier;
        private boolean ready;
        private @Nullable R result;
        private @Nullable Throwable failure;
        private final ArrayDeque<PoolTask<?>> nextTask = new ArrayDeque<>();


        @Override
        public synchronized boolean isReady() {
            return this.ready;
        }

        private void complete(@Nullable R value, @Nullable Throwable cause) {
            ArrayDeque<PoolTask<?>> children;

            synchronized (this) {
                result = value;
                failure = cause;
                ready = true;

                children = new ArrayDeque<>(nextTask);
                nextTask.clear();
                notifyAll();
            }

            for (PoolTask<?> child : children) {
                if (cause == null) {
                    putInQ(child);
                } else {
                    child.complete(null, cause);
                }
            }
        }

        @Override
        public void run() {
            R value;
            try {
                value = supplier.get();
            } catch (Throwable cause) {
                complete(null, cause);
                return;
            }
            complete(value, null);
        }

        @Override
        public synchronized @NonNull R get() throws LightExecutionException, InterruptedException {
            while (!ready) {
                wait();
            }
            if (failure != null) {
                throw new LightExecutionException(failure);
            }
            if (result == null) {
                throw new LightExecutionException("Returned null");
            }
            return result;
        }

        @Override
        public @NonNull <R1> LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            PoolTask<R1> child = new PoolTask<>(() -> function.apply(finalVal()));

            Throwable cause;
            synchronized (this) {
                if (!ready) {
                    nextTask.addLast(child);
                    return child;
                }
                cause = failure;
            }
            if (cause == null) {
                putInQ(child);
            } else {
                child.complete(null, cause);
            }
            return child;
        }

        public synchronized R finalVal() {
            if (result == null) {
                throw new IllegalStateException("Returned null");
            }
            return result;
        }


        public PoolTask(Supplier<? extends R> supplier) {
            this.supplier = supplier;
        }
    }

    @Override
    public @NonNull <R> LightFuture<R> submit(Supplier<? extends R> supplier) {
        PoolTask<R> task = new PoolTask<>(supplier);
        putInQ(task);
        return task;
    }

    private void putInQ(PoolTask<?> task) {
        synchronized (tasks) {
            if (!stopped) {
                tasks.addLast(task);
                tasks.notify();
                return;
            }
        }
        task.complete(null, new Exception("Pool stopped"));
    }

    @Override
    public void shutdown() {
        synchronized (tasks) {
            stopped = true;
            while (!tasks.isEmpty()) {
                tasks.removeFirst().complete(null, new Exception("Pool stopped"));
            }
        }
        for (Thread worker : fixedWorkers) {
            worker.interrupt();
        }

        boolean interrupted = false;
        for (Thread worker : fixedWorkers) {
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

    @Override
    public int getNumberOfThreads() {
        return fixedWorkers.length;
    }


}
