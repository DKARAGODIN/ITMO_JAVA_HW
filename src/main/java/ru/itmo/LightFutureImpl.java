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

public class LightFutureImpl<R> implements LightFuture<R> {
    private final ThreadPoolImpl pool;
    private final Supplier<? extends R> computation;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition doneCondition = lock.newCondition();
    private final List<Runnable> continuations = new ArrayList<>();

    private boolean done = false;
    private @Nullable R result;
    private @Nullable Throwable error;

    LightFutureImpl(ThreadPoolImpl pool, Supplier<? extends R> computation) {
        this.pool = pool;
        this.computation = computation;
    }

    @Override
    public boolean isReady() {
        lock.lock();
        try {
            return done;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public @NonNull R get() throws LightExecutionException, InterruptedException {
        lock.lock();
        try {
            while (!done) {
                doneCondition.await();
            }
            if (error != null) {
                throw new LightExecutionException(error);
            }
            return Objects.requireNonNull(result);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(
            Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> child =
                new LightFutureImpl<>(pool, () -> function.apply(resultWhenDone()));
        boolean alreadyDone;
        lock.lock();
        try {
            alreadyDone = done;
            if (!done) {
                continuations.add(() -> scheduleChild(child));
            }
        } finally {
            lock.unlock();
        }
        if (alreadyDone) {
            scheduleChild(child);
        }
        return child;
    }

    void run() {
        @Nullable R value = null;
        @Nullable Throwable failure = null;
        try {
            value = computation.get();
        } catch (Throwable throwable) {
            failure = throwable;
        }
        complete(value, failure);
    }

    void fail(Throwable cause) {
        complete(null, cause);
    }

    private void complete(@Nullable R value, @Nullable Throwable failure) {
        List<Runnable> readyContinuations;
        lock.lock();
        try {
            if (done) {
                return;
            }
            done = true;
            result = value;
            error = failure;
            readyContinuations = new ArrayList<>(continuations);
            continuations.clear();
            doneCondition.signalAll();
        } finally {
            lock.unlock();
        }

        for (Runnable continuation : readyContinuations) {
            continuation.run();
        }
    }

    private void scheduleChild(LightFutureImpl<?> child) {
        Throwable failure;
        lock.lock();
        try {
            failure = error;
        } finally {
            lock.unlock();
        }
        if (failure != null) {
            child.fail(failure);
        } else {
            pool.enqueue(child);
        }
    }

    private R resultWhenDone() {
        lock.lock();
        try {
            return Objects.requireNonNull(result);
        } finally {
            lock.unlock();
        }
    }
}
