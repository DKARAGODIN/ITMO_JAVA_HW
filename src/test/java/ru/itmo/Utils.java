package ru.itmo;

import java.util.Collection;
import java.util.Comparator;
import java.util.stream.Collectors;
import ru.itmo.model.TestResult;
import ru.itmo.model.TestStatus;

public final class Utils {
    private Utils() {
    }

    public static String dumpTestResults(Collection<TestResult> results) {
        return results.stream()
                .sorted(Comparator.comparing(TestResult::testName))
                .map(Utils::renderTestResult)
                .collect(Collectors.joining("\n"));
    }

    private static String renderTestResult(TestResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("Test case: ").append(result.testCaseName()).append('\n')
                .append("Test: ").append(result.testName()).append('\n')
                .append("Result ").append(result.testStatus()).append('\n');

        if (result.testStatus() == TestStatus.IGNORED) {
            sb.append("Ignore reason: '").append(result.ignoreReason()).append("'\n");
        } else {
            if (result.timeNanos() > 0) {
                sb.append("Run for some time\n");
            } else {
                sb.append("Run for ").append(result.timeNanos()).append(" nanoseconds\n");
            }
            if (result.testStatus() == TestStatus.FAIL) {
                sb.append("Failed with: ").append(result.throwable()).append('\n');
            }
        }
        return sb.toString();
    }
}
