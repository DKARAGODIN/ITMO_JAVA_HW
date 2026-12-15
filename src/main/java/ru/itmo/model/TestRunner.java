package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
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
            runClass(testClass, results);
        }
        return results;
    }

    private static void runClass(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        Object instance;
        try {
            instance = testClass.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }

        List<Method> methods = List.of(testClass.getMethods());
        List<Method> tests = annotatedElements(methods, ATest.class);
        List<Method> beforeEach = annotatedElements(methods, BeforeEach.class);
        List<Method> afterEach = annotatedElements(methods, AfterEach.class);
        List<Field> rules = annotatedElements(List.of(testClass.getFields()), Rule.class);

        runFixtures(instance, annotatedElements(methods, SetUp.class));
        try {
            for (Method test : tests) {
                Statement statement = () -> evaluateWithRules(instance, test, beforeEach, afterEach, rules);
                results.add(runTest(testClass.getSimpleName(), test, statement));
            }
        } finally {
            runFixtures(instance, annotatedElements(methods, TearDown.class));
        }
    }

    private static <T extends AnnotatedElement> List<T> annotatedElements(
            List<T> elements, Class<? extends Annotation> annotation) {
        return elements.stream()
                .filter(element -> element.isAnnotationPresent(annotation))
                .toList();
    }

    private static void runFixtures(Object instance, List<Method> methods) throws TestExecutionException {
        try {
            for (Method method : methods) {
                invoke(instance, method);
            }
        } catch (Throwable failure) {
            throw new TestExecutionException(failure);
        }
    }

    private static void invoke(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static void evaluateWithRules(
            Object instance, Method test, List<Method> beforeEach, List<Method> afterEach, List<Field> rules)
            throws Throwable {
        Statement statement = () -> {
            Throwable failure = null;
            try {
                for (Method method : beforeEach) {
                    invoke(instance, method);
                }
                invoke(instance, test);
            } catch (Throwable thrown) {
                failure = thrown;
            }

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
            if (failure != null) {
                throw failure;
            }
        };

        for (Field field : rules) {
            TestRule rule = (TestRule) field.get(instance);
            statement = rule.apply(statement);
        }
        statement.evaluate();
    }

    private static @Nullable Throwable evaluate(Statement statement, long timeout) throws TestTimeoutException {
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        Runnable task = () -> {
            try {
                statement.evaluate();
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        };
        if (timeout == 0) {
            task.run();
            return failure.get();
        }

        Thread worker = Thread.ofPlatform().daemon().start(task);
        try {
            if (!worker.join(Duration.ofMillis(timeout))) {
                worker.interrupt();
                throw new TestTimeoutException(timeout);
            }
        } catch (InterruptedException e) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return failure.get();
    }

    private static TestResult runTest(String className, Method test, Statement statement) {
        String testName = test.getName();
        Ignore ignore = test.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(className, testName, ignore.reason());
        }

        ATest annotation = test.getAnnotation(ATest.class);
        long start = System.nanoTime();
        Throwable failure;
        try {
            failure = evaluate(statement, annotation.timeout());
        } catch (TestTimeoutException e) {
            return TestResult.failure(className, testName, System.nanoTime() - start, e);
        }
        long elapsed = System.nanoTime() - start;

        Class<? extends Throwable> expected = annotation.expected();
        if (expected == ATest.None.class) {
            if (failure == null) {
                return TestResult.success(className, testName, elapsed);
            }
        } else if (expected.isInstance(failure)) {
            return TestResult.success(className, testName, elapsed);
        } else if (failure == null) {
            failure = new AssertionError();
        }
        return TestResult.failure(className, testName, elapsed, failure);
    }
}
