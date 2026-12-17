package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The chart's autoscaler is off until the app's owner switches it on, since every copy in
 * production counts on the app's bill. Its fewest copies are the copies the app runs with it off,
 * so switching it on never takes a copy away.
 */
class AutoscalerChartTest {

    private static final Path HELM = Path.of("infrastructure/Helm");

    /** The settings under autoscaling in a values file. */
    private static Map<String, String> autoscalingSettings(List<String> values) {
        Map<String, String> settings = new HashMap<>();
        int start = values.indexOf("autoscaling:");
        assertThat(start).as("the values file has an autoscaling block").isNotNegative();
        for (String line : values.subList(start + 1, values.size())) {
            if (!line.startsWith("  ")) {
                break;
            }
            String[] pair = line.strip().split(":", 2);
            settings.put(pair[0], pair[1].strip());
        }
        return settings;
    }

    private static List<String> readValuesFile(String environment) throws IOException {
        return Files.readAllLines(HELM.resolve("values." + environment + ".yaml"));
    }

    // The Dockerfile's unit-tests stage copies the chart in; a build with only pom.xml and src/ has none
    @BeforeEach
    void theChartIsInThisBuild() {
        assumeTrue(Files.exists(HELM), "the chart is not in this build");
    }

    @ParameterizedTest
    @CsvSource({"production, 2", "staging, 1", "qualityassurance, 1"})
    void theAutoscalerIsOffAndNeverBelowTheCopiesTheAppRuns(String environment, String copies) throws IOException {
        List<String> values = readValuesFile(environment);

        assertThat(values).contains("replicaCount: " + copies);
        assertThat(autoscalingSettings(values))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "enabled", "false", "minReplicas", copies,
                        "maxReplicas", "4", "targetCPUAverageValue", "150m"));
    }

    @Test
    void theAutoscalerActsOnEverySettingTheValuesFilesGiveIt() throws IOException {
        String autoscaler = Files.readString(HELM.resolve("templates/hpa.yaml"));

        assertThat(autoscalingSettings(readValuesFile("production")).keySet())
                .allSatisfy(setting -> assertThat(autoscaler).contains(".Values.autoscaling." + setting + " }}"));
    }
}
