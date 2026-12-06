package org.ctc.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SimulationToolsTest {

    @Test
    void whenRunningTheSimulationToolTests_thenAllPass(@TempDir Path directory) throws Exception {
        // given
        Path output = directory.resolve("simulation-tools.log");
        Process process = new ProcessBuilder("python3", "-B", "-m", "unittest", "discover", "-s", "sim/tests")
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            // when
            boolean completed = process.waitFor(60, TimeUnit.SECONDS);

            // then
            assertThat(completed).as("simulation tool tests completed").isTrue();
            assertThat(process.exitValue()).as("simulation tool tests: %s", Files.readString(output)).isZero();
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
