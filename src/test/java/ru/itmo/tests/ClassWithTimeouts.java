package ru.itmo.tests;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import ru.itmo.aunit.ATest;

public class ClassWithTimeouts {
    /**
     * Отпускается, когда {@link #slowTest()} замечает прерывание.
     */
    public static volatile CountDownLatch slowTestInterrupted = new CountDownLatch(1);

    @ATest(timeout = 5_000)
    public void fastTest() {
    }

    @ATest(timeout = 5_000)
    public void failingTest() {
        throw new IllegalStateException("failed in time");
    }

    @ATest(timeout = 100)
    public void slowTest() throws InterruptedException {
        try {
            Thread.sleep(TimeUnit.SECONDS.toMillis(10));
        } catch (InterruptedException e) {
            slowTestInterrupted.countDown();
            throw e;
        }
    }

    @ATest(timeout = 100, expected = Exception.class)
    public void slowTestWithExpected() throws InterruptedException {
        Thread.sleep(TimeUnit.SECONDS.toMillis(10));
    }

    @ATest(timeout = 100)
    public void stubbornTest() {
        // Ignores interruption on purpose: the runner must not wait for this test to finish.
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }
}
