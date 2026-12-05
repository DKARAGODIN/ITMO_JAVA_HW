package ru.itmo;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

class LightFutureImpl<R> implements LightFuture<R> {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition readyCondition = lock.newCondition();
    private final Supplier<? extends R> supplier;
    private final ThreadPoolImpl pool;
    private final List<LightFutureImpl<?>> dependents = new ArrayList<>();

    private boolean ready;
    private @Nullable R value;
    private @Nullable Throwable failure;

    LightFutureImpl(@NonNull Supplier<? extends R> supplier, @NonNull ThreadPoolImpl pool) {
        this.supplier = supplier;
        this.pool = pool;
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
                readyCondition.await();
            }
            if (failure != null) {
                throw new LightExecutionException(failure);
            }
            return Objects.requireNonNull(value);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(
            @NonNull Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> dependent = new LightFutureImpl<>(
                () -> function.apply(resultOrThrow()), pool);

        boolean submitNow;
        lock.lock();
        try {
            submitNow = ready;
            if (!submitNow) {
                dependents.add(dependent);
            }
        } finally {
            lock.unlock();
        }

        if (submitNow) {
            propagate(dependent);
        }

        return dependent;
    }

    void run() {
        R computed = null;
        Throwable thrown = null;
        try {
            computed = supplier.get();
        } catch (Throwable throwable) {
            thrown = throwable;
        }
        complete(computed, thrown);
    }

    void failDueToShutdown() {
        complete(null, new LightExecutionException("Pool was shut down before the task started"));
    }

    private void complete(@Nullable R computed, @Nullable Throwable thrown) {
        List<LightFutureImpl<?>> toPropagate;
        lock.lock();
        try {
            if (ready) {
                return;
            }
            value = computed;
            failure = thrown;
            ready = true;
            readyCondition.signalAll();
            toPropagate = new ArrayList<>(dependents);
            dependents.clear();
        } finally {
            lock.unlock();
        }

        for (LightFutureImpl<?> dependent : toPropagate) {
            if (thrown == null) {
                pool.submitFuture(dependent);
            } else {
                dependent.complete(null, thrown);
            }
        }
    }

    private void propagate(@NonNull LightFutureImpl<?> dependent) {
        Throwable thrown;
        lock.lock();
        try {
            thrown = failure;
        } finally {
            lock.unlock();
        }

        if (thrown == null) {
            pool.submitFuture(dependent);
        } else {
            dependent.complete(null, thrown);
        }
    }

    private R resultOrThrow() {
        lock.lock();
        try {
            if (failure != null) {
                throw new IllegalStateException("Computation failed with an exception", failure);
            }
            return Objects.requireNonNull(value);
        } finally {
            lock.unlock();
        }
    }
}
