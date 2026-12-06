package ru.itmo.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import ru.itmo.LightExecutionException;
import ru.itmo.LightFuture;

public class LightFutureImpl<R> implements LightFuture<R> {
    Lock lock = new ReentrantLock();
    Condition ready = lock.newCondition();
    private final AtomicBoolean isReady = new AtomicBoolean(false);
    private final ThreadPoolImpl executor;
    private final Collection<Runnable> continuations = new ArrayList<>();

    @Nullable R result;
    @Nullable Exception e;

    LightFutureImpl(ThreadPoolImpl executor) {
        this.executor = executor;
    }

    @Override
    public boolean isReady() {
        return isReady.get();
    }

    @Override
    public @NonNull R get() throws LightExecutionException, InterruptedException {
        try {
            lock.lock();
            while (!isReady.get()) {
                ready.await();
            }
        } finally {
            lock.unlock();
        }
        if (e != null) { throw new LightExecutionException(e); }
        return Objects.requireNonNull(result);
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> child = new LightFutureImpl<>(executor);
        Runnable childSupplier = () -> {
            try {
                get();
                executor.enqueue(() -> function.apply(Objects.requireNonNull(result)), child);
            } catch (LightExecutionException | InterruptedException ex) {
                child.setError(ex);
            }
        };

        lock.lock();
        try {
            if (!isReady.get()) {
                continuations.add(childSupplier);
                return child;
            }
        } finally {
            lock.unlock();
        }

        childSupplier.run();
        return child;
    }

    void setValue(R value) {
        complete(value, null);
    }

    void setError(Exception error) {
        complete(null, error);
    }

    private void complete(@Nullable R value, @Nullable Exception error) {
        lock.lock();
        try {
            if (isReady.get()) {
                return;
            }
            result = value;
            e = error;
            isReady.set(true);
            ready.signalAll();
        } finally {
            lock.unlock();
        }

        continuations.forEach(Runnable::run);
        continuations.clear();
    }
}
