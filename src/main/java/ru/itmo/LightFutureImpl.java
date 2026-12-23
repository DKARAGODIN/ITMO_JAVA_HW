package ru.itmo;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

final class LightFutureImpl<R> implements LightFuture<R> {
    private enum State {
        PENDING,
        COMPLETED,
        FAILED,
        CANCELLED
    }

    private final Object lock = new Object();
    private final List<Runnable> continuations = new ArrayList<>();
    private final @NonNull Supplier<? extends R> supplier;
    private final @NonNull ThreadPoolImpl pool;

    private State state = State.PENDING;
    private @Nullable R value;
    private @Nullable Throwable failure;
    private @Nullable String cancelReason;

    LightFutureImpl(@NonNull Supplier<? extends R> supplier, @NonNull ThreadPoolImpl pool) {
        this.supplier = supplier;
        this.pool = pool;
    }

    @Override
    public boolean isReady() {
        synchronized (lock) {
            return state != State.PENDING;
        }
    }

    @Override
    public @NonNull R get() throws LightExecutionException, InterruptedException {
        synchronized (lock) {
            while (state == State.PENDING) {
                lock.wait();
            }
            return switch (state) {
                case COMPLETED -> Objects.requireNonNull(value);
                case FAILED -> throw new LightExecutionException(Objects.requireNonNull(failure));
                case CANCELLED -> throw new LightExecutionException(
                        Objects.requireNonNull(cancelReason));
                default -> throw new AssertionError("Unexpected state: " + state);
            };
        }
    }

    @Override
    public <R1> @NonNull LightFuture<R1> thenApply(
            @NonNull Function<? super R, ? extends R1> function) {
        LightFutureImpl<R1> dependent = new LightFutureImpl<>(
                () -> function.apply(requireCompletedValue()), pool);
        whenComplete(() -> {
            Throwable cause = failureCause();
            if (cause != null) {
                dependent.complete(null, cause);
            } else if (!pool.enqueue(dependent)) {
                dependent.cancel("Pool was shut down before the task started");
            }
        });
        return dependent;
    }

    void run() {
        R computed = null;
        Throwable thrown = null;
        try {
            computed = supplier.get();
        } catch (Throwable throwable) {
            thrown = unwrap(throwable);
        }
        complete(computed, thrown);
    }

    void cancel(@NonNull String reason) {
        List<Runnable> toRun;
        synchronized (lock) {
            if (state != State.PENDING) {
                return;
            }
            state = State.CANCELLED;
            cancelReason = reason;
            toRun = takeContinuations();
        }
        for (Runnable continuation : toRun) {
            continuation.run();
        }
    }

    private void complete(@Nullable R computed, @Nullable Throwable thrown) {
        List<Runnable> toRun;
        synchronized (lock) {
            if (state != State.PENDING) {
                return;
            }
            if (thrown == null) {
                value = computed;
                state = State.COMPLETED;
            } else {
                failure = thrown;
                state = State.FAILED;
            }
            toRun = takeContinuations();
        }
        for (Runnable continuation : toRun) {
            continuation.run();
        }
    }

    private List<Runnable> takeContinuations() {
        List<Runnable> toRun = new ArrayList<>(continuations);
        continuations.clear();
        lock.notifyAll();
        return toRun;
    }

    private void whenComplete(@NonNull Runnable callback) {
        boolean runNow;
        synchronized (lock) {
            runNow = state != State.PENDING;
            if (!runNow) {
                continuations.add(callback);
            }
        }
        if (runNow) {
            callback.run();
        }
    }

    private @NonNull R requireCompletedValue() {
        synchronized (lock) {
            if (state != State.COMPLETED) {
                throw new IllegalStateException("Parent future is not completed");
            }
            return Objects.requireNonNull(value);
        }
    }

    private @Nullable Throwable failureCause() {
        synchronized (lock) {
            return switch (state) {
                case FAILED -> failure;
                case CANCELLED -> new LightExecutionException(Objects.requireNonNull(cancelReason));
                default -> null;
            };
        }
    }

    private static @NonNull Throwable unwrap(@NonNull Throwable throwable) {
        if (throwable instanceof LightExecutionException && throwable.getCause() != null) {
            return Objects.requireNonNull(throwable.getCause());
        }
        return throwable;
    }
}
