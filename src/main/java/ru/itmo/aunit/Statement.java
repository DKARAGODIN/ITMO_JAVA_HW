package ru.itmo.aunit;

/**
 * Запуск теста, возможно обёрнутый правилами {@link TestRule}.
 */
@FunctionalInterface
public interface Statement {
    /**
     * Выполняет тест вместе с {@code @BeforeEach} и {@code @AfterEach}.
     *
     * @throws Throwable исключение теста, {@code @BeforeEach} или {@code @AfterEach} как есть, без обёрток из
     *     reflection API; обёртка правила может бросить и своё исключение
     */
    void evaluate() throws Throwable;
}
