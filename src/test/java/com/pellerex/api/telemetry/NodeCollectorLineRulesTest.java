package com.pellerex.api.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.logs.LogRecordBuilder;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import java.time.Instant;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;

/**
 * The lines the OpenTelemetry agent sends to the node collector are the ones the app sends on Azure,
 * with their request's name and no value too long. The extension's processor and exporter run here
 * inside the OpenTelemetry SDK itself, the one the agent carries, with an exporter that keeps what it
 * is sent in place of the OTLP one.
 */
class NodeCollectorLineRulesTest {

    private static final String LOGGER = "com.example.orders.OrderService";

    private final InMemoryLogRecordExporter sent = InMemoryLogRecordExporter.create();
    private final SdkLoggerProvider loggerProvider = SdkLoggerProvider.builder()
            .addLogRecordProcessor(new AzureMatchingLogRecordProcessor(
                    SimpleLogRecordProcessor.create(new ValueCuttingLogRecordExporter(sent))))
            .build();

    @AfterEach
    void shutDownTheLoggerProvider() {
        loggerProvider.shutdown();
    }

    @ParameterizedTest
    @EnumSource(names = {"TRACE", "DEBUG", "DEBUG4"})
    void aLineBelowInfo_IsLeftOut(Severity level) {
        aLine().setSeverity(level).emit();

        assertThat(sent.getFinishedLogRecordItems()).isEmpty();
    }

    /** A record with no level is one no logger wrote, so nothing says it is too low. */
    @ParameterizedTest
    @EnumSource(names = {"INFO", "WARN", "ERROR", "FATAL", "UNDEFINED_SEVERITY_NUMBER"}, mode = Mode.INCLUDE)
    void aLineFromInfoUp_IsSent(Severity level) {
        aLine().setSeverity(level).emit();

        assertThat(sent.getFinishedLogRecordItems()).singleElement()
                .satisfies(line -> assertThat(line.getSeverity()).isEqualTo(level));
    }

    @Test
    void aLine_NamesItsLoggerAndItsThreadAsOnAzure() {
        aLine().emit();

        LogRecordData line = theLineSent();
        assertThat(line.getAttributes().get(AttributeKey.stringKey("LoggerName"))).isEqualTo(LOGGER);
        assertThat(line.getAttributes().get(AttributeKey.stringKey("ThreadName"))).isEqualTo(Thread.currentThread().getName());
        assertThat(line.getAttributes().get(AttributeKey.stringKey("SourceType"))).isEqualTo("Logger");
    }

    @Test
    void aLineWrittenInARequest_CarriesTheRequestsName() {
        aLine().setContext(RequestOperationTest.aRequestOn("/v1/orders/{id}")).emit();

        assertThat(theLineSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isEqualTo("GET /v1/orders/{id}");
    }

    @Test
    void aLineWrittenBeforeTheRouteIsKnown_CarriesNoRequestsName() {
        aLine().setContext(RequestOperationTest.aRequestOn("/*")).emit();

        assertThat(theLineSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isNull();
    }

    /** The line that carries the answer's status is written once the request is answered, so a route still unknown is none. */
    @Test
    void theRequestLine_CarriesTheMethodAlone_WhenTheRequestMatchedNoRoute() {
        aLine().setContext(RequestOperationTest.aRequestOn("/*")).setAttribute(AttributeKey.stringKey("StatusCode"), "405").emit();

        assertThat(theLineSent().getAttributes().get(RequestOperation.REQUEST_OPERATION)).isEqualTo("GET");
    }

    @Test
    void aLineWithALongText_IsSentWithItsTextCutAndEverythingElseAsItWas() {
        SpanContext request = SpanContext.create(
                "0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331", TraceFlags.getSampled(), TraceState.getDefault());
        Instant written = Instant.parse("2026-12-24T10:15:30Z");

        aLine().setBody("t".repeat(40_000))
                .setTimestamp(written)
                .setObservedTimestamp(written.plusMillis(1))
                .setSeverity(Severity.WARN)
                .setSeverityText("WARN")
                .setEventName("order.locked")
                .setContext(Context.root().with(Span.wrap(request)))
                .emit();

        LogRecordData line = theLineSent();
        assertThat(line.getBodyValue().asString()).hasSize(32_768).endsWith("t[cut]");
        assertThat(line.getBody().asString()).isEqualTo(line.getBodyValue().asString());
        assertThat(line.getSpanContext()).isEqualTo(request);
        assertThat(line.getTimestampEpochNanos()).isEqualTo(written.toEpochMilli() * 1_000_000);
        assertThat(line.getObservedTimestampEpochNanos()).isEqualTo(written.toEpochMilli() * 1_000_000 + 1_000_000);
        assertThat(line.getSeverity()).isEqualTo(Severity.WARN);
        assertThat(line.getSeverityText()).isEqualTo("WARN");
        assertThat(line.getEventName()).isEqualTo("order.locked");
        assertThat(line.getInstrumentationScopeInfo().getName()).isEqualTo(LOGGER);
        assertThat(line.getResource()).isNotNull();
        assertThat(line.getTotalAttributeCount()).isEqualTo(line.getAttributes().size());
    }

    /** The text is not cut because a value beside it is. */
    @Test
    void aLineWithALongValue_KeepsItsTextAsItWas() {
        Value<?> text = Value.of("Order read");
        aLine().setBody(text).setAttribute(ValueCutter.EXCEPTION_STACKTRACE, "s".repeat(40_000)).emit();

        assertThat(theLineSent().getBodyValue()).isEqualTo(text);
        assertThat(theLineSent().getAttributes().get(ValueCutter.EXCEPTION_STACKTRACE)).hasSize(32_768).endsWith("s[cut]");
    }

    @Test
    void aLineWithNoText_IsSentWithNone_WhenAValueBesideItIsCut() {
        loggerProvider.get(LOGGER).logRecordBuilder().setAttribute(ValueCutter.EXCEPTION_STACKTRACE, "s".repeat(40_000)).emit();

        assertThat(theLineSent().getBodyValue()).isNull();
        assertThat(theLineSent().getBody().asString()).isEmpty();
    }

    /** The agent asks for both as the app stops, so the last lines still go out. */
    @Test
    void lastLines_AreSentToTheNodeCollector_WhenTheAgentAsksForAFlushAndShutsDown() {
        LogRecordExporter otlpExporter = mock(LogRecordExporter.class);
        LogRecordProcessor sendingProcessor = mock(LogRecordProcessor.class);
        when(otlpExporter.flush()).thenReturn(CompletableResultCode.ofSuccess());
        when(sendingProcessor.forceFlush()).thenReturn(CompletableResultCode.ofSuccess());

        assertThat(new ValueCuttingLogRecordExporter(otlpExporter).flush().isSuccess()).isTrue();
        assertThat(new AzureMatchingLogRecordProcessor(sendingProcessor).forceFlush().isSuccess()).isTrue();
        new AzureMatchingLogRecordProcessor(sendingProcessor).shutdown();

        verify(otlpExporter).flush();
        verify(sendingProcessor).forceFlush();
        verify(sendingProcessor).shutdown();
    }

    /** The extension puts both around what the agent sets up: the processor that sends in the background, and its OTLP exporter. */
    @Test
    @SuppressWarnings("unchecked")
    void theAgentExtension_NamesAndCutsTheLines_WhenTheAgentStarts() {
        AutoConfigurationCustomizer agentStart =
                mock(AutoConfigurationCustomizer.class, withSettings().defaultAnswer(Answers.RETURNS_SELF));
        ArgumentCaptor<BiFunction<LogRecordProcessor, ConfigProperties, LogRecordProcessor>> processor = ArgumentCaptor.forClass(BiFunction.class);
        ArgumentCaptor<BiFunction<LogRecordExporter, ConfigProperties, LogRecordExporter>> exporter = ArgumentCaptor.forClass(BiFunction.class);

        new NodeCollectorLinesCustomizerProvider().customize(agentStart);

        verify(agentStart).addLogRecordProcessorCustomizer(processor.capture());
        verify(agentStart).addLogRecordExporterCustomizer(exporter.capture());
        ConfigProperties settings = mock(ConfigProperties.class);
        assertThat(processor.getValue().apply(mock(LogRecordProcessor.class), settings)).isInstanceOf(AzureMatchingLogRecordProcessor.class);
        assertThat(exporter.getValue().apply(sent, settings)).isInstanceOf(ValueCuttingLogRecordExporter.class);
    }

    /** A line as the agent makes it of one the app writes. */
    private LogRecordBuilder aLine() {
        return loggerProvider.get(LOGGER).logRecordBuilder().setSeverity(Severity.INFO).setBody("Order read").setContext(Context.root());
    }

    private LogRecordData theLineSent() {
        assertThat(sent.getFinishedLogRecordItems()).hasSize(1);
        return sent.getFinishedLogRecordItems().get(0);
    }
}
