package ru.itmo;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

public class MemoizedFunction<T, R> {
    private static final int NEW = 0;
    private static final int COMPUTING = 1;
    private static final int DONE = 2;

    private final Function<T, R> function;
    private final Function<T, R> onRecursion;
    private final Object mapLock = new Object();
    private final Map<T, Cell> cells = new HashMap<>();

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
        Cell cell;
        synchronized (mapLock) {
            cell = cells.get(argument);
            if (cell == null) {
                cell = new Cell();
                cells.put(argument, cell);
            }
        }

        synchronized (cell) {
            while (true) {
                if (cell.state == DONE) {
                    return cell.resultOrThrow();
                }
                if (cell.state == COMPUTING) {
                    if (cell.computingThread == Thread.currentThread()) {
                        return cell.handleRecursion(argument);
                    }
                    cell.wait();
                    continue;
                }
                cell.state = COMPUTING;
                cell.computingThread = Thread.currentThread();
                break;
            }
        }

        R result = null;
        RuntimeException runtimeFailure = null;
        try {
            result = function.apply(argument);
        } catch (RuntimeException e) {
            runtimeFailure = e;
        }

        synchronized (cell) {
            if (cell.hasRecursiveOutcome) {
                cell.value = cell.recursiveValue;
                cell.failure = cell.recursiveRuntimeFailure;
                cell.recursiveFailure = cell.recursiveComputationFailure;
            } else if (runtimeFailure != null) {
                cell.failure = runtimeFailure;
            } else {
                cell.value = result;
            }
            cell.state = DONE;
            cell.computingThread = null;
            cell.notifyAll();
            return cell.resultOrThrow();
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения в точке {@code argument} завершилось
     * (успешно или исключением), иначе {@code false}. Сам вызов {@code isComputedAt} вычисление
     * не запускает.
     */
    public boolean isComputedAt(T argument) {
        Cell cell;
        synchronized (mapLock) {
            cell = cells.get(argument);
        }
        if (cell == null) {
            return false;
        }
        synchronized (cell) {
            return cell.state == DONE;
        }
    }

    private class Cell {
        private int state = NEW;
        private Thread computingThread;
        private R value;
        private RuntimeException failure;
        private RecursiveComputationException recursiveFailure;

        private boolean hasRecursiveOutcome;
        private R recursiveValue;
        private RuntimeException recursiveRuntimeFailure;
        private RecursiveComputationException recursiveComputationFailure;

        private R handleRecursion(T argument) throws RecursiveComputationException {
            if (hasRecursiveOutcome) {
                if (recursiveComputationFailure != null) {
                    throw recursiveComputationFailure;
                }
                if (recursiveRuntimeFailure != null) {
                    throw recursiveRuntimeFailure;
                }
                return recursiveValue;
            }
            if (onRecursion == null) {
                recursiveComputationFailure = new RecursiveComputationException();
                hasRecursiveOutcome = true;
                throw recursiveComputationFailure;
            }
            try {
                R result = onRecursion.apply(argument);
                recursiveValue = result;
                hasRecursiveOutcome = true;
                return result;
            } catch (RuntimeException e) {
                recursiveRuntimeFailure = e;
                hasRecursiveOutcome = true;
                throw e;
            }
        }

        private R resultOrThrow() throws RecursiveComputationException {
            if (recursiveFailure != null) {
                throw recursiveFailure;
            }
            if (failure != null) {
                throw failure;
            }
            return value;
        }
    }
}