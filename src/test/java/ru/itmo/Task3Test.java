package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import ru.itmo.tests.ClassWithRules;

public class Task3Test extends AbstractTest {
    @Test
    public void testClassWithRules() throws Exception {
        checkRules();
    }

    @Test
    public void testClassWithRulesTwice() throws Exception {
        checkRules();
        checkRules();
    }

    private void checkRules() throws Exception {
        doTest("Rules", List.of(ClassWithRules.class));
        String expectedLog = """
                Inner rule apply, 1
                Outer rule apply, 2
                Outer rule before wrapper, 3
                Inner rule before wrapper, 4
                Before, 5
                Executing test
                After, 6
                Inner rule after wrapper, 7
                Outer rule after wrapper, 8
                Inner rule apply, 9
                Outer rule apply, 10
                Outer rule before wrapper, 11
                Inner rule before wrapper, 12
                Before, 13
                Executing test
                After, 14
                Inner rule after wrapper, 15
                Outer rule after wrapper, 16
                Inner rule apply, 17
                Outer rule apply, 18
                Outer rule before wrapper, 19
                Inner rule before wrapper, 20
                Before, 21
                Executing test
                After, 22
                Inner rule after wrapper, 23
                Outer rule after wrapper, 24
                """;
        assertEquals(expectedLog, StaticLog.LOG.toString(), "Wrong rule method calls");
    }
}
