package ru.itmo.model;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import ru.itmo.aunit.ATest;
import ru.itmo.aunit.Ignore;

public class TestRunner {
    /**
     * Запускает тесты из переданных классов.
     *
     * @return результаты всех тестов, в том числе пропущенных, в любом порядке
     * @throws TestExecutionException если бросил исключение метод {@code @SetUp} или
     *     {@code @TearDown}; причина ({@code getCause}) — это исключение
     */
    public Collection<TestResult> runTests(List<Class<?>> classesToTest) throws TestExecutionException {
        List<TestResult> results = new ArrayList<>();
        for (Class<?> testClass : classesToTest) {
            runClass(testClass, results);
        }
        return results;
    }

    private void runClass(Class<?> testClass, List<TestResult> results) {
        List<Method> tests = new ArrayList<>();
        for (Method method : testClass.getDeclaredMethods()) {
            if (method.isAnnotationPresent(ATest.class)) {
                tests.add(method);
            }
        }

        Object instance = createInstance(testClass);
        for (Method test : tests) {
            ATest annotation = test.getAnnotation(ATest.class);
            Ignore ignore = test.getAnnotation(Ignore.class);
            if (ignore != null) {
                results.add(TestResult.ignored(testClass.getSimpleName(), test.getName(), ignore.reason()));
            } else {
                results.add(runTest(testClass, instance, test, annotation));
            }
        }
    }

    private TestResult runTest(Class<?> testClass, Object instance, Method test, ATest annotation) {
        long startNanos = System.nanoTime();
        Throwable throwable = null;
        try {
            invokeMethod(test, instance);
        } catch (Throwable failure) {
            throwable = failure;
        }
        return toResult(testClass.getSimpleName(), test.getName(),
                elapsedNanos(startNanos), throwable, annotation);
    }

    private static TestResult toResult(String testCaseName, String testName, long timeNanos,
            Throwable throwable, ATest annotation) {
        Class<? extends Throwable> expected = annotation.expected();
        boolean hasExpected = expected != ATest.None.class;

        if (throwable == null) {
            if (hasExpected) {
                return TestResult.failure(testCaseName, testName, timeNanos,
                        new AssertionError("Expected " + expected.getName() + " to be thrown"));
            }
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        if (hasExpected && expected.isInstance(throwable)) {
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        return TestResult.failure(testCaseName, testName, timeNanos, throwable);
    }

    private static void invokeMethod(Method method, Object instance) throws Throwable {
        try {
            method.setAccessible(true);
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause != null) {
                throw cause;
            }
            throw e;
        }
    }

    private static Object createInstance(Class<?> testClass) {
        try {
            Constructor<?> constructor = testClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot create an instance of " + testClass.getName(), e);
        }
    }

    private static long elapsedNanos(long startNanos) {
        long elapsed = System.nanoTime() - startNanos;
        return elapsed > 0 ? elapsed : 1;
    }
}
