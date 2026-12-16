package ru.itmo.model;

import org.jspecify.annotations.Nullable;

/**
 * Результат одного теста.
 *
 * @param testCaseName простое имя тестового класса ({@link Class#getSimpleName()})
 * @param testName имя тестового метода
 * @param timeNanos время выполнения теста в наносекундах; у пропущенного теста 0
 * @param throwable исключение, с которым провалился тест; у остальных {@code null}
 * @param ignoreReason причина пропуска из {@code @Ignore}; у остальных {@code null}
 */
public record TestResult(
        String testCaseName,
        String testName,
        TestStatus testStatus,
        long timeNanos,
        @Nullable Throwable throwable,
        @Nullable String ignoreReason) {

    public static TestResult success(String testCaseName, String testName, long timeNanos) {
        return new TestResult(testCaseName, testName, TestStatus.SUCCESS, timeNanos, null, null);
    }

    public static TestResult failure(String testCaseName, String testName, long timeNanos, Throwable throwable) {
        return new TestResult(testCaseName, testName, TestStatus.FAIL, timeNanos, throwable, null);
    }

    public static TestResult ignored(String testCaseName, String testName, String ignoreReason) {
        return new TestResult(testCaseName, testName, TestStatus.IGNORED, 0, null, ignoreReason);
    }
}
