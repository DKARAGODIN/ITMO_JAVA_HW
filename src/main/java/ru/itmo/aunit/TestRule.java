package ru.itmo.aunit;

/**
 * Правило, которое оборачивает запуск теста.
 */
@FunctionalInterface
public interface TestRule {
    /**
     * Оборачивает запуск теста. Сам {@code base} внутри {@code apply} запускать нельзя, его
     * можно запускать только внутри возвращённого {@link Statement}.
     *
     * @param base запуск теста, возможно уже обёрнутый предыдущими правилами
     * @return обёрнутый запуск теста
     */
    Statement apply(Statement base);
}
