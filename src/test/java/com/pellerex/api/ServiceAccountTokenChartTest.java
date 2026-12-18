package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The pod gets no key to the cluster's own API: the app never calls that API, and the vault is read
 * with the node's own identity, not with this key. So a flaw in the app cannot be turned into
 * actions on the cluster.
 */
class ServiceAccountTokenChartTest {

    private static final Path CHART = Path.of("infrastructure/Helm/templates/deployment.yaml");

    @Test
    void thePodIsGivenNoServiceAccountToken() throws IOException {
        // The Dockerfile's unit-tests stage copies the chart in; a build with only pom.xml and src/ has none
        assumeTrue(Files.exists(CHART), "the chart is not in this build");
        List<String> chart = Files.readAllLines(CHART);

        List<String> settings =
                chart.stream().filter(line -> line.contains("automountServiceAccountToken")).toList();
        String serviceAccount = chart.stream().filter(line -> line.strip().startsWith("serviceAccountName:"))
                .findFirst().orElseThrow();
        assertThat(settings).hasSize(1);
        // In the pod's own settings, beside the service account it names, so no value can turn it on
        assertThat(settings.get(0)).isEqualTo(indentOf(serviceAccount) + "automountServiceAccountToken: false");
    }

    private static String indentOf(String line) {
        return line.substring(0, line.length() - line.stripLeading().length());
    }
}
