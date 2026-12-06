package ru.itmo;

import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.CommandLineOptionException;
import org.openjdk.jmh.runner.options.CommandLineOptions;
import org.openjdk.jmh.runner.options.OptionsBuilder;

public final class CounterBenchmarkRunner {
    private CounterBenchmarkRunner() {
    }

    public static void main(String[] args) throws CommandLineOptionException, RunnerException {
        var overrides = new CommandLineOptions(args);
        for (int threads : new int[]{1, 2, 4, 8}) {
            var options = new OptionsBuilder()
                    .parent(overrides)
                    .include("^" + CounterBenchmark.class.getName() + "\\.")
                    .threads(threads)
                    .shouldFailOnError(true)
                    .resultFormat(ResultFormatType.JSON)
                    .result("counter-" + threads + "-threads.json")
                    .build();
            new Runner(options).run();
        }
    }
}
