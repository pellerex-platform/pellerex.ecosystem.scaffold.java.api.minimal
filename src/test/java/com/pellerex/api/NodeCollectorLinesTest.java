package com.pellerex.api;

import static com.pellerex.loglinesapp.AppWithLinesAndCalls.BROKEN_TEXT;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.BROKEN_VALUE_NAME;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.BURST;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_AFTER_THE_ANSWER;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_AFTER_THE_BROKEN_ONE;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_AS_THE_APP_STARTS;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_BEFORE_THE_BROKEN_ONE;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_BEFORE_THE_ROUTE_IS_KNOWN;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_BELOW_THE_LOWEST_LEVEL;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_OF_A_CAUGHT_ERROR;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_OF_THE_BURST;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_OF_THE_INVOICE_ROUTE;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.LINE_OF_THE_ORDER_ROUTE;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.MESSAGE_OF_THE_ERRORS;
import static com.pellerex.loglinesapp.AppWithLinesAndCalls.STAND_IN_SERVICE_ADDRESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import com.pellerex.api.StandInNodeCollector.ReceivedLine;
import com.pellerex.api.StandInNodeCollector.ReceivedSpan;
import com.pellerex.api.web.CorrelationIdFilter;
import com.pellerex.loglinesapp.AppWithLinesAndCalls;
import com.pellerex.loglinesapp.LongStack;
import io.opentelemetry.proto.logs.v1.SeverityNumber;
import io.opentelemetry.proto.trace.v1.Span.SpanKind;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.io.TempDir;

/**
 * An app whose shard names a node collector sends its log lines there over gRPC, beside its traces
 * ({@link NodeCollectorTracesTest}): the lines it sends on Azure, with the same names, and on each
 * record of a request the request's name. A burst of long errors arrives whole, and a node collector
 * that refuses or does not answer never slows the app, fills its lines or keeps it from stopping.
 *
 * <p>The app runs as its image runs it ({@link AppStartedAsTheImageStartsIt}); the node collector is
 * stood in for ({@link StandInNodeCollector}).
 */
class NodeCollectorLinesTest {

    /** The longest a line or a span may take to reach the collector, on a machine busy with other work. */
    private static final Duration ARRIVAL_LIMIT = Duration.ofSeconds(30);

    /** The most bytes of a stack as it is sent. */
    private static final int LONGEST_STACK = 32_768;

    private static final String REQUEST_OPERATION = "RequestOperation";

    @Nested
    @TestInstance(Lifecycle.PER_CLASS)
    class WhenTheNodeCollectorAnswers {

        private StandInNodeCollector collector;
        private StandInService standInService;
        private AppStartedAsTheImageStartsIt app;

        @BeforeAll
        void startTheApp(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            collector = StandInNodeCollector.start();
            standInService = StandInService.start();
            app = AppStartedAsTheImageStartsIt.start(appFolder, AppWithLinesAndCalls.class, Map.of(
                    "OTEL_EXPORTER_OTLP_ENDPOINT", collector.address(),
                    "SPRING_PROFILES_ACTIVE", "staging",
                    STAND_IN_SERVICE_ADDRESS, standInService.address(),
                    // The app itself writes lines below the lowest level sent, so their absence says something
                    "LOG_LEVEL", "DEBUG",
                    // Only how often spans go out, so no test waits the agent's own 5 seconds for one
                    "OTEL_BSP_SCHEDULE_DELAY", "500"));
        }

        @AfterAll
        void stopEverything() throws InterruptedException {
            if (app != null) {
                app.close();
            }
            if (standInService != null) {
                standInService.close();
            }
            if (collector != null) {
                collector.close();
            }
        }

        @Test
        void aLineWrittenInARequest_ArrivesOnceWithItsTextItsLevelItsRequestAndItsApp() throws Exception {
            HttpResponse<String> reply = app.get("/v1/orders/41");
            String correlationId = correlationIdOf(reply);
            ReceivedSpan request = spanOfTheRequest("/v1/orders/41");
            awaitTheRequestLine("/v1/orders/41");

            // The request's closing line is written after it, so a second copy would have arrived by now
            List<ReceivedLine> lines = linesOf(request).stream().filter(line -> line.text().equals(LINE_OF_THE_ORDER_ROUTE)).toList();
            assertThat(lines).singleElement().satisfies(line -> {
                assertThat(line.line().getSeverityNumber()).isEqualTo(SeverityNumber.SEVERITY_NUMBER_INFO);
                assertThat(line.line().getSeverityText()).isEqualTo("INFO");
                assertThat(line.spanId()).isEqualTo(request.spanId());
                // The app's name as the template has it, before Pellerex fills in each app's own
                assertThat(line.resource()).containsEntry("service.name", "RepoUniqueNormalisedIdentifier");
                assertThat(line.resource()).containsEntry("deployment.environment", "staging");
                assertThat(line.attribute(CorrelationIdFilter.CORRELATION_ID_MDC_KEY)).isEqualTo(correlationId);
                assertThat(line.attribute(REQUEST_OPERATION)).isEqualTo("GET /v1/orders/{id}");
                assertThat(line.attribute("LoggerName")).isEqualTo(AppWithLinesAndCalls.class.getName());
            });
        }

        /** The names the App Insights agent sends for the same line, and the request's. */
        @Test
        void theRequestLine_CarriesEveryNameItCarriesOnAzureAndTheRequestsName() throws Exception {
            app.get("/v1/hello");

            assertThat(awaitTheRequestLine("/v1/hello").attributes()).containsOnlyKeys(
                    "RequestMethod", "RequestPath", "StatusCode", "Elapsed", "CorrelationId", "Environment", "UserAgent",
                    "ClientIPAddress", "ClientPort", "Port", "MachineName", "LoggerName", "ThreadName", "SourceType", REQUEST_OPERATION)
                    .containsEntry("RequestMethod", "GET")
                    .containsEntry("StatusCode", "200")
                    .containsEntry("Environment", "staging")
                    .containsEntry("SourceType", "Logger")
                    .containsEntry(REQUEST_OPERATION, "GET /v1/hello");
        }

        @Test
        void theRequestAndTheCallsItMakes_CarryTheRouteAndNotTheId_WhenTheAddressHasOne() throws Exception {
            app.get("/v1/orders/42");
            ReceivedSpan request = spanOfTheRequest("/v1/orders/42");

            List<ReceivedSpan> callsItMade = collector.awaitSpans(span -> span.span().getKind() == SpanKind.SPAN_KIND_CLIENT
                    && span.traceId().equals(request.traceId()), 2, ARRIVAL_LIMIT);
            assertThat(callsItMade).as("the call to another service and the query").hasSize(2)
                    .anySatisfy(call -> assertThat(call.attribute("url.full")).startsWith(standInService.address()))
                    .anySatisfy(call -> assertThat(call.attribute("db.system")).isEqualTo("mssql"))
                    .allSatisfy(call -> assertThat(call.attribute(REQUEST_OPERATION)).isEqualTo("GET /v1/orders/{id}"));
            assertThat(request.attribute(REQUEST_OPERATION)).isEqualTo("GET /v1/orders/{id}");
            assertThat(awaitTheRequestLine("/v1/orders/42").attribute(REQUEST_OPERATION)).isEqualTo("GET /v1/orders/{id}");
        }

        @Test
        void theRequestsName_LeavesOutThePatternItsIdMustMatch() throws Exception {
            app.get("/v1/invoices/123");

            assertThat(awaitLine(LINE_OF_THE_INVOICE_ROUTE).attribute(REQUEST_OPERATION)).isEqualTo("GET /v1/invoices/{number}");
            assertThat(spanOfTheRequest("/v1/invoices/123").attribute(REQUEST_OPERATION)).isEqualTo("GET /v1/invoices/{number}");
        }

        @Test
        void aCallThatMatchesNoRoute_CarriesItsMethodAlone_WhenTheAddressDoesNotExist() throws Exception {
            assertThat(app.get("/v1/no-such-address").statusCode()).isEqualTo(404);

            assertThat(awaitTheRequestLine("/v1/no-such-address").attribute(REQUEST_OPERATION)).isEqualTo("GET");
            assertThat(spanOfTheRequest("/v1/no-such-address").attribute(REQUEST_OPERATION)).isEqualTo("GET");
        }

        @Test
        void aCallThatMatchesNoRoute_CarriesItsMethodAlone_WhenTheAddressDoesNotTakeTheMethod() throws Exception {
            assertThat(app.call("DELETE", "/v1/invoices/405").statusCode()).isEqualTo(405);

            assertThat(awaitTheRequestLine("/v1/invoices/405").attribute(REQUEST_OPERATION)).isEqualTo("DELETE");
            assertThat(spanOfTheRequest("/v1/invoices/405").attribute(REQUEST_OPERATION)).isEqualTo("DELETE");
        }

        /** A made-up method is the caller's own text, so neither record keeps it: the agent calls it HTTP. */
        @Test
        void aCallWithAMadeUpMethod_CarriesTheSameNameOnItsLineAndItsSpan() throws Exception {
            app.call("BREW", "/v1/invoices/418");

            assertThat(awaitTheRequestLine("/v1/invoices/418").attribute(REQUEST_OPERATION)).isEqualTo("HTTP");
            assertThat(spanOfTheRequest("/v1/invoices/418").attribute(REQUEST_OPERATION)).isEqualTo("HTTP");
        }

        /** A health call's outgoing call is left out with it, as on Azure (NodeCollectorTraceRulesTest). */
        @Test
        void aLineWrittenInAHealthCall_CarriesTheHealthAddress_AndTheCallHasNoSpan() throws Exception {
            assertThat(app.get("/health/live").statusCode()).isEqualTo(200);

            List<ReceivedLine> lines = collector.awaitLines(line -> "GET /health/live".equals(line.attribute(REQUEST_OPERATION)), 1, ARRIVAL_LIMIT);
            assertThat(lines).singleElement().satisfies(line -> {
                assertThat(line.text()).isEqualTo(LINE_AFTER_THE_ANSWER);
                assertThat(line.traceId()).isNotEmpty();
            });
            // Spans are sent in the order they ended, so one of the health call's would have come before this call's
            app.get("/v1/hello?after-the-health-call");
            app.get("/v1/orders/43");
            spanOfTheRequest("/v1/orders/43");
            assertThat(collector.spansReceived()).noneSatisfy(span ->
                    assertThat(span.traceId()).isEqualTo(lines.get(0).traceId()));
        }

        @Test
        void aLineWrittenOutsideARequest_ArrivesWithoutARequestsName() throws Exception {
            assertThat(awaitLine(LINE_AS_THE_APP_STARTS).attributes()).doesNotContainKey(REQUEST_OPERATION);
        }

        @Test
        void aLineWrittenBeforeTheRouteIsKnown_ArrivesWithoutARequestsName() throws Exception {
            app.get("/v1/orders/44");
            ReceivedSpan request = spanOfTheRequest("/v1/orders/44");
            awaitTheRequestLine("/v1/orders/44");

            assertThat(linesOf(request)).filteredOn(line -> line.text().equals(LINE_BEFORE_THE_ROUTE_IS_KNOWN)).singleElement()
                    .satisfies(line -> assertThat(line.attributes()).doesNotContainKey(REQUEST_OPERATION));
        }

        @Test
        void aLineBelowTheLowestLevel_DoesNotArrive_ThoughTheConsoleHasIt() throws Exception {
            app.get("/v1/orders/45");
            // The debug line was written before this one of the same request
            awaitTheRequestLine("/v1/orders/45");

            assertThat(app.outputSoFar()).contains(LINE_BELOW_THE_LOWEST_LEVEL);
            assertThat(collector.linesReceived()).allSatisfy(line ->
                    assertThat(line.line().getSeverityNumberValue()).isGreaterThanOrEqualTo(SeverityNumber.SEVERITY_NUMBER_INFO_VALUE));
        }

        @Test
        void aCaughtError_ArrivesWithItsTypeItsMessageAndItsStackCutToItsLimit() throws Exception {
            app.get("/v1/caught-error");

            ReceivedLine line = awaitLine(LINE_OF_A_CAUGHT_ERROR);
            assertThat(line.line().getSeverityNumber()).isEqualTo(SeverityNumber.SEVERITY_NUMBER_ERROR);
            assertThat(line.attribute("exception.type")).isEqualTo(IllegalStateException.class.getName());
            assertThat(line.attribute("exception.message")).isEqualTo(MESSAGE_OF_THE_ERRORS);
            assertThatIsALongStackCut(line.attribute("exception.stacktrace"));
        }

        /** The names are for the node collector alone: what the app writes itself is what it was. */
        @Test
        void theConsole_CarriesNoneOfTheNewNames() throws Exception {
            app.get("/v1/orders/46");
            awaitTheRequestLine("/v1/orders/46");

            assertThat(app.outputSoFar()).contains(LINE_OF_THE_ORDER_ROUTE).doesNotContain(REQUEST_OPERATION, "LoggerName");
        }

        @Test
        void everyError_Arrives_WhenABurstOfThemHasLongStacks() throws Exception {
            assertThat(app.get("/v1/burst-of-errors").statusCode()).isEqualTo(200);

            assertThat(collector.awaitLines(line -> line.text().equals(LINE_OF_THE_BURST), BURST, ARRIVAL_LIMIT)).hasSize(BURST)
                    .allSatisfy(line -> assertThatIsALongStackCut(line.attribute("exception.stacktrace")));
            assertThat(collector.mostRecordsInOneCall()).isLessThanOrEqualTo(50);
        }

        @Test
        void everySpan_Arrives_WhenABurstOfThemHasExceptionsWithLongStacks() throws Exception {
            assertThat(app.get("/v1/burst-of-failing-queries").body()).isEqualTo(String.valueOf(BURST));

            assertThat(collector.awaitSpans(span -> span.span().getKind() == SpanKind.SPAN_KIND_CLIENT
                    && "GET /v1/burst-of-failing-queries".equals(span.attribute(REQUEST_OPERATION)), BURST, ARRIVAL_LIMIT)).hasSize(BURST)
                    .allSatisfy(span -> assertThatIsALongStackCut(span.attributeOfItsException("exception.stacktrace")));
            assertThat(collector.mostRecordsInOneCall()).isLessThanOrEqualTo(50);
        }

        /** Else a refused send would write a line, whose send is refused, which writes a line. */
        @Test
        void theAgentsOwnMessageOfARefusedSend_IsNeverSentAsALineOfTheApp() throws Exception {
            collector.refuseLines(true);
            try {
                app.get("/v1/orders/47");
                awaitTheOutputOf(app, StandInNodeCollector.REASON_FOR_REFUSING);
            } finally {
                collector.refuseLines(false);
            }
            app.get("/v1/orders/48");
            awaitTheRequestLine("/v1/orders/48");

            assertThat(collector.linesReceived()).noneSatisfy(line ->
                    assertThat(line.attribute("LoggerName")).startsWith("io.opentelemetry"));
            assertThat(collector.linesReceived()).noneSatisfy(line ->
                    assertThat(line.text()).contains(StandInNodeCollector.REASON_FOR_REFUSING));
        }

        /**
         * One bad character from outside must not cost the records sent beside it. The agent writes half of
         * a character pair as a question mark, and the stand-in takes no text that is not UTF-8. An address
         * with a broken character never reaches the app: the web server refuses it (400), so it has a span
         * and no line.
         */
        @Test
        void everyLineAndSpan_Arrives_WhenOneOfThemHoldsABrokenCharacter() throws Exception {
            assertThat(app.get("/v1/%ff").statusCode()).isEqualTo(400);
            app.get("/v1/broken-character");

            ReceivedLine broken = awaitLine(BROKEN_TEXT.replace('\ud800', '?'));
            assertThat(broken.attribute(BROKEN_VALUE_NAME)).isEqualTo(BROKEN_TEXT.replace('\ud800', '?'));
            assertThat(List.of(awaitLine(LINE_BEFORE_THE_BROKEN_ONE), awaitLine(LINE_AFTER_THE_BROKEN_ONE)))
                    .allSatisfy(line -> assertThat(line.call()).as("the call it was sent in").isEqualTo(broken.call()));
            assertThat(collector.awaitSpans(span -> "GET /v1/broken-character".equals(span.attribute(REQUEST_OPERATION)), 2, ARRIVAL_LIMIT))
                    .as("the request's span and its query's").hasSize(2)
                    .anySatisfy(span -> assertThat(span.attributeOfItsException("exception.message")).isEqualTo(BROKEN_TEXT.replace('\ud800', '?')));
            assertThat(spanOfTheRequest("/v1/%ff").attribute(REQUEST_OPERATION)).isEqualTo("GET");
        }

        private ReceivedLine awaitLine(String text) throws Exception {
            return collector.awaitLines(line -> line.text().equals(text), 1, ARRIVAL_LIMIT).stream().findFirst()
                    .orElseThrow(() -> new AssertionError("no line \"" + text + "\" arrived" + whatTheAgentSaid()));
        }

        /** The line the app writes once a request is answered, the last but one it writes of the request. */
        private ReceivedLine awaitTheRequestLine(String path) throws Exception {
            return collector.awaitLines(line -> path.equals(line.attribute("RequestPath")), 1, ARRIVAL_LIMIT).stream().findFirst()
                    .orElseThrow(() -> new AssertionError("no request line of " + path + " arrived" + whatTheAgentSaid()));
        }

        private ReceivedSpan spanOfTheRequest(String path) throws Exception {
            return collector.awaitSpan(span -> span.span().getKind() == SpanKind.SPAN_KIND_SERVER
                            && path.equals(span.attribute("url.path")), ARRIVAL_LIMIT)
                    .orElseThrow(() -> new AssertionError("no span of the call to " + path + " arrived" + whatTheAgentSaid()));
        }

        private String whatTheAgentSaid() {
            try {
                return "; the agent wrote:\n" + app.agentsOwnMessages();
            } catch (IOException unreadable) {
                return "; the app's output could not be read: " + unreadable.getMessage();
            }
        }

        private List<ReceivedLine> linesOf(ReceivedSpan request) {
            return collector.linesReceived().stream().filter(line -> line.traceId().equals(request.traceId())).toList();
        }
    }

    /**
     * What the app still holds when it is told to stop goes out before it ends. The call is over by
     * then; {@link WhenACallIsStillOpenAsTheAppIsToldToStop} has the calls that are not.
     */
    @Nested
    class WhenTheAppStopsRightAfterACall {

        @Test
        void theCallsLineAndSpan_StillArrive(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            try (StandInNodeCollector collector = StandInNodeCollector.start()) {
                try (AppStartedAsTheImageStartsIt app = AppStartedAsTheImageStartsIt.start(appFolder, AppWithLinesAndCalls.class, Map.of(
                        "OTEL_EXPORTER_OTLP_ENDPOINT", collector.address(),
                        // So long that only the stop itself can send anything
                        "OTEL_BSP_SCHEDULE_DELAY", "600000",
                        "OTEL_BLRP_SCHEDULE_DELAY", "600000"))) {
                    assertThat(app.getAndWaitUntilTheCallIsOver("/v1/hello")).startsWith("HTTP/1.1 200");
                }

                assertThat(collector.linesReceived()).anySatisfy(line -> assertThat(line.attribute("RequestPath")).isEqualTo("/v1/hello"));
                assertThat(collector.spansReceived()).anySatisfy(span -> assertThat(span.attribute("url.path")).isEqualTo("/v1/hello"));
            }
        }
    }

    /** The app finishes a call it is still serving when it is told to stop, and its records go out too. */
    @Nested
    class WhenACallIsStillOpenAsTheAppIsToldToStop {

        /** What Spring Boot writes as the web server begins to finish the calls it holds. */
        private static final String WEB_SERVER_IS_STOPPING = "Commencing graceful shutdown";

        /**
         * How long the call stays open after that. An agent that does not wait for the call sends what
         * it holds and closes within this time, and the test goes on as soon as it does. Nothing tells
         * from outside that an agent is waiting, so only then is the whole time used.
         */
        private static final Duration CALL_STAYS_OPEN = Duration.ofSeconds(2);

        /**
         * The longest the app may take to stop: 20 seconds for its open calls, then one send of what it
         * holds, with room for a machine busy with other work.
         */
        private static final Duration LONGEST_STOP = Duration.ofSeconds(30);

        /** The same with a collector that never answers: the agent gives its last sends 10 seconds, all together. */
        private static final Duration LONGEST_STOP_WITHOUT_A_COLLECTOR = Duration.ofSeconds(40);

        @Test
        void theCallsLastLineAndSpan_StillArrive(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            try (StandInNodeCollector collector = StandInNodeCollector.start(); StandInService standInService = StandInService.start()) {
                HttpResponse<String> reply;
                try (AppStartedAsTheImageStartsIt app = startSendingOnlyAsItStops(appFolder, collector.address(), standInService)) {
                    app.getAndWaitUntilTheCallIsOver("/v1/hello");
                    CompletableFuture<HttpResponse<String>> openCall = openACall(app, standInService);

                    app.tellToStop();
                    awaitTheOutputOf(app, WEB_SERVER_IS_STOPPING);
                    collector.awaitSpan(span -> "/v1/hello".equals(span.attribute("url.path")), CALL_STAYS_OPEN);
                    standInService.answer();
                    reply = openCall.get(ARRIVAL_LIMIT.toSeconds(), TimeUnit.SECONDS);
                }

                assertThat(reply.statusCode()).as("the app finishes the call").isEqualTo(200);
                // The route writes its line before the call is held open, so it names the call's trace in any case
                String traceId = collector.linesReceived().stream()
                        .filter(line -> line.text().equals(LINE_OF_THE_ORDER_ROUTE)).findFirst().orElseThrow().traceId();
                assertSoftly(all -> {
                    all.assertThat(collector.spansReceived()).as("the addresses of the calls whose spans arrived")
                            .extracting(span -> span.attribute("url.path")).contains("/v1/orders/41");
                    all.assertThat(collector.linesReceived()).as("the addresses of the calls whose request lines arrived")
                            .extracting(line -> line.attribute("RequestPath")).contains("/v1/orders/41");
                    all.assertThat(collector.linesReceived().stream().filter(line -> line.traceId().equals(traceId))).as("the call's lines")
                            .extracting(ReceivedLine::text).contains(LINE_AFTER_THE_ANSWER);
                });
            }
        }

        @Test
        void theAppStopsInTimeAndSendsWhatItHolds_WhenTheCallNeverEnds(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            try (StandInNodeCollector collector = StandInNodeCollector.start()) {
                assertThat(stopDuringACallThatNeverEnds(appFolder, collector.address())).as("the time the app took to stop").isLessThan(LONGEST_STOP);

                assertThat(collector.spansReceived()).extracting(span -> span.attribute("url.path")).contains("/v1/hello");
            }
        }

        @Test
        void theAppStopsInTime_WhenTheCallNeverEndsAndTheCollectorNeverAnswers(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            try (SilentNodeCollector collector = new SilentNodeCollector()) {
                assertThat(stopDuringACallThatNeverEnds(appFolder, collector.address())).as("the time the app took to stop")
                        .isLessThan(LONGEST_STOP_WITHOUT_A_COLLECTOR);
            }
        }

        /** Starts the app, lets it serve one call to its end and one that never ends, stops it, and returns how long the stop took. */
        private Duration stopDuringACallThatNeverEnds(Path appFolder, String collectorAddress) throws Exception {
            try (StandInService standInService = StandInService.start()) {
                long stopBegins;
                try (AppStartedAsTheImageStartsIt app = startSendingOnlyAsItStops(appFolder, collectorAddress, standInService)) {
                    app.getAndWaitUntilTheCallIsOver("/v1/hello");
                    openACall(app, standInService);
                    stopBegins = System.nanoTime();
                }
                return Duration.ofNanos(System.nanoTime() - stopBegins);
            }
        }

        private AppStartedAsTheImageStartsIt startSendingOnlyAsItStops(Path appFolder, String collectorAddress, StandInService standInService) throws Exception {
            return AppStartedAsTheImageStartsIt.start(appFolder, AppWithLinesAndCalls.class, Map.of(
                    "OTEL_EXPORTER_OTLP_ENDPOINT", collectorAddress,
                    STAND_IN_SERVICE_ADDRESS, standInService.address(),
                    // So long that only the stop itself can send anything
                    "OTEL_BSP_SCHEDULE_DELAY", "600000",
                    "OTEL_BLRP_SCHEDULE_DELAY", "600000"));
        }

        /** A call that stays open until the service it calls is told to answer. */
        private CompletableFuture<HttpResponse<String>> openACall(AppStartedAsTheImageStartsIt app, StandInService standInService) throws InterruptedException {
            standInService.holdItsAnswers();
            CompletableFuture<HttpResponse<String>> openCall = app.startGetting("/v1/orders/41");
            assertThat(standInService.awaitTheHeldCall(ARRIVAL_LIMIT)).as("the app is in the middle of the call").isTrue();
            return openCall;
        }
    }

    @Nested
    class WhenTheNodeCollectorNeverAnswers {

        /**
         * The slowest answer allowed. The sample route answers in a few milliseconds, a busy build machine can
         * stand still for a second or two, and a call that waited for the collector would take the 10 seconds.
         */
        private static final Duration SLOWEST_ANSWER = Duration.ofSeconds(5);

        /** The longest the app may take to stop: the agent gives its last sends 10 seconds, all together. */
        private static final Duration LONGEST_STOP = Duration.ofSeconds(20);

        @Test
        void everyCall_IsAnsweredAtOnceAndTheAppStopsInTime_ThoughTheQueueOfLinesIsFull(@TempDir Path appFolder) throws Exception {
            AppStartedAsTheImageStartsIt.assumeTheImageFilesAreInThisBuild();
            try (SilentNodeCollector collector = new SilentNodeCollector()) {
                long stopBegins;
                try (AppStartedAsTheImageStartsIt app = AppStartedAsTheImageStartsIt.start(appFolder, AppWithLinesAndCalls.class, Map.of(
                        "OTEL_EXPORTER_OTLP_ENDPOINT", collector.address(),
                        // Room for one call's lines only, so the burst fills it ten times over
                        "OTEL_BLRP_MAX_QUEUE_SIZE", "50"))) {
                    assertThat(app.get("/v1/burst-of-errors").statusCode()).isEqualTo(200);
                    for (int call = 0; call < 20; call++) {
                        long start = System.nanoTime();
                        assertThat(app.get("/v1/hello").statusCode()).isEqualTo(200);
                        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("the answer time of call %d", call + 1).isLessThan(SLOWEST_ANSWER);
                    }
                    assertThat(collector.connectionsTaken()).as("the agent's connections to the collector").isPositive();
                    stopBegins = System.nanoTime();
                }

                assertThat(Duration.ofNanos(System.nanoTime() - stopBegins)).as("the time the app took to stop").isLessThan(LONGEST_STOP);
            }
        }
    }

    private static void awaitTheOutputOf(AppStartedAsTheImageStartsIt app, String text) throws Exception {
        long deadline = System.nanoTime() + ARRIVAL_LIMIT.toNanos();
        while (!app.outputSoFar().contains(text)) {
            assertThat(System.nanoTime()).as("the app wrote \"%s\" in time", text).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    private static String correlationIdOf(HttpResponse<String> reply) {
        return reply.headers().firstValue(CorrelationIdFilter.CORRELATION_ID_HEADER).orElseThrow();
    }

    private static void assertThatIsALongStackCut(String stack) {
        assertThat(LongStack.CHARACTERS).isGreaterThan(LONGEST_STACK);
        assertThat(stack).startsWith("java.").contains("at com.example.orders.OrderRepository.readOrder0(").endsWith("[cut]");
        // Every character of the stack is one byte, so the cut one fills its limit, less the two bytes a broken character may cost it
        assertThat(stack.getBytes(StandardCharsets.UTF_8)).hasSizeBetween(LONGEST_STACK - 2, LONGEST_STACK);
    }
}
