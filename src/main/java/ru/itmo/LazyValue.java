package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Object lock = new Object();
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private volatile Result<R> result;
    private boolean computing;
    private Result<R> recursiveResult;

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
            if (result != null) {
                return result.get();
            }
            if (computing) {
                return resolveRecursion().get();
            }

            computing = true;
            try {
                Result<R> suppliedResult = evaluate(supplier);
                result = recursiveResult == null ? suppliedResult : recursiveResult;
                return result.get();
            } finally {
                computing = false;
                recursiveResult = null;
            }
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return result != null;
    }

    private interface Result<R> {
        R get() throws RecursiveComputationException;
    }

    private Result<R> resolveRecursion() {
        if (recursiveResult == null) {
            recursiveResult = () -> {
                throw new RecursiveComputationException();
            };
            if (onRecursion != null) {
                recursiveResult = evaluate(onRecursion);
            }
        }
        return recursiveResult;
    }

    private Result<R> evaluate(Supplier<R> computation) {
        try {
            R value = computation.get();
            return () -> value;
        } catch (RuntimeException | Error failure) {
            return () -> {
                throw failure;
            };
        }
    }
}
