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
        for (Class<?> type : classesToTest) {
            try {
                Object instance = type.getConstructor().newInstance();
                invokeFixtures(instance, SetUp.class);
                for (Method method : type.getMethods()) {
                    ATest test = method.getAnnotation(ATest.class);
                    if (test != null) {
                        results.add(runTest(instance, method, test));
                    }
                }
                invokeFixtures(instance, TearDown.class);
            } catch (Throwable failure) {
                throw new TestExecutionException(failure);
            }
        }
        return results;
    }

    private static TestResult runTest(Object instance, Method method, ATest test) {
        String className = instance.getClass().getSimpleName();
        String name = method.getName();
        Ignore ignore = method.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(className, name, ignore.reason());
        }

        long start = System.nanoTime();
        Throwable failure = test.timeout() > 0
                ? runWithTimeout(instance, method, test)
                : evaluate(instance, method, test);
        long duration = Math.max(1L, System.nanoTime() - start);
        if (failure != null) {
            return TestResult.failure(className, name, duration, failure);
        }
        return TestResult.success(className, name, duration);
    }

    private static @Nullable Throwable runWithTimeout(Object instance, Method method, ATest test) {
        FutureTask<Throwable> task = new FutureTask<>(() -> evaluate(instance, method, test));
        Thread.ofPlatform().daemon().start(task);
        try {
            return task.get(test.timeout(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            return new TestTimeoutException(test.timeout());
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            return e;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    private static @Nullable Throwable evaluate(Object instance, Method method, ATest test) {
        Statement statement = () -> runWithFixtures(instance, method);
        try {
            for (Field field : instance.getClass().getFields()) {
                if (field.isAnnotationPresent(Rule.class)) {
                    TestRule rule = (TestRule) field.get(instance);
                    statement = rule.apply(statement);
                }
            }
            statement.evaluate();
        } catch (Throwable failure) {
            return test.expected().isInstance(failure) ? null : failure;
        }
        if (test.expected() != ATest.None.class) {
            return new AssertionError("Expected " + test.expected().getName());
        }
        return null;
    }

    private static void runWithFixtures(Object instance, Method method) throws Throwable {
        try {
            invokeFixtures(instance, BeforeEach.class);
            invoke(instance, method);
        } finally {
            invokeFixtures(instance, AfterEach.class);
        }
    }

    private static void invokeFixtures(Object instance, Class<? extends Annotation> annotation) throws Throwable {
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
}
