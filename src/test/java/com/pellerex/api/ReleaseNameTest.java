package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import org.junit.jupiter.api.Test;

/**
 * The release file names what the cluster installs the app as, once for each environment. The setup
 * fills the mark in with the app's own name, hyphens kept, so no two apps of an app space are
 * installed under one name.
 */
class ReleaseNameTest {

    private static final Path RELEASE_FILE = Path.of(".github/workflows/cd.yaml");

    @Test
    void theAppIsInstalledUnderANameOfItsOwnInEveryEnvironment() throws IOException {
        // The Dockerfile's unit-tests stage has no release file: .dockerignore leaves .github out
        assumeTrue(Files.exists(RELEASE_FILE), "the release file is not in this build");

        assertThat(Files.readAllLines(RELEASE_FILE).stream().map(String::strip))
                .filteredOn(line -> line.startsWith("helm_release_name"))
                .isEqualTo(Collections.nCopies(3, "helm_release_name: \"<managed-service-name>-app\""));
    }
}
