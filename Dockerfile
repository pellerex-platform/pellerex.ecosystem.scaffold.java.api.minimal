# syntax=docker/dockerfile:1

# ---------------------------------------------------------------------------
# Build stage: Temurin 21 JDK + Maven (JV-D15). Builds, extracts the
# layered jar, and fetches the pinned App Insights agent. The Maven build
# also copies the pinned OpenTelemetry agent and builds the app's extension
# to it (pom.xml), for a shard that names a node collector. It runs on the
# build machine's own chip ($BUILDPLATFORM), never under emulation: the jar
# and the agent are the same on either chip, and only the runtime stage is
# built once for each chip type the image carries.
# ---------------------------------------------------------------------------
FROM --platform=$BUILDPLATFORM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build

# Resolve dependencies first so they cache independently of source changes.
COPY pom.xml .
RUN mvn -B dependency:go-offline

# Compile and package without the tests, then explode the Spring Boot layered jar (JV-D14).
# The tests run once, in the unit-tests stage below, which the CI builds run before the image.
# Test sources are not compiled here either, so a compile error in a test reaches that
# stage's exit code instead of stopping this stage.
COPY src ./src
RUN mvn -B clean package -Dmaven.test.skip=true
RUN java -Djarmode=tools -jar target/application.jar extract --layers --destination target/extracted

# Pinned Application Insights Java agent for codeless telemetry (JV-D7 / J5).
RUN mvn -B dependency:copy \
      -Dartifact=com.microsoft.azure:applicationinsights-agent:3.7.9 \
      -DoutputDirectory=/agent

# ---------------------------------------------------------------------------
# Unit tests stage: runs the unit tests with the JaCoCo coverage agent and keeps
# Surefire's JUnit XML, the JaCoCo XML report and the test command's exit code.
# The RUN always succeeds, so the results are kept when a test fails: the CI
# builds read the exit code and stop. The default image build skips this stage.
# Pellerex reads these folder and file names from the build's test-coverage
# artifact for the app's Test Coverage tab, so they stay as they are (decided
# 20 Oct 2026).
# ---------------------------------------------------------------------------
FROM build AS unit-tests

# What the tests read besides the code: the App Insights agent's settings (ApplicationInsightsSettingsTest),
# the Helm chart (HealthChartTest and the other chart tests), and the start script and the OpenTelemetry
# agent's settings, which StartAppScriptTest, NodeCollectorTracesTest and NodeCollectorLinesTest start the
# app with.
COPY applicationinsights.json ./
COPY infrastructure/Helm ./infrastructure/Helm
COPY start-app.sh opentelemetry.properties ./

RUN mkdir -p /unit-test-results/test-coverage/unit-tests /unit-test-results/test-coverage/coverage; \
    mvn -B jacoco:prepare-agent test; \
    echo "$?" > /unit-test-results/unit-tests-exit-code; \
    mvn -B jacoco:report; \
    cp target/surefire-reports/TEST-*.xml /unit-test-results/test-coverage/unit-tests/; \
    cp target/site/jacoco/jacoco.xml /unit-test-results/test-coverage/coverage/; \
    exit 0

# ---------------------------------------------------------------------------
# Unit test results: only the files the unit-tests stage kept. Exporting it
# (--target unit-test-results with a local --output) puts test-coverage/ and
# unit-tests-exit-code at the root of the export folder.
# ---------------------------------------------------------------------------
FROM scratch AS unit-test-results
COPY --from=unit-tests /unit-test-results /

# ---------------------------------------------------------------------------
# Runtime stage — JRE only, non-root, read-only-root-FS friendly (JV-D15 / J14).
# ---------------------------------------------------------------------------
FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app

# Non-root user; UID 10001 matches the Helm pod securityContext.runAsUser.
# (Avoids GID/UID 1000, already taken by the base image's 'ubuntu' user.)
RUN groupadd --gid 10001 spring \
 && useradd --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin spring

# App Insights agent + its config. The COPY target filename matches the -javaagent: path in start-app.sh exactly.
COPY --from=build /agent/applicationinsights-agent-3.7.9.jar /app/applicationinsights-agent-3.7.9.jar
COPY applicationinsights.json /app/applicationinsights.json

# The OpenTelemetry agent, its settings and the app's extension to it, which start-app.sh starts the
# app with in place of the App Insights agent when the shard names a node collector. The COPY target
# filenames match the paths in start-app.sh exactly.
COPY --from=build /build/target/opentelemetry/opentelemetry-javaagent.jar /app/opentelemetry-javaagent.jar
COPY --from=build /build/target/application-opentelemetry-agent-extension.jar /app/opentelemetry-agent-extension.jar
COPY opentelemetry.properties /app/opentelemetry.properties
COPY --chmod=755 start-app.sh /app/start-app.sh

# Layered jar copied least- to most-frequently-changed for optimal Docker caching.
COPY --from=build /build/target/extracted/dependencies/ ./
COPY --from=build /build/target/extracted/spring-boot-loader/ ./
COPY --from=build /build/target/extracted/snapshot-dependencies/ ./
COPY --from=build /build/target/extracted/application/ ./

USER spring
EXPOSE <port-number>

# start-app.sh starts Java with one agent: App Insights codelessly (APPLICATIONINSIGHTS_CONNECTION_STRING
# is supplied by the tokenised Helm env), or the OpenTelemetry agent when the chart sets
# OTEL_EXPORTER_OTLP_ENDPOINT. -XX:MaxRAMPercentage sizes the heap to the container memory limit (J13).
ENTRYPOINT ["/app/start-app.sh"]
