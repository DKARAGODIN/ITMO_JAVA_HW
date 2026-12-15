package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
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
        List<TestResult> results = new ArrayList<>();
        for (Class<?> testClass : classesToTest) {
            runTests(testClass, results);
        }
        return results;
    }

    private static void runTests(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        Object instance = createInstance(testClass);
        invokeClassFixture(instance, SetUp.class);
        try {
            for (Method method : testClass.getMethods()) {
                if (!method.isAnnotationPresent(ATest.class)) {
                    continue;
                }
                ATest test = method.getAnnotation(ATest.class);
                if (method.isAnnotationPresent(Ignore.class)) {
                    Ignore ignore = method.getAnnotation(Ignore.class);
                    results.add(TestResult.ignored(testClass.getSimpleName(), method.getName(), ignore.reason()));
                } else {
                    results.add(runTest(instance, method, test));
                }
            }
        } finally {
            invokeClassFixture(instance, TearDown.class);
        }
    }

    private static Object createInstance(Class<?> testClass) throws TestExecutionException {
        try {
            return testClass.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new TestExecutionException(e);
        }
    }

    private static void invokeClassFixture(Object instance, Class<? extends Annotation> annotation)
            throws TestExecutionException {
        try {
            invokeAnnotatedMethods(instance, annotation);
        } catch (Throwable throwable) {
            throw new TestExecutionException(throwable);
        }
    }

    private static TestResult runTest(Object instance, Method method, ATest test) {
        long startNanos = System.nanoTime();
        TestOutcome outcome;
        try {
            Statement statement = createStatement(instance, method);
            outcome = evaluate(statement, test.timeout());
        } catch (Throwable throwable) {
            outcome = new TestOutcome(throwable, false);
        }
        long timeNanos = Math.max(1, System.nanoTime() - startNanos);
        return createResult(instance.getClass(), method, test, timeNanos, outcome);
    }

    private static Statement createStatement(Object instance, Method method) throws IllegalAccessException {
        Statement statement = () -> evaluateWithFixtures(instance, method);
        for (Field field : instance.getClass().getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                TestRule rule = (TestRule) field.get(instance);
                statement = rule.apply(statement);
            }
        }
        return statement;
    }

    private static void evaluateWithFixtures(Object instance, Method method) throws Throwable {
        Throwable failure = null;
        try {
            invokeAnnotatedMethods(instance, BeforeEach.class);
            invoke(instance, method);
        } catch (Throwable throwable) {
            failure = throwable;
        }
        try {
            invokeAnnotatedMethods(instance, AfterEach.class);
        } catch (Throwable throwable) {
            if (failure == null) {
                failure = throwable;
            } else {
                failure.addSuppressed(throwable);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void invokeAnnotatedMethods(Object instance, Class<? extends Annotation> annotation)
            throws Throwable {
        for (Method method : instance.getClass().getMethods()) {
            if (method.isAnnotationPresent(annotation)) {
                invoke(instance, method);
            }
        }
    }

    private static void invoke(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static TestOutcome evaluate(Statement statement, long timeoutMillis) {
        if (timeoutMillis == 0) {
            return evaluate(statement);
        }

        FutureTask<TestOutcome> task = new FutureTask<>(() -> evaluate(statement));
        Thread thread = new Thread(task, "aunit-test");
        thread.setDaemon(true);
        thread.start();
        try {
            return task.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            thread.interrupt();
            return new TestOutcome(new TestTimeoutException(timeoutMillis), true);
        } catch (ExecutionException e) {
            return new TestOutcome(e.getCause(), false);
        } catch (InterruptedException e) {
            thread.interrupt();
            Thread.currentThread().interrupt();
            return new TestOutcome(e, false);
        }
    }

    private static TestOutcome evaluate(Statement statement) {
        try {
            statement.evaluate();
            return new TestOutcome(null, false);
        } catch (Throwable throwable) {
            return new TestOutcome(throwable, false);
        }
    }

    private static TestResult createResult(
            Class<?> testClass, Method method, ATest test, long timeNanos, TestOutcome outcome) {
        String testCaseName = testClass.getSimpleName();
        String testName = method.getName();
        Throwable throwable = outcome.throwable();
        if (outcome.timedOut()) {
            return TestResult.failure(testCaseName, testName, timeNanos, throwable);
        }

        Class<? extends Throwable> expected = test.expected();
        if (throwable == null) {
            if (expected == ATest.None.class) {
                return TestResult.success(testCaseName, testName, timeNanos);
            }
            return TestResult.failure(
                    testCaseName,
                    testName,
                    timeNanos,
                    new AssertionError("Expected exception: " + expected.getName()));
        }
        if (expected != ATest.None.class && expected.isInstance(throwable)) {
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        return TestResult.failure(testCaseName, testName, timeNanos, throwable);
    }

    private record TestOutcome(@Nullable Throwable throwable, boolean timedOut) {
    }
}
