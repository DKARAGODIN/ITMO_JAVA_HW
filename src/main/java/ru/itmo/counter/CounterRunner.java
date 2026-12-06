package ru.itmo.counter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Locale;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

public final class CounterRunner {

    private static final int MIN_THREADS = 1;
    private static final int MAX_THREADS = 32;

    private CounterRunner() {
    }

    public static void main(String[] args) throws IOException, RunnerException {
        Files.createDirectories(Path.of("results"));

        StringBuilder summary = new StringBuilder();
        summary.append("# Результаты бенчмарка CounterBenchmark\n\n");
        summary.append("| Потоки | Бенчмарк | readsPerWrite | Score | Error | Единицы |\n");
        summary.append("|---|---|---|---|---|---|\n");

        for (int threads = MIN_THREADS; threads <= MAX_THREADS; threads++) {
            String resultFile = "results/results-threads-" + threads + ".json";

            System.out.println("Запуск с количеством потоков: " + threads);
            System.out.println("Файл результата: " + resultFile);

            Options options = new OptionsBuilder()
                    .include(CounterBenchmark.class.getName())
                    .threads(threads)
                    .warmupTime(TimeValue.seconds(1))
                    .warmupIterations(3)
                    .measurementTime(TimeValue.seconds(1))
                    .measurementIterations(5)
                    .resultFormat(ResultFormatType.JSON)
                    .result(resultFile)
                    .build();

            Collection<RunResult> runResults = new Runner(options).run();

            for (RunResult runResult : runResults) {
                var primary = runResult.getPrimaryResult();
                summary.append("| ").append(threads)
                        .append(" | ").append(runResult.getParams().getBenchmark())
                        .append(" | ").append(runResult.getParams().getParam("readsPerWrite"))
                        .append(" | ").append(format(primary.getScore()))
                        .append(" | ").append(format(primary.getScoreError()))
                        .append(" | ").append(primary.getScoreUnit())
                        .append(" |\n");
            }
        }

        Files.writeString(Path.of("results/results.md"), summary.toString());
        System.out.println("Сводный отчёт сохранён в results/results.md");
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
