package ru.itmo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public class MemoizedFunction<T, R> {

    private final Function<T, R> function;
    private final Function<T, R> onRecursion;

    private final ConcurrentHashMap<T, Cell<R>> cache = new ConcurrentHashMap<>();

    private final ThreadLocal<Object[]> inProgress =
            ThreadLocal.withInitial(() -> new Object[0]);

    public MemoizedFunction(Function<T, R> function) {
        this(function, null);
    }

    private static final class Cell<R> {
        enum State {
            PENDING, COMPUTING, DONE
        }

        volatile State state = State.PENDING;
        R value;
        Throwable error;

        boolean recursionHappened;
        R recursionValue;
        Throwable recursionError;

        R result() throws RecursiveComputationException {
            if (error != null) {
                if (error instanceof RuntimeException re) {
                    throw re;
                }
                if (error instanceof RecursiveComputationException rce) {
                    throw rce;
                }
                throw new IllegalStateException(error);
            }
            return value;
        }
    }

    private boolean isRecursive(T argument) {
        Object[] stack = inProgress.get();
        for (Object o : stack) {
            if (java.util.Objects.equals(o, argument)) {
                return true;
            }
        }
        return false;
    }

    private R handleRecursion(T argument, Cell<R> cell) throws RecursiveComputationException {
        if (onRecursion == null) {
            RecursiveComputationException e = new RecursiveComputationException();
            cell.recursionHappened = true;
            cell.recursionError = e;
            throw e;
        }
        try {
            R v = onRecursion.apply(argument);
            cell.recursionHappened = true;
            cell.recursionValue = v;
            return v;
        } catch (RuntimeException e) {
            cell.recursionHappened = true;
            cell.recursionError = e;
            throw e;
        }
    }

    private void pushInProgress(T argument) {
        Object[] old = inProgress.get();
        Object[] next = java.util.Arrays.copyOf(old, old.length + 1);
        next[old.length] = argument;
        inProgress.set(next);
    }

    private void popInProgress() {
        Object[] old = inProgress.get();
        if (old.length == 0) {
            return;
        }
        Object[] next = java.util.Arrays.copyOf(old, old.length - 1);
        if (next.length == 0) {
            inProgress.remove();
        } else {
            inProgress.set(next);
        }
    }

    /**
     * Создаёт мемоизированную функцию с обработкой рекурсивных вызовов (задание 3).
     *
     * @param onRecursion вызывается, если вычисление в точке рекурсивно вызывает {@code apply}
     *                    в той же точке; может быть {@code null}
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
        Cell<R> cell = cache.computeIfAbsent(argument, a -> new Cell<>());

        if (isRecursive(argument)) {
            return handleRecursion(argument, cell);
        }

        synchronized (cell) {
            while (true) {
                if (cell.state == Cell.State.DONE) {
                    return cell.result();
                }
                if (cell.state == Cell.State.COMPUTING) {
                    try {
                        cell.wait();
                    } catch (InterruptedException e) {
                        throw new InterruptedException();
                    }
                    continue;
                }
                cell.state = Cell.State.COMPUTING;
                break;
            }
        }

        pushInProgress(argument);
        R computed;
        try {
            computed = function.apply(argument);
        } catch (RuntimeException e) {
            synchronized (cell) {
                cell.error = e;
                cell.state = Cell.State.DONE;
                cell.notifyAll();
            }
            throw e;
        } catch (Throwable t) {
            synchronized (cell) {
                cell.state = Cell.State.PENDING;
                cell.notifyAll();
            }
            throw t;
        } finally {
            popInProgress();
        }

        synchronized (cell) {
            if (cell.recursionHappened) {
                cell.value = cell.recursionValue;
                cell.error = cell.recursionError;
            } else {
                cell.value = computed;
            }
            cell.state = Cell.State.DONE;
            cell.notifyAll();
        }

        return cell.result();
    }

    /**
     * Возвращает {@code true}, если вычисление значения в точке {@code argument} завершилось
     * (успешно или исключением), иначе {@code false}. Сам вызов {@code isComputedAt} вычисление
     * не запускает.
     */
    public boolean isComputedAt(T argument) {
        Cell<R> cell = cache.get(argument);
        return cell != null && cell.state == Cell.State.DONE;
    }
}
