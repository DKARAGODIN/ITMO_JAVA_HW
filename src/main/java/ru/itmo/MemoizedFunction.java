package ru.itmo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

public class MemoizedFunction<T, R> {
    private final Function<T, R> function;
    private final Function<T, R> onRecursion;
    private final ConcurrentHashMap<T, LazyValue<R>> values = new ConcurrentHashMap<>();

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
        LazyValue<R> lazyValue = values.computeIfAbsent(argument, this::createLazyValue);
        return lazyValue.get();
    }

    /**
     * Возвращает {@code true}, если вычисление значения в точке {@code argument} завершилось
     * (успешно или исключением), иначе {@code false}. Сам вызов {@code isComputedAt} вычисление
     * не запускает.
     */
    public boolean isComputedAt(T argument) {
        LazyValue<R> lazyValue = values.get(argument);
        return (lazyValue != null) && lazyValue.isReady();
    }

    private LazyValue<R> createLazyValue(T argument) {
        Supplier<R> recursionHandler = null;
        if (onRecursion != null) {
            recursionHandler = () -> onRecursion.apply(argument);
        }
        return new LazyValue<>(() -> function.apply(argument), recursionHandler);
    }
}
