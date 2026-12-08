package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Object monitor = new Object();
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private Thread computingThread;
    private Outcome<R> outcome;
    private boolean ready;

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
        Thread currentThread = Thread.currentThread();
        boolean shouldCompute = false;
        synchronized (monitor) {
            while (!ready) {
                if (computingThread == currentThread) {
                    if (outcome != null) {
                        return outcome.get();
                    }
                    break;
                }
                if (computingThread == null) {
                    computingThread = currentThread;
                    shouldCompute = true;
                    break;
                }
                monitor.wait();
            }
            if (ready) {
                return outcome.get();
            }
        }
        if (shouldCompute) {
            return compute();
        }
        return getRecursiveOutcome();
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        synchronized (monitor) {
            return ready;
        }
    }

    private R compute() throws RecursiveComputationException {
        Outcome<R> computedOutcome;
        try {
            computedOutcome = Outcome.success(supplier.get());
        } catch (RuntimeException | Error e) {
            computedOutcome = Outcome.failure(e);
        }
        synchronized (monitor) {
            if (outcome == null) {
                outcome = computedOutcome;
            }
            ready = true;
            computingThread = null;
            monitor.notifyAll();
            return outcome.get();
        }
    }

    private R getRecursiveOutcome() throws RecursiveComputationException {
        Outcome<R> recursiveOutcome;
        if (onRecursion == null) {
            recursiveOutcome = Outcome.failure(new RecursiveComputationException());
        } else {
            try {
                recursiveOutcome = Outcome.success(onRecursion.get());
            } catch (RuntimeException | Error e) {
                recursiveOutcome = Outcome.failure(e);
            }
        }
        synchronized (monitor) {
            if (outcome == null) {
                outcome = recursiveOutcome;
            }
            return outcome.get();
        }
    }

    private static final class Outcome<R> {
        private final R value;
        private final Throwable failure;

        private Outcome(R value, Throwable failure) {
            this.value = value;
            this.failure = failure;
        }

        private static <R> Outcome<R> success(R value) {
            return new Outcome<>(value, null);
        }

        private static <R> Outcome<R> failure(Throwable failure) {
            return new Outcome<>(null, failure);
        }

        private R get() throws RecursiveComputationException {
            if (failure instanceof RecursiveComputationException exception) {
                throw exception;
            }
            if (failure instanceof RuntimeException exception) {
                throw exception;
            }
            if (failure instanceof Error exception) {
                throw exception;
            }
            return value;
        }
    }
}
