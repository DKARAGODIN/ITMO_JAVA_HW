package ru.itmo;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

public class LazyValue<R> {

    private enum State {
        FST,
        SND,
        THR
    }

    private final Supplier<R> supplier;
    private final Lock mtx;
    private R value;
    private RuntimeException exception;
    private final Condition cv;
    private final AtomicReference<State> status;
    private final Supplier<R> onRecursion;
    private Thread owner;
    private boolean handlingRecursion;
    private RecursiveComputationException recursionException;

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
        this.mtx = new ReentrantLock();
        cv = mtx.newCondition();
        status = new AtomicReference<>(State.FST);
        this.supplier = supplier;
        value = null;
        exception = null;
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
        if (status.get() == State.THR) {
            return valueOr();
        }

        mtx.lockInterruptibly();
        try {
            while (status.get() == State.SND && owner != Thread.currentThread()) {
                cv.await();
            }

            if (status.compareAndSet(State.FST, State.SND)) {
                owner = Thread.currentThread();
                try {
                    compute(supplier);
                } finally {
                    owner = null;
                    status.compareAndSet(State.SND, State.FST);
                    cv.signalAll();
                }
            } else if (status.get() == State.SND) {
                if (onRecursion == null || handlingRecursion) {
                    recursionException = new RecursiveComputationException();
                    status.set(State.THR);
                } else {
                    handlingRecursion = true;
                    try {
                        compute(onRecursion);
                    } finally {
                        handlingRecursion = false;
                    }
                }
                cv.signalAll();
            }

            return valueOr();
        } finally {
            mtx.unlock();
        }
    }

    private R valueOr() throws RecursiveComputationException {
        if (recursionException != null) {
            throw recursionException;
        }
        if (exception != null) {
            throw exception;
        }
        return value;
    }

    private void compute(Supplier<R> computation) {
        R result = null;
        RuntimeException failure = null;
        mtx.unlock();
        try {
            result = computation.get();
        } catch (RuntimeException e) {
            failure = e;
        } finally {
            mtx.lock();
        }

        if (status.get() == State.SND) {
            value = result;
            exception = failure;
            status.set(State.THR);
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return status.get() == State.THR;
    }
}
