package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import ru.itmo.tests.ClassWithTimeouts;

public class Task4Test extends AbstractTest {
    @Test
    public void testTimeouts() throws Exception {
        CountDownLatch slowTestInterrupted = new CountDownLatch(1);
        ClassWithTimeouts.slowTestInterrupted = slowTestInterrupted;
        // Timed out tests sleep or spin for seconds, so a runner that waits for them fails here.
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> doTest("Timeouts", List.of(ClassWithTimeouts.class)));
        assertTrue(slowTestInterrupted.await(1, TimeUnit.SECONDS), "Timed out test was not interrupted");
    }
}
