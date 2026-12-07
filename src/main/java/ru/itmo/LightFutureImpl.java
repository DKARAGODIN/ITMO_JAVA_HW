package ru.itmo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public final class LightFutureImpl<R> implements LightFuture<R> {
    private boolean ready;
    private @Nullable R result;
    private @Nullable LightExecutionException error;
    private final Consumer<ThreadPoolImpl.Task<?>> submitter;
    private final List<Dependent<?>> dependents = new ArrayList<>();

    LightFutureImpl(Consumer<ThreadPoolImpl.Task<?>> submitter) {
        this.submitter = submitter;
    }

    @Override
    public synchronized boolean isReady() {
        return ready;
    }

    @Override
    public synchronized @NonNull R get() throws LightExecutionException, InterruptedException {
        while (!ready) {
            wait();
        }
        if (error != null) {
            throw error;
        }
        R res = result;
        if (res == null) {
            throw new IllegalStateException("Result must not be null");
        }
        return res;
    }

    void complete(@Nullable R value, @Nullable LightExecutionException failure) {
        List<Dependent<?>> toStart;
        synchronized (this) {
            if (ready) {
                return;
            }
            result = value;
            error = failure;
            ready = true;
            toStart = new ArrayList<>(dependents);
            dependents.clear();
            notifyAll();
        }
        for (Dependent<?> dependent : toStart) {
            dependent.start(value, failure);
        }
    }

    private final class Dependent<R1> {
        private final Function<? super R, ? extends R1> function;
        private final LightFutureImpl<R1> future;

        Dependent(Function<? super R, ? extends R1> function, LightFutureImpl<R1> future) {
            this.function = function;
            this.future = future;
        }

        void start(@Nullable R res, @Nullable LightExecutionException err) {
            if (err != null) {
                future.complete(null, err);
                return;
            }
            if (res == null) {
                throw new IllegalStateException("Result must not be null");
            }
            submitter.accept(new ThreadPoolImpl.Task<>(() -> function.apply(res), future));
        }
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> next = new LightFutureImpl<>(submitter);
        Dependent<R1> dependent = new Dependent<>(function, next);
        R res = null;
        LightExecutionException err = null;
        boolean runNow;
        synchronized (this) {
            if (!ready) {
                dependents.add(dependent);
                runNow = false;
            } else {
                res = result;
                err = error;
                runNow = true;
            }
        }
        if (runNow) {
            dependent.start(res, err);
        }
        return next;
    }
}
