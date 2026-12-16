package ru.itmo;

import static org.junit.jupiter.api.Assertions.assertLinesMatch;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import ru.itmo.model.TestResult;
import ru.itmo.model.TestRunner;

public abstract class AbstractTest {
    /**
     * Запускает тесты из {@code classes} и сравнивает результаты с ресурсом
     * {@code expectedResource}. Строки ресурса сравниваются по правилам {@code assertLinesMatch}:
     * строка может быть регулярным выражением.
     */
    protected void doTest(String expectedResource, List<Class<?>> classes) throws Exception {
        URL resource = Objects.requireNonNull(getClass().getClassLoader().getResource(expectedResource));
        String expected = Files.readString(Path.of(resource.toURI()));

        Collection<TestResult> results = new TestRunner().runTests(classes);

        assertLinesMatch(expected.lines(), Utils.dumpTestResults(results).lines());
    }
}
