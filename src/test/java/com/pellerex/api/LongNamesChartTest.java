package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Kubernetes allows 63 characters in the name of a volume and of a container. The vault's volume has
 * a fixed name, as it only has to be unique in the app's own pod, and the container's name is cut.
 */
class LongNamesChartTest {

    private static final Path HELM = Path.of("infrastructure/Helm");
    private static final String NAME_SETTING = "- name: ";
    private static final int LONGEST_NAME = 63;

    // The Dockerfile's unit-tests stage copies the chart in; a build with only pom.xml and src/ has none
    @BeforeEach
    void theChartIsInThisBuild() {
        assumeTrue(Files.exists(HELM), "the chart is not in this build");
    }

    @ParameterizedTest
    @ValueSource(strings = {"production", "staging", "qualityassurance"})
    void everyNameFitsWhenTheAppAndItsAppSpaceHave40CharactersEach(String environment) throws IOException {
        String longAppName = "a".repeat(40) + "-" + "b".repeat(40);

        List<String> names = Files.readAllLines(HELM.resolve("values." + environment + ".yaml")).stream()
                .map(line -> line.strip().replace("RepoUniqueNormalisedIdentifier", longAppName))
                .filter(line -> line.startsWith(NAME_SETTING))
                .map(line -> line.substring(NAME_SETTING.length()).replace("\"", ""))
                .toList();

        assertThat(names).filteredOn("keyvault-volume"::equals).hasSize(2);
        assertThat(names).allSatisfy(name -> assertThat(name).hasSizeLessThanOrEqualTo(LONGEST_NAME));
        assertThat(Files.readAllLines(HELM.resolve("templates/deployment.yaml")))
                .contains("        - name: {{ .Chart.Name | trunc 63 | trimSuffix \"-\" }}");
    }
}
