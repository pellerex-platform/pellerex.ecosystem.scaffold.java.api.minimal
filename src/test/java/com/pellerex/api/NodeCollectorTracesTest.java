package com.pellerex.api;

import static com.pellerex.outgoingcallapp.AppWithAnOutgoingCall.CALLED_PATH_AND_QUERY;
import static com.pellerex.outgoingcallapp.AppWithAnOutgoingCall.OUTGOING_CALL_PATH;
import static com.pellerex.outgoingcallapp.AppWithAnOutgoingCall.STAND_IN_SERVICE_ADDRESS;
import static org.assertj.core.api.Assertions.assertThat;

import com.pellerex.api.StandInNodeCollector.ReceivedSpan;
import com.pellerex.api.health.HealthAddresses;
import com.pellerex.outgoingcallapp.AppWithAnOutgoingCall;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.trace.v1.Span.SpanKind;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.io.TempDir;

/**
 * An app whose shard names a node collector sends its traces there over gRPC: the span of each call
 * it serves and of each call it makes, under the app's name and its environment, with no query text
 * and without the health calls, and nothing but traces. A node collector that does not answer never
 * slows the app's answers.
 *
 * <p>The app runs as its image runs it, through start-app.sh with the real OpenTelemetry agent, its
 * settings and the app's extension to it ({@link AppStartedAsTheImageStartsIt}); the node collector
 * is stood in for ({@link StandInNodeCollector}).
 */
class NodeCollectorTracesTest {

    /** The longest a span may take to reach the collector: the agent sends what it has every 5 seconds. */
    private static final Duration SPAN_ARRIVAL_LIMIT = Duration.ofSeconds(30);

    @Nested
    @TestInstance(Lifecycle.PER_CLASS)
    class WhenTheNodeCollectorAnswers {

        private StandInNodeCollector collector;
        private HttpServer standInService;
        private AppStartedAsTheImageStartsIt app;
        private ReceivedSpan servedCall;
        private ReceivedSpan callTheAppMade;

        /**
         * Starts the app (which asks its startup address until it answers), calls the two other health
         * addresses, then one route that calls another service, and waits for that route's two spans.
         */
        @BeforeAll
        void startTheAppAndCallItOnce(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            collector = StandInNodeCollector.start();
            standInService = startTheStandInService();
            app = AppStartedAsTheImageStartsIt.start(appFolder, AppWithAnOutgoingCall.class, Map.of(
                    "OTEL_EXPORTER_OTLP_ENDPOINT", collector.address(),
                    "SPRING_PROFILES_ACTIVE", "staging",
                    STAND_IN_SERVICE_ADDRESS, "http://127.0.0.1:" + standInService.getAddress().getPort(),
                    // Only how often figures would go out, so any figure would reach the collector during the test
                    "OTEL_METRIC_EXPORT_INTERVAL", "500"));

            assertThat(app.get("/health/live").statusCode()).isEqualTo(200);
            assertThat(app.get("/health/ready").statusCode()).isEqualTo(200);
            HttpResponse<String> reply = app.get(OUTGOING_CALL_PATH + "?caller=anything");
            assertThat(reply.statusCode()).as("the route's answer, the app having written:%n%s", app.outputSoFar())
                    .isEqualTo(200);
            assertThat(reply.body()).isEqualTo("items");

            servedCall = collector.awaitSpan(span -> span.span().getKind() == SpanKind.SPAN_KIND_SERVER
                            && OUTGOING_CALL_PATH.equals(span.attribute("url.path")), SPAN_ARRIVAL_LIMIT)
                    .orElseThrow(() -> new AssertionError("no span of the served call arrived; the app wrote:\n" + output()));
            callTheAppMade = collector.awaitSpan(span -> span.span().getKind() == SpanKind.SPAN_KIND_CLIENT
                            && span.traceId().equals(servedCall.traceId()), SPAN_ARRIVAL_LIMIT)
                    .orElseThrow(() -> new AssertionError("no span of the call the app made arrived; the app wrote:\n" + output()));
        }

        @AfterAll
        void stopEverything() throws InterruptedException {
            if (app != null) {
                app.close();
            }
            if (standInService != null) {
                standInService.stop(0);
            }
            if (collector != null) {
                collector.close();
            }
        }

        @Test
        void oneCall_SendsTheSpanOfTheCallAndOfTheCallItMade_ToTheNodeCollectorOverGrpc() {
            // The collector stood in for takes gRPC alone, so both arrived over gRPC
            assertThat(callTheAppMade.parentSpanId()).as("the call the app made sits inside the served call")
                    .isEqualTo(servedCall.spanId());
            assertThat(callTheAppMade.attribute("url.full"))
                    .startsWith("http://127.0.0.1:" + standInService.getAddress().getPort() + "/v1/items");
            assertThat(callTheAppMade.attribute("http.response.status_code")).isEqualTo("200");
            assertThat(servedCall.attribute("http.route")).isEqualTo(OUTGOING_CALL_PATH);
        }

        @Test
        void bothSpans_CarryTheAppsNameAndTheEnvironmentItRunsIn() {
            for (ReceivedSpan span : List.of(servedCall, callTheAppMade)) {
                // The app's name as the template has it, before Pellerex fills in each app's own
                assertThat(span.resource()).containsEntry("service.name", "RepoUniqueNormalisedIdentifier");
                assertThat(span.resource()).containsEntry("deployment.environment", "staging");
            }
        }

        @Test
        void neitherSpan_KeepsQueryText_WhenTheCallsHadSome() {
            assertThat(CALLED_PATH_AND_QUERY).contains("?");
            assertThat(servedCall.span().getAttributesList()).noneSatisfy(attribute ->
                    assertThat(attribute.getKey()).isEqualTo("url.query"));
            assertThat(callTheAppMade.attribute("url.full")).doesNotContain("?").doesNotContain("Key=Value");
        }

        /**
         * The health calls were made before the route's, and the agent sends spans in the order they
         * ended, so any span of theirs would have arrived with or before the route's.
         */
        @Test
        void callsToTheThreeHealthAddresses_AreLeftOut() {
            assertThat(collector.spansReceived()).noneSatisfy(span ->
                    assertThat(HealthAddresses.CALLED_BY_KUBERNETES).contains(span.attribute("url.path")));
        }

        /** The real node collector refuses log lines from an app with no log group of its own, and takes no figures. */
        @Test
        void noLogLineAndNoFigure_IsSentToTheNodeCollector() {
            assertThat(collector.logBatchesReceived()).as("batches of log lines").isZero();
            assertThat(collector.figureBatchesReceived()).as("batches of figures").isZero();
        }

        private String output() {
            try {
                return app.outputSoFar();
            } catch (IOException unreadable) {
                return "(the app's output could not be read: " + unreadable.getMessage() + ")";
            }
        }

        /** Another service the route calls: it answers "items" to anything. */
        private HttpServer startTheStandInService() throws IOException {
            HttpServer service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            service.createContext("/", exchange -> {
                byte[] body = "items".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            service.start();
            return service;
        }
    }

    @Nested
    @TestInstance(Lifecycle.PER_CLASS)
    class WhenTheNodeCollectorDoesNotAnswer {

        /** How long the app is called for: past the first send, which waits 10 seconds for an answer before it gives up. */
        private static final Duration CALLING_TIME = Duration.ofSeconds(12);

        /** The slowest answer allowed: the sample route answers in a few milliseconds. */
        private static final Duration SLOWEST_ANSWER = Duration.ofSeconds(1);

        private SilentNodeCollector collector;
        private AppStartedAsTheImageStartsIt app;

        @BeforeAll
        void startTheAppWithASilentNodeCollector(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            collector = new SilentNodeCollector();
            app = AppStartedAsTheImageStartsIt.start(appFolder, AppWithAnOutgoingCall.class, Map.of(
                    "OTEL_EXPORTER_OTLP_ENDPOINT", collector.address(),
                    "SPRING_PROFILES_ACTIVE", "staging",
                    // Only when the agent first sends, so it is already waiting on the collector while the app is called
                    "OTEL_BSP_SCHEDULE_DELAY", "100"));
        }

        @AfterAll
        void stopEverything() throws Exception {
            if (app != null) {
                app.close();
            }
            if (collector != null) {
                collector.close();
            }
        }

        @Test
        void everyCall_IsAnsweredAtOnce_WhileTheNodeCollectorKeepsTheAgentWaiting() throws Exception {
            long callingEnds = System.nanoTime() + CALLING_TIME.toNanos();
            int calls = 0;
            while (System.nanoTime() < callingEnds) {
                long start = System.nanoTime();
                HttpResponse<String> reply = app.get("/v1/hello");
                Duration took = Duration.ofNanos(System.nanoTime() - start);

                assertThat(reply.statusCode()).isEqualTo(200);
                assertThat(took).as("call %d's answer time", calls + 1).isLessThan(SLOWEST_ANSWER);
                calls++;
                Thread.sleep(200);
            }

            assertThat(collector.connectionsTaken()).as("the agent's connections to the collector").isPositive();
            assertThat(calls).isGreaterThan(20);
        }
    }

    /** A node collector that takes the agent's connection and then never answers, as a hung one does. */
    private static final class SilentNodeCollector implements AutoCloseable {

        private final ServerSocket socket = new ServerSocket(0);
        private final List<Socket> connections = new CopyOnWriteArrayList<>();

        SilentNodeCollector() throws IOException {
            Thread.ofVirtual().start(() -> {
                while (!socket.isClosed()) {
                    try {
                        connections.add(socket.accept());
                    } catch (IOException closed) {
                        // The test is over
                    }
                }
            });
        }

        String address() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        int connectionsTaken() {
            return connections.size();
        }

        @Override
        public void close() throws IOException {
            socket.close();
            for (Socket connection : connections) {
                connection.close();
            }
        }
    }
}
