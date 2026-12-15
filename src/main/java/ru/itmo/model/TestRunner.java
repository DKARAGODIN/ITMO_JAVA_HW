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
            Object testInstance = newInstance(testClass);
            List<Method> methods = List.of(testClass.getMethods());
            List<Method> testMethods = methods.stream()
                    .filter(method -> method.isAnnotationPresent(ATest.class))
                    .toList();
            List<Method> runnableTests = testMethods.stream()
                    .filter(method -> !method.isAnnotationPresent(Ignore.class))
                    .toList();

            for (Method method : testMethods) {
                Ignore ignore = method.getAnnotation(Ignore.class);
                if (ignore != null) {
                    results.add(TestResult.ignored(
                            testClass.getSimpleName(), method.getName(), ignore.reason()));
                }
            }

            if (runnableTests.isEmpty()) {
                continue;
            }

            invokeClassMethods(methods, testInstance, SetUp.class);
            List<Method> beforeEachMethods = annotatedMethods(methods, BeforeEach.class);
            List<Method> afterEachMethods = annotatedMethods(methods, AfterEach.class);
            List<TestRule> rules = getRules(testClass, testInstance);

            for (Method testMethod : runnableTests) {
                long startTime = System.nanoTime();
                Statement statement = () -> runTestMethod(
                        testInstance, beforeEachMethods, testMethod, afterEachMethods);
                long timeoutMillis = testMethod.getAnnotation(ATest.class).timeout();
                Throwable throwable = runTest(rules, statement, timeoutMillis);
                results.add(resultFor(testClass, testMethod, startTime, throwable));
            }

            invokeClassMethods(methods, testInstance, TearDown.class);
        }
        return results;
    }

    private static Throwable runTest(List<TestRule> rules, Statement base, long timeoutMillis) {
        if (timeoutMillis == 0) {
            return runStatement(rules, base);
        }

        FutureTask<Throwable> task = new FutureTask<>(() -> runStatement(rules, base));
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();

        try {
            return task.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            thread.interrupt();
            return new TestTimeoutException(timeoutMillis);
        } catch (ExecutionException exception) {
            return exception.getCause();
        } catch (InterruptedException exception) {
            thread.interrupt();
            Thread.currentThread().interrupt();
            return exception;
        }
    }

    private static Throwable runStatement(List<TestRule> rules, Statement base) {
        try {
            Statement statement = base;
            for (TestRule rule : rules) {
                statement = rule.apply(statement);
            }
            statement.evaluate();
            return null;
        } catch (Throwable throwable) {
            return throwable;
        }
    }

    private static Object newInstance(Class<?> testClass) {
        try {
            return testClass.getConstructor().newInstance();
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static <A extends Annotation> List<Method> annotatedMethods(
            List<Method> methods, Class<A> annotationClass) {
        return methods.stream()
                .filter(method -> method.isAnnotationPresent(annotationClass))
                .toList();
    }

    private static <A extends Annotation> void invokeClassMethods(
            List<Method> methods, Object instance, Class<A> annotationClass)
            throws TestExecutionException {
        for (Method method : annotatedMethods(methods, annotationClass)) {
            try {
                invoke(method, instance);
            } catch (Throwable throwable) {
                throw new TestExecutionException(throwable);
            }
        }
    }

    private static List<TestRule> getRules(Class<?> testClass, Object instance) {
        List<TestRule> rules = new ArrayList<>();
        for (Field field : testClass.getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                try {
                    rules.add((TestRule) field.get(instance));
                } catch (IllegalAccessException exception) {
                    throw new IllegalStateException(exception);
                }
            }
        }
        return rules;
    }

    private static void runTestMethod(
            Object instance, List<Method> beforeMethods, Method testMethod, List<Method> afterMethods)
            throws Throwable {
        Throwable failure = null;
        try {
            for (Method method : beforeMethods) {
                invoke(method, instance);
            }
            invoke(testMethod, instance);
        } catch (Throwable throwable) {
            failure = throwable;
        }

        for (Method method : afterMethods) {
            try {
                invoke(method, instance);
            } catch (Throwable throwable) {
                if (failure == null) {
                    failure = throwable;
                } else {
                    failure.addSuppressed(throwable);
                }
            }
        }

        if (failure != null) {
            throw failure;
        }
    }

    private static void invoke(Method method, Object instance) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }

    private static TestResult resultFor(Class<?> testClass, Method testMethod, long startTime, Throwable throwable) {
        long timeNanos = Math.max(1, System.nanoTime() - startTime);
        Class<? extends Throwable> expected = testMethod.getAnnotation(ATest.class).expected();

        if (throwable instanceof TestTimeoutException) {
            return TestResult.failure(testClass.getSimpleName(), testMethod.getName(), timeNanos, throwable);
        }

        if (throwable == null) {
            if (expected == ATest.None.class) {
                return TestResult.success(testClass.getSimpleName(), testMethod.getName(), timeNanos);
            }
            return TestResult.failure(
                    testClass.getSimpleName(), testMethod.getName(), timeNanos, new AssertionError());
        }

        if (expected.isInstance(throwable)) {
            return TestResult.success(testClass.getSimpleName(), testMethod.getName(), timeNanos);
        }
        return TestResult.failure(testClass.getSimpleName(), testMethod.getName(), timeNanos, throwable);
    }
}
