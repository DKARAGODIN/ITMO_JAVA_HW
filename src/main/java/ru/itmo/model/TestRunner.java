package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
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

    private void runClass(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        Object instance = newInstance(testClass);
        String className = testClass.getSimpleName();

        final List<Method> beforeEach = methodsWith(testClass, BeforeEach.class);
        final List<Method> afterEach = methodsWith(testClass, AfterEach.class);
        final List<Method> setUp = methodsWith(testClass, SetUp.class);
        final List<Method> tearDown = methodsWith(testClass, TearDown.class);
        final List<Field> rules = rulesOf(testClass);

        List<Method> toRun = new ArrayList<>();
        for (Method method : methodsWith(testClass, ATest.class)) {
            Ignore ignore = method.getAnnotation(Ignore.class);
            if (ignore != null) {
                results.add(TestResult.ignored(className, method.getName(), ignore.reason()));
            } else {
                toRun.add(method);
            }
        }
        if (toRun.isEmpty()) {
            return;
        }

        invokeLifecycle(instance, setUp);
        for (Method method : toRun) {
            results.add(runTest(instance, className, method, beforeEach, afterEach, rules));
        }
        invokeLifecycle(instance, tearDown);
    }

    private TestResult runTest(
            Object instance,
            String className,
            Method method,
            List<Method> beforeEach,
            List<Method> afterEach,
            List<Field> rules) {
        ATest annotation = method.getAnnotation(ATest.class);
        long timeoutMillis = annotation.timeout();

        Statement execution = () -> {
            Statement statement = baseStatement(instance, method, beforeEach, afterEach);
            for (Field rule : rules) {
                TestRule testRule = (TestRule) get(rule, instance);
                statement = testRule.apply(statement);
            }
            statement.evaluate();
        };

        long start = System.nanoTime();
        @Nullable Throwable thrown;
        if (timeoutMillis > 0) {
            thrown = runWithTimeout(execution, timeoutMillis);
        } else {
            thrown = runCatching(execution);
        }
        long elapsed = Math.max(1, System.nanoTime() - start);

        if (thrown instanceof TestTimeoutException) {
            return TestResult.failure(className, method.getName(), elapsed, thrown);
        }
        Class<? extends Throwable> expected = annotation.expected();
        if (expected == ATest.None.class) {
            if (thrown == null) {
                return TestResult.success(className, method.getName(), elapsed);
            }
            return TestResult.failure(className, method.getName(), elapsed, thrown);
        }
        if (thrown == null) {
            return TestResult.failure(className, method.getName(), elapsed,
                    new AssertionError("Expected exception " + expected.getName() + " was not thrown"));
        }
        if (expected.isInstance(thrown)) {
            return TestResult.success(className, method.getName(), elapsed);
        }
        return TestResult.failure(className, method.getName(), elapsed, thrown);
    }

    private Statement baseStatement(
            Object instance, Method method, List<Method> beforeEach, List<Method> afterEach) {
        return () -> {
            try {
                for (Method before : beforeEach) {
                    invoke(instance, before);
                }
                invoke(instance, method);
            } finally {
                for (Method after : afterEach) {
                    invoke(instance, after);
                }
            }
        };
    }

    private @Nullable Throwable runCatching(Statement statement) {
        try {
            statement.evaluate();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private @Nullable Throwable runWithTimeout(Statement statement, long timeoutMillis) {
        AtomicReference<@Nullable Throwable> outcome = new AtomicReference<>();
        Thread worker = new Thread(() -> outcome.set(runCatching(statement)), "aunit-test-runner");
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(timeoutMillis);
        } catch (InterruptedException e) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Test runner was interrupted", e);
        }
        if (worker.isAlive()) {
            worker.interrupt();
            return new TestTimeoutException(timeoutMillis);
        }
        return outcome.get();
    }

    private void invokeLifecycle(Object instance, List<Method> methods) throws TestExecutionException {
        for (Method method : methods) {
            try {
                invoke(instance, method);
            } catch (Throwable t) {
                throw new TestExecutionException(t);
            }
        }
    }

    private void invoke(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private Object newInstance(Class<?> testClass) {
        try {
            var constructor = testClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot instantiate " + testClass.getName(), e);
        }
    }

    private Object get(Field field, Object instance) {
        try {
            return field.get(instance);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Method> methodsWith(Class<?> testClass, Class<? extends Annotation> annotation) {
        List<Method> methods = new ArrayList<>();
        for (Method method : testClass.getMethods()) {
            if (method.isAnnotationPresent(annotation)) {
                method.setAccessible(true);
                methods.add(method);
            }
        }
        return methods;
    }

    private List<Field> rulesOf(Class<?> testClass) {
        List<Field> fields = new ArrayList<>();
        for (Field field : testClass.getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                field.setAccessible(true);
                fields.add(field);
            }
        }
        return fields;
    }
}