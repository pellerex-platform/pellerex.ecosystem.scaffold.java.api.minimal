package com.pellerex.api.telemetry;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.logs.data.Body;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.resources.Resource;
import java.util.Collection;

/**
 * Sends each line to the node collector with no value longer than the collector's limit allows
 * ({@link ValueCutter}): its text, its exception's stack and every other attribute. It wraps the OTLP
 * exporter itself, and runs in the background as the exporter does, so no request waits for it.
 */
final class ValueCuttingLogRecordExporter implements LogRecordExporter {

    private final LogRecordExporter otlpExporter;

    ValueCuttingLogRecordExporter(LogRecordExporter otlpExporter) {
        this.otlpExporter = otlpExporter;
    }

    @Override
    public CompletableResultCode export(Collection<LogRecordData> lines) {
        return otlpExporter.export(lines.stream().map(ValueCuttingLogRecordExporter::withItsLongValuesCut).toList());
    }

    @Override
    public CompletableResultCode flush() {
        return otlpExporter.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return otlpExporter.shutdown();
    }

    private static LogRecordData withItsLongValuesCut(LogRecordData line) {
        Attributes attributes = ValueCutter.cut(line.getAttributes());
        Value<?> text = line.getBodyValue();
        String wholeText = text == null ? "" : text.asString();
        String keptText = ValueCutter.cut(wholeText, ValueCutter.LONGEST_TEXT);
        if (attributes == line.getAttributes() && keptText.equals(wholeText)) {
            return line;
        }
        return new CutLine(line, keptText.equals(wholeText) ? text : Value.of(keptText), attributes);
    }

    /** A line with its text and attributes replaced: the SDK has a class for this for spans, and none for lines. */
    private record CutLine(LogRecordData line, Value<?> text, Attributes attributes) implements LogRecordData {

        @Override
        public Value<?> getBodyValue() {
            return text;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        /** The SDK's older form of the text, which it still asks every line for. */
        @Override
        @Deprecated
        public Body getBody() {
            return text == null ? Body.empty() : Body.string(text.asString());
        }

        @Override
        public Resource getResource() {
            return line.getResource();
        }

        @Override
        public InstrumentationScopeInfo getInstrumentationScopeInfo() {
            return line.getInstrumentationScopeInfo();
        }

        @Override
        public long getTimestampEpochNanos() {
            return line.getTimestampEpochNanos();
        }

        @Override
        public long getObservedTimestampEpochNanos() {
            return line.getObservedTimestampEpochNanos();
        }

        @Override
        public SpanContext getSpanContext() {
            return line.getSpanContext();
        }

        @Override
        public Severity getSeverity() {
            return line.getSeverity();
        }

        @Override
        public String getSeverityText() {
            return line.getSeverityText();
        }

        @Override
        public int getTotalAttributeCount() {
            return line.getTotalAttributeCount();
        }

        @Override
        public String getEventName() {
            return line.getEventName();
        }
    }
}
