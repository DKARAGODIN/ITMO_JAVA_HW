package ru.itmo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class FixedThreadPool implements ThreadPool {
    private final Thread[] workers;
    private final @Nullable Task<?>[] running;
    private final ReentrantLock tasksLock = new ReentrantLock();
    private final Condition tasksCond = tasksLock.newCondition();
    private final Deque<Task<?>> tasks = new ArrayDeque<>();
    private final AtomicBoolean stopped = new AtomicBoolean();

    public FixedThreadPool(int numberOfThreads) {
        if (numberOfThreads <= 0) {
            throw new IllegalArgumentException();
        }

        workers = new Thread[numberOfThreads];
        running = new Task<?>[numberOfThreads];
        for (var i = 0; i < numberOfThreads; i++) {
            workers[i] = new Thread(new Worker(i));
            workers[i].start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        Objects.requireNonNull(supplier);
        tasksLock.lock();
        try {
            if (stopped.get()) {
                throw new IllegalStateException();
            }
            var task = new RootTask<R>(supplier);
            tasks.addLast(task);
            tasksCond.signal();
            return task;
        } finally {
            tasksLock.unlock();
        }
    }

    @Override
    public void shutdown() {
        for (var worker : workers) {
            if (worker == Thread.currentThread()) {
                throw new IllegalStateException();
            }
        }
        tasksLock.lock();
        try {
            if (!stopped.get()) {
                stopped.set(true);
                for (var worker : workers) {
                    worker.interrupt();
                }
                for (var task : running) {
                    if (task != null) {
                        task.cancelChildren(null);
                    }
                }
                for (var task : tasks) {
                    task.cancel(null);
                }
                tasks.clear();
                tasksCond.signalAll();
            }
        } finally {
            tasksLock.unlock();
        }

        var interrupted = false;
        for (var worker : workers) {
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

    @Override
    public int getNumberOfThreads() {
        return workers.length;
    }

    private void enqueueAll(List<Task<?>> pending) {
        tasksLock.lock();
        try {
            if (stopped.get()) {
                cancelAll(pending, null);
            } else {
                for (var task : pending) {
                    tasks.addLast(task);
                    tasksCond.signal();
                }
            }
        } finally {
            tasksLock.unlock();
        }
    }

    private void cancelAll(List<Task<?>> roots, @Nullable Throwable cause) {
        for (var task : roots) {
            task.cancel(cause);
        }
    }

    private final class Worker implements Runnable {
        private final int workerIndex;

        private Worker(int workerIndex) {
            this.workerIndex = workerIndex;
        }

        @Override
        public void run() {
            while (true) {
                Task<?> task;
                tasksLock.lock();
                try {
                    running[workerIndex] = null;
                    while (tasks.isEmpty() && !stopped.get()) {
                        tasksCond.awaitUninterruptibly();
                    }
                    if (stopped.get()) {
                        return;
                    }
                    Thread.interrupted();
                    task = tasks.removeFirst();
                    running[workerIndex] = task;
                } finally {
                    tasksLock.unlock();
                }
                task.run();
            }
        }
    }

    private record TaskResult<R>(@Nullable R value, @Nullable Throwable err) {
    }

    private abstract sealed class Task<R> implements LightFuture<R> {
        private final ReentrantLock lock = new ReentrantLock();
        private final Condition completed = lock.newCondition();
        private final AtomicReference<@Nullable TaskResult<R>> result = new AtomicReference<>();
        private final List<Task<?>> children = new ArrayList<>();

        abstract R runImpl();

        private void run() {
            TaskResult<R> outcome;
            try {
                outcome = new TaskResult<>(runImpl(), null);
            } catch (Throwable err) {
                outcome = new TaskResult<>(null, err);
            }
            lock.lock();
            try {
                result.set(outcome);
                completed.signalAll();
            } finally {
                lock.unlock();
            }
            if (outcome.value == null) {
                cancelAll(children, outcome.err);
            } else {
                enqueueAll(children);
            }
        }

        private void cancel(@Nullable Throwable cause) {
            lock.lock();
            try {
                if (result.get() != null) {
                    return;
                }
                result.set(new TaskResult<>(null, cause));
                completed.signalAll();
                cancelAll(children, cause);
            } finally {
                lock.unlock();
            }
        }

        private void cancelChildren(@Nullable Throwable cause) {
            lock.lock();
            try {
                if (result.get() == null) {
                    cancelAll(children, cause);
                }
            } finally {
                lock.unlock();
            }
        }

        @Override
        public boolean isReady() {
            return result.get() != null;
        }

        @Override
        public @NonNull R get() throws LightExecutionException, InterruptedException {
            var outcome = result.get();
            if (outcome == null) {
                lock.lockInterruptibly();
                try {
                    outcome = result.get();
                    while (outcome == null) {
                        completed.await();
                        outcome = result.get();
                    }
                } finally {
                    lock.unlock();
                }
            }
            if (outcome.err != null) {
                throw new LightExecutionException(outcome.err);
            }
            if (outcome.value == null) {
                throw new InterruptedException();
            }
            return outcome.value;
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
            Objects.requireNonNull(function);
            Task<R1> child = new ChildTask<>(this, function);
            var outcome = result.get();
            if (outcome == null && !stopped.get()) {
                lock.lock();
                try {
                    outcome = result.get();
                    if (outcome == null && !stopped.get()) {
                        children.add(child);
                        return child;
                    }
                } finally {
                    lock.unlock();
                }
            }
            if (outcome != null && outcome.value == null) {
                child.result.set(new TaskResult<>(null, outcome.err));
            } else if (stopped.get()) {
                child.result.set(new TaskResult<>(null, null));
            } else {
                enqueueAll(List.of(child));
            }
            return child;
        }
    }

    private final class RootTask<R> extends Task<R> {
        private final Supplier<? extends R> supplier;

        private RootTask(Supplier<? extends R> supplier) {
            this.supplier = supplier;
        }

        @Override
        R runImpl() {
            return supplier.get();
        }
    }

    private final class ChildTask<R1, R> extends Task<R> {
        private final Task<R1> parent;
        private final Function<? super R1, ? extends R> func;

        private ChildTask(Task<R1> parent, Function<? super R1, ? extends R> func) {
            this.parent = parent;
            this.func = func;
        }

        @Override
        R runImpl() {
            var parentResult = parent.result.get();
            if (parentResult == null || parentResult.value == null) {
                // NOTE: `assert` doesn't count as null check assertion
                throw new AssertionError();
            }
            return func.apply(parentResult.value);
        }
    }
}
