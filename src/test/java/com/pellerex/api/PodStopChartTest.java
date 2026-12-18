package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A pod that leaves waits 15 seconds before the app is told to stop, so the front door stops
 * sending to it first and the calls it holds finish, their records with them. It then has up to 120
 * seconds in all before Kubernetes stops it outright, as the platform charts have (the owner's A of
 * 19 Dec 2026).
 */
class PodStopChartTest {

    private static final Path HELM = Path.of("infrastructure/Helm");
    private static final Path CHART = HELM.resolve("templates/deployment.yaml");

    // The Dockerfile's unit-tests stage copies the chart in; a build with only pom.xml and src/ has none
    @BeforeEach
    void theChartIsInThisBuild() {
        assumeTrue(Files.exists(CHART), "the chart is not in this build");
    }

    @Test
    void thePodHas120SecondsInAllToLeave_SetOnceInTheChart() throws IOException {
        List<String> chart = Files.readAllLines(CHART);

        List<String> settings =
                chart.stream().filter(line -> line.strip().startsWith("terminationGracePeriodSeconds:")).toList();
        String serviceAccount = chart.stream().filter(line -> line.strip().startsWith("serviceAccountName:"))
                .findFirst().orElseThrow();
        assertThat(settings).hasSize(1);
        // In the pod's own settings, a fixed number, so no values file can shorten it
        assertThat(settings.get(0)).isEqualTo(indentOf(serviceAccount) + "terminationGracePeriodSeconds: 120");
    }

    @Test
    void theAppWaits15SecondsBeforeItIsToldToStop() throws IOException {
        List<String> chart = Files.readAllLines(CHART);
        // The app container's own settings, as its image pull policy is
        String container = indentOf(chart.stream().filter(line -> line.strip().startsWith("imagePullPolicy:"))
                .findFirst().orElseThrow());

        int lifecycle = chart.indexOf(container + "lifecycle:");
        assertThat(lifecycle).as("the app container has a lifecycle").isNotNegative();
        List<String> settings = new ArrayList<>();
        for (String line : chart.subList(lifecycle + 1, chart.size())) {
            if (indentOf(line).length() <= container.length()) {
                break;
            }
            settings.add(line);
        }
        // The wait and nothing else: Kubernetes runs it itself, so the image needs no command for it
        assertThat(settings).containsExactly(
                container + "  preStop:",
                container + "    sleep:",
                container + "      seconds: 15");
        // The only wait in the chart (the comments name it too, so settings are counted, not words)
        assertThat(chart.stream().filter(line -> line.strip().startsWith("preStop:"))).hasSize(1);
    }

    @Test
    void noValuesFileSetsTheTimeAPodHasToLeave() throws IOException {
        List<Path> valuesFiles;
        try (Stream<Path> files = Files.list(HELM)) {
            valuesFiles = files.filter(file -> file.getFileName().toString().startsWith("values")).toList();
        }

        assertThat(valuesFiles).hasSize(3);
        for (Path valuesFile : valuesFiles) {
            assertThat(Files.readAllLines(valuesFile)).as(valuesFile.getFileName().toString())
                    .noneMatch(line -> line.strip().startsWith("terminationGracePeriodSeconds:"));
        }
    }

    private static String indentOf(String line) {
        return line.substring(0, line.length() - line.stripLeading().length());
    }
}
