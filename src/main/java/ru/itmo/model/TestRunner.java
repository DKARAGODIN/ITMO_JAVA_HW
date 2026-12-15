package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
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
        List<TestResult> results = new ArrayList<>();
        for (Class<?> testClass : classesToTest) {
            try {
                runClass(testClass, results);
            } catch (Throwable cause) {
                throw new TestExecutionException(cause);
            }
        }
        return results;
    }

    private static void runClass(Class<?> testClass, List<TestResult> results) throws Throwable {
        Object instance = testClass.getConstructor().newInstance();
        Method[] methods = testClass.getMethods();
        List<Method> beforeEach = annotated(methods, BeforeEach.class);
        List<Method> afterEach = annotated(methods, AfterEach.class);
        List<Field> rules = annotated(testClass.getFields(), Rule.class);

        Throwable failure = null;
        try {
            invokeAll(instance, annotated(methods, SetUp.class));
            for (Method method : annotated(methods, ATest.class)) {
                TestExecution test = new TestExecution(method);
                Statement base = () -> test.runBody(instance, beforeEach, afterEach);
                Statement wrapped = () -> runWithRules(instance, rules, base);
                results.add(runTest(testClass.getSimpleName(), test, wrapped));
            }
        } catch (Throwable cause) {
            failure = cause;
        } finally {
            failure = runCleanup(instance, annotated(methods, TearDown.class), failure);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static <T extends AnnotatedElement> List<T> annotated(T[] elements, Class<? extends Annotation> type) {
        return Arrays.stream(elements).filter(element -> element.isAnnotationPresent(type)).toList();
    }

    private static void invokeAll(Object instance, List<Method> methods) throws Throwable {
        for (Method method : methods) {
            invoke(instance, method);
        }
    }

    private static void invoke(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static @Nullable Throwable runCleanup(Object instance, List<Method> methods, @Nullable Throwable failure) {
        for (Method method : methods) {
            try {
                invoke(instance, method);
            } catch (Throwable cause) {
                if (failure == null) {
                    failure = cause;
                } else if (!sameException(failure, cause)) {
                    failure.addSuppressed(cause);
                }
            }
        }
        return failure;
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean sameException(Throwable actual, @Nullable Throwable original) {
        return actual == original;
    }

    private static void runWithRules(Object instance, List<Field> rules, Statement base) throws Throwable {
        Statement statement = base;
        for (Field field : rules) {
            TestRule rule = (TestRule) field.get(instance);
            statement = rule.apply(statement);
        }
        statement.evaluate();
    }

    private static TestResult runTest(String className, TestExecution test, Statement statement) {
        String testName = test.method.getName();
        Ignore ignore = test.method.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(className, testName, ignore.reason());
        }

        long start = System.nanoTime();
        Throwable failure = execute(statement, test);
        long elapsed = Math.max(1, System.nanoTime() - start);
        return failure == null
                ? TestResult.success(className, testName, elapsed)
                : TestResult.failure(className, testName, elapsed, failure);
    }

    private static @Nullable Throwable execute(Statement statement, TestExecution test) {
        long timeout = test.annotation.timeout();
        if (timeout == 0) {
            return test.checkExpected(statement);
        }

        FutureTask<Throwable> task = new FutureTask<>(() -> test.checkExpected(statement));
        Thread.ofPlatform().daemon().start(task);
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            return new TestTimeoutException(timeout);
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            return e;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    private static final class TestExecution {
        private final Method method;
        private final ATest annotation;
        private @Nullable Throwable primaryFailure;

        private TestExecution(Method method) {
            this.method = method;
            this.annotation = method.getAnnotation(ATest.class);
        }

        private void runBody(Object instance, List<Method> beforeEach, List<Method> afterEach) throws Throwable {
            primaryFailure = null;
            Throwable expectedException = null;
            boolean testStarted = false;
            try {
                invokeAll(instance, beforeEach);
                testStarted = true;
                invoke(instance, method);
            } catch (Throwable cause) {
                if (testStarted && annotation.expected().isInstance(cause)) {
                    expectedException = cause;
                } else {
                    primaryFailure = cause;
                }
            } finally {
                primaryFailure = runCleanup(instance, afterEach, primaryFailure);
            }

            if (primaryFailure != null) {
                if (expectedException != null && !sameException(expectedException, primaryFailure)) {
                    primaryFailure.addSuppressed(expectedException);
                }
                throw primaryFailure;
            }
            if (expectedException != null) {
                throw expectedException;
            }
        }

        private @Nullable Throwable checkExpected(Statement statement) {
            Class<? extends Throwable> expected = annotation.expected();
            try {
                statement.evaluate();
            } catch (Throwable actual) {
                if (sameException(actual, primaryFailure)) {
                    return actual;
                }
                return expected.isInstance(actual) ? null : actual;
            }
            if (expected != ATest.None.class) {
                return new AssertionError("Expected " + expected.getName());
            }
            return null;
        }
    }
}
