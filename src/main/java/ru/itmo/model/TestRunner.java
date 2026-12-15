package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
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
        for (Class<?> clazz : classesToTest) {
            runClass(clazz, results);
        }
        return results;
    }

    private void runClass(Class<?> clazz, List<TestResult> results) throws TestExecutionException {
        Object instance = instantiate(clazz);
        List<Method> beforeEach = findMethods(clazz, BeforeEach.class);
        List<Method> afterEach = findMethods(clazz, AfterEach.class);
        List<Field> ruleFields = findRuleFields(clazz);

        invokeFixtures(findMethods(clazz, SetUp.class), instance);
        for (Method testMethod : findMethods(clazz, ATest.class)) {
            results.add(runTest(clazz, instance, testMethod, beforeEach, afterEach, ruleFields));
        }
        invokeFixtures(findMethods(clazz, TearDown.class), instance);
    }

    private static TestResult runTest(
            Class<?> clazz,
            Object instance,
            Method testMethod,
            List<Method> beforeEach,
            List<Method> afterEach,
            List<Field> ruleFields) {
        String testCaseName = clazz.getSimpleName();
        String testName = testMethod.getName();
        Ignore ignore = testMethod.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(testCaseName, testName, ignore.reason());
        }

        ATest annotation = testMethod.getAnnotation(ATest.class);
        Statement statement = () -> {
            Statement current = () -> runWithFixtures(instance, testMethod, beforeEach, afterEach);
            for (Field field : ruleFields) {
                field.setAccessible(true);
                TestRule rule = (TestRule) field.get(instance);
                current = rule.apply(current);
            }
            current.evaluate();
        };

        long start = System.nanoTime();
        long timeoutMillis = annotation.timeout();
        Throwable throwable;
        boolean timedOut = false;
        if (timeoutMillis > 0) {
            Outcome outcome = runWithTimeout(statement, timeoutMillis);
            throwable = outcome.throwable();
            timedOut = outcome.timedOut();
        } else {
            throwable = evaluateDirectly(statement);
        }
        long elapsed = System.nanoTime() - start;
        if (elapsed <= 0) {
            elapsed = 1;
        }
        if (timedOut) {
            return TestResult.failure(testCaseName, testName, elapsed, new TestTimeoutException(timeoutMillis));
        }
        return toResult(testCaseName, testName, annotation, elapsed, throwable);
    }

    private static TestResult toResult(
            String testCaseName,
            String testName,
            ATest annotation,
            long elapsed,
            Throwable throwable) {
        Class<? extends Throwable> expected = annotation.expected();
        if (ATest.None.class.equals(expected)) {
            if (throwable == null) {
                return TestResult.success(testCaseName, testName, elapsed);
            }
            return TestResult.failure(testCaseName, testName, elapsed, throwable);
        }
        if (throwable == null) {
            AssertionError error = new AssertionError("Expected " + expected.getName() + " to be thrown");
            return TestResult.failure(testCaseName, testName, elapsed, error);
        }
        if (expected.isInstance(throwable)) {
            return TestResult.success(testCaseName, testName, elapsed);
        }
        return TestResult.failure(testCaseName, testName, elapsed, throwable);
    }

    private static void runWithFixtures(
            Object instance,
            Method testMethod,
            List<Method> beforeEach,
            List<Method> afterEach) throws Throwable {
        try {
            for (Method method : beforeEach) {
                invokeUnwrapped(method, instance);
            }
            invokeUnwrapped(testMethod, instance);
        } finally {
            for (Method method : afterEach) {
                invokeUnwrapped(method, instance);
            }
        }
    }

    private static Throwable evaluateDirectly(Statement statement) {
        try {
            statement.evaluate();
            return null;
        } catch (Throwable throwable) {
            return throwable;
        }
    }

    private static Outcome runWithTimeout(Statement statement, long timeoutMillis) {
        Throwable[] holder = new Throwable[1];
        Thread thread = new Thread(() -> {
            try {
                statement.evaluate();
            } catch (Throwable throwable) {
                holder[0] = throwable;
            }
        });
        thread.setDaemon(true);
        thread.start();
        try {
            thread.join(timeoutMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            thread.interrupt();
            return new Outcome(new RuntimeException(e), false);
        }
        if (thread.isAlive()) {
            thread.interrupt();
            return new Outcome(null, true);
        }
        return new Outcome(holder[0], false);
    }

    private static void invokeFixtures(List<Method> methods, Object instance) throws TestExecutionException {
        for (Method method : methods) {
            try {
                invokeUnwrapped(method, instance);
            } catch (Throwable throwable) {
                throw new TestExecutionException(throwable);
            }
        }
    }

    private static <A extends Annotation> List<Method> findMethods(Class<?> clazz, Class<A> annotation) {
        List<Method> result = new ArrayList<>();
        for (Method method : clazz.getMethods()) {
            if (method.isAnnotationPresent(annotation)) {
                result.add(method);
            }
        }
        return result;
    }

    private static List<Field> findRuleFields(Class<?> clazz) {
        List<Field> result = new ArrayList<>();
        for (Field field : clazz.getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                result.add(field);
            }
        }
        return result;
    }

    private static Object instantiate(Class<?> clazz) {
        try {
            Constructor<?> constructor = clazz.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void invokeUnwrapped(Method method, Object instance) throws Throwable {
        method.setAccessible(true);
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            throw cause == null ? e : cause;
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    private record Outcome(Throwable throwable, boolean timedOut) {
    }
}
