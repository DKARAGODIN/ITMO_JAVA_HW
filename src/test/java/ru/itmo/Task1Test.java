package ru.itmo;

import java.util.List;
import org.junit.jupiter.api.Test;
import ru.itmo.tests.SimpleClass;
import ru.itmo.tests.SimulatingTests;

public class Task1Test extends AbstractTest {
    @Test
    public void testBasic() throws Exception {
        doTest("SimpleTest", List.of(SimpleClass.class));
    }

    @Test
    public void testMulticlass() throws Exception {
        doTest("MulticlassTest", List.of(SimpleClass.class, SimulatingTests.class));
    }
}
