package com.pellerex.api.telemetry;

import com.pellerex.api.health.HealthAddresses;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.List;

/**
 * Decides, as each span starts, whether the OpenTelemetry agent keeps it: every span is kept, as
 * CommonLayer keeps every trace (the owner's choice of 6 Nov 2026), except a call Kubernetes makes
 * to one of the three health addresses ({@link HealthAddresses}) and anything inside such a call.
 * The Application Insights agent leaves the same calls out with its sampling overrides
 * (applicationinsights.json), so an app keeps the same calls whichever agent it runs with.
 *
 * <p>A caller's own choice not to keep its trace does not count: a call that comes in from another
 * service is kept either way.
 */
final class HealthCallsLeftOutSampler implements Sampler {

    /** The path of the address a call came in on, OpenTelemetry's own name for it. */
    static final AttributeKey<String> URL_PATH = AttributeKey.stringKey("url.path");

    @Override
    public SamplingResult shouldSample(
            Context parentContext,
            String traceId,
            String name,
            SpanKind spanKind,
            Attributes attributes,
            List<LinkData> parentLinks) {
        if (spanKind == SpanKind.SERVER && HealthAddresses.CALLED_BY_KUBERNETES.contains(attributes.get(URL_PATH))) {
            return SamplingResult.drop();
        }
        // A span this app started inside a call it left out is left out too, so no part of it is sent alone
        SpanContext parent = Span.fromContext(parentContext).getSpanContext();
        if (parent.isValid() && !parent.isRemote() && !parent.isSampled()) {
            return SamplingResult.drop();
        }
        return SamplingResult.recordAndSample();
    }

    @Override
    public String getDescription() {
        return "HealthCallsLeftOutSampler";
    }
}
