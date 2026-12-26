package com.pellerex.api.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.io.ClassPathResource;

/**
 * The agent waits for the calls the app still serves before it closes, and for nothing else. The
 * processor runs here inside the OpenTelemetry SDK itself, the one the agent carries, around one that
 * stands in for the agent's own. NodeCollectorLinesTest has the same in an app that is told to stop.
 */
class OpenCallAwaitingSpanProcessorTest {

    /** How long one step of a test may take: enough on a machine busy with other work, and far less than the longest wait. */
    private static final Duration STEP_TIME_LIMIT = Duration.ofSeconds(10);

    /** Enough for a stop to close when nothing holds it. Nothing tells that a stop will not close, so the test looks this long. */
    private static final Duration TIME_TO_CLOSE_TOO_EARLY = Duration.ofMillis(300);

    private final SpanProcessor sendingProcessor = mock(SpanProcessor.class);
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .setSampler(new HealthCallsLeftOutSampler())
            .addSpanProcessor(new OpenCallAwaitingSpanProcessor(sendingProcessor))
            .build();
    private final Tracer tracer = tracerProvider.get("open-call-awaiting-span-processor-test");
    private final Thread stop = new Thread(tracerProvider::shutdown, "stop");

    @BeforeEach
    void letTheSendingProcessorClose() {
        when(sendingProcessor.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    }

    /** An interrupt ends a wait that a failed test left behind. */
    @AfterEach
    void endTheStop() throws InterruptedException {
        stop.interrupt();
        stop.join(STEP_TIME_LIMIT.toMillis());
    }

    @Test
    void theAgentCloses_OnlyOnceEveryCallTheAppServesHasEndedAndIsHandedOver() throws InterruptedException {
        List<String> whatTheSendingProcessorDid = new CopyOnWriteArrayList<>();
        doAnswer(handingOver -> {
            // A stop that waits for less than this call closes meanwhile
            stop.join(TIME_TO_CLOSE_TOO_EARLY.toMillis());
            return whatTheSendingProcessorDid.add("took a call");
        }).when(sendingProcessor).onEnd(any());
        when(sendingProcessor.shutdown()).thenAnswer(closing -> {
            whatTheSendingProcessorDid.add("closed");
            return CompletableResultCode.ofSuccess();
        });
        Span firstCall = start(SpanKind.SERVER, "/v1/hello");
        Span secondCall = start(SpanKind.SERVER, "/v1/orders/41");

        stop.start();
        waitUntilTheStopIsWaiting();
        firstCall.end();
        secondCall.end();
        stop.join(STEP_TIME_LIMIT.toMillis());

        assertThat(whatTheSendingProcessorDid).containsExactly("took a call", "took a call", "closed");
    }

    @Test
    void theAgentClosesAtOnce_WhenEveryCallHasEnded() throws InterruptedException {
        start(SpanKind.SERVER, "/v1/hello").end();

        stop.start();
        stop.join(STEP_TIME_LIMIT.toMillis());

        verify(sendingProcessor).shutdown();
    }

    @ParameterizedTest
    @CsvSource({"CLIENT, /v1/items", "INTERNAL, /v1/hello", "SERVER, /health/live"})
    void theAgentClosesAtOnce_WhenWhatIsStillOpenIsNoCallToWaitFor(SpanKind kind, String path) throws InterruptedException {
        start(kind, path);

        stop.start();
        stop.join(STEP_TIME_LIMIT.toMillis());

        verify(sendingProcessor).shutdown();
    }

    @Test
    void theAgentCloses_WhenItsWaitIsInterrupted() throws InterruptedException {
        start(SpanKind.SERVER, "/v1/hello");

        stop.start();
        waitUntilTheStopIsWaiting();
        stop.interrupt();
        stop.join(STEP_TIME_LIMIT.toMillis());

        verify(sendingProcessor).shutdown();
    }

    @Test
    void theAgentsFlush_ReachesTheSendingProcessor() {
        when(sendingProcessor.forceFlush()).thenReturn(CompletableResultCode.ofSuccess());

        assertThat(tracerProvider.forceFlush().isSuccess()).isTrue();

        verify(sendingProcessor).forceFlush();
    }

    /** An app that gives its calls longer, or less, changes both. */
    @Test
    void theLongestWait_IsTheTimeTheWebServerGivesItsCalls() {
        YamlPropertiesFactoryBean settings = new YamlPropertiesFactoryBean();
        settings.setResources(new ClassPathResource("application.yml"));
        Properties properties = settings.getObject();

        assertThat(OpenCallAwaitingSpanProcessor.LONGEST_WAIT)
                .isEqualTo(DurationStyle.detectAndParse(properties.getProperty("spring.lifecycle.timeout-per-shutdown-phase")));
    }

    private Span start(SpanKind kind, String path) {
        return tracer.spanBuilder("GET").setSpanKind(kind).setAttribute(HealthCallsLeftOutSampler.URL_PATH, path).startSpan();
    }

    /** Waits until the stop itself waits for the open calls. */
    private void waitUntilTheStopIsWaiting() {
        long deadline = System.nanoTime() + STEP_TIME_LIMIT.toNanos();
        while (stop.getState() != Thread.State.TIMED_WAITING) {
            assertThat(System.nanoTime()).as("the stop waits, in time").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }
}
