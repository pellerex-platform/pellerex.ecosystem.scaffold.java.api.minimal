package com.pellerex.api.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;

/**
 * Sends each span of a call the app served with the call's name ({@link RequestOperation}), made of
 * the method and the route the agent writes on the span. The agent writes the route as the span ends,
 * when no span processor can add to it any more, so the name goes on here. The span's own name stays
 * as it is. The calls the app makes get theirs from {@link RequestNamingSpanProcessor}.
 */
final class RequestNamingSpanExporter implements SpanExporter {

    /** The method of a call, OpenTelemetry's own name for it. */
    static final AttributeKey<String> HTTP_REQUEST_METHOD = AttributeKey.stringKey("http.request.method");

    /** The route a call the app served matched, OpenTelemetry's own name for it. */
    static final AttributeKey<String> HTTP_ROUTE = AttributeKey.stringKey("http.route");

    /** What the agent writes as the method of a call whose method HTTP does not know, which is the caller's own text. */
    private static final String UNKNOWN_METHOD = "_OTHER";

    /** What the agent calls that method while the request is served, and so what the request's lines carry. */
    private static final String UNKNOWN_METHOD_WHILE_SERVED = "HTTP";

    private final SpanExporter nextExporter;

    RequestNamingSpanExporter(SpanExporter nextExporter) {
        this.nextExporter = nextExporter;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        return nextExporter.export(spans.stream().map(RequestNamingSpanExporter::withItsRequestsName).toList());
    }

    @Override
    public CompletableResultCode flush() {
        return nextExporter.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return nextExporter.shutdown();
    }

    /** The span as it is when it is no call the app served over HTTP, else a copy of it with the call's name. */
    private static SpanData withItsRequestsName(SpanData span) {
        String method = span.getAttributes().get(HTTP_REQUEST_METHOD);
        if (span.getKind() != SpanKind.SERVER || method == null) {
            return span;
        }

        String operation = RequestOperation.onceAnswered(
                method.equals(UNKNOWN_METHOD) ? UNKNOWN_METHOD_WHILE_SERVED : method, span.getAttributes().get(HTTP_ROUTE));
        Attributes named = span.getAttributes().toBuilder().put(RequestOperation.REQUEST_OPERATION, operation).build();
        return new DelegatingSpanData(span) {
            @Override
            public Attributes getAttributes() {
                return named;
            }

            @Override
            public int getTotalAttributeCount() {
                return span.getTotalAttributeCount() + 1;
            }
        };
    }
}
