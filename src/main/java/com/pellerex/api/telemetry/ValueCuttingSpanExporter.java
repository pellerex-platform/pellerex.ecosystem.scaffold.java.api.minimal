package com.pellerex.api.telemetry;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;
import java.util.List;

/**
 * Sends each span to the node collector with no value longer than the collector's limit allows
 * ({@link ValueCutter}): its attributes, those of its events (an exception on a span is an event, with
 * its message and stack) and the text of its status. It wraps the OTLP exporter itself, so nothing is
 * added to a span after its values are cut.
 */
final class ValueCuttingSpanExporter implements SpanExporter {

    private final SpanExporter otlpExporter;

    ValueCuttingSpanExporter(SpanExporter otlpExporter) {
        this.otlpExporter = otlpExporter;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return otlpExporter.export(spans.stream().map(ValueCuttingSpanExporter::withItsLongValuesCut).toList());
    }

    @Override
    public CompletableResultCode flush() {
        return otlpExporter.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return otlpExporter.shutdown();
    }

    private static SpanData withItsLongValuesCut(SpanData span) {
        Attributes attributes = ValueCutter.cut(span.getAttributes());
        List<EventData> events = span.getEvents().stream().map(ValueCuttingSpanExporter::withItsLongValuesCut).toList();
        StatusData status = StatusData.create(
                span.getStatus().getStatusCode(),
                ValueCutter.cut(span.getStatus().getDescription(), ValueCutter.LONGEST_OTHER_VALUE));
        return new DelegatingSpanData(span) {
            @Override
            public Attributes getAttributes() {
                return attributes;
            }

            @Override
            public List<EventData> getEvents() {
                return events;
            }

            @Override
            public StatusData getStatus() {
                return status;
            }
        };
    }

    private static EventData withItsLongValuesCut(EventData event) {
        return EventData.create(
                event.getEpochNanos(), event.getName(), ValueCutter.cut(event.getAttributes()), event.getTotalAttributeCount());
    }
}
