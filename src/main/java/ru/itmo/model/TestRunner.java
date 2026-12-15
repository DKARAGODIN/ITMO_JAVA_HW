package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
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
        var results = new ArrayList<TestResult>();
        for (var testClass : classesToTest) {
            runTestClass(testClass, results);
        }
        return results;
    }

    private static void runTestClass(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        try {
            var instance = testClass.getConstructor().newInstance();
            var className = testClass.getSimpleName();
            var methods = testClass.getMethods();
            var beforeEach = findFixtures(methods, BeforeEach.class);
            var afterEach = findFixtures(methods, AfterEach.class);
            var ruleFields = Arrays.stream(testClass.getFields())
                    .filter(field -> field.isAnnotationPresent(Rule.class))
                    .toList();
            runClassFixtures(instance, findFixtures(methods, SetUp.class));
            for (var method : methods) {
                var test = method.getAnnotation(ATest.class);
                if (test != null) {
                    results.add(runTest(instance, className, method, test, beforeEach, afterEach, ruleFields));
                }
            }
            runClassFixtures(instance, findFixtures(methods, TearDown.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Method> findFixtures(Method[] methods, Class<? extends Annotation> annotation) {
        var fixtures = new ArrayList<Method>();
        for (var method : methods) {
            if (method.isAnnotationPresent(annotation)) {
                fixtures.add(method);
            }
        }
        return fixtures;
    }

    private static void runClassFixtures(
            Object instance,
            List<Method> fixtures
    ) throws IllegalAccessException, TestExecutionException {
        try {
            for (var fixture : fixtures) {
                fixture.invoke(instance);
            }
        } catch (InvocationTargetException e) {
            throw new TestExecutionException(e.getCause());
        }
    }

    private static TestResult runTest(
            Object instance,
            String className,
            Method method,
            ATest test,
            List<Method> beforeEach,
            List<Method> afterEach,
            List<Field> ruleFields
    ) {
        var testName = method.getName();
        var ignore = method.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(className, testName, ignore.reason());
        }

        var start = System.nanoTime();
        var timeout = test.timeout();
        Throwable failure;
        try {
            Statement statement = () -> evaluateTest(
                    instance,
                    method,
                    test.expected(),
                    beforeEach,
                    afterEach,
                    ruleFields
            );
            failure = timeout == 0 ? evaluate(statement) : evaluateWithTimeout(statement, timeout);
        } catch (TimeoutException e) {
            var elapsed = Math.max(1, System.nanoTime() - start);
            return TestResult.failure(className, testName, elapsed, new TestTimeoutException(timeout));
        }

        var elapsed = Math.max(1, System.nanoTime() - start);
        if (failure == null) {
            return TestResult.success(className, testName, elapsed);
        }
        return TestResult.failure(className, testName, elapsed, failure);
    }

    private static void evaluateTest(
            Object instance,
            Method method,
            Class<? extends Throwable> expected,
            List<Method> beforeEach,
            List<Method> afterEach,
            List<Field> ruleFields
    ) throws Throwable {
        Statement testBody = () -> invokeMethod(instance, method);
        if (ruleFields.isEmpty()) {
            runTestBody(instance, () -> evaluateExpected(testBody, expected), beforeEach, afterEach);
            return;
        }

        Statement statement = () -> runTestBody(instance, testBody, beforeEach, afterEach);
        for (var field : ruleFields) {
            var rule = (TestRule) field.get(instance);
            statement = rule.apply(statement);
        }
        evaluateExpected(statement, expected);
    }

    private static void invokeMethod(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static void evaluateExpected(Statement statement, Class<? extends Throwable> expected) throws Throwable {
        try {
            statement.evaluate();
        } catch (Throwable failure) {
            if (expected != ATest.None.class && expected.isInstance(failure)) {
                return;
            }
            throw failure;
        }
        if (expected != ATest.None.class) {
            throw new AssertionError("Expected exception: " + expected.getName());
        }
    }

    private static @Nullable Throwable evaluate(Statement statement) {
        try {
            statement.evaluate();
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    private static @Nullable Throwable evaluateWithTimeout(Statement statement, long timeout) throws TimeoutException {
        var task = new FutureTask<>(() -> evaluate(statement));
        Thread.ofPlatform().daemon().start(task);
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            throw e;
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    private static void runTestBody(
            Object instance,
            Statement testBody,
            List<Method> beforeEach,
            List<Method> afterEach
    ) throws Throwable {
        Throwable failure = null;
        try {
            for (var fixture : beforeEach) {
                invokeMethod(instance, fixture);
            }
            testBody.evaluate();
        } catch (Throwable e) {
            failure = e;
        }

        for (var fixture : afterEach) {
            try {
                invokeMethod(instance, fixture);
            } catch (Throwable e) {
                if (failure == null) {
                    failure = e;
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
