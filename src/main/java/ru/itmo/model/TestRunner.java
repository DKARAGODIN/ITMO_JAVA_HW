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
            Object instance;
            try {
                instance = testClass.getConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new TestExecutionException(e);
            }

            List<Method> beforeEach = methodsWith(testClass, BeforeEach.class);
            List<Method> afterEach = methodsWith(testClass, AfterEach.class);
            List<Field> rules = Arrays.stream(testClass.getFields())
                    .filter(field -> field.isAnnotationPresent(Rule.class))
                    .toList();

            try {
                invokeAll(instance, methodsWith(testClass, SetUp.class));
                for (Method method : methodsWith(testClass, ATest.class)) {
                    Ignore ignore = method.getAnnotation(Ignore.class);
                    if (ignore != null) {
                        results.add(TestResult.ignored(testClass.getSimpleName(), method.getName(), ignore.reason()));
                        continue;
                    }
                    Statement test = () -> runWithRules(instance, method, beforeEach, afterEach, rules);
                    results.add(runTest(instance, method, test));
                }
                invokeAll(instance, methodsWith(testClass, TearDown.class));
            } catch (Throwable cause) {
                throw new TestExecutionException(cause);
            }
        }
        return results;
    }

    private static List<Method> methodsWith(Class<?> testClass, Class<? extends Annotation> annotation) {
        return Arrays.stream(testClass.getMethods())
                .filter(method -> method.isAnnotationPresent(annotation))
                .toList();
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

    private static void runWithRules(Object instance, Method method, List<Method> beforeEach,
            List<Method> afterEach, List<Field> rules) throws Throwable {
        Statement test = () -> {
            try {
                invokeAll(instance, beforeEach);
                invoke(instance, method);
            } finally {
                invokeAll(instance, afterEach);
            }
        };
        for (Field field : rules) {
            TestRule rule = (TestRule) field.get(instance);
            test = rule.apply(test);
        }
        test.evaluate();
    }

    private static TestResult runTest(Object instance, Method method, Statement test)
            throws InterruptedException, ExecutionException {
        ATest annotation = method.getAnnotation(ATest.class);
        String className = instance.getClass().getSimpleName();
        String testName = method.getName();
        long start = System.nanoTime();
        Throwable failure;
        try {
            failure = annotation.timeout() == 0 ? evaluate(test) : evaluateWithTimeout(test, annotation.timeout());
        } catch (TimeoutException e) {
            return TestResult.failure(className, testName, System.nanoTime() - start,
                    new TestTimeoutException(annotation.timeout()));
        }

        long elapsed = Math.max(1, System.nanoTime() - start);
        Class<? extends Throwable> expected = annotation.expected();
        if (failure == null && expected != ATest.None.class) {
            return TestResult.failure(className, testName, elapsed,
                    new AssertionError("Expected " + expected.getName()));
        }
        if (failure != null && !expected.isInstance(failure)) {
            return TestResult.failure(className, testName, elapsed, failure);
        }
        return TestResult.success(className, testName, elapsed);
    }

    private static @Nullable Throwable evaluate(Statement test) {
        try {
            test.evaluate();
            return null;
        } catch (Throwable cause) {
            return cause;
        }
    }

    private static @Nullable Throwable evaluateWithTimeout(Statement test, long timeout)
            throws TimeoutException, InterruptedException, ExecutionException {
        FutureTask<Throwable> task = new FutureTask<>(() -> evaluate(test));
        Thread worker = Thread.ofPlatform().daemon().start(task);
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            worker.interrupt();
            throw e;
        }
    }
}
