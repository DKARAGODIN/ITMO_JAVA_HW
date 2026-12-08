package ru.itmo;

import java.util.Objects;
import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private final Object lock = new Object();

    private volatile boolean ready;
    private Thread ownerThread;
    private R value;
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
            while (!ready && ownerThread != null && ownerThread != Thread.currentThread()) {
                lock.wait();
            }
            if (ready) {
                return returnOrThrow();
            }
            if (ownerThread == Thread.currentThread()) {
                if (onRecursion == null) {
                    exception = new RecursiveComputationException();
                    ready = true;
                    return returnOrThrow();
                }
                try {
                    value = onRecursion.get();
                } catch (Throwable t) {
                    exception = t;
                }
                ready = true;
                return returnOrThrow();
            }
            ownerThread = Thread.currentThread();
        }

        R computedValue = null;
        Throwable computedException = null;
        try {
            computedValue = supplier.get();
        } catch (Throwable t) {
            computedException = t;
        }

        synchronized (lock) {
            if (!ready) {
                value = computedValue;
                exception = computedException;
                ready = true;
            }
            ownerThread = null;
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

    private R returnOrThrow() throws RecursiveComputationException {
        return switch (exception) {
            case null -> value;
            case RecursiveComputationException rce -> throw rce;
            case RuntimeException re -> throw re;
            case Error err -> throw err;
            default -> throw new IllegalStateException("Unexpected", exception);
        };
    }
}
