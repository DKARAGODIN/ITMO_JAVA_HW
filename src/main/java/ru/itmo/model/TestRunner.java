package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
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
            Object instance = newInstance(testClass);
            List<Method> methods = Arrays.stream(testClass.getMethods()).filter(method -> !method.isBridge()).toList();
            List<Method> beforeEach = annotatedMethods(methods, BeforeEach.class);
            List<Method> afterEach = annotatedMethods(methods, AfterEach.class);
            List<Field> rules = Arrays.stream(testClass.getFields())
                    .filter(field -> field.isAnnotationPresent(Rule.class))
                    .toList();

            runClassFixtures(instance, annotatedMethods(methods, SetUp.class));
            for (Method test : annotatedMethods(methods, ATest.class)) {
                Statement base = () -> evaluateTest(instance, test, beforeEach, afterEach);
                results.add(runTest(instance, test, rules, base));
            }
            runClassFixtures(instance, annotatedMethods(methods, TearDown.class));
        }
        return results;
    }

    private static TestResult runTest(Object instance, Method test, List<Field> rules, Statement base)
            throws TestExecutionException {
        String className = instance.getClass().getSimpleName();
        String testName = test.getName();
        Ignore ignore = test.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(className, testName, ignore.reason());
        }

        Statement statement = () -> {
            Statement wrapped = base;
            for (Field field : rules) {
                field.setAccessible(true);
                wrapped = ((TestRule) field.get(instance)).apply(wrapped);
            }
            wrapped.evaluate();
        };
        long start = System.nanoTime();
        Throwable failure = execute(statement, test.getAnnotation(ATest.class));
        long time = Math.max(1, System.nanoTime() - start);
        return failure == null
                ? TestResult.success(className, testName, time)
                : TestResult.failure(className, testName, time, failure);
    }

    private static @Nullable Throwable execute(Statement statement, ATest test) throws TestExecutionException {
        long timeout = test.timeout();
        Class<? extends Throwable> expected = test.expected();
        if (timeout == 0) {
            return evaluate(statement, expected);
        }

        FutureTask<@Nullable Throwable> task = new FutureTask<>(() -> evaluate(statement, expected));
        Thread.ofPlatform().daemon().start(task);
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return new TestTimeoutException(timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TestExecutionException(e);
        } catch (ExecutionException e) {
            throw new TestExecutionException(e.getCause());
        } finally {
            task.cancel(true);
        }
    }

    private static @Nullable Throwable evaluate(Statement statement, Class<? extends Throwable> expected) {
        try {
            statement.evaluate();
        } catch (Throwable e) {
            return expected.isInstance(e) ? null : e;
        }
        return expected == ATest.None.class ? null : new AssertionError("Expected exception: " + expected.getName());
    }

    @SuppressWarnings("ReferenceEquality")
    private static void evaluateTest(Object instance, Method test, List<Method> beforeEach, List<Method> afterEach)
            throws Throwable {
        Throwable failure = null;
        try {
            for (Method method : beforeEach) {
                invoke(instance, method);
            }
            invoke(instance, test);
        } catch (Throwable e) {
            failure = e;
        }
        for (Method method : afterEach) {
            try {
                invoke(instance, method);
            } catch (Throwable e) {
                if (failure == null) {
                    failure = e;
                } else if (failure != e) {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void runClassFixtures(Object instance, List<Method> fixtures) throws TestExecutionException {
        for (Method fixture : fixtures) {
            try {
                invoke(instance, fixture);
            } catch (Throwable e) {
                throw new TestExecutionException(e);
            }
        }
    }

    private static List<Method> annotatedMethods(List<Method> methods, Class<? extends Annotation> annotation) {
        return methods.stream().filter(method -> method.isAnnotationPresent(annotation)).toList();
    }

    private static Object newInstance(Class<?> testClass) {
        try {
            Constructor<?> constructor = testClass.getConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void invoke(Object instance, Method method) throws Throwable {
        try {
            method.setAccessible(true);
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
