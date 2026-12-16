package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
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
            runTestClass(testClass, results);
        }

        return results;
    }

    private void runTestClass(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        Object instance = createInstance(testClass);
        Method[] methods = testClass.getMethods();

        List<Method> beforeEach = annotatedMethods(methods, BeforeEach.class);
        List<Method> afterEach = annotatedMethods(methods, AfterEach.class);

        List<Field> rules = Arrays.stream(testClass.getFields())
                .filter(field -> field.isAnnotationPresent(Rule.class))
                .toList();

        String className = testClass.getSimpleName();

        runClassFixtures(instance, annotatedMethods(methods, SetUp.class));

        for (Method test : annotatedMethods(methods, ATest.class)) {
            Ignore ignore = test.getAnnotation(Ignore.class);
            if (ignore != null) {
                results.add(TestResult.ignored(className, test.getName(), ignore.reason()));
                continue;
            }

            Statement body = () -> runWithFixtures(instance, test, beforeEach, afterEach);

            results.add(runTest(className, test, instance, rules, body));
        }

        runClassFixtures(instance, annotatedMethods(methods, TearDown.class));
    }

    private TestResult runTest(String className, Method test, Object instance, List<Field> rules, Statement body) {
        String testName = test.getName();
        var expected = test.getAnnotation(ATest.class).expected();

        long start = System.nanoTime();
        try {
            Statement wrapped = body;

            for (Field field : rules) {
                TestRule rule = (TestRule) field.get(instance);
                wrapped = rule.apply(wrapped);
            }

            wrapped.evaluate();
        } catch (Throwable failure) {
            long elapsed = elapsedSince(start);

            if (expected != ATest.None.class && expected.isInstance(failure)) {
                return TestResult.success(className, testName, elapsed);
            }

            return TestResult.failure(className, testName, elapsed, failure);
        }

        long elapsed = elapsedSince(start);

        if (expected != ATest.None.class) {
            return TestResult.failure(className, testName, elapsed,
                    new AssertionError("Expected exception: " + expected.getName()));
        }

        return TestResult.success(className, testName, elapsed);
    }

    private void runWithFixtures(Object instance, Method test, List<Method> beforeEach, List<Method> afterEach)
            throws Throwable {
        Throwable failure = null;
        try {
            for (Method method : beforeEach) {
                invoke(instance, method);
            }

            invoke(instance, test);
        } catch (Throwable thrown) {
            failure = thrown;
        } finally {
            for (Method method : afterEach) {
                try {
                    invoke(instance, method);
                } catch (Throwable thrown) {
                    if (failure == null) {
                        failure = thrown;
                    } else if (failure != thrown) {
                        failure.addSuppressed(thrown);
                    }
                }
            }
        }

        if (failure != null) {
            throw failure;
        }
    }

    private void runClassFixtures(Object instance, List<Method> methods) throws TestExecutionException {
        for (Method method : methods) {
            try {
                invoke(instance, method);
            } catch (Throwable failure) {
                throw new TestExecutionException(failure);
            }
        }
    }

    private List<Method> annotatedMethods(Method[] methods, Class<? extends Annotation> annotation) {
        return Arrays.stream(methods).filter(method -> method.isAnnotationPresent(annotation)).toList();
    }

    private Object createInstance(Class<?> testClass) {
        try {
            return testClass.getConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void invoke(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private long elapsedSince(long start) {
        return Math.max(1, System.nanoTime() - start);
    }
}
