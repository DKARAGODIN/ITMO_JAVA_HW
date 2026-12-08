package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {

    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;

    private static final Object NOT_COMPUTED = new Object();
    private static final Object COMPUTING = new Object();

    private volatile Object state = NOT_COMPUTED;

    private final ThreadLocal<Boolean> inComputation = new ThreadLocal<>();
    private volatile boolean recursionHappened;
    private R recursionValue;
    private Throwable recursionError;

    public LazyValue(Supplier<R> supplier) {
        this(supplier, null);
    }

    /**
     * Создаёт ленивое значение с обработкой рекурсивных вызовов (задание 3).
     *
     * @param onRecursion вызывается, если вычисление рекурсивно вызывает {@code get} у самого
     *                    себя; может быть {@code null}
     */
    public LazyValue(Supplier<R> supplier, Supplier<R> onRecursion) {
        this.supplier = supplier;
        this.onRecursion = onRecursion;
    }

    private static final class Failure {
        final Throwable exception;

        Failure(Throwable e) {
            this.exception = e;
        }
    }

    private R handleRecursion() throws RecursiveComputationException {
        if (onRecursion == null) {
            RecursiveComputationException e = new RecursiveComputationException();
            recursionHappened = true;
            recursionError = e;
            throw e;
        }
        try {
            R v = onRecursion.get();
            recursionHappened = true;
            recursionValue = v;
            return v;
        } catch (RuntimeException e) {
            recursionHappened = true;
            recursionError = e;
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    private R unwrap(Object s) throws RecursiveComputationException {
        if (s instanceof Failure f) {
            if (f.exception instanceof RuntimeException re) {
                throw re;
            }
            if (f.exception instanceof RecursiveComputationException rce) {
                throw rce;
            }
            throw new IllegalStateException(f.exception);
        }
        return (R) s;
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
        Object s = state;
        if (s != NOT_COMPUTED && s != COMPUTING) {
            return unwrap(s);
        }

        if (Boolean.TRUE.equals(inComputation.get())) {
            return handleRecursion();
        }

        synchronized (this) {
            while (true) {
                s = state;
                if (s != NOT_COMPUTED && s != COMPUTING) {
                    return unwrap(s);
                }
                if (s == COMPUTING) {
                    wait();
                    if (Thread.interrupted()) {
                        throw new InterruptedException();
                    }
                    continue;
                }
                state = COMPUTING;
                break;
            }
        }

        Object result;
        inComputation.set(Boolean.TRUE);
        try {
            result = supplier.get();
        } catch (RuntimeException e) {
            result = new Failure(e);
        } catch (Throwable t) {
            synchronized (this) {
                state = NOT_COMPUTED;
                notifyAll();
            }
            throw t;
        } finally {
            inComputation.remove();
        }

        synchronized (this) {
            if (recursionHappened) {
                if (recursionError != null) {
                    state = new Failure(recursionError);
                } else {
                    state = recursionValue;
                }
            } else {
                state = result;
            }
            notifyAll();
        }

        return unwrap(state);
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        Object s = state;
        return s != NOT_COMPUTED && s != COMPUTING;
    }
}
