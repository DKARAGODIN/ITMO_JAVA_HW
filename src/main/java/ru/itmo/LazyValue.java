package ru.itmo;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private final AtomicReference<Thread> owner = new AtomicReference<>();
    private final CountDownLatch done = new CountDownLatch(1);
    private volatile Outcome<R> outcome;
    private Outcome<R> recursionOutcome;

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
        Outcome<R> result = outcome;
        if (result == null) {
            Thread current = Thread.currentThread();
            if (owner.compareAndSet(null, current)) {
                result = compute();
            } else if (owner.get() == current) {
                // Вычисление ещё не закончено (иначе outcome уже был бы виден), а мы его владелец,
                // значит, вычисление вызвало get у самого себя.
                result = handleRecursion();
            } else {
                done.await();
                result = outcome;
            }
        }
        return result.get();
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return outcome != null;
    }

    private Outcome<R> compute() {
        Outcome<R> result;
        try {
            R value = supplier.get();
            result = Outcome.ofValue(value);
        } catch (RuntimeException | Error e) {
            result = Outcome.ofFailure(e);
        }
        if (recursionOutcome != null) {
            // Результат рекурсивного вызова становится результатом всего вычисления.
            result = recursionOutcome;
        }
        outcome = result;
        done.countDown();
        return result;
    }

    private Outcome<R> handleRecursion() {
        if (recursionOutcome == null) {
            // Заглушка на случай, если сам onRecursion рекурсивно вызовет get.
            recursionOutcome = Outcome.ofFailure(new RecursiveComputationException());
            if (onRecursion != null) {
                try {
                    recursionOutcome = Outcome.ofValue(onRecursion.get());
                } catch (RuntimeException | Error e) {
                    recursionOutcome = Outcome.ofFailure(e);
                }
            }
        }
        return recursionOutcome;
    }

    private record Outcome<R>(R value, Throwable failure) {
        static <R> Outcome<R> ofValue(R value) {
            return new Outcome<>(value, null);
        }

        static <R> Outcome<R> ofFailure(Throwable failure) {
            return new Outcome<>(null, failure);
        }

        R get() throws RecursiveComputationException {
            switch (failure) {
                case null -> {
                    return value;
                }
                case RecursiveComputationException e -> throw e;
                case RuntimeException e -> throw e;
                case Error e -> throw e;
                default -> throw new IllegalStateException(failure);
            }
        }
    }
}
