package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import ru.itmo.tests.ClassWithFixtures;

public class Task2Test extends AbstractTest {
    @Test
    public void testFixtures() throws Exception {
        checkFixtures();
    }

    @Test
    public void testFixturesTwice() throws Exception {
        // Catches a runner that reuses a test class instance between runTests calls:
        // the counter would continue from 3 and the log would not be cleared by the constructor.
        checkFixtures();
        checkFixtures();
    }

    private void checkFixtures() throws Exception {
        doTest("Fixtures", List.of(ClassWithFixtures.class));
        String expectedLog = """
                Set up
                Before 1
                Executing test
                After 1
                Before 2
                Executing test
                After 2
                Before 3
                Executing test
                After 3
                Tear down
                """;
        assertEquals(expectedLog, StaticLog.LOG.toString(), "Wrong fixture method calls");
    }
}
