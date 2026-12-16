package ru.itmo.tests;

import ru.itmo.StaticLog;
import ru.itmo.aunit.ATest;
import ru.itmo.aunit.AfterEach;
import ru.itmo.aunit.BeforeEach;
import ru.itmo.aunit.Ignore;
import ru.itmo.aunit.SetUp;
import ru.itmo.aunit.TearDown;

public class ClassWithFixtures {
    private int counter;

    public ClassWithFixtures() {
        StaticLog.LOG.setLength(0);
    }

    @SetUp
    public void setUp() {
        StaticLog.LOG.append("Set up\n");
    }

    @TearDown
    public void tearDown() {
        StaticLog.LOG.append("Tear down\n");
    }

    @BeforeEach
    public void beforeTest() {
        StaticLog.LOG.append("Before ").append(++counter).append('\n');
    }

    @AfterEach
    public void afterTest() {
        StaticLog.LOG.append("After ").append(counter).append('\n');
    }

    @ATest
    public String okTest() {
        StaticLog.LOG.append("Executing test\n");
        return "ok";
    }

    @Ignore
    @ATest
    public String ignoredTest() {
        StaticLog.LOG.append("IGNORED TEST\n");
        throw new RuntimeException();
    }

    @ATest(expected = RuntimeException.class)
    public void failWithExpected() {
        StaticLog.LOG.append("Executing test\n");
        throw new RuntimeException();
    }

    @ATest
    public void failWithoutExpected() {
        StaticLog.LOG.append("Executing test\n");
        throw new RuntimeException();
    }
}
