package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The chart gives the app its shard's node collector address in OTEL_EXPORTER_OTLP_ENDPOINT only
 * when the shard's values name one (nodeCollectorEndpoint), and every values file here leaves it
 * empty: an AWS shard's values set it. With the variable out of the pod, start-app.sh starts the app
 * with the Application Insights agent exactly as before. The chart is a Helm template, not plain
 * YAML, so it is read as text.
 */
class NodeCollectorChartTest {

    private static final Path HELM = Path.of("infrastructure/Helm");
    private static final Path CHART = HELM.resolve("templates/deployment.yaml");

    // The Dockerfile's unit-tests stage copies the chart in; a build with only pom.xml and src/ has none
    @BeforeEach
    void theChartIsInThisBuild() {
        assumeTrue(Files.exists(CHART), "the chart is not in this build");
    }

    @Test
    void everyValuesFile_LeavesTheNodeCollectorAddressEmpty() throws IOException {
        List<Path> valuesFiles;
        try (Stream<Path> files = Files.list(HELM)) {
            valuesFiles = files.filter(file -> file.getFileName().toString().startsWith("values")).toList();
        }

        assertThat(valuesFiles).hasSize(3);
        for (Path valuesFile : valuesFiles) {
            // A top-level value, once, empty
            assertThat(Files.readAllLines(valuesFile)).as(valuesFile.getFileName().toString())
                    .filteredOn(line -> line.contains("nodeCollectorEndpoint"))
                    .containsExactly("nodeCollectorEndpoint: \"\"");
        }
    }

    @Test
    void theChartGivesTheAppTheNodeCollectorAddress_OnlyWhenTheValuesNameOne() throws IOException {
        List<String> chart = Files.readAllLines(CHART);
        // The app container's own variables, as the values file's env list is
        String variables = indentOf(chart.stream().filter(line -> line.strip().startsWith("{{- range $k, $v := .Values.env }}"))
                .findFirst().orElseThrow());

        int onlyWhenNamed = chart.indexOf(variables + "{{- with .Values.nodeCollectorEndpoint }}");
        assertThat(onlyWhenNamed).as("the variable is written only when the value is set").isNotNegative();
        assertThat(chart.subList(onlyWhenNamed + 1, onlyWhenNamed + 4)).containsExactly(
                variables + "- name: \"OTEL_EXPORTER_OTLP_ENDPOINT\"",
                variables + "  value: {{ . | quote }}",
                variables + "{{- end }}");
        // Nowhere else, so no other line can give the app an address when the value is empty
        assertThat(chart).filteredOn(line -> line.contains("OTEL_EXPORTER_OTLP_ENDPOINT")).hasSize(1);
    }

    private static String indentOf(String line) {
        return line.substring(0, line.length() - line.stripLeading().length());
    }
}
