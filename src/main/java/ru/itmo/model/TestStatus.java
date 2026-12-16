package ru.itmo.model;

import ru.itmo.aunit.ATest;
import ru.itmo.aunit.Ignore;

public enum TestStatus {
    /**
     * Тест без {@link ATest#expected()} не бросил исключений или тест бросил исключение, заявленное в
     * {@link ATest#expected()}.
     */
    SUCCESS,

    /**
     * Тест, {@code @BeforeEach} или {@code @AfterEach} бросили исключение, не заявленное в {@link ATest#expected()};
     * тест не бросил заявленное исключение или не уложился в {@link ATest#timeout()}.
     */
    FAIL,

    /**
     * Тест помечен аннотацией {@link Ignore} и не запускался.
     */
    IGNORED
}
