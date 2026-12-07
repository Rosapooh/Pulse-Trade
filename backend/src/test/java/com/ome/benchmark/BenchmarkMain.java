package com.ome.benchmark;

import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Runs the JMH benchmarks: {@code mvn -pl backend -Pbench [-Dbench.args=<regex>]}.
 * Results are printed and written to {@code target/jmh-result.json}.
 */
public final class BenchmarkMain {

    private BenchmarkMain() {
    }

    public static void main(String[] args) throws RunnerException {
        String include = args.length > 0 ? args[0] : ".*";
        Options options = new OptionsBuilder()
                .include("com\\.ome\\.benchmark\\..*(" + include + ").*")
                .resultFormat(ResultFormatType.JSON)
                .result("target/jmh-result.json")
                .shouldFailOnError(true)
                .build();
        new Runner(options).run();
    }
}
