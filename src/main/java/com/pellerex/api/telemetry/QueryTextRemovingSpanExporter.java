package com.pellerex.api.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;

/**
 * Sends each span to the node collector without the part of an address after the question mark
 * (the query text): the gateway adds its own query text to every call it forwards, and a caller can
 * put anything there (plan step 441, decided 29 Nov 2026: no query string in any log). A call the
 * app serves loses its url.query, and a call the app makes keeps its url.full only up to the question
 * mark. The Application Insights agent does the same with its attribute processor
 * (applicationinsights.json), so an app keeps no query text whichever agent it runs with.
 *
 * <p>It wraps the OTLP exporter the OpenTelemetry agent builds ({@link NodeCollectorTracesCustomizerProvider}),
 * so the query text never leaves the app.
 */
final class QueryTextRemovingSpanExporter implements SpanExporter {

    /** The query text of a call the app serves, OpenTelemetry's own name for it. */
    static final AttributeKey<String> URL_QUERY = AttributeKey.stringKey("url.query");

    /** The whole address of a call the app makes, OpenTelemetry's own name for it. */
    static final AttributeKey<String> URL_FULL = AttributeKey.stringKey("url.full");

    private final SpanExporter otlpExporter;

    QueryTextRemovingSpanExporter(SpanExporter otlpExporter) {
        this.otlpExporter = otlpExporter;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return otlpExporter.export(spans.stream().map(QueryTextRemovingSpanExporter::withoutQueryText).toList());
    }

    @Override
    public CompletableResultCode flush() {
        return otlpExporter.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return otlpExporter.shutdown();
    }

    /** The span as it is when it has no query text, else a copy of it without its query text. */
    private static SpanData withoutQueryText(SpanData span) {
        Attributes attributes = span.getAttributes();
        String fullAddress = attributes.get(URL_FULL);
        int queryStart = fullAddress == null ? -1 : fullAddress.indexOf('?');
        if (attributes.get(URL_QUERY) == null && queryStart < 0) {
            return span;
        }

        var kept = attributes.toBuilder().remove(URL_QUERY);
        if (queryStart >= 0) {
            kept.put(URL_FULL, fullAddress.substring(0, queryStart));
        }
        Attributes keptAttributes = kept.build();
        // The count of attributes the span was given, less the one taken out, so no reader takes it as dropped
        int totalAttributeCount = span.getTotalAttributeCount() - (attributes.size() - keptAttributes.size());
        return new DelegatingSpanData(span) {
            @Override
            public Attributes getAttributes() {
                return keptAttributes;
            }

            @Override
            public int getTotalAttributeCount() {
                return totalAttributeCount;
            }
        };
    }
}
