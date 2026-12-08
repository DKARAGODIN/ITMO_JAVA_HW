package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    @FunctionalInterface
    private interface Outcome<R> {
        R get() throws RecursiveComputationException;
    }

    private final Object lock = new Object();
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private volatile Outcome<R> outcome;
    private Outcome<R> recursionOutcome;
    private boolean computing;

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
        Outcome<R> cached = outcome;
        if (cached == null) {
            synchronized (lock) {
                cached = computeIfNeeded();
            }
        }
        return cached.get();
    }

    private Outcome<R> computeIfNeeded() {
        if (outcome != null) {
            return outcome;
        }
        if (computing) {
            return resolveRecursion();
        }
        computing = true;
        try {
            Outcome<R> supplied = evaluate(supplier);
            outcome = recursionOutcome == null ? supplied : recursionOutcome;
            return outcome;
        } finally {
            computing = false;
            recursionOutcome = null;
        }
    }

    private Outcome<R> resolveRecursion() {
        if (recursionOutcome == null) {
            var failure = new RecursiveComputationException();
            recursionOutcome = () -> {
                throw failure;
            };
            if (onRecursion != null) {
                recursionOutcome = evaluate(onRecursion);
            }
        }
        return recursionOutcome;
    }

    private static <R> Outcome<R> evaluate(Supplier<R> computation) {
        try {
            R value = computation.get();
            return () -> value;
        } catch (RuntimeException failure) {
            return () -> {
                throw failure;
            };
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return outcome != null;
    }
}
