package ru.itmo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public class MemoizedFunction<T, R> {
    private static final Object NULL_KEY = new Object();

    private final Function<T, R> function;
    private final Function<T, R> onRecursion;
    private final ConcurrentHashMap<Object, Cell<T, R>> cells = new ConcurrentHashMap<>();

    public MemoizedFunction(Function<T, R> function) {
        this(function, null);
    }

    /**
     * Создаёт мемоизированную функцию с обработкой рекурсивных вызовов (задание 3).
     *
     * @param onRecursion вызывается, если вычисление в точке рекурсивно вызывает {@code apply}
     *     в той же точке; может быть {@code null}
     */
    public MemoizedFunction(Function<T, R> function, Function<T, R> onRecursion) {
        this.function = function;
        this.onRecursion = onRecursion;
    }

    /**
     * Запрашивает значение функции в точке {@code argument}.
     *
     * <p>1. Если значение функции в точке не было вычислено, то вызвавший {@code apply} поток
     * используется для вычисления этого значения.
     *
     * <p>2. Если некоторый другой поток вычисляет значение функции в точке {@code argument},
     * то вызвавший {@code apply} поток блокируется до тех пор, пока вычисление не завершится
     * (возможно, аварийно).
     * Обратите внимание, что для первого задания не требуется реализовывать т.н. fine-grained
     * locking, т.е. возможность нескольким потокам параллельно вычислять значения в нескольких
     * точках. Обратите внимание и на то, что от вас это потребуется сделать в следующем задании.
     *
     * <p>3. Вызов {@code apply} может завершиться следующими способами:
     * <ul>
     *     <li>Если вычисление значения в точке было успешно и вернуло объект X, то этот и все
     *     последующие вызовы {@code apply} в этой точке закончатся именно возвращением того же
     *     самого X.</li>
     *     <li>Если вычисление значения бросило {@code RuntimeException e}, то этот и все
     *     последующие вызовы {@code apply} в этой точке должны бросать тот же самый
     *     {@code e}.</li>
     *     <li>Если вычисление в точке рекурсивно вызвало {@code apply} в той же точке, результат
     *     определяется {@code onRecursion} или становится {@code RecursiveComputationException}
     *     (задание 3, см. README).</li>
     * </ul>
     *
     * <p>Если ожидающий поток прервали ({@code Thread.interrupt}), то <b>данный</b> вызов
     * {@code apply} может бросить {@code InterruptedException}, но не обязан.
     */
    public R apply(T argument) throws RecursiveComputationException, InterruptedException {
        Cell<T, R> cell = cells.computeIfAbsent(key(argument), k -> new Cell<>());
        return cell.getOrCompute(argument, function, onRecursion);
    }

    /**
     * Возвращает {@code true}, если вычисление значения в точке {@code argument} завершилось
     * (успешно или исключением), иначе {@code false}. Сам вызов {@code isComputedAt} вычисление
     * не запускает.
     */
    public boolean isComputedAt(T argument) {
        Cell<T, R> cell = cells.get(key(argument));
        return cell != null && cell.isReady();
    }

    private Object key(T argument) {
        return argument == null ? NULL_KEY : argument;
    }

    private static final class Cell<T, R> {
        private enum State {
            EMPTY,
            RUNNING,
            READY
        }

        private State state = State.EMPTY;
        private R result;
        private Throwable error;
        private Thread computingThread;

        R getOrCompute(T argument, Function<T, R> function, Function<T, R> onRecursion)
                throws RecursiveComputationException, InterruptedException {
            synchronized (this) {
                while (state == State.RUNNING && computingThread != Thread.currentThread()) {
                    wait();
                }
                if (state == State.READY) {
                    return readyResult();
                }
                if (state == State.RUNNING) {
                    return handleRecursionLocked(argument, onRecursion);
                }

                state = State.RUNNING;
                computingThread = Thread.currentThread();
            }

            try {
                R value = function.apply(argument);
                synchronized (this) {
                    if (state != State.READY) {
                        completeWithValueLocked(value);
                    }
                }
            } catch (RuntimeException e) {
                synchronized (this) {
                    if (state != State.READY) {
                        completeWithErrorLocked(e);
                    }
                }
            }

            synchronized (this) {
                return readyResult();
            }
        }

        synchronized boolean isReady() {
            return state == State.READY;
        }

        private R handleRecursionLocked(T argument, Function<T, R> onRecursion)
                throws RecursiveComputationException {
            if (onRecursion == null) {
                RecursiveComputationException ex = new RecursiveComputationException();
                completeWithErrorLocked(ex);
                throw ex;
            }

            try {
                R value = onRecursion.apply(argument);
                completeWithValueLocked(value);
                return value;
            } catch (RuntimeException e) {
                completeWithErrorLocked(e);
                throw e;
            }
        }

        private void completeWithValueLocked(R value) {
            result = value;
            error = null;
            state = State.READY;
            computingThread = null;
            notifyAll();
        }

        private void completeWithErrorLocked(Throwable e) {
            error = e;
            state = State.READY;
            computingThread = null;
            notifyAll();
        }

        private R readyResult() throws RecursiveComputationException {
            if (error != null) {
                if (error instanceof RecursiveComputationException rce) {
                    throw rce;
                }
                if (error instanceof RuntimeException re) {
                    throw re;
                }
                throw new IllegalStateException("Unexpected checked exception", error);
            }
            return result;
        }
    }
}
