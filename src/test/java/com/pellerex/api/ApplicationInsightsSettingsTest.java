package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/**
 * The Application Insights agent records every call the app serves as a request, and the portal's
 * request list shows them. The chart's Kubernetes checks call the health addresses every minute, so
 * the agent's settings leave those calls out, as the request line does ({@code CorrelationIdFilter}).
 *
 * <p>The agent also records every call the app makes to another service as an outgoing call. No
 * request record and no outgoing call record keeps the part of an address after the question mark
 * (the query text): the gateway adds its own query text to every call it forwards, and a caller can
 * put anything there (plan step 441, decided 2026-11-29: no query string in any log).
 *
 * <p>The attribute names url.query and url.full were checked on 2026-11-30 against agent 3.7.9 (the
 * version the Dockerfile pins) and Microsoft's page "Configure Azure Monitor Application Insights for
 * Java", section "Configure telemetry processors (preview)". Microsoft keeps telemetry processors in
 * preview because attribute names may change between agent releases, so a change of agent version
 * checks these names again with a call that carries a query.
 */
class ApplicationInsightsSettingsTest {

    private static final Path SETTINGS = Path.of("applicationinsights.json");

    /**
     * Each setting drops the requests to one exact path. The path holds no query string (the agent
     * keeps that apart), so a call with one is left out too, and an address that only looks like a
     * health address, such as /health/readyz, is still recorded.
     */
    @Test
    void theAgentLeavesOutCallsToTheThreeHealthAddressesOnly() throws IOException {
        JsonNode overrides = settings().at("/sampling/overrides");

        assertThat(overrides).allSatisfy(override -> {
            assertThat(override.path("telemetryType").asText()).isEqualTo("request");
            assertThat(override.path("percentage").asInt(-1)).isZero();
            assertThat(override.path("attributes")).hasSize(1);
            assertThat(override.at("/attributes/0/key").asText()).isEqualTo("url.path");
            assertThat(override.at("/attributes/0/matchType").asText()).isEqualTo("strict");
        });
        assertThat(overrides)
                .extracting(override -> override.at("/attributes/0/value").asText())
                .containsExactlyInAnyOrder("/health/startup", "/health/live", "/health/ready");
    }

    /**
     * The agent builds a request record's address from the path and, after a question mark, the
     * query text, which it keeps apart as url.query. The setting deletes url.query before the
     * record is sent, so the record keeps its path and loses the query text.
     */
    @Test
    void requestRecord_KeepsItsPathWithoutTheQueryText_WhenTheCallHasOne() throws IOException {
        assertThat(queryTextProcessor().path("actions")).anySatisfy(action -> {
            assertThat(action.path("key").asText()).isEqualTo("url.query");
            assertThat(action.path("action").asText()).isEqualTo("delete");
        });
    }

    /**
     * An outgoing call record's address is the whole address the app called, url.full. The setting
     * cuts it at the question mark, the way the agent applies a mask: the pattern replaced
     * everywhere it matches.
     */
    @Test
    void outgoingCallRecord_KeepsItsAddressWithoutTheQueryText_WhenTheAddressHasOne() throws IOException {
        assertThat(outgoingCallAddressAsSent("https://example.com/v1/items?Key=Value&page=2"))
                .isEqualTo("https://example.com/v1/items");
    }

    @Test
    void outgoingCallRecord_KeepsItsAddressAsItWas_WhenTheAddressHasNoQueryText() throws IOException {
        assertThat(outgoingCallAddressAsSent("https://example.com/v1/items"))
                .isEqualTo("https://example.com/v1/items");
    }

    /** A setting limited to some records (an include or exclude part) lets the others keep the query text. */
    @Test
    void queryTextSetting_AppliesToEveryRecord_WhenAnyKindOfRecordIsSent() throws IOException {
        JsonNode processor = queryTextProcessor();

        assertThat(processor.has("include")).as("an include part").isFalse();
        assertThat(processor.has("exclude")).as("an exclude part").isFalse();
    }

    private static JsonNode settings() throws IOException {
        // The Dockerfile's unit-tests stage copies the settings in; a build with only pom.xml and src/ has none
        assumeTrue(Files.exists(SETTINGS), "the agent's settings are not in this build");
        return new ObjectMapper().readTree(SETTINGS.toFile());
    }

    /** The attribute processor that takes out the query text: the one with an action on url.query. */
    private static JsonNode queryTextProcessor() throws IOException {
        List<JsonNode> found = StreamSupport.stream(settings().at("/preview/processors").spliterator(), false)
                .filter(processor -> "attribute".equals(processor.path("type").asText()))
                .filter(processor -> StreamSupport.stream(processor.path("actions").spliterator(), false)
                        .anyMatch(action -> "url.query".equals(action.path("key").asText())))
                .toList();

        assertThat(found).as("attribute processors with an action on url.query").hasSize(1);
        return found.get(0);
    }

    /** What the agent sends as an outgoing call record's address after the mask on url.full. */
    private static String outgoingCallAddressAsSent(String address) throws IOException {
        List<JsonNode> masks = StreamSupport.stream(queryTextProcessor().path("actions").spliterator(), false)
                .filter(action -> "url.full".equals(action.path("key").asText()))
                .filter(action -> "mask".equals(action.path("action").asText()))
                .toList();

        assertThat(masks).as("mask actions on url.full").hasSize(1);
        JsonNode mask = masks.get(0);

        // The agent refuses a mask without both, so an empty replace must be written out, not left out
        assertThat(mask.path("pattern").isTextual()).as("the mask's pattern").isTrue();
        assertThat(mask.path("replace").isTextual()).as("the mask's replace").isTrue();

        Pattern pattern = Pattern.compile(mask.path("pattern").asText());
        return pattern.matcher(address).replaceAll(mask.path("replace").asText());
    }
}
