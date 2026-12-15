package ru.itmo.model;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
            runClassTests(testClass, results);
        }
        return results;
    }

    private static void runClassTests(Class<?> testClass, List<TestResult> results) throws TestExecutionException {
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

        List<Field> ruleFields = new ArrayList<>();
        for (Field field : testClass.getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                ruleFields.add(field);
            }
        }

        Throwable fixtureFailure = null;
        try {
            for (Method setUp : setUpMethods) {
                invokeMethod(instance, setUp);
            }
            for (Method testMethod : testMethods) {
                results.add(runSingleTest(
                        testClass.getSimpleName(),
                        instance,
                        testMethod,
                        beforeEachMethods,
                        afterEachMethods,
                        ruleFields));
            }
        } catch (Throwable t) {
            fixtureFailure = t;
        } finally {
            for (Method tearDown : tearDownMethods) {
                try {
                    invokeMethod(instance, tearDown);
                } catch (Throwable tearDownEx) {
                    if (fixtureFailure == null) {
                        fixtureFailure = tearDownEx;
                    } else {
                        fixtureFailure.addSuppressed(tearDownEx);
                    }
                }
            }
        }
        if (fixtureFailure != null) {
            throw new TestExecutionException(fixtureFailure);
        }
    }

    private static TestResult runSingleTest(
            String testCaseName,
            Object instance,
            Method testMethod,
            List<Method> beforeEachMethods,
            List<Method> afterEachMethods,
            List<Field> ruleFields) {
        Ignore ignore = testMethod.getAnnotation(Ignore.class);
        if (ignore != null) {
            return TestResult.ignored(testCaseName, testMethod.getName(), ignore.reason());
        }

        ATest testAnnotation = Objects.requireNonNull(testMethod.getAnnotation(ATest.class));
        Class<? extends Throwable> expected = testAnnotation.expected();
        long timeoutMillis = testAnnotation.timeout();

        if (timeoutMillis <= 0) {
            long startNanos = System.nanoTime();
            Throwable thrown = evaluateStatement(
                    instance, testMethod, beforeEachMethods, afterEachMethods, ruleFields, expected);
            long timeNanos = Math.max(1L, System.nanoTime() - startNanos);
            return toTestResult(testCaseName, testMethod.getName(), timeNanos, thrown, expected);
        }

        AtomicReference<@Nullable Throwable> thrownRef = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                thrownRef.set(evaluateStatement(
                        instance, testMethod, beforeEachMethods, afterEachMethods, ruleFields, expected));
            } finally {
                done.countDown();
            }
        });
        worker.setDaemon(true);

        long startNanos = System.nanoTime();
        worker.start();
        boolean finished;
        try {
            finished = done.await(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            worker.interrupt();
            long timeNanos = Math.max(1L, System.nanoTime() - startNanos);
            return TestResult.failure(testCaseName, testMethod.getName(), timeNanos, e);
        }
        long timeNanos = Math.max(1L, System.nanoTime() - startNanos);
        if (!finished) {
            worker.interrupt();
            return TestResult.failure(
                    testCaseName, testMethod.getName(), timeNanos, new TestTimeoutException(timeoutMillis));
        }
        return toTestResult(testCaseName, testMethod.getName(), timeNanos, thrownRef.get(), expected);
    }

    private static @Nullable Throwable evaluateStatement(
            Object instance,
            Method testMethod,
            List<Method> beforeEachMethods,
            List<Method> afterEachMethods,
            List<Field> ruleFields,
            Class<? extends Throwable> expected) {
        try {
            Statement statement = () -> {
                Throwable primaryFailure = null;
                try {
                    for (Method beforeEach : beforeEachMethods) {
                        invokeMethod(instance, beforeEach);
                    }
                    invokeMethod(instance, testMethod);
                } catch (Throwable t) {
                    primaryFailure = t;
                } finally {
                    for (Method afterEach : afterEachMethods) {
                        try {
                            invokeMethod(instance, afterEach);
                        } catch (Throwable afterEx) {
                            if (primaryFailure == null) {
                                primaryFailure = afterEx;
                            } else if (expected != ATest.None.class
                                    && expected.isInstance(primaryFailure)
                                    && !expected.isInstance(afterEx)) {
                                afterEx.addSuppressed(primaryFailure);
                                primaryFailure = afterEx;
                            } else {
                                primaryFailure.addSuppressed(afterEx);
                            }
                        }
                    }
                }
                if (primaryFailure != null) {
                    throw primaryFailure;
                }
            };

            for (Field ruleField : ruleFields) {
                TestRule rule = (TestRule) Objects.requireNonNull(ruleField.get(instance));
                statement = rule.apply(statement);
            }
            statement.evaluate();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static TestResult toTestResult(
            String testCaseName,
            String testName,
            long timeNanos,
            @Nullable Throwable thrown,
            Class<? extends Throwable> expected) {
        if (expected == ATest.None.class) {
            if (thrown == null) {
                return TestResult.success(testCaseName, testName, timeNanos);
            }
            return TestResult.failure(testCaseName, testName, timeNanos, thrown);
        }
        if (thrown == null) {
            return TestResult.failure(
                    testCaseName,
                    testName,
                    timeNanos,
                    new AssertionError("Expected exception " + expected.getName() + " was not thrown"));
        }
        if (expected.isInstance(thrown)) {
            return TestResult.success(testCaseName, testName, timeNanos);
        }
        return TestResult.failure(testCaseName, testName, timeNanos, thrown);
    }

    private static Object createInstance(Class<?> testClass) {
        try {
            Constructor<?> constructor = testClass.getConstructor();
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to instantiate test class " + testClass.getName(), e);
        }
    }

    private static void invokeMethod(Object instance, Method method) throws Throwable {
        try {
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            throw cause != null ? cause : e;
        }
    }
}
