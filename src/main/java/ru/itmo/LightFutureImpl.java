package ru.itmo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public class LightFutureImpl<R> implements LightFuture<R> {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition condition = lock.newCondition();
    private final List<Runnable> subscribers = new ArrayList<>();
    private final ThreadPoolImpl pool;

    private @Nullable R result;
    private final AtomicReference<@Nullable Exception> exception = new AtomicReference<>();
    private boolean isDone = false;

    public LightFutureImpl(ThreadPoolImpl pool) {
        this.pool = pool;
    }

    @Override
    public boolean isReady() {
        lock.lock();
        try {
            return isDone;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public @NonNull R get() throws LightExecutionException, InterruptedException {
        lock.lock();
        try {
            while (!isDone) {
                condition.await();
            }
            Exception ex = exception.get();
            if (ex != null) {
                if (ex instanceof LightExecutionException lightEx) {
                    throw lightEx;
                }
                throw new LightExecutionException(ex);
            }
            if (result == null) {
                throw new LightExecutionException("Returned null");
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> nextFuture = new LightFutureImpl<>(pool);
        Runnable nextTask = () -> {
            try {
                R currentResult = this.get();
                R1 nextResult = function.apply(currentResult);
                nextFuture.complete(nextResult);
            } catch (LightExecutionException e) {
                nextFuture.completeExceptionally(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                nextFuture.completeExceptionally(e);
            }
        };

        lock.lock();
        try {
            if (isDone) {
                pool.submit(() -> {
                    nextTask.run();
                    return null;
                });
            } else {
                subscribers.add(nextTask);
            }
        } finally {
            lock.unlock();
        }
        return nextFuture;
    }

    public void complete(R result) {
        lock.lock();
        try {
            this.result = result;
            isDone = true;
            condition.signalAll();
            for (Runnable subscriber : subscribers) {
                pool.submit(() -> {
                    subscriber.run();
                    return null;
                });
            }
            subscribers.clear();
        } finally {
            lock.unlock();
        }
    }

    public void completeExceptionally(@NonNull Exception ex) {
        lock.lock();
        try {
            exception.set(ex);
            isDone = true;
            condition.signalAll();
            for (Runnable subscriber : subscribers) {
                pool.submit(() -> {
                    subscriber.run();
                    return null;
                });
            }
            subscribers.clear();
        } finally {
            lock.unlock();
        }
    }
}