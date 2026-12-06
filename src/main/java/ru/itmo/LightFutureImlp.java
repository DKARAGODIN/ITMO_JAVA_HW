//package ru.itmo;
//
//import org.jspecify.annotations.NonNull;
//import org.jspecify.annotations.Nullable;
//
//import java.util.ArrayList;
//import java.util.List;
//import java.util.Objects;
//import java.util.concurrent.locks.Condition;
//import java.util.concurrent.locks.ReentrantLock;
//import java.util.function.Function;
//import java.util.function.Supplier;
//
//public class LightFutureImlp<R> implements LightFuture<R> {
//    private enum State {
//        NEW, SUCCESS, FAILED
//    }
//
//    private final Supplier<R> supplier;
//    private final ReentrantLock stateLock = new ReentrantLock();
//    private final Condition finished = stateLock.newCondition();
//    private final List<Runnable> callbacks = new ArrayList<>();
//
//    private State state = State.NEW;
//    private @Nullable R result;
//    private @Nullable Throwable exception;
//
//    LightFutureImlp(Supplier<R> supplier) {
//        this.supplier = supplier;
//    }
//
//    void run() {
//        stateLock.lock();
//        try {
//            if (state != State.NEW) {
//                return;
//            }
//        } finally {
//            stateLock.unlock();
//        }
//
//        try {
//            R value = supplier.get();
//            complete(value);
//        } catch (Throwable t) {
//            completeExceptionally(t);
//        }
//    }
//
//    void completeExceptionally(Throwable t) {
//        List<Runnable> toRun;
//        stateLock.lock();
//        try {
//            if (state != State.NEW) {
//                return;
//            }
//            this.exception = t;
//            this.state = State.FAILED;
//            finished.signalAll();
//            toRun = new ArrayList<>(callbacks);
//            callbacks.clear();
//        } finally {
//            stateLock.unlock();
//        }
//        for (Runnable callback : toRun) {
//            callback.run();
//        }
//    }
//
//
//    @Override
//    public boolean isReady() {
//        stateLock.lock();
//        try {
//            return state != State.NEW;
//        } finally {
//            stateLock.unlock();
//        }
//    }
//
//    @Override
//    public @NonNull R get() throws LightExecutionException, InterruptedException {
//        stateLock.lock();
//        try {
//            while (state == State.NEW) {
//                finished.await();
//            }
//            if (state == State.FAILED) {
//                throw new LightExecutionException(Objects.requireNonNull(exception));
//            }
//            return result;
//        } finally {
//            stateLock.unlock();
//        }
//    }
//
//    @Override
//    public @NonNull <R1> LightFuture<R1> thenApply(Function<? super R, ? extends R1> function) {
//        Objects.requireNonNull(function, "Function must not be null");
//
//        LightFutureImlp<R1> nextTask = new LightFutureImlp<>(() -> {
//            // На момент запуска nextTask текущая задача гарантированно завершена
//            stateLock.lock();
//            try {
//                if (state == State.FAILED) {
//                    // Оборачиваем и пробрасываем исходное исключение, чтобы get() у nextTask
//                    // выбросил LightExecutionException с исходной причиной
//                    throw new UpstreamException(Objects.requireNonNull(exception));
//                }
//                @SuppressWarnings("NullAway")
//                R res = result;
//                return function.apply(res);
//            } finally {
//                stateLock.unlock();
//            }
//        });
//
//        Runnable scheduleNext = () -> enqueue(nextTask);
//
//        boolean runImmediately = false;
//        stateLock.lock();
//        try {
//            if (state == State.NEW) {
//                callbacks.add(scheduleNext);
//            } else {
//                runImmediately = true;
//            }
//        } finally {
//            stateLock.unlock();
//        }
//
//        if (runImmediately) {
//            scheduleNext.run();
//        }
//
//        return nextTask;
//    }
//
//    private void complete(@Nullable R value) {
//        List<Runnable> toRun;
//        stateLock.lock();
//        try {
//            if (state != State.NEW) {
//                return;
//            }
//            this.result = value;
//            this.state = State.SUCCESS;
//            finished.signalAll();
//            toRun = new ArrayList<>(callbacks);
//            callbacks.clear();
//        } finally {
//            stateLock.unlock();
//        }
//        for (Runnable callback : toRun) {
//            callback.run();
//        }
//    }
//}
