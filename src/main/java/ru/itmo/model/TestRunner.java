package ru.itmo.model;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
        for (Class<?> testClass : classesToTest) {
            runClassTests(testClass, results);
        }
        return results;
    }

    private void runClassTests(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
        Object instance = createInstance(testClass);

        List<Method> setUpMethods = new ArrayList<>();
        List<Method> tearDownMethods = new ArrayList<>();
        List<Method> beforeEachMethods = new ArrayList<>();
        List<Method> afterEachMethods = new ArrayList<>();
        List<Method> testMethods = new ArrayList<>();

        for (Method method : testClass.getMethods()) {
            if (method.isAnnotationPresent(SetUp.class)) {
                setUpMethods.add(method);
            }
            if (method.isAnnotationPresent(TearDown.class)) {
                tearDownMethods.add(method);
            }
            if (method.isAnnotationPresent(BeforeEach.class)) {
                beforeEachMethods.add(method);
            }
            if (method.isAnnotationPresent(AfterEach.class)) {
                afterEachMethods.add(method);
            }
            if (method.isAnnotationPresent(ATest.class)) {
                testMethods.add(method);
            }
        }

        List<Field> ruleFields = collectRuleFields(testClass);

        invokeLifecycleMethods(setUpMethods, instance);

        for (Method testMethod : testMethods) {
            results.add(runSingleTest(
                    testClass.getSimpleName(), instance, testMethod, beforeEachMethods, afterEachMethods, ruleFields));
        }

        invokeLifecycleMethods(tearDownMethods, instance);
    }

    private Object createInstance(Class<?> testClass) throws TestExecutionException {
        try {
            return testClass.getDeclaredConstructor().newInstance();
        } catch (InvocationTargetException e) {
            throw new TestExecutionException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new TestExecutionException(e);
        }
    }

    private List<Field> collectRuleFields(Class<?> testClass) {
        List<Field> ruleFields = new ArrayList<>();
        for (Field field : testClass.getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                ruleFields.add(field);
            }
        }
        return ruleFields;
    }

    private void invokeLifecycleMethods(List<Method> methods, Object instance) throws TestExecutionException {
        for (Method method : methods) {
            try {
                invokeMethod(method, instance);
            } catch (Throwable t) {
                throw new TestExecutionException(t);
            }
        }
    }

    private TestResult runSingleTest(
            String testCaseName,
            Object instance,
            Method testMethod,
            List<Method> beforeEachMethods,
            List<Method> afterEachMethods,
            List<Field> ruleFields) throws TestExecutionException {
        String testName = testMethod.getName();
        Ignore ignore = testMethod.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(testCaseName, testName, ignore.reason());
        }

        ATest testAnnotation = testMethod.getAnnotation(ATest.class);
        Statement statement = () -> {
            Throwable primary = null;
            try {
                for (Method before : beforeEachMethods) {
                    invokeMethod(before, instance);
                }
                invokeMethod(testMethod, instance);
            } catch (Throwable t) {
                primary = t;
            } finally {
                for (Method after : afterEachMethods) {
                    try {
                        invokeMethod(after, instance);
                    } catch (Throwable t) {
                        if (primary == null) {
                            primary = t;
                        } else {
                            primary.addSuppressed(t);
                        }
                    }
                }
            }
            if (primary != null) {
                throw primary;
            }
        };

        for (Field ruleField : ruleFields) {
            try {
                Object value = ruleField.get(instance);
                if (value instanceof TestRule rule) {
                    statement = rule.apply(statement);
                }
            } catch (IllegalAccessException e) {
                throw new TestExecutionException(e);
            }
        }

        long timeout = testAnnotation.timeout();
        long startNanos = System.nanoTime();
        Throwable thrown;

        if (timeout > 0) {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> thrownRef = new AtomicReference<>();
            Statement finalStatement = statement;
            Thread worker = new Thread(() -> {
                try {
                    finalStatement.evaluate();
                } catch (Throwable t) {
                    thrownRef.set(t);
                } finally {
                    done.countDown();
                }
            });
            worker.setDaemon(true);
            worker.start();

            boolean finished;
            try {
                finished = done.await(timeout, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                worker.interrupt();
                long elapsed = Math.max(1L, System.nanoTime() - startNanos);
                return TestResult.failure(testCaseName, testName, elapsed, e);
            }

            if (!finished) {
                worker.interrupt();
                long elapsed = Math.max(1L, System.nanoTime() - startNanos);
                return TestResult.failure(testCaseName, testName, elapsed, new TestTimeoutException(timeout));
            }
            thrown = thrownRef.get();
        } else {
            thrown = null;
            try {
                statement.evaluate();
            } catch (Throwable t) {
                thrown = t;
            }
        }

        long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
        return buildResult(testCaseName, testName, elapsedNanos, testAnnotation.expected(), thrown);
    }

    private TestResult buildResult(
            String testCaseName,
            String testName,
            long elapsedNanos,
            Class<? extends Throwable> expected,
            Throwable thrown) {
        if (expected == ATest.None.class) {
            if (thrown == null) {
                return TestResult.success(testCaseName, testName, elapsedNanos);
            }
            return TestResult.failure(testCaseName, testName, elapsedNanos, thrown);
        }

        if (thrown == null) {
            return TestResult.failure(
                    testCaseName,
                    testName,
                    elapsedNanos,
                    new AssertionError("Expected exception: " + expected.getName()));
        }
        if (expected.isInstance(thrown)) {
            return TestResult.success(testCaseName, testName, elapsedNanos);
        }
        return TestResult.failure(testCaseName, testName, elapsedNanos, thrown);
    }

    private void invokeMethod(Method method, Object instance) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
