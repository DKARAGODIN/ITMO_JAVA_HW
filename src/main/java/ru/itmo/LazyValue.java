package ru.itmo;

import java.util.function.Supplier;

public class LazyValue<R> {
    private final Supplier<R> supplier;
    private final Supplier<R> onRecursion;

    private Thread owner;
    private Result<R> result;
    private Result<R> recursiveResult;
    private boolean handlingRecursion;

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
        boolean recursive;
        synchronized (this) {
            while (owner != null && owner != currentThread) {
                wait();
            }
            if (result != null) {
                return result.get();
            }
            recursive = owner == currentThread;
            if (!recursive) {
                owner = currentThread;
            }
        }

        if (recursive) {
            return getRecursiveResult();
        }

        Result<R> computed = compute(supplier);
        synchronized (this) {
            result = recursiveResult == null ? computed : recursiveResult;
            recursiveResult = null;
            owner = null;
            notifyAll();
            return result.get();
        }
    }

    /**
     * Возвращает {@code true}, если вычисление значения завершилось (успешно или исключением),
     * иначе {@code false}. Сам вызов {@code isReady} вычисление не запускает.
     */
    public synchronized boolean isReady() {
        return result != null;
    }

    private R getRecursiveResult() throws RecursiveComputationException {
        if (handlingRecursion) {
            throw new RecursiveComputationException();
        }
        if (recursiveResult == null) {
            if (onRecursion == null) {
                recursiveResult = new Result<>(null, new RecursiveComputationException());
            } else {
                handlingRecursion = true;
                recursiveResult = compute(onRecursion);
                handlingRecursion = false;
            }
        }
        return recursiveResult.get();
    }

    private Result<R> compute(Supplier<R> action) {
        try {
            return new Result<>(action.get(), null);
        } catch (RuntimeException | Error e) {
            return new Result<>(null, e);
        }
    }

    private record Result<R>(R value, Throwable error) {
        private R get() throws RecursiveComputationException {
            if (error instanceof RecursiveComputationException e) {
                throw e;
            }
            if (error instanceof RuntimeException e) {
                throw e;
            }
            if (error instanceof Error e) {
                throw e;
            }
            return value;
        }
    }
}
