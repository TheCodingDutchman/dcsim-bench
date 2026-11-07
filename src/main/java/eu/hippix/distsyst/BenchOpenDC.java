package eu.hippix.distsyst;

import org.opendc.sdk.model.dsl.TopologyBuilder;
import org.opendc.sdk.model.topology.ClusterSpec;
import org.opendc.sdk.model.topology.TopologySpec;
import org.openjdk.jmh.annotations.*;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Measurement(iterations = 3)
@Fork(1)
@SuppressWarnings("KotlinInternalInJava")
public class BenchOpenDC {
    private org.opendc.cli.run.SimulationSession session = null;

    @Setup(Level.Trial)
    public void setup() {
        var backend = new org.opendc.cli.run.LocalBackend();
        var basePath = Path.of("../opendc-useful/demo");
        var jsonPath = Path.of(basePath + "/sample.json");
        var experiment = org.opendc.cli.ExperimentImportsKt.readExperiment(jsonPath.toFile(), basePath.toFile(), false);

        var topology = new TopologySpec(List.of(), List.of());
        session = backend.prepare(new org.opendc.cli.run.RunRequest(
                experiment,
                basePath,
                Path.of("/tmp/out"),
                null,
                1,
                false
        ));
    }

    @Benchmark
    public Object runLocal() {
        return session.run();
    }


    @TearDown(Level.Trial)
    public void teardown() {

        // The following is done to prevent JFR overwriting the result of the previous fork
        var jfrOutputDir = new File("./output/jfr/").list();
        assert jfrOutputDir != null;
        for (var jfrOutputSubDirName : jfrOutputDir) {
            if (!jfrOutputSubDirName.startsWith("eu.")) continue;
            var jfrOutputSubDir = new File("./output/jfr/" + jfrOutputSubDirName).list();
            assert jfrOutputSubDir != null;
            if (Arrays.stream(jfrOutputSubDir).noneMatch(("profile.jfr")::equals)) continue;
            var nEntries = jfrOutputSubDir.length;
            var jfrOutputFile = new File("./output/jfr/" + jfrOutputSubDirName + "/profile.jfr");
            jfrOutputFile.renameTo(new File("./output/jfr/" + jfrOutputSubDirName + "/profile" + nEntries + ".jfr"));
        }
    }
}
