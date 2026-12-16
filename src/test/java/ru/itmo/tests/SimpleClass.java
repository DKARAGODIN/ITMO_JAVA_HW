package ru.itmo.tests;

import ru.itmo.aunit.ATest;
import ru.itmo.aunit.Ignore;

public class SimpleClass {
    @ATest
    public void okTest() {
    }

    @ATest
    public void failTestWithoutExpectedException() {
        throw new IllegalStateException("unexpected");
    }

    @Ignore
    @ATest
    public void ignoreTestNoReason() {
        throw new RuntimeException();
    }

    @Ignore(reason = "reason")
    @ATest
    public void ignoreTestWithReason() {
        throw new RuntimeException();
    }

    @ATest(expected = MyException.class)
    public void testWithExpectedException() throws Exception {
        throw new MyException();
    }

    @ATest(expected = RuntimeException.class)
    public void testWithExpectedSuperclass() {
        throw new IllegalArgumentException();
    }

    @ATest(expected = MyException.class)
    public void testWithExpectedExceptionNotThrown() {
    }

    @ATest(expected = MyException.class)
    public void testWithOtherException() {
        throw new UnsupportedOperationException();
    }

    public static class MyException extends Exception {
    }
}
