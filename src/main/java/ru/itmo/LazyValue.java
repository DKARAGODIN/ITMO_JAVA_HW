package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private final Object lock = new Object();
    private volatile boolean ready;
    private boolean computing;
    private boolean handlingRecursion;
    private Outcome<R> outcome;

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
            return compute();
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return ready;
    }

    private R compute() throws RecursiveComputationException {
        if (outcome != null) {
            return outcome.get();
        }

        if (computing) {
            if (handlingRecursion) {
                throw new RecursiveComputationException();
            }

            handlingRecursion = true;
            outcome = onRecursion == null
                    ? new Outcome<>(null, new RecursiveComputationException())
                    : Outcome.evaluate(onRecursion);

            return outcome.get();
        }

        computing = true;

        try {
            Outcome<R> result = Outcome.evaluate(supplier);
            if (outcome == null) {
                outcome = result;
            }

            return outcome.get();
        } finally {
            computing = false;
            handlingRecursion = false;
            ready = outcome != null;
        }
    }

    private record Outcome<R>(R value, Throwable failure) {
        private static <R> Outcome<R> evaluate(Supplier<R> supplier) {
            try {
                return new Outcome<>(supplier.get(), null);
            } catch (RuntimeException | Error e) {
                return new Outcome<>(null, e);
            }
        }

        private R get() throws RecursiveComputationException {
            return switch (failure) {
                case null -> value;
                case RecursiveComputationException e -> throw e;
                case RuntimeException e -> throw e;
                case Error e -> throw e;
                default -> throw new AssertionError(failure);
            };
        }
    }
}
