package ru.itmo.tests;

import ru.itmo.StaticLog;
import ru.itmo.aunit.ATest;
import ru.itmo.aunit.AfterEach;
import ru.itmo.aunit.BeforeEach;
import ru.itmo.aunit.Ignore;
import ru.itmo.aunit.Rule;
import ru.itmo.aunit.Statement;
import ru.itmo.aunit.TestRule;

public class ClassWithRules {
    @Rule
    public TestRule innerRule = new LoggingRule("Inner rule");

    @Rule
    public LoggingRule outerRule = new LoggingRule("Outer rule");

    private int counter;

    public ClassWithRules() {
        StaticLog.LOG.setLength(0);
    }

    @BeforeEach
    public void before() {
        StaticLog.LOG.append("Before, ").append(++counter).append('\n');
    }

    @AfterEach
    public void after() {
        StaticLog.LOG.append("After, ").append(++counter).append('\n');
    }

    @ATest
    public void okTest() {
        StaticLog.LOG.append("Executing test\n");
    }

    @ATest(expected = RuntimeException.class)
    public void expectException() {
        StaticLog.LOG.append("Executing test\n");
        throw new RuntimeException();
    }

    @ATest
    public void fail() {
        StaticLog.LOG.append("Executing test\n");
        throw new RuntimeException();
    }

    @ATest
    @Ignore(reason = "ignore")
    public void ignored() {
        StaticLog.LOG.append("Ignored test shouldn't be invoked!\n");
    }

    public class LoggingRule implements TestRule {
        private final String name;

        private LoggingRule(String name) {
            this.name = name;
        }

        @Override
        public Statement apply(Statement base) {
            StaticLog.LOG.append(name).append(" apply, ").append(++counter).append('\n');
            return () -> {
                StaticLog.LOG.append(name).append(" before wrapper, ").append(++counter).append('\n');
                try {
                    base.evaluate();
                } finally {
                    StaticLog.LOG.append(name).append(" after wrapper, ").append(++counter).append('\n');
                }
            };
        }
    }
}
