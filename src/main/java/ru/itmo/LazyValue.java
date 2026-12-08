package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private boolean computing;
    private boolean ready;
    private Thread computingThread;
    private R value;
    private Throwable failure;
    private boolean recursionOutcomeSet;
    private R recursionValue;
    private Throwable recursionFailure;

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
        // TODO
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
        Thread currentThread = Thread.currentThread();
        while (true) {
            synchronized (this) {
                if (ready) {
                    return getOutcome(value, failure);
                }
                if (!computing) {
                    computing = true;
                    computingThread = currentThread;
                    break;
                }
                if (computingThread == currentThread) {
                    if (recursionOutcomeSet) {
                        return getOutcome(recursionValue, recursionFailure);
                    }
                } else {
                    wait();
                    continue;
                }
            }
            return computeRecursionOutcome();
        }

        R computedValue = null;
        Throwable computedFailure = null;
        try {
            computedValue = supplier.get();
        } catch (RuntimeException | Error exception) {
            computedFailure = exception;
        }

        synchronized (this) {
            if (recursionOutcomeSet) {
                value = recursionValue;
                failure = recursionFailure;
            } else {
                value = computedValue;
                failure = computedFailure;
            }
            ready = true;
            computing = false;
            computingThread = null;
            notifyAll();
            return getOutcome(value, failure);
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        synchronized (this) {
            return ready;
        }
    }

    private R computeRecursionOutcome() throws RecursiveComputationException {
        R computedValue = null;
        Throwable computedFailure = null;
        try {
            if (onRecursion == null) {
                computedFailure = new RecursiveComputationException();
            } else {
                computedValue = onRecursion.get();
            }
        } catch (RuntimeException | Error exception) {
            computedFailure = exception;
        }

        synchronized (this) {
            if (!recursionOutcomeSet) {
                recursionValue = computedValue;
                recursionFailure = computedFailure;
                recursionOutcomeSet = true;
            }
            return getOutcome(recursionValue, recursionFailure);
        }
    }

    private R getOutcome(R result, Throwable exception) throws RecursiveComputationException {
        if (exception instanceof RecursiveComputationException recursiveException) {
            throw recursiveException;
        }
        if (exception instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (exception instanceof Error error) {
            throw error;
        }
        return result;
    }
}
