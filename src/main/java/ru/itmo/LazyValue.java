package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private enum State {
        EMPTY,
        RUNNING,
        READY
    }

    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;

    private State state = State.EMPTY;
    private R result;
    private Throwable error;
    private Thread computingThread;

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
        synchronized (this) {
            while (state == State.RUNNING && computingThread != Thread.currentThread()) {
                wait();
            }
            if (state == State.READY) {
                return readyResult();
            }
            if (state == State.RUNNING) {
                return handleRecursionLocked();
            }

            state = State.RUNNING;
            computingThread = Thread.currentThread();
        }

        try {
            R value = supplier.get();
            synchronized (this) {
                if (state != State.READY) {
                    completeWithValueLocked(value);
                }
            }
        } catch (RuntimeException e) {
            synchronized (this) {
                if (state != State.READY) {
                    completeWithErrorLocked(e);
                }
            }
        }

        synchronized (this) {
            return readyResult();
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public synchronized boolean isReady() {
        return state == State.READY;
    }

    private R handleRecursionLocked() throws RecursiveComputationException {
        if (onRecursion == null) {
            RecursiveComputationException ex = new RecursiveComputationException();
            completeWithErrorLocked(ex);
            throw ex;
        }

        try {
            R value = onRecursion.get();
            completeWithValueLocked(value);
            return value;
        } catch (RuntimeException e) {
            completeWithErrorLocked(e);
            throw e;
        }
    }

    private void completeWithValueLocked(R value) {
        result = value;
        error = null;
        state = State.READY;
        computingThread = null;
        notifyAll();
    }

    private void completeWithErrorLocked(Throwable e) {
        error = e;
        state = State.READY;
        computingThread = null;
        notifyAll();
    }

    private R readyResult() throws RecursiveComputationException {
        if (error != null) {
            if (error instanceof RecursiveComputationException rce) {
                throw rce;
            }
            if (error instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("Unexpected checked exception", error);
        }
        return result;
    }
}
