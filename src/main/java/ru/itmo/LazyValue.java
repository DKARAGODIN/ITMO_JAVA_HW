package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private static final int NEW = 0;
    private static final int COMPUTING = 1;
    private static final int DONE = 2;

    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private final Object lock = new Object();

    private int state = NEW;
    private Thread computingThread;
    private R value;
    private RuntimeException failure;
    private RecursiveComputationException recursiveFailure;

    private boolean hasRecursiveOutcome;
    private R recursiveValue;
    private RuntimeException recursiveRuntimeFailure;
    private RecursiveComputationException recursiveComputationFailure;

    public LazyValue(Supplier<R> supplier) {
        this(supplier, null);
    }

    /**
     * Создаёт ленивое значение с обработкой рекурсивных вызовов (задание 3).
     *
     * @param onRecursion вызывается, если вычисление рекурсивно вызывает {@code get} у самого
     *     себя; может быть {@code null}
     */
    public LazyValue(Supplier<R> supplier, Supplier<R> onRecursion) {
        this.supplier = supplier;
        this.onRecursion = onRecursion;
    }

    /**
     * Запрашивает значение.
     *
     * <p>1. Если значение еще не было вычислено, то вызвавший {@code get} поток используется
     * для вычисления значения.
     *
     * <p>2. Если значение находится в процессе вычисления другим потоком, то вызвавший {@code get}
     * поток блокируется до тех пор, пока вычисление не завершится (возможно, аварийно).
     *
     * <p>3. Вызов {@code get} может завершиться следующими способами:
     * <ul>
     *     <li>Если вычисление значения было успешно, то данное значение возвращается. Если на
     *     какой-то вызов {@code get} было возвращено значение X, то гарантируется, что все
     *     последующие вызовы {@code get} закончатся именно возвращением того же самого X.</li>
     *     <li>Если вычисление значения бросило {@code RuntimeException e}, то все вызовы
     *     {@code get} должны бросать тот же самый {@code e}.</li>
     *     <li>Если вычисление рекурсивно вызвало {@code get} у самого себя, результат
     *     определяется {@code onRecursion} или становится {@code RecursiveComputationException}
     *     (задание 3, см. README).</li>
     * </ul>
     *
     * <p>Если ожидающий поток прервали ({@code Thread.interrupt}), то <b>данный</b> вызов
     * {@code get} может бросить {@code InterruptedException}, но не обязан.
     */
    public R get() throws RecursiveComputationException, InterruptedException {
        synchronized (lock) {
            while (true) {
                if (state == DONE) {
                    return resultOrThrow();
                }
                if (state == COMPUTING) {
                    if (computingThread == Thread.currentThread()) {
                        return handleRecursion();
                    }
                    lock.wait();
                    continue;
                }
                state = COMPUTING;
                computingThread = Thread.currentThread();
                break;
            }
        }

        R result = null;
        RuntimeException runtimeFailure = null;
        try {
            result = supplier.get();
        } catch (RuntimeException e) {
            runtimeFailure = e;
        }

        synchronized (lock) {
            if (hasRecursiveOutcome) {
                value = recursiveValue;
                failure = recursiveRuntimeFailure;
                recursiveFailure = recursiveComputationFailure;
            } else if (runtimeFailure != null) {
                failure = runtimeFailure;
            } else {
                value = result;
            }
            state = DONE;
            computingThread = null;
            lock.notifyAll();
            return resultOrThrow();
        }
    }


    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        synchronized (lock) {
            return state == DONE;
        }
    }

    private R handleRecursion() throws RecursiveComputationException {
        if (hasRecursiveOutcome) {
            if (recursiveComputationFailure != null) {
                throw recursiveComputationFailure;
            }
            if (recursiveRuntimeFailure != null) {
                throw recursiveRuntimeFailure;
            }
            return recursiveValue;
        }
        if (onRecursion == null) {
            recursiveComputationFailure = new RecursiveComputationException();
            hasRecursiveOutcome = true;
            throw recursiveComputationFailure;
        }
        try {
            R result = onRecursion.get();
            recursiveValue = result;
            hasRecursiveOutcome = true;
            return result;
        } catch (RuntimeException e) {
            recursiveRuntimeFailure = e;
            hasRecursiveOutcome = true;
            throw e;
        }
    }

    private R resultOrThrow() throws RecursiveComputationException {
        if (recursiveFailure != null) {
            throw recursiveFailure;
        }
        if (failure != null) {
            throw failure;
        }
        return value;
    }
}