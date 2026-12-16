package ru.itmo.aunit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Помечает тестовый метод.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ATest {
    /**
     * Исключение, которое должен бросить тест: тест успешен, только если бросил исключение
     * этого класса или его наследника. По умолчанию ({@link None}) тест не должен бросать
     * исключений.
     */
    Class<? extends Throwable> expected() default None.class;

    /**
     * Ограничение времени выполнения теста в миллисекундах; 0 — без ограничения.
     */
    long timeout() default 0;

    /**
     * Значение {@link #expected()} по умолчанию: тест не должен бросать исключений.
     */
    final class None extends Throwable {
        private None() {
        }
    }
}
