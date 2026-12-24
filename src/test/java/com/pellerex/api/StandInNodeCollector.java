package com.pellerex.api;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceResponse;
import io.opentelemetry.proto.collector.logs.v1.LogsServiceGrpc;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceResponse;
import io.opentelemetry.proto.collector.metrics.v1.MetricsServiceGrpc;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.trace.v1.Span;
import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A stand-in for the shard's node collector, for the tests that start the app with the OpenTelemetry
 * agent: an OTLP receiver over gRPC alone, as the AWS node collector is (it has no HTTP receiver).
 * It keeps every span and every log line it is sent, counts the figures, which the real one does not
 * take, and refuses a call larger than 4 MB whole, as the real one does, and one with a text that is
 * not valid UTF-8, which the generated OTLP messages check as they are read.
 */
final class StandInNodeCollector implements AutoCloseable {

    /** The largest call the real node collector takes (measured on 25 Dec 2026, plan step 1534). */
    private static final int LARGEST_CALL_BYTES = 4 * 1024 * 1024;

    /** What it answers when told to refuse lines. */
    static final String REASON_FOR_REFUSING = "the stand-in collector refuses these lines";

    /** One span as the collector got it, with the attributes of the resource (the app) that sent it. */
    record ReceivedSpan(Map<String, String> resource, Span span) {

        String attribute(String key) {
            return textOf(span.getAttributesList()).get(key);
        }

        /** An attribute of the exception the call ended in, which is an event of the span, or null when it ended in none. */
        String attributeOfItsException(String key) {
            return span.getEventsCount() == 0 ? null : textOf(span.getEvents(0).getAttributesList()).get(key);
        }

        String traceId() {
            return HexFormat.of().formatHex(span.getTraceId().toByteArray());
        }

        String spanId() {
            return HexFormat.of().formatHex(span.getSpanId().toByteArray());
        }

        String parentSpanId() {
            return HexFormat.of().formatHex(span.getParentSpanId().toByteArray());
        }
    }

    /** One log line as the collector got it: which call brought it, and the attributes of the resource (the app) that sent it. */
    record ReceivedLine(int call, Map<String, String> resource, LogRecord line) {

        String text() {
            return line.getBody().getStringValue();
        }

        Map<String, String> attributes() {
            return textOf(line.getAttributesList());
        }

        String attribute(String key) {
            return attributes().get(key);
        }

        String traceId() {
            return HexFormat.of().formatHex(line.getTraceId().toByteArray());
        }

        String spanId() {
            return HexFormat.of().formatHex(line.getSpanId().toByteArray());
        }
    }

    private final List<ReceivedSpan> spans = new CopyOnWriteArrayList<>();
    private final List<ReceivedLine> lines = new CopyOnWriteArrayList<>();
    private final AtomicInteger callsWithLines = new AtomicInteger();
    private final AtomicInteger mostRecordsInOneCall = new AtomicInteger();
    private final AtomicInteger figureBatches = new AtomicInteger();
    private volatile boolean refusingLines;
    private final Server server;

    private StandInNodeCollector() throws IOException {
        this.server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create())
                .maxInboundMessageSize(LARGEST_CALL_BYTES)
                .addService(new TraceServiceGrpc.TraceServiceImplBase() {
                    @Override
                    public void export(ExportTraceServiceRequest request, StreamObserver<ExportTraceServiceResponse> reply) {
                        keep(request);
                        reply.onNext(ExportTraceServiceResponse.getDefaultInstance());
                        reply.onCompleted();
                    }
                })
                .addService(new LogsServiceGrpc.LogsServiceImplBase() {
                    @Override
                    public void export(ExportLogsServiceRequest request, StreamObserver<ExportLogsServiceResponse> reply) {
                        if (refusingLines) {
                            reply.onError(Status.INVALID_ARGUMENT.withDescription(REASON_FOR_REFUSING).asRuntimeException());
                            return;
                        }
                        keep(request);
                        reply.onNext(ExportLogsServiceResponse.getDefaultInstance());
                        reply.onCompleted();
                    }
                })
                .addService(new MetricsServiceGrpc.MetricsServiceImplBase() {
                    @Override
                    public void export(ExportMetricsServiceRequest request, StreamObserver<ExportMetricsServiceResponse> reply) {
                        figureBatches.incrementAndGet();
                        reply.onNext(ExportMetricsServiceResponse.getDefaultInstance());
                        reply.onCompleted();
                    }
                })
                .build()
                .start();
    }

    static StandInNodeCollector start() throws IOException {
        return new StandInNodeCollector();
    }

    /** The address the app sends to, in the form a shard's values give it. */
    String address() {
        return "http://127.0.0.1:" + server.getPort();
    }

    List<ReceivedSpan> spansReceived() {
        return List.copyOf(spans);
    }

    List<ReceivedLine> linesReceived() {
        return List.copyOf(lines);
    }

    /** The most spans or lines any one call brought. */
    int mostRecordsInOneCall() {
        return mostRecordsInOneCall.get();
    }

    /** Has every call with log lines refused, as the real one refuses an app it does not know, until told otherwise. */
    void refuseLines(boolean refuse) {
        refusingLines = refuse;
    }

    int figureBatchesReceived() {
        return figureBatches.get();
    }

    /** The first span received that matches, waiting for it up to the given time. */
    Optional<ReceivedSpan> awaitSpan(Predicate<ReceivedSpan> wanted, Duration timeLimit) throws InterruptedException {
        return awaitMatches(spans, wanted, 1, timeLimit).stream().findFirst();
    }

    /** The spans received that match, once there are as many as wanted or the given time is up. */
    List<ReceivedSpan> awaitSpans(Predicate<ReceivedSpan> wanted, int howMany, Duration timeLimit) throws InterruptedException {
        return awaitMatches(spans, wanted, howMany, timeLimit);
    }

    /** The lines received that match, once there are as many as wanted or the given time is up. */
    List<ReceivedLine> awaitLines(Predicate<ReceivedLine> wanted, int howMany, Duration timeLimit) throws InterruptedException {
        return awaitMatches(lines, wanted, howMany, timeLimit);
    }

    private static <T> List<T> awaitMatches(List<T> received, Predicate<T> wanted, int howMany, Duration timeLimit)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeLimit.toNanos();
        while (true) {
            List<T> found = received.stream().filter(wanted).toList();
            if (found.size() >= howMany || System.nanoTime() >= deadline) {
                return found;
            }
            Thread.sleep(100);
        }
    }

    @Override
    public void close() throws InterruptedException {
        server.shutdownNow().awaitTermination(10, TimeUnit.SECONDS);
    }

    private void keep(ExportTraceServiceRequest request) {
        request.getResourceSpansList().forEach(resourceSpans -> {
            Map<String, String> resource = textOf(resourceSpans.getResource().getAttributesList());
            resourceSpans.getScopeSpansList().forEach(scopeSpans ->
                    scopeSpans.getSpansList().forEach(span -> spans.add(new ReceivedSpan(resource, span))));
        });
        countRecords(request.getResourceSpansList().stream()
                .flatMap(resourceSpans -> resourceSpans.getScopeSpansList().stream())
                .mapToInt(scopeSpans -> scopeSpans.getSpansCount())
                .sum());
    }

    private void keep(ExportLogsServiceRequest request) {
        int call = callsWithLines.incrementAndGet();
        request.getResourceLogsList().forEach(resourceLogs -> {
            Map<String, String> resource = textOf(resourceLogs.getResource().getAttributesList());
            resourceLogs.getScopeLogsList().forEach(scopeLogs ->
                    scopeLogs.getLogRecordsList().forEach(line -> lines.add(new ReceivedLine(call, resource, line))));
        });
        countRecords(request.getResourceLogsList().stream()
                .flatMap(resourceLogs -> resourceLogs.getScopeLogsList().stream())
                .mapToInt(scopeLogs -> scopeLogs.getLogRecordsCount())
                .sum());
    }

    private void countRecords(int recordsInThisCall) {
        mostRecordsInOneCall.accumulateAndGet(recordsInThisCall, Math::max);
    }

    /** Each attribute's value as text, whatever its kind. */
    private static Map<String, String> textOf(List<KeyValue> attributes) {
        return attributes.stream().collect(Collectors.toMap(KeyValue::getKey, attribute -> textOf(attribute.getValue()), (first, second) -> second));
    }

    private static String textOf(AnyValue value) {
        return switch (value.getValueCase()) {
            case STRING_VALUE -> value.getStringValue();
            case INT_VALUE -> String.valueOf(value.getIntValue());
            case BOOL_VALUE -> String.valueOf(value.getBoolValue());
            case DOUBLE_VALUE -> String.valueOf(value.getDoubleValue());
            default -> value.toString();
        };
    }
}
