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

        for (Class<?> clazz : classesToTest) {
            Method[] methods = clazz.getMethods();
            Object instance = createInstance(clazz);

            invokeAll(filterMethods(methods, SetUp.class), instance);

            List<Method> beforeEach = filterMethods(methods, BeforeEach.class);
            List<Method> afterEach = filterMethods(methods, AfterEach.class);
            for (Method test : filterMethods(methods, ATest.class)) {
                results.add(runTest(clazz, instance, test, beforeEach, afterEach));
            }

            invokeAll(filterMethods(methods, TearDown.class), instance);
        }

        return results;
    }

    private List<Method> filterMethods(Method[] methods, Class<? extends Annotation> annotation) {
        return Arrays.stream(methods)
                .filter(method -> method.isAnnotationPresent(annotation))
                .toList();
    }

    private Object createInstance(Class<?> clazz) {
        try {
            return clazz.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private TestResult runTest(Class<?> clazz, Object instance, Method test,
            List<Method> beforeEach, List<Method> afterEach) {
        String className = clazz.getSimpleName();
        String testName = test.getName();

        Ignore ignore = test.getAnnotation(Ignore.class);

        if (ignore != null) {
            return TestResult.ignored(className, testName, ignore.reason());
        }

        ATest annotation = test.getAnnotation(ATest.class);
        long start = System.nanoTime();
        Throwable failure;

        try {
            Throwable actual = executeWithTimeout(() -> {
                Statement base = createStatement(instance, test, beforeEach, afterEach);
                applyRules(instance, base).evaluate();
            }, annotation.timeout());
            failure = checkExpected(annotation.expected(), actual);
        } catch (TimeoutException e) {
            failure = new TestTimeoutException(annotation.timeout());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = e;
        }

        long time = Math.max(1, System.nanoTime() - start);

        if (failure == null) {
            return TestResult.success(className, testName, time);
        }

        return TestResult.failure(className, testName, time, failure);
    }

    private Statement createStatement(Object instance, Method test,
            List<Method> beforeEach, List<Method> afterEach) {
        return () -> {
            Throwable failure = null;
            try {
                for (Method method : beforeEach) {
                    invoke(method, instance);
                }
                invoke(test, instance);
            } catch (Throwable e) {
                failure = e;
            } finally {
                for (Method method : afterEach) {
                    try {
                        invoke(method, instance);
                    } catch (Throwable e) {
                        failure = combineFailures(failure, e);
                    }
                }
            }

            if (failure != null) {
                throw failure;
            }
        };
    }

    @SuppressWarnings("ReferenceEquality")
    private Throwable combineFailures(Throwable failure, Throwable next) {
        if (failure == null) {
            return next;
        }
        if (failure != next) {
            failure.addSuppressed(next);
        }
        return failure;
    }

    private Statement applyRules(Object instance, Statement statement) throws IllegalAccessException {
        for (Field field : instance.getClass().getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                TestRule rule = (TestRule) field.get(instance);
                statement = rule.apply(statement);
            }
        }
        return statement;
    }

    private Throwable executeWithTimeout(Statement statement, long timeout)
            throws InterruptedException, TimeoutException {
        if (timeout == 0) {
            return execute(statement);
        }

        FutureTask<Throwable> task = new FutureTask<>(() -> execute(statement));
        Thread.ofPlatform().daemon().start(task);

        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            task.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    private Throwable execute(Statement statement) {
        try {
            statement.evaluate();
            return null;
        } catch (Throwable e) {
            return e;
        }
    }

    private Throwable checkExpected(Class<? extends Throwable> expected, Throwable actual) {
        if (expected == ATest.None.class) {
            return actual;
        }

        if (actual == null) {
            return new AssertionError("Expected exception: " + expected.getName());
        }

        return expected.isInstance(actual) ? null : actual;
    }

    private void invokeAll(List<Method> methods, Object instance)
            throws TestExecutionException {
        for (Method method : methods) {
            try {
                invoke(method, instance);
            } catch (Throwable e) {
                throw new TestExecutionException(e);
            }
        }
    }

    private void invoke(Method method, Object instance) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
