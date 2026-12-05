package ru.itmo;

import java.util.LinkedList;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

import org.jspecify.annotations.NonNull;

public class FixedThreadPool implements ThreadPool {
    private final int numberOfThreads;
    private final Thread[] workers;
    private final LinkedList<Task<?>> tasks;
    private final Lock tasksLock;
    private final Condition tasksCond;
    private final AtomicBoolean shutdowned;

    public FixedThreadPool(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException();
        }

        this.numberOfThreads = numberOfThreads;
        this.workers = new Thread[numberOfThreads];
        this.tasks = new LinkedList<>();
        this.tasksLock = new ReentrantLock();
        this.tasksCond = tasksLock.newCondition();
        this.shutdowned = new AtomicBoolean(false);

        for (int i = 0; i < numberOfThreads; i++) {
            this.workers[i] = new Thread(new Worker());
            this.workers[i].start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        Objects.requireNonNull(supplier);

        var task = new RootTask<R>(supplier);
        enqueue(task);
        return new FixedThreadPoolLightFuture<R>(task);
    }

    @Override
    public void shutdown() {
        tasksLock.lock();

        try {
            this.shutdowned.set(true);
            for (var thread : workers) {
                thread.interrupt();
            }
            for (var thread : workers) {
                try {
                    thread.join();
                } catch (InterruptedException exc) {
                    // ignore
                }
            }
            for (var task : tasks) {
                task.lock.unlock();
            }
        } finally {
            tasksLock.unlock();
        }
    }

    @Override
    public int getNumberOfThreads() {
        return numberOfThreads;
    }

    private void enqueue(Task<?> task) {
        tasksLock.lock();
        try {
            tasks.add(task);
            tasksCond.signal();
        } finally {
            tasksLock.unlock();
        }
    }

    private class Worker implements Runnable {
        @Override
        public void run() {
            while (true) {
                tasksLock.lock();
                Task<?> task = null;
                try {
                    while (tasks.isEmpty()) {
                        try {
                            tasksCond.await();
                        } catch (InterruptedException exc) {
                            // TODO:
                            return;
                        }
                    }
                    task = tasks.remove();
                } finally {
                    tasksLock.unlock();
                }
                task.run();
            }
        }
    }

    private record TaskResult<R>(R value, Throwable err) {
    }

    private abstract sealed class Task<R> {
        private final Lock lock;
        private AtomicReference<TaskResult<R>> result;

        private final Lock childsLock;
        private LinkedList<Task<?>> childs;

        public Task() {
            this.lock = new ReentrantLock();
            this.result = new AtomicReference<TaskResult<R>>();
            this.childsLock = new ReentrantLock();
            this.childs = new LinkedList<Task<?>>();

            lock.lock();
        }

        protected abstract R runImpl();

        public void run() {
            try {
                try {
                    result.set(new TaskResult<R>(runImpl(), null));
                    for (var child : childs) {
                        enqueue(child);
                    }
                } catch (Throwable err) {
                    cancel(err);
                }
            } finally {
                lock.unlock();
            }
        }

        public void cancel(Throwable err) {
            childsLock.lock();

            try {
                result.set(new TaskResult<R>(null, err));

                for (var child : childs) {
                    child.cancel(err);
                    child.lock.unlock();
                }
            } finally {
                childsLock.unlock();
            }
        }

        public <R1> FixedThreadPoolLightFuture<R1> thenApply(Function<? super R, ? extends R1> func) {
            childsLock.lock();
            try {
                var task = new ChildTask<R, R1>(this, func);
                childs.add(task);
                return new FixedThreadPoolLightFuture<R1>(task);
            } finally {
                childsLock.unlock();
            }
        }
    }

    private final class RootTask<R> extends Task<R> {
        private final Supplier<? extends R> supplier;

        public RootTask(Supplier<? extends R> supplier) {
            super();
            this.supplier = supplier;
        }

        @Override
        protected R runImpl() {
            return supplier.get();
        }

    }

    private final class ChildTask<R1, R> extends Task<R> {
        private final Task<R1> parent;
        private final Function<? super R1, ? extends R> func;

        public ChildTask(Task<R1> parent, Function<? super R1, ? extends R> func) {
            this.parent = parent;
            this.func = func;
        }

        @Override
        protected R runImpl() {
            var parentResult = parent.result.get();
            assert parentResult != null && parentResult.value != null;
            return func.apply(parentResult.value);
        }
    }

    class FixedThreadPoolLightFuture<R> implements LightFuture<R> {
        private Task<R> task;

        public FixedThreadPoolLightFuture(Task<R> task) {
            this.task = task;
        }

        @Override
        public boolean isReady() {
            return task.result.get() != null;
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            task.lock.lockInterruptibly();

            try {
                var result = task.result.get();
                assert result != null;
                if (result.err == null && result.value == null) {
                    throw new InterruptedException();
                }

                if (result.err != null) {
                    throw new LightExecutionException(result.err);
                }

                return result.value;
            } finally {
                task.lock.unlock();
            }
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            return task.thenApply(function);
        }
    }
}
