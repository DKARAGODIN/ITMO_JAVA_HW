package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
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
            runTestClass(testClass, results);
        }
        return results;
    }

    private void runTestClass(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        Object testInstance = createInstance(testClass);
        List<Method> testMethods = getAnnotatedMethods(testClass, ATest.class);
        List<Method> setUpMethods = getAnnotatedMethods(testClass, SetUp.class);
        List<Method> tearDownMethods = getAnnotatedMethods(testClass, TearDown.class);
        List<Method> beforeEachMethods = getAnnotatedMethods(testClass, BeforeEach.class);
        List<Method> afterEachMethods = getAnnotatedMethods(testClass, AfterEach.class);
        List<Field> ruleFields = Arrays.stream(testClass.getFields())
                .filter(field -> field.isAnnotationPresent(Rule.class))
                .toList();

        runClassFixtures(setUpMethods, testInstance);
        try {
            for (Method testMethod : testMethods) {
                Ignore ignore = testMethod.getAnnotation(Ignore.class);
                if (ignore != null) {
                    var res = TestResult.ignored(testClass.getSimpleName(), testMethod.getName(), ignore.reason());
                    results.add(res);
                    continue;
                }
                TestResult res = runTest(
                        testClass, testInstance, testMethod,
                        beforeEachMethods, afterEachMethods, ruleFields
                );
                results.add(res);
            }
        } finally {
            runClassFixtures(tearDownMethods, testInstance);
        }
    }

    private TestResult runTest(
            Class<?> testClass, Object testInstance, Method testMethod,
            List<Method> beforeEachMethods, List<Method> afterEachMethods, List<Field> ruleFields
    ) {
        Statement baseStatement = () -> {
            try {
                invokeMethods(beforeEachMethods, testInstance);
                invoke(testMethod, testInstance);
            } finally {
                invokeMethods(afterEachMethods, testInstance);
            }
        };
        Statement statement = () -> {
            Statement wrappedStatement = baseStatement;
            for (Field ruleField : ruleFields) {
                TestRule rule = (TestRule) ruleField.get(testInstance);
                wrappedStatement = rule.apply(wrappedStatement);
            }
            wrappedStatement.evaluate();
        };

        long startNanos = System.nanoTime();
        Execution execution = execute(statement, testMethod.getAnnotation(ATest.class).timeout());
        long timeNanos = Math.max(1, System.nanoTime() - startNanos);
        return createResult(testClass, testMethod, timeNanos, execution);
    }

    private Execution execute(Statement statement, long timeoutMillis) {
        if (timeoutMillis > 0) {
            return executeWithTimeout(statement, timeoutMillis);
        }
        try {
            statement.evaluate();
            return new Execution(null, false);
        } catch (Throwable throwable) {
            return new Execution(throwable, false);
        }
    }

    private Execution executeWithTimeout(Statement statement, long timeoutMillis) {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread testThread = new Thread(() -> {
            try {
                statement.evaluate();
            } catch (Throwable throwable) {
                thrown.set(throwable);
            }
        });
        testThread.setDaemon(true);
        testThread.start();
        try {
            testThread.join(timeoutMillis);
        } catch (InterruptedException interrupted) {
            testThread.interrupt();
            Thread.currentThread().interrupt();
            return new Execution(interrupted, false);
        }
        if (testThread.isAlive()) {
            testThread.interrupt();
            return new Execution(new TestTimeoutException(timeoutMillis), true);
        }
        return new Execution(thrown.get(), false);
    }

    private TestResult createResult(
            Class<?> testClass, Method testMethod, long timeNanos, Execution execution
    ) {
        String testCaseName = testClass.getSimpleName();
        String testName = testMethod.getName();
        Throwable throwable = execution.throwable();
        if (execution.timedOut()) {
            return TestResult.failure(testCaseName, testName, timeNanos, throwable);
        }

        Class<? extends Throwable> expected = testMethod.getAnnotation(ATest.class).expected();
        if (expected == ATest.None.class) {
            if (throwable == null) {
                return TestResult.success(testCaseName, testName, timeNanos);
            }
            return TestResult.failure(testCaseName, testName, timeNanos, throwable);
        }
        if (throwable == null) {
            return TestResult.failure(testCaseName, testName, timeNanos, new AssertionError());
        }
        if (expected.isInstance(throwable)) {
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        return TestResult.failure(testCaseName, testName, timeNanos, throwable);
    }

    private Object createInstance(Class<?> testClass) {
        try {
            return testClass.getConstructor().newInstance();
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private List<Method> getAnnotatedMethods(
            Class<?> testClass, Class<? extends Annotation> annotationClass
    ) {
        return Arrays.stream(testClass.getMethods())
                .filter(method -> method.isAnnotationPresent(annotationClass))
                .toList();
    }

    private void runClassFixtures(List<Method> methods, Object testInstance) throws TestExecutionException {
        try {
            invokeMethods(methods, testInstance);
        } catch (Throwable throwable) {
            throw new TestExecutionException(throwable);
        }
    }

    private void invokeMethods(List<Method> methods, Object testInstance) throws Throwable {
        for (Method method : methods) {
            invoke(method, testInstance);
        }
    }

    private void invoke(Method method, Object testInstance) throws Throwable {
        try {
            method.invoke(testInstance);
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }

    private record Execution(@Nullable Throwable throwable, boolean timedOut) {
    }
}
