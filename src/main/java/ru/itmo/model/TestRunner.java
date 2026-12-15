package ru.itmo.model;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import ru.itmo.aunit.ATest;
import ru.itmo.aunit.AfterEach;
import ru.itmo.aunit.BeforeEach;
import ru.itmo.aunit.Ignore;
import ru.itmo.aunit.Rule;
import ru.itmo.aunit.SetUp;
import ru.itmo.aunit.Statement;
import ru.itmo.aunit.TearDown;
import ru.itmo.aunit.TestRule;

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

    private void runClass(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        List<Method> tests = new ArrayList<>();
        List<Method> beforeEach = new ArrayList<>();
        List<Method> afterEach = new ArrayList<>();
        List<Method> setUp = new ArrayList<>();
        List<Method> tearDown = new ArrayList<>();
        List<Field> rules = new ArrayList<>();

        for (Method method : testClass.getDeclaredMethods()) {
            if (method.isAnnotationPresent(ATest.class)) {
                tests.add(method);
            }
            if (method.isAnnotationPresent(BeforeEach.class)) {
                beforeEach.add(method);
            }
            if (method.isAnnotationPresent(AfterEach.class)) {
                afterEach.add(method);
            }
            if (method.isAnnotationPresent(SetUp.class)) {
                setUp.add(method);
            }
            if (method.isAnnotationPresent(TearDown.class)) {
                tearDown.add(method);
            }
        }
        for (Field field : testClass.getDeclaredFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                field.setAccessible(true);
                rules.add(field);
            }
        }

        Object instance = createInstance(testClass);
        Throwable setUpFailure = null;
        try {
            invokeAll(setUp, instance);
        } catch (Throwable throwable) {
            setUpFailure = throwable;
        }

        Throwable tearDownFailure = null;
        try {
            if (setUpFailure == null) {
                for (Method test : tests) {
                    ATest annotation = test.getAnnotation(ATest.class);
                    Ignore ignore = test.getAnnotation(Ignore.class);
                    if (ignore != null) {
                        results.add(TestResult.ignored(
                                testClass.getSimpleName(), test.getName(), ignore.reason()));
                    } else {
                        results.add(runTest(testClass, instance, test, annotation,
                                beforeEach, afterEach, rules));
                    }
                }
            }
        } finally {
            try {
                invokeAll(tearDown, instance);
            } catch (Throwable throwable) {
                tearDownFailure = throwable;
            }
        }

        if (setUpFailure != null) {
            addSuppressed(setUpFailure, tearDownFailure);
            throw new TestExecutionException(setUpFailure);
        }
        if (tearDownFailure != null) {
            throw new TestExecutionException(tearDownFailure);
        }
    }

    private TestResult runTest(Class<?> testClass, Object instance, Method test, ATest annotation,
            List<Method> beforeEach, List<Method> afterEach, List<Field> rules) {
        long startNanos = System.nanoTime();
        Outcome outcome = executeTest(instance, test, beforeEach, afterEach, rules);
        return toResult(testClass.getSimpleName(), test.getName(),
                elapsedNanos(startNanos), outcome, annotation);
    }

    private Outcome executeTest(Object instance, Method test, List<Method> beforeEach,
            List<Method> afterEach, List<Field> rules) {
        Statement statement;
        try {
            statement = buildStatement(instance, test, beforeEach, afterEach);
            for (Field field : rules) {
                TestRule rule = (TestRule) field.get(instance);
                statement = rule.apply(statement);
            }
        } catch (Throwable throwable) {
            return new Outcome(throwable, false);
        }

        try {
            statement.evaluate();
            return new Outcome(null, true);
        } catch (Throwable throwable) {
            return new Outcome(throwable, true);
        }
    }

    private Statement buildStatement(Object instance, Method test,
            List<Method> beforeEach, List<Method> afterEach) {
        return () -> {
            Throwable failure = null;
            try {
                invokeAll(beforeEach, instance);
                invokeMethod(test, instance);
            } catch (Throwable throwable) {
                failure = throwable;
            }

            Throwable afterFailure = null;
            try {
                invokeAll(afterEach, instance);
            } catch (Throwable throwable) {
                afterFailure = throwable;
            }

            if (afterFailure != null) {
                addSuppressed(afterFailure, failure);
                failure = afterFailure;
            }
            if (failure != null) {
                throw failure;
            }
        };
    }

    private static void invokeAll(List<Method> methods, Object instance) throws Throwable {
        Throwable failure = null;
        for (Method method : methods) {
            try {
                invokeMethod(method, instance);
            } catch (Throwable throwable) {
                if (failure == null) {
                    failure = throwable;
                } else {
                    addSuppressed(failure, throwable);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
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

    private static void addSuppressed(Throwable primary, Throwable secondary) {
        if (primary != null && secondary != null && !primary.equals(secondary)) {
            primary.addSuppressed(secondary);
        }
    }

    private static TestResult toResult(String testCaseName, String testName, long timeNanos,
            Outcome outcome, ATest annotation) {
        Throwable throwable = outcome.throwable();
        Class<? extends Throwable> expected = annotation.expected();
        boolean hasExpected = expected != ATest.None.class;

        if (throwable == null) {
            if (hasExpected) {
                return TestResult.failure(testCaseName, testName, timeNanos,
                        new AssertionError("Expected " + expected.getName() + " thrown"));
            }
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        if (outcome.checkExpected() && hasExpected && expected.isInstance(throwable)) {
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        return TestResult.failure(testCaseName, testName, timeNanos, throwable);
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

    private record Outcome(Throwable throwable, boolean checkExpected) {
    }
}
