package com.pellerex.api.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;

/**
 * The spans the OpenTelemetry agent sends to the node collector carry their request's name, and no
 * value too long for the collector. The extension's processor and exporters run here inside the
 * OpenTelemetry SDK itself, the one the agent carries, with an exporter that keeps what it is sent in
 * place of the OTLP one.
 */
class NodeCollectorSpanNamesAndLimitsTest {

    private final InMemorySpanExporter sent = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(new RequestNamingSpanProcessor())
            .addSpanProcessor(SimpleSpanProcessor.create(new RequestNamingSpanExporter(new ValueCuttingSpanExporter(sent))))
            .build();

    @AfterEach
    void shutDownTheTracerProvider() {
        tracerProvider.shutdown();
    }

    /** The agent writes the method and the route on the span of a call the app serves; _OTHER stands for a made-up method. */
    @ParameterizedTest
    @CsvSource({"GET, /v1/orders/{id}, GET /v1/orders/{id}", "GET, /**, GET", "POST, /*, POST", "GET, , GET", "_OTHER, /*, HTTP"})
    void aCallTheAppServes_CarriesItsOwnName(String method, String route, String name) {
        var call = aSpan(SpanKind.SERVER, Context.root()).setAttribute(RequestNamingSpanExporter.HTTP_REQUEST_METHOD, method).startSpan();
        if (route != null) {
            call.setAttribute(RequestNamingSpanExporter.HTTP_ROUTE, route);
        }
        call.end();

        assertThat(theSpanSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isEqualTo(name);
        assertThat(theSpanSent().getName()).as("the span's own name").isEqualTo("a span");
        assertThat(theSpanSent().getTotalAttributeCount()).as("no attribute counts as dropped").isEqualTo(theSpanSent().getAttributes().size());
    }

    @Test
    void aCallTheAppMakes_CarriesTheNameOfTheRequestItIsMadeIn() {
        aSpan(SpanKind.CLIENT, RequestOperationTest.aRequestOn("/v1/orders/{id}")).startSpan().end();

        assertThat(theSpanSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isEqualTo("GET /v1/orders/{id}");
    }

    @Test
    void aCallTheAppMakesOutsideARequest_CarriesNoRequestsName() {
        aSpan(SpanKind.CLIENT, Context.root()).startSpan().end();

        assertThat(theSpanSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isNull();
    }

    /** The name goes on three kinds of record only: a request, the calls it makes and its lines. */
    @ParameterizedTest
    @EnumSource(names = {"CLIENT"}, mode = Mode.EXCLUDE)
    void anyOtherSpan_CarriesNoRequestsName(SpanKind kind) {
        aSpan(kind, RequestOperationTest.aRequestOn("/v1/orders/{id}")).startSpan().end();

        assertThat(theSpanSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isNull();
    }

    @Test
    void aSpanWithLongValues_IsSentWithEachCutToItsLimit() {
        AttributeKey<String> query = AttributeKey.stringKey("db.statement");
        aSpan(SpanKind.CLIENT, Context.root()).setAttribute(query, "q".repeat(40_000)).startSpan()
                .addEvent("exception", Attributes.of(
                        ValueCutter.EXCEPTION_STACKTRACE, "s".repeat(40_000), AttributeKey.stringKey("exception.message"), "m".repeat(40_000)))
                .setStatus(StatusCode.ERROR, "d".repeat(40_000))
                .end();

        SpanData span = theSpanSent();
        assertThat(span.getAttributes().get(query)).hasSize(4_096).endsWith("q[cut]");
        EventData exception = span.getEvents().get(0);
        assertThat(exception.getName()).isEqualTo("exception");
        assertThat(exception.getAttributes().get(ValueCutter.EXCEPTION_STACKTRACE)).hasSize(32_768).endsWith("s[cut]");
        assertThat(exception.getAttributes().get(AttributeKey.stringKey("exception.message"))).hasSize(4_096).endsWith("m[cut]");
        assertThat(exception.getTotalAttributeCount()).isEqualTo(2);
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(span.getStatus().getDescription()).hasSize(4_096).endsWith("d[cut]");
    }

    /** The agent asks for a flush as the app stops, so the last spans the OTLP exporter holds still go out. */
    @Test
    void lastSpans_AreSentToTheNodeCollector_WhenTheAgentAsksForAFlush() {
        SpanExporter otlpExporter = mock(SpanExporter.class);
        when(otlpExporter.flush()).thenReturn(CompletableResultCode.ofSuccess());

        CompletableResultCode flushed = new RequestNamingSpanExporter(new ValueCuttingSpanExporter(otlpExporter)).flush();

        assertThat(flushed.isSuccess()).isTrue();
        verify(otlpExporter).flush();
    }

    private SpanBuilder aSpan(SpanKind kind, Context parentContext) {
        return tracerProvider.get("node-collector-span-names-and-limits-test").spanBuilder("a span").setParent(parentContext).setSpanKind(kind);
    }

    private SpanData theSpanSent() {
        assertThat(sent.getFinishedSpanItems()).hasSize(1);
        return sent.getFinishedSpanItems().get(0);
    }
}
