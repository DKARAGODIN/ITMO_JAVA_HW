package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Object lock = new Object();
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;
    private volatile State state = State.NEW;
    private R value;
    private Throwable failure;

    private enum State {
        NEW,
        COMPUTING,
        HANDLING_RECURSION,
        RECURSION_RESOLVED,
        READY
    }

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
            switch (state) {
                case NEW -> compute();
                case COMPUTING -> resolveRecursion();
                case HANDLING_RECURSION -> throw new RecursiveComputationException();
                case RECURSION_RESOLVED, READY -> {
                    // The outcome is already stored.
                }
                default -> throw new AssertionError(state);
            }
            return result();
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public boolean isReady() {
        return state == State.READY;
    }

    private void compute() {
        state = State.COMPUTING;
        try {
            R computed = supplier.get();
            if (state == State.COMPUTING) {
                value = computed;
            }
        } catch (RuntimeException | Error e) {
            if (state == State.COMPUTING) {
                failure = e;
            }
        } finally {
            state = State.READY;
        }
    }

    private void resolveRecursion() {
        state = State.HANDLING_RECURSION;
        try {
            if (onRecursion == null) {
                failure = new RecursiveComputationException();
            } else {
                value = onRecursion.get();
            }
        } catch (RuntimeException | Error e) {
            failure = e;
        } finally {
            state = State.RECURSION_RESOLVED;
        }
    }

    private R result() throws RecursiveComputationException {
        if (failure instanceof RecursiveComputationException exception) {
            throw exception;
        }
        if (failure instanceof RuntimeException exception) {
            throw exception;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return value;
    }
}
