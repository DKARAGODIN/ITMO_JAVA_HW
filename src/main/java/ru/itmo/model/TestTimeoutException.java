package ru.itmo.model;

/**
 * Тест не уложился в {@code timeout}, заданный в {@code @ATest}.
 */
public class TestTimeoutException extends Exception {
    public TestTimeoutException(long timeoutMillis) {
        super("test timed out after " + timeoutMillis + " ms");
    }
}
