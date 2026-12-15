package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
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
            runClass(clazz, results);
        }
        return results;
    }

    private static void runClass(Class<?> clazz, List<TestResult> results) throws TestExecutionException {
        Object instance = instantiate(clazz);
        String caseName = clazz.getSimpleName();
        List<Method> setUp = methods(clazz, SetUp.class);
        List<Method> tearDown = methods(clazz, TearDown.class);
        List<Method> beforeEach = methods(clazz, BeforeEach.class);
        List<Method> afterEach = methods(clazz, AfterEach.class);
        List<TestRule> rules = rules(instance, clazz);

        runLifecycle(instance, setUp);
        for (Method test : methods(clazz, ATest.class)) {
            runTest(instance, caseName, test, beforeEach, afterEach, rules, results);
        }
        runLifecycle(instance, tearDown);
    }

    private static void runTest(Object instance, String caseName, Method test, List<Method> beforeEach,
            List<Method> afterEach, List<TestRule> rules, List<TestResult> results) {
        Ignore ignore = test.getAnnotation(Ignore.class);
        if (ignore != null) {
            results.add(TestResult.ignored(caseName, test.getName(), ignore.reason()));
            return;
        }
        ATest atest = test.getAnnotation(ATest.class);
        Statement statement = wrap(instance, test, beforeEach, afterEach, rules);
        long timeout = atest.timeout();
        if (timeout <= 0) {
            long start = System.nanoTime();
            Throwable thrown = evaluate(statement);
            results.add(toResult(caseName, test.getName(), atest, System.nanoTime() - start, thrown));
        } else {
            results.add(runTimed(caseName, test.getName(), atest, timeout, statement));
        }
    }

    private static Statement wrap(Object instance, Method test, List<Method> beforeEach, List<Method> afterEach,
            List<TestRule> rules) {
        Statement statement = () -> {
            for (Method method : beforeEach) {
                invoke(method, instance);
            }
            try {
                invoke(test, instance);
            } finally {
                for (Method method : afterEach) {
                    invoke(method, instance);
                }
            }
        };
        for (TestRule rule : rules) {
            statement = rule.apply(statement);
        }
        return statement;
    }

    private static TestResult runTimed(String caseName, String testName, ATest atest, long timeout,
            Statement statement) {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread thread = new Thread(() -> thrown.set(evaluate(statement)));
        thread.setDaemon(true);
        long start = System.nanoTime();
        thread.start();
        boolean finished = join(thread, timeout);
        long timeNanos = System.nanoTime() - start;
        if (!finished) {
            thread.interrupt();
            return TestResult.failure(caseName, testName, timeNanos, new TestTimeoutException(timeout));
        }
        return toResult(caseName, testName, atest, timeNanos, thrown.get());
    }

    private static boolean join(Thread thread, long timeout) {
        try {
            thread.join(timeout);
            return !thread.isAlive();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static TestResult toResult(String caseName, String testName, ATest atest, long timeNanos,
            Throwable thrown) {
        Class<? extends Throwable> expected = atest.expected();
        if (expected == ATest.None.class) {
            if (thrown == null) {
                return TestResult.success(caseName, testName, timeNanos);
            }
            return TestResult.failure(caseName, testName, timeNanos, thrown);
        }
        if (thrown != null && expected.isAssignableFrom(thrown.getClass())) {
            return TestResult.success(caseName, testName, timeNanos);
        }
        if (thrown == null) {
            return TestResult.failure(caseName, testName, timeNanos,
                    new AssertionError("expected " + expected.getName() + " to be thrown"));
        }
        return TestResult.failure(caseName, testName, timeNanos, thrown);
    }

    private static Throwable evaluate(Statement statement) {
        try {
            statement.evaluate();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static void runLifecycle(Object instance, List<Method> methods) throws TestExecutionException {
        for (Method method : methods) {
            try {
                invoke(method, instance);
            } catch (Throwable t) {
                throw new TestExecutionException(t);
            }
        }
    }

    private static void invoke(Method method, Object instance) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Object instantiate(Class<?> clazz) {
        try {
            return clazz.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static List<TestRule> rules(Object instance, Class<?> clazz) {
        List<TestRule> result = new ArrayList<>();
        for (Field field : clazz.getDeclaredFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                try {
                    result.add((TestRule) field.get(instance));
                } catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
            }
        }
        return result;
    }

    private static List<Method> methods(Class<?> clazz, Class<? extends Annotation> annotation) {
        List<Method> result = new ArrayList<>();
        for (Method method : clazz.getDeclaredMethods()) {
            if (method.isAnnotationPresent(annotation)) {
                result.add(method);
            }
        }
        return result;
    }
}
