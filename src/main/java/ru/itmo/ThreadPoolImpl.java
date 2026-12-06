package ru.itmo;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;

public class ThreadPoolImpl implements ThreadPool {

    private class Task<T> implements LightFuture<T>, Runnable {

        private final AtomicBoolean ready;
        private T result;
        private final Supplier<? extends T> supplier;
        private LightExecutionException exception;
        private final Lock mtx;
        private final Condition finishedCondition;
        private final List<Task<?>> awaiting;

        public Task(Supplier<? extends T> supplier) {
            this.supplier = supplier;
            mtx = new ReentrantLock();
            finishedCondition = mtx.newCondition();
            awaiting = new ArrayList<>();
            ready = new AtomicBoolean(false);
            exception = null;
            result = null;
        }

        private void completeWithException(LightExecutionException error) {
            List<Task<?>> othres;

            mtx.lock();
            try {
                if (isReady()) {
                    return;
                }
                exception = error;
                ready.set(true);
                othres = new ArrayList<>(awaiting);
                awaiting.clear();
                finishedCondition.signalAll();
            } finally {
                mtx.unlock();
            }

            for (Task<?> task : othres) {
                task.completeWithException(error);
            }
        }

        @Override
        public void run() {
            if (isReady()) {
                return;
            }

            T value;
            List<Task<?>> othres;
            final var tmpError = new LightExecutionException("shutted down");
            try {
                value = supplier.get();
            } catch (Exception error) {
                completeWithException(new LightExecutionException(error));
                return;
            }

            mtx.lock();
            try {
                result = value;
                othres = new ArrayList<>(awaiting);
                awaiting.clear();
                ready.set(true);
                finishedCondition.signalAll();
            } finally {
                mtx.unlock();
            }

            boolean stop = false;
            ThreadPoolImpl.this.mtx.lock();
            try {
                stop = shutdown.get();
                if (!stop) {
                    tasks.addAll(othres);
                    threadWaitCondition.signalAll();
                }
            } finally {
                ThreadPoolImpl.this.mtx.unlock();
            }

            if (stop) {
                for (Task<?> task : othres) {
                    task.completeWithException(tmpError);
                }
            }
        }

        @Override
        public boolean isReady() {
            return ready.get();
        }

        @Override
        public @NonNull T get() throws LightExecutionException, InterruptedException {
            mtx.lockInterruptibly();
            try {
                while (!isReady()) {
                    finishedCondition.await();
                }
                if (exception != null) {
                    throw exception;
                }
            } finally {
                mtx.unlock();
            }
            return result;
        }

        @Override
        public <R1> @NonNull LightFuture<R1> thenApply(Function<? super T, ? extends R1> function) {
            Supplier<R1> supplier = new Supplier<>() {
                @Override
                public R1 get() {
                    return function.apply(result);
                }

            };
            var task = new Task<R1>(supplier);

            boolean stop = false;
            var tmpError = new LightExecutionException("shutted down");
            mtx.lock();
            try {
                if (isReady()) {
                    if (exception != null) {
                        stop = true;
                        tmpError = exception;
                    }
                } else {
                    awaiting.add(task);
                    return task;
                }
            } finally {
                mtx.unlock();
            }

            if (stop) {
                task.completeWithException(tmpError);
                return task;
            }

            ThreadPoolImpl.this.mtx.lock();
            try {
                stop = shutdown.get();
                if (!stop) {
                    tasks.add(task);
                    threadWaitCondition.signalAll();
                }
            } finally {
                ThreadPoolImpl.this.mtx.unlock();
            }

            if (stop) {
                task.completeWithException(tmpError);
            }

            return task;
        }
    }

    private final List<Thread> storage;
    private final Lock mtx;
    private final Condition threadWaitCondition;
    private final Queue<Task<?>> tasks;
    private final AtomicBoolean shutdown;

    public ThreadPoolImpl(int cnt) {
        if (cnt <= 0) {
            throw new IllegalArgumentException("What do you want do to with non-positive count of workers?");
        }
        storage = new ArrayList<>(cnt);
        mtx = new ReentrantLock();
        threadWaitCondition = mtx.newCondition();
        tasks = new LinkedList<>();
        shutdown = new AtomicBoolean(false);

        for (int idx = 0; idx < cnt; ++idx) {
            storage.add(new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        Task<?> task = null;
                        mtx.lock();
                        try {
                            while (!shutdown.get() && tasks.isEmpty()) {
                                threadWaitCondition.await();
                            }
                            if (shutdown.get()) {
                                return;
                            }
                            task = tasks.poll();
                        } catch (InterruptedException ex) {
                            if (shutdown.get()) {
                                return;
                            }
                        } finally {
                            mtx.unlock();
                        }
                        task.run();
                    }
                }
            }));
        }

        for (Thread thread : storage) {
            thread.start();
        }
    }

    @Override
    public <R> @NonNull LightFuture<R> submit(Supplier<? extends R> supplier) {
        boolean stop = false;
        var task = new Task<R>(supplier);
        mtx.lock();
        try {
            stop = shutdown.get();
            if (!stop) {
                tasks.add(task);
                threadWaitCondition.signalAll();
                return task;
            }
        } finally {
            mtx.unlock();
        }
        if (stop) {
            task.completeWithException(new LightExecutionException("shutted down"));
        }
        return task;
    }

    @Override
    public void shutdown() {
        mtx.lock();
        shutdown.set(true);
        mtx.unlock();
        for (Thread thread : storage) {
            thread.interrupt();
        }
        for (Thread thread : storage) {
            try {
                thread.join();
            } catch (Exception exception) {
                // NOTE: OK
            }
        }
        var yaTmpException = new LightExecutionException("shutted down");
        for (Task<?> task : tasks) {
            task.completeWithException(yaTmpException);
        }
    }

    @Override
    public int getNumberOfThreads() {
        return storage.size();
    }

}
