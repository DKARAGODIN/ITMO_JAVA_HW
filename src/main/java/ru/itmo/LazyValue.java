package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private boolean computing;
    private volatile boolean ready;
    private R value;
    private RuntimeException failure;
    private boolean recurseFailure;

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
        if (!ready) {
            compute();
        }
        if (recurseFailure) {
            throw new RecursiveComputationException();
        }
        if (failure != null) {
            throw failure;
        }
        return value;
    }

    private synchronized void compute() {
        if (ready) {
            return;
        }
        if (computing) {
            if (onRecursion == null) {
                recurseFailure = true;
            } else {
                evaluate(onRecursion);
            }
        } else {
            computing = true;
            try {
                evaluate(supplier);
            } finally {
                computing = false;
            }
        }
        ready = true;
    }

    private void evaluate(Supplier<R> source) {
        try {
            R result = source.get();
            if (!ready) {
                value = result;
            }
        } catch (RuntimeException e) {
            if (!ready) {
                failure = e;
            }
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return ready;
    }
}
