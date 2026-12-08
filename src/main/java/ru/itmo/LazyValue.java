package ru.itmo;

import java.util.Objects;
import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private final Object lock = new Object();

    private volatile boolean ready;
    private Thread computingThread;
    private boolean recursionResolved;
    private R result;
    private Throwable exception;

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
        this.supplier = Objects.requireNonNull(supplier, "supplier");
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
        if (ready) {
            return returnOrThrow();
        }

        synchronized (lock) {
            if (ready) {
                return returnOrThrow();
            }
            Thread current = Thread.currentThread();
            if (computingThread == current) {
                return handleRecursion();
            }
            if (computingThread != null) {
                while (!ready) {
                    lock.wait();
                }
                return returnOrThrow();
            }
            computingThread = current;
        }

        R computedResult = null;
        Throwable computedException = null;
        try {
            computedResult = supplier.get();
        } catch (Throwable t) {
            computedException = t;
        }

        synchronized (lock) {
            if (!recursionResolved) {
                result = computedResult;
                exception = computedException;
            }
            ready = true;
            computingThread = null;
            lock.notifyAll();
            return returnOrThrow();
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return ready;
    }

    private R handleRecursion() throws RecursiveComputationException {
        if (recursionResolved) {
            return returnOrThrow();
        }
        R recResult = null;
        Throwable recException = null;
        if (onRecursion == null) {
            recException = new RecursiveComputationException();
        } else {
            try {
                recResult = onRecursion.get();
            } catch (Throwable t) {
                recException = t;
            }
        }
        if (!recursionResolved) {
            result = recResult;
            exception = recException;
            recursionResolved = true;
        }
        return returnOrThrow();
    }

    private R returnOrThrow() throws RecursiveComputationException {
        if (exception != null) {
            switch (exception) {
                case RuntimeException re -> throw re;
                case Error err -> throw err;
                case RecursiveComputationException rce -> throw rce;
                default -> {
                }
            }
            throw new IllegalStateException(exception);
        }
        return result;
    }
}
