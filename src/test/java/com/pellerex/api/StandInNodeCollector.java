package com.pellerex.api;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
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
 * It keeps every span it is sent, and counts the log lines and figures it is sent, which the real one
 * refuses or does not take.
 */
final class StandInNodeCollector implements AutoCloseable {

    /** One span as the collector got it, with the attributes of the resource (the app) that sent it. */
    record ReceivedSpan(Map<String, String> resource, Span span) {

        String attribute(String key) {
            return textOf(span.getAttributesList()).get(key);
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

    private final List<ReceivedSpan> spans = new CopyOnWriteArrayList<>();
    private final AtomicInteger logBatches = new AtomicInteger();
    private final AtomicInteger figureBatches = new AtomicInteger();
    private final Server server;

    private StandInNodeCollector() throws IOException {
        this.server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create())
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
                        logBatches.incrementAndGet();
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

    int logBatchesReceived() {
        return logBatches.get();
    }

    int figureBatchesReceived() {
        return figureBatches.get();
    }

    /** The first span received that matches, waiting for it up to the given time. */
    Optional<ReceivedSpan> awaitSpan(Predicate<ReceivedSpan> wanted, Duration timeLimit) throws InterruptedException {
        long deadline = System.nanoTime() + timeLimit.toNanos();
        do {
            Optional<ReceivedSpan> found = spans.stream().filter(wanted).findFirst();
            if (found.isPresent()) {
                return found;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return Optional.empty();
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
