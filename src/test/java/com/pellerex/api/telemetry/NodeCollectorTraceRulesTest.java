package com.pellerex.api.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;

/**
 * The traces the OpenTelemetry agent sends to the node collector keep to the rules the Application
 * Insights agent's settings set: every call kept but the health calls, and no query text. The
 * extension's sampler and exporter run here inside the OpenTelemetry SDK itself, the one the agent
 * carries, with an exporter that keeps what it is sent in place of the OTLP one.
 */
class NodeCollectorTraceRulesTest {

    private static final AttributeKey<String> HTTP_REQUEST_METHOD = AttributeKey.stringKey("http.request.method");

    private final InMemorySpanExporter sent = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .setSampler(new HealthCallsLeftOutSampler())
            .addSpanProcessor(SimpleSpanProcessor.create(new QueryTextRemovingSpanExporter(sent)))
            .build();
    private final Tracer tracer = tracerProvider.get("node-collector-trace-rules-test");

    @AfterEach
    void shutDownTheTracerProvider() {
        tracerProvider.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health/startup", "/health/live", "/health/ready"})
    void callToAHealthAddress_IsLeftOut_WhenKubernetesMakesIt(String path) {
        serveACall(path, null);

        assertThat(sent.getFinishedSpanItems()).isEmpty();
    }

    /** Only the three exact paths are left out: the database check, and an address that only looks like one, are kept. */
    @ParameterizedTest
    @ValueSource(strings = {"/health/database", "/health/readyz", "/v1/hello"})
    void callToAnyOtherAddress_IsKept(String path) {
        serveACall(path, null);

        assertThat(sent.getFinishedSpanItems()).singleElement()
                .satisfies(span -> assertThat(span.getAttributes().get(HealthCallsLeftOutSampler.URL_PATH)).isEqualTo(path));
    }

    /** A call the app makes is never left out, whatever the address it calls. */
    @Test
    void callTheAppMakes_IsKept_WhenItGoesToAnotherServicesHealthAddress() {
        tracer.spanBuilder("GET")
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute(QueryTextRemovingSpanExporter.URL_FULL, "http://orders/health/live")
                .startSpan()
                .end();

        assertThat(sent.getFinishedSpanItems()).hasSize(1);
    }

    @Test
    void spanTheAppStarts_IsLeftOut_WhenItIsInsideALeftOutHealthCall() {
        Span healthCall = startServedCall("/health/ready", null);
        try (Scope inside = healthCall.makeCurrent()) {
            tracer.spanBuilder("SELECT").setSpanKind(SpanKind.CLIENT).startSpan().end();
        } finally {
            healthCall.end();
        }

        assertThat(sent.getFinishedSpanItems()).isEmpty();
    }

    /** Every trace is kept, as CommonLayer keeps them: a caller's own choice not to keep its trace does not count. */
    @Test
    void callFromAnotherService_IsKept_WhenTheCallerChoseNotToKeepItsTrace() {
        SpanContext callerNotKeepingItsTrace = SpanContext.createFromRemoteParent(
                "0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331", TraceFlags.getDefault(), TraceState.getDefault());
        Context fromTheCaller = Context.root().with(Span.wrap(callerNotKeepingItsTrace));

        tracer.spanBuilder("GET /v1/hello")
                .setParent(fromTheCaller)
                .setSpanKind(SpanKind.SERVER)
                .setAttribute(HealthCallsLeftOutSampler.URL_PATH, "/v1/hello")
                .startSpan()
                .end();

        assertThat(sent.getFinishedSpanItems()).singleElement()
                .satisfies(span -> assertThat(span.getTraceId()).isEqualTo("0af7651916cd43dd8448eb211c80319c"));
    }

    @Test
    void callTheAppServes_IsSentWithItsPathButWithoutItsQueryText_WhenTheCallHasSome() {
        serveACall("/v1/hello", "Key=Value&page=2");

        SpanData span = sent.getFinishedSpanItems().get(0);
        assertThat(span.getAttributes().get(QueryTextRemovingSpanExporter.URL_QUERY)).isNull();
        assertThat(span.getAttributes().get(HealthCallsLeftOutSampler.URL_PATH)).isEqualTo("/v1/hello");
        assertThat(span.getAttributes().get(HTTP_REQUEST_METHOD)).isEqualTo("GET");
    }

    /** The span still counts only the attributes it was sent with, so no reader takes the query text as dropped. */
    @Test
    void callTheAppServes_CountsNoAttributeAsDropped_WhenItsQueryTextIsTakenOut() {
        serveACall("/v1/hello", "Key=Value");

        SpanData span = sent.getFinishedSpanItems().get(0);
        assertThat(span.getTotalAttributeCount()).isEqualTo(span.getAttributes().size());
    }

    @Test
    void callTheAppMakes_IsSentWithItsAddressUpToTheQuestionMark_WhenTheAddressHasQueryText() {
        makeACall("https://example.com/v1/items?Key=Value&page=2");

        assertThat(sent.getFinishedSpanItems().get(0).getAttributes().get(QueryTextRemovingSpanExporter.URL_FULL))
                .isEqualTo("https://example.com/v1/items");
    }

    @Test
    void callTheAppMakes_IsSentAsItWas_WhenTheAddressHasNoQueryText() {
        makeACall("https://example.com/v1/items");

        SpanData span = sent.getFinishedSpanItems().get(0);
        assertThat(span.getAttributes().get(QueryTextRemovingSpanExporter.URL_FULL)).isEqualTo("https://example.com/v1/items");
        assertThat(span.getTotalAttributeCount()).isEqualTo(span.getAttributes().size());
    }

    /** The agent asks for a flush as the app stops, so the last spans the OTLP exporter holds still go out. */
    @Test
    void lastSpans_AreSentToTheNodeCollector_WhenTheAgentAsksForAFlush() {
        SpanExporter otlpExporter = mock(SpanExporter.class);
        when(otlpExporter.flush()).thenReturn(CompletableResultCode.ofSuccess());

        CompletableResultCode flushed = new QueryTextRemovingSpanExporter(otlpExporter).flush();

        assertThat(flushed.isSuccess()).isTrue();
        verify(otlpExporter).flush();
    }

    /** The agent names its sampler by this description when it writes out its settings. */
    @Test
    void theSampler_NamesItself_WhenTheAgentWritesOutItsSettings() {
        assertThat(new HealthCallsLeftOutSampler().getDescription()).isEqualTo("HealthCallsLeftOutSampler");
    }

    /** The extension puts both in place when the agent starts: the sampler instead of the agent's own, and the exporter around the agent's OTLP one. */
    @Test
    @SuppressWarnings("unchecked")
    void theAgentExtension_LeavesOutHealthCallsAndTakesOutQueryText_WhenTheAgentStarts() {
        AutoConfigurationCustomizer agentStart =
                mock(AutoConfigurationCustomizer.class, withSettings().defaultAnswer(Answers.RETURNS_SELF));
        ArgumentCaptor<BiFunction<Sampler, ConfigProperties, Sampler>> sampler = ArgumentCaptor.forClass(BiFunction.class);
        ArgumentCaptor<BiFunction<SpanExporter, ConfigProperties, SpanExporter>> exporter =
                ArgumentCaptor.forClass(BiFunction.class);

        new NodeCollectorTracesCustomizerProvider().customize(agentStart);

        verify(agentStart).addSamplerCustomizer(sampler.capture());
        verify(agentStart).addSpanExporterCustomizer(exporter.capture());
        ConfigProperties settings = mock(ConfigProperties.class);
        assertThat(sampler.getValue().apply(Sampler.parentBased(Sampler.alwaysOn()), settings))
                .isInstanceOf(HealthCallsLeftOutSampler.class);
        assertThat(exporter.getValue().apply(sent, settings)).isInstanceOf(QueryTextRemovingSpanExporter.class);
    }

    private void serveACall(String path, String queryText) {
        startServedCall(path, queryText).end();
    }

    /** A call the app serves starts as the agent starts it: with its path and query text known when the sampler is asked. */
    private Span startServedCall(String path, String queryText) {
        var span = tracer.spanBuilder("GET")
                .setSpanKind(SpanKind.SERVER)
                .setAttribute(HTTP_REQUEST_METHOD, "GET")
                .setAttribute(HealthCallsLeftOutSampler.URL_PATH, path);
        if (queryText != null) {
            span.setAttribute(QueryTextRemovingSpanExporter.URL_QUERY, queryText);
        }
        return span.startSpan();
    }

    private void makeACall(String address) {
        tracer.spanBuilder("GET")
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute(HTTP_REQUEST_METHOD, "GET")
                .setAttribute(QueryTextRemovingSpanExporter.URL_FULL, address)
                .startSpan()
                .end();
    }
}
