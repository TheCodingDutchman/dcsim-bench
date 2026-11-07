package eu.hippix.distsyst;

import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.profile.JavaFlightRecorderProfiler;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

import java.util.concurrent.TimeUnit;

public class App {

    public static void main(String[] args) throws RunnerException {
        Options opt = new OptionsBuilder()
                .include(BenchOpenDC.class.getSimpleName())
                .mode(Mode.AverageTime)
                .timeUnit(TimeUnit.MILLISECONDS)
                .warmupIterations(0)
                .measurementIterations(2)
                .forks(3)
                .jvmArgsAppend("-Xms16g", "-Xmx16g", "-XX:+UseG1GC")
                .output("output/logs/"+BenchOpenDC.class.getSimpleName()+".txt")
                .addProfiler(JavaFlightRecorderProfiler.class, "dir=./output/jfr/")
                .build();

        new Runner(opt).run();
    }
}