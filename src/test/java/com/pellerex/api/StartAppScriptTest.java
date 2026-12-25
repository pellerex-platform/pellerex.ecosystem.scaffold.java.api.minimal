package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The image starts the app through start-app.sh (the Dockerfile's entrypoint), which picks the
 * telemetry agent from OTEL_EXPORTER_OTLP_ENDPOINT: the Application Insights agent when the shard
 * names no node collector, as the image always did, and the OpenTelemetry agent when it names one.
 * The script runs here from a folder of its own, as it runs from /app in the image, with a stand-in
 * java that writes down the folder it was started in and the command it was given.
 */
class StartAppScriptTest {

    private static final Path START_SCRIPT = Path.of("start-app.sh");

    /** Writes the folder it runs in, then each argument it was given, one to a line. */
    private static final String STAND_IN_JAVA = """
            #!/bin/sh
            pwd
            for argument in "$@"; do
              echo "$argument"
            done
            """;

    @TempDir
    private Path appFolder;

    @TempDir
    private Path standInJavaFolder;

    @BeforeEach
    void layOutTheAppFolderWithAStandInJava() throws IOException {
        // The Dockerfile's unit-tests stage copies the script in; a build with only pom.xml and src/ has none
        assumeTrue(Files.exists(START_SCRIPT), "the start script is not in this build");
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")), "this machine has no /bin/sh to run it");
        Files.copy(START_SCRIPT, appFolder.resolve("start-app.sh"));
        Path standInJava = Files.writeString(standInJavaFolder.resolve("java"), STAND_IN_JAVA);
        assertThat(standInJava.toFile().setExecutable(true)).isTrue();
    }

    /** In the image the folder is /app, so this is the command the image ran before it had a choice. */
    @Test
    void theAppStartsWithTheApplicationInsightsAgentExactlyAsBefore_WhenTheShardNamesNoNodeCollector() throws Exception {
        List<String> started = startTheApp(Map.of("SPRING_PROFILES_ACTIVE", "staging"));

        String folder = started.get(0);
        assertThat(started.subList(1, started.size())).containsExactly(
                "-javaagent:" + folder + "/applicationinsights-agent-3.7.9.jar",
                "-XX:MaxRAMPercentage=75.0",
                "-jar", "application.jar");
    }

    /** An empty address names no node collector, whatever leaves the variable in the pod. */
    @Test
    void theAppStartsWithTheApplicationInsightsAgentExactlyAsBefore_WhenTheNodeCollectorAddressIsEmpty() throws Exception {
        List<String> started = startTheApp(Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "", "SPRING_PROFILES_ACTIVE", "staging"));

        String folder = started.get(0);
        assertThat(started.subList(1, started.size())).containsExactly(
                "-javaagent:" + folder + "/applicationinsights-agent-3.7.9.jar",
                "-XX:MaxRAMPercentage=75.0",
                "-jar", "application.jar");
    }

    @Test
    void theAppStartsWithTheOpenTelemetryAgentAlone_WhenTheShardNamesANodeCollector() throws Exception {
        List<String> started = startTheApp(Map.of(
                "OTEL_EXPORTER_OTLP_ENDPOINT", "http://customer-apps-collector.monitoring:4317",
                "SPRING_PROFILES_ACTIVE", "staging"));

        String folder = started.get(0);
        assertThat(started.subList(1, started.size())).containsExactly(
                "-javaagent:" + folder + "/opentelemetry-javaagent.jar",
                "-Dotel.javaagent.configuration-file=" + folder + "/opentelemetry.properties",
                "-Dotel.javaagent.extensions=" + folder + "/opentelemetry-agent-extension.jar",
                "-Dotel.resource.attributes=deployment.environment=staging",
                "-XX:MaxRAMPercentage=75.0",
                "-jar", "application.jar");
    }

    /** As the app's log lines say development when no profile is set (application.yml). */
    @Test
    void theSpansSayTheAppRunsInDevelopment_WhenNoSpringProfileIsSet() throws Exception {
        List<String> started = startTheApp(Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://localhost:4317"));

        assertThat(started).contains("-Dotel.resource.attributes=deployment.environment=development");
    }

    /** A list of profiles would not be one value to the agent, so the first one names the environment. */
    @Test
    void theSpansNameTheFirstSpringProfileAsTheEnvironment_WhenSeveralAreSet() throws Exception {
        List<String> started = startTheApp(Map.of(
                "OTEL_EXPORTER_OTLP_ENDPOINT", "http://localhost:4317", "SPRING_PROFILES_ACTIVE", "staging,extra"));

        assertThat(started).contains("-Dotel.resource.attributes=deployment.environment=staging");
    }

    /** Java runs from the folder the script is in, where application.jar is, wherever the script is started from. */
    @Test
    void javaRunsFromTheScriptsOwnFolder_WhenTheScriptIsStartedFromElsewhere() throws Exception {
        List<String> started = startTheApp(Map.of());

        assertThat(Path.of(started.get(0)).toRealPath()).isEqualTo(appFolder.toRealPath());
    }

    /** Runs the script, from another folder, with the stand-in java first on the path and the given variables alone. */
    private List<String> startTheApp(Map<String, String> variables) throws IOException, InterruptedException {
        ProcessBuilder script = new ProcessBuilder("/bin/sh", appFolder.resolve("start-app.sh").toString())
                .directory(standInJavaFolder.toFile())
                .redirectErrorStream(true);
        Map<String, String> environment = script.environment();
        environment.remove("OTEL_EXPORTER_OTLP_ENDPOINT");
        environment.remove("SPRING_PROFILES_ACTIVE");
        environment.put("PATH", standInJavaFolder + ":" + environment.getOrDefault("PATH", "/usr/bin:/bin"));
        environment.putAll(variables);

        Process run = script.start();
        assertThat(run.waitFor(30, TimeUnit.SECONDS)).as("the script finished").isTrue();
        String output = new String(run.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(run.exitValue()).as("the script's exit code, after writing:%n%s", output).isZero();
        return output.lines().toList();
    }
}
