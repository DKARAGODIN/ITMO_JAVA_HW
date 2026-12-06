package ru.itmo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

final class LightFutureImpl<R> implements LightFuture<R>, Runnable {
    private final ThreadPoolImpl pool;
    private final Supplier<? extends R> supplier;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition completed = lock.newCondition();

    private boolean ready;
    private @Nullable R result;
    private @Nullable Throwable exception;
    private @Nullable List<LightFutureImpl<?>> subscribers;

    LightFutureImpl(ThreadPoolImpl pool, Supplier<? extends R> supplier) {
        this.pool = pool;
        this.supplier = supplier;
    }

    @Override
    public boolean isReady() {
        lock.lock();
        try {
            return ready;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public @NonNull R get() throws LightExecutionException, InterruptedException {
        lock.lock();
        try {
            while (!ready) {
                completed.await();
            }
            if (exception != null) {
                throw new LightExecutionException(exception);
            }
            if (result == null) {
                throw new LightExecutionException(
                        new NullPointerException("Task returned null result"));
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> nextTask =
                new LightFutureImpl<>(
                        pool,
                        () -> {
                            R parentResult = getParentResultUnchecked();
                            return function.apply(parentResult);
                        });

        boolean submitImmediately = false;
        lock.lock();
        try {
            if (ready) {
                submitImmediately = true;
            } else {
                if (subscribers == null) {
                    subscribers = new ArrayList<>();
                }
                subscribers.add(nextTask);
            }
        } finally {
            lock.unlock();
        }

        if (submitImmediately) {
            pool.submitInternal(nextTask);
        }
        return nextTask;
    }

    @Override
    public void run() {
        R computedResult = null;
        Throwable computedException = null;
        try {
            computedResult = supplier.get();
            if (computedResult == null) {
                computedException = new NullPointerException("Supplier returned null");
            }
        } catch (Throwable t) {
            if (t instanceof ParentFailedException && t.getCause() != null) {
                computedException = t.getCause();
            } else {
                computedException = t;
            }
        }
        complete(computedResult, computedException);
    }

    void cancelBecauseShutdown() {
        complete(null, new IllegalStateException("ThreadPool has been shut down"));
    }

    private @NonNull R getParentResultUnchecked() throws RuntimeException {
        lock.lock();
        try {
            if (exception != null) {
                throw new ParentFailedException(exception);
            }
            if (result == null) {
                throw new NullPointerException("Parent task returned null");
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    private void complete(@Nullable R value, @Nullable Throwable error) {
        List<LightFutureImpl<?>> toSubmit = null;
        lock.lock();
        try {
            if (ready) {
                return;
            }
            this.result = value;
            this.exception = error;
            this.ready = true;
            this.completed.signalAll();
            if (subscribers != null) {
                toSubmit = subscribers;
                subscribers = null;
            }
        } finally {
            lock.unlock();
        }

        if (toSubmit != null) {
            for (LightFutureImpl<?> subscriber : toSubmit) {
                pool.submitInternal(subscriber);
            }
        }
    }

    private static final class ParentFailedException extends RuntimeException {
        ParentFailedException(Throwable cause) {
            super(cause);
        }
    }
}
