package ru.itmo.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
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
     *                                {@code @TearDown}; причина ({@code getCause}) — это исключение
     */
    public Collection<TestResult> runTests(List<Class<?>> classesToTest) throws TestExecutionException {
        List<TestResult> results = new ArrayList<>();


        try {
            for (Class<?> item : classesToTest) {
                Object obj = item.getConstructor().newInstance();

                callMethods(obj, SetUp.class);

                for (Method method : item.getMethods()) {
                    if (method.isAnnotationPresent(ATest.class)) {
                        results.add(runTest(obj, method));
                    }
                }

                callMethods(obj, TearDown.class);
            }
        } catch (Exception e) {
            if (e.getCause() != null) {
                throw new TestExecutionException(e.getCause());
            }
            throw new TestExecutionException(e);
        }

        return results;
    }

    private TestResult runTest(Object obj, Method method) {
        String className = obj.getClass().getSimpleName();
        String methodName = method.getName();
        ATest test = method.getAnnotation(ATest.class);

        if (method.isAnnotationPresent(Ignore.class)) {
            String reason = method.getAnnotation(Ignore.class).reason();
            return TestResult.ignored(className, methodName, reason);
        }

        long start = System.nanoTime();
        Throwable error = null;

        Statement base = () -> runBeforeAfter(obj, method);
        Statement act = () -> addRules(obj, base).evaluate();

        try {
            if (!runWithTimeout(act, test.timeout())) {
                error = new TestTimeoutException(test.timeout());
            } else if (test.expected() != ATest.None.class) {
                error = new AssertionError();
            }
        } catch (Throwable e) {
            if (!test.expected().isInstance(e)) {
                error = e;
            }
        }

        long time = System.nanoTime() - start;

        if (time == 0) {
            time = 1;
        }

        if (error == null) {
            return TestResult.success(className, methodName, time);
        }

        return TestResult.failure(className, methodName, time, error);
    }

    private void callMethods(Object obj, Class<? extends Annotation> ann) throws Exception {

        for (Method method : obj.getClass().getMethods()) {
            if (method.isAnnotationPresent(ann)) {
                method.invoke(obj);
            }
        }
    }

    private Statement addRules(Object obj, Statement action) throws Exception {

        for (Field field : obj.getClass().getFields()) {
            if (field.isAnnotationPresent(Rule.class)) {
                TestRule rule = (TestRule) field.get(obj);
                action = rule.apply(action);
            }
        }

        return action;
    }

    private void runBeforeAfter(Object obj, Method method) throws Throwable {
        try {
            try {
                callMethods(obj, BeforeEach.class);
                method.invoke(obj);
            } finally {
                callMethods(obj, AfterEach.class);
            }
        } catch (Exception e) {
            throw e.getCause();
        }
    }

    private boolean runWithTimeout(Statement action, long timeout) throws Throwable {
        if (timeout == 0) {
            action.evaluate();
            return true;
        }

        AtomicReference<Throwable> error = new AtomicReference<>();

        Thread thread = new Thread(() -> {
            try {
                action.evaluate();
            } catch (Throwable e) {
                error.set(e);
            }
        });

        thread.setDaemon(true);
        thread.start();
        thread.join(timeout);

        if (thread.isAlive()) {
            thread.interrupt();
            return false;
        }

        Throwable exception = error.get();

        if (exception != null) {
            throw exception;
        }

        return true;
    }
}
