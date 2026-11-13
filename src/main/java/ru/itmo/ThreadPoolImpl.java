package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class ThreadPoolImpl implements ThreadPool {
    private final Object lock = new Object();
    private final ArrayDeque<LightFutureImpl<?>> queue = new ArrayDeque<>();
    private final List<Thread> workers = new ArrayList<>();
    private final int numberOfThreads;
    private boolean isShutdown;

    public ThreadPoolImpl(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException("Number of threads must be positive");
        }
        this.numberOfThreads = numberOfThreads;
        for (int i = 0; i < numberOfThreads; i++) {
            Thread worker = new Thread(this::runWorker, "thread-pool-worker-" + i);
            workers.add(worker);
            worker.start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        Objects.requireNonNull(supplier);
        LightFutureImpl<R> future = new LightFutureImpl<>(this, supplier);
        synchronized (lock) {
            if (isShutdown) {
                throw new IllegalStateException("Thread pool is shut down");
            }
            queue.add(future);
            lock.notify();
        }
        return future;
    }

    @Override
    public void shutdown() {
        List<LightFutureImpl<?>> cancelledTasks;
        synchronized (lock) {
            if (!isShutdown) {
                isShutdown = true;
                for (Thread worker : workers) {
                    worker.interrupt();
                }
            }
            cancelledTasks = new ArrayList<>(queue);
            queue.clear();
        }

        for (LightFutureImpl<?> task : cancelledTasks) {
            task.fail(new IllegalStateException("Task was cancelled by thread pool shutdown"));
        }

        boolean wasInterrupted = false;
        for (Thread worker : workers) {
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException e) {
                    wasInterrupted = true;
                }
            }
        }
        if (wasInterrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return numberOfThreads;
    }

    private void runWorker() {
        try {
            while (true) {
                LightFutureImpl<?> task;
                synchronized (lock) {
                    while (queue.isEmpty() && !isShutdown) {
                        lock.wait();
                    }
                    if (isShutdown) {
                        return;
                    }
                    task = queue.removeFirst();
                }
                task.run();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void enqueueContinuation(LightFutureImpl<?> future) {
        synchronized (lock) {
            if (!isShutdown) {
                queue.add(future);
                lock.notify();
                return;
            }
        }
        future.fail(new IllegalStateException("Task was cancelled by thread pool shutdown"));
    }

    private static final class LightFutureImpl<R> implements LightFuture<R> {
        private final ThreadPoolImpl pool;
        private final Object monitor = new Object();
        private final List<Runnable> continuations = new ArrayList<>();
        private @Nullable Runnable action;
        private @Nullable R result;
        private @Nullable Throwable failure;
        private boolean ready;

        LightFutureImpl(ThreadPoolImpl pool, Supplier<? extends R> supplier) {
            this.pool = pool;
            action = () -> execute(supplier);
        }

        private LightFutureImpl(ThreadPoolImpl pool) {
            this.pool = pool;
        }

        static <P, R1> LightFutureImpl<R1> continuation(
                LightFutureImpl<P> parent,
                Function<? super P, ? extends R1> function) {
            LightFutureImpl<R1> future = new LightFutureImpl<>(parent.pool);
            future.action = () -> future.executeContinuation(parent, function);
            return future;
        }

        @Override
        public boolean isReady() {
            synchronized (monitor) {
                return ready;
            }
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            synchronized (monitor) {
                while (!ready) {
                    monitor.wait();
                }
                if (failure != null) {
                    throw new LightExecutionException(failure);
                }
                return Objects.requireNonNull(result);
            }
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(
                Function<? super R, ? extends R1> function) {
            Objects.requireNonNull(function);
            LightFutureImpl<R1> future = continuation(this, function);
            Runnable enqueue = () -> pool.enqueueContinuation(future);
            synchronized (monitor) {
                if (!ready) {
                    continuations.add(enqueue);
                    return future;
                }
            }
            enqueue.run();
            return future;
        }

        void run() {
            Runnable currentAction;
            synchronized (monitor) {
                if (ready) {
                    return;
                }
                currentAction = Objects.requireNonNull(action);
                action = null;
            }
            currentAction.run();
        }

        void fail(Throwable throwable) {
            complete(null, throwable);
        }

        private void execute(Supplier<? extends R> supplier) {
            try {
                complete(supplier.get(), null);
            } catch (Throwable throwable) {
                complete(null, throwable);
            }
        }

        private <P> void executeContinuation(
                LightFutureImpl<P> parent,
                Function<? super P, ? extends R> function) {
            Throwable parentFailure = parent.getFailure();
            if (parentFailure != null) {
                complete(null, parentFailure);
                return;
            }
            execute(() -> function.apply(parent.getResult()));
        }

        private @Nullable Throwable getFailure() {
            synchronized (monitor) {
                return failure;
            }
        }

        private R getResult() {
            synchronized (monitor) {
                return Objects.requireNonNull(result);
            }
        }

        private void complete(@Nullable R value, @Nullable Throwable throwable) {
            List<Runnable> completedContinuations;
            synchronized (monitor) {
                if (ready) {
                    return;
                }
                result = value;
                failure = throwable;
                ready = true;
                action = null;
                completedContinuations = new ArrayList<>(continuations);
                continuations.clear();
                monitor.notifyAll();
            }
            for (Runnable continuation : completedContinuations) {
                continuation.run();
            }
        }
    }
}
