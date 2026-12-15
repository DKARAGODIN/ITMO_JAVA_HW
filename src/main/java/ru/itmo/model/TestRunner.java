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
        for (Class<?> type : classesToTest) {
            try {
                var instance = type.getConstructor().newInstance();
                var methods = type.getMethods();
                var before = annotated(methods, BeforeEach.class);
                var after = annotated(methods, AfterEach.class);
                var rules = Arrays.stream(type.getFields())
                        .filter(field -> field.isAnnotationPresent(Rule.class))
                        .toList();

                invokeAll(instance, annotated(methods, SetUp.class));
                for (var method : annotated(methods, ATest.class)) {
                    var ignore = method.getAnnotation(Ignore.class);
                    if (ignore != null) {
                        results.add(TestResult.ignored(type.getSimpleName(), method.getName(), ignore.reason()));
                        continue;
                    }
                    Statement base = () -> {
                        try {
                            invokeAll(instance, before);
                            invoke(instance, method);
                        } finally {
                            invokeAll(instance, after);
                        }
                    };
                    results.add(runTest(type.getSimpleName(), method, () -> {
                        var test = base;
                        for (var field : rules) {
                            test = ((TestRule) field.get(instance)).apply(test);
                        }
                        test.evaluate();
                    }));
                }
                invokeAll(instance, annotated(methods, TearDown.class));
            } catch (Throwable cause) {
                throw new TestExecutionException(cause);
            }
        }
        return results;
    }

    private static List<Method> annotated(Method[] methods, Class<? extends Annotation> annotation) {
        return Arrays.stream(methods).filter(method -> method.isAnnotationPresent(annotation)).toList();
    }

    private static void invokeAll(Object instance, List<Method> methods) throws Throwable {
        Throwable failure = null;
        for (var method : methods) {
            try {
                invoke(instance, method);
            } catch (Throwable cause) {
                if (failure == null) {
                    failure = cause;
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void invoke(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static TestResult runTest(String className, Method method, Statement test)
            throws InterruptedException, ExecutionException {
        var options = method.getAnnotation(ATest.class);
        var timeout = options.timeout();
        var start = System.nanoTime();
        Throwable failure;
        if (timeout == 0) {
            failure = evaluate(test, options.expected());
        } else {
            var task = new FutureTask<>(() -> evaluate(test, options.expected()));
            Thread.ofPlatform().daemon().start(task);
            try {
                failure = task.get(timeout, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                task.cancel(true);
                failure = new TestTimeoutException(timeout);
            }
        }
        var elapsed = Math.max(1, System.nanoTime() - start);
        return failure == null
                ? TestResult.success(className, method.getName(), elapsed)
                : TestResult.failure(className, method.getName(), elapsed, failure);
    }

    private static Throwable evaluate(Statement test, Class<? extends Throwable> expected) {
        try {
            test.evaluate();
        } catch (Throwable thrown) {
            return expected.isInstance(thrown) ? null : thrown;
        }
        return expected == ATest.None.class ? null : new AssertionError("Expected " + expected.getName());
    }
}
