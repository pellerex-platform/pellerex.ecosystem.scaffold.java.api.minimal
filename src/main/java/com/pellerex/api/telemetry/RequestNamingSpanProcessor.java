package com.pellerex.api.telemetry;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;

/**
 * Writes the name of the request being served ({@link RequestOperation}) on every call the app makes
 * meanwhile, over HTTP and to its database, as the call starts. The request's own span gets it when
 * it is sent ({@link RequestNamingSpanExporter}), since its route is known only at its end.
 */
final class RequestNamingSpanProcessor implements SpanProcessor {

    @Override
    public void onStart(Context parentContext, ReadWriteSpan span) {
        if (span.getKind() != SpanKind.CLIENT) {
            return;
        }

        String operation = RequestOperation.whileServed(parentContext);
        if (operation != null) {
            span.setAttribute(RequestOperation.REQUEST_OPERATION, operation);
        }
    }

    @Override
    public boolean isStartRequired() {
        return true;
    }

    @Override
    public void onEnd(ReadableSpan span) {
        // Never called: isEndRequired says so
    }

    @Override
    public boolean isEndRequired() {
        return false;
    }
}
