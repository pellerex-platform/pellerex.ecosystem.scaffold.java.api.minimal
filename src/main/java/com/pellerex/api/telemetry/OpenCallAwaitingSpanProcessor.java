package com.pellerex.api.telemetry;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import java.time.Duration;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Makes the agent wait for the calls the app is still serving when it is told to stop, so their
 * records go out too. The web server and the agent hear the stop at the same moment, and the server
 * then finishes the calls it holds, so the agent stays open until it has.
 *
 * <p>It wraps the agent's own processor, which holds the spans and sends them in the background, and
 * waits before it closes that one. The agent closes its traces first and its log lines after them, so
 * the wait keeps those calls' last lines too. The 10 seconds the agent gives its last sends begin only
 * once this wait is over.
 *
 * <p>Only a call the app serves is waited for, never one it makes. A health call has no span
 * ({@link HealthCallsLeftOutSampler}), so it never holds a stop.
 */
final class OpenCallAwaitingSpanProcessor implements SpanProcessor {

    /**
     * The longest wait: as long as the web server gives its calls (application.yml's
     * spring.lifecycle.timeout-per-shutdown-phase). It is a copy, since the agent starts before the
     * app and reads none of its settings; OpenCallAwaitingSpanProcessorTest holds the two equal.
     */
    static final Duration LONGEST_WAIT = Duration.ofSeconds(20);

    private final SpanProcessor sendingProcessor;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition everyCallHasEnded = lock.newCondition();
    private int openCalls;

    OpenCallAwaitingSpanProcessor(SpanProcessor sendingProcessor) {
        this.sendingProcessor = sendingProcessor;
    }

    @Override
    public void onStart(Context parentContext, ReadWriteSpan span) {
        if (isACallTheAppServes(span)) {
            countOpenCalls(1);
        }
        sendingProcessor.onStart(parentContext, span);
    }

    @Override
    public boolean isStartRequired() {
        return true;
    }

    @Override
    public void onEnd(ReadableSpan span) {
        // The sending processor gets the span first, else it could be closed without it
        sendingProcessor.onEnd(span);
        if (isACallTheAppServes(span)) {
            countOpenCalls(-1);
        }
    }

    @Override
    public boolean isEndRequired() {
        return true;
    }

    @Override
    public CompletableResultCode forceFlush() {
        return sendingProcessor.forceFlush();
    }

    @Override
    public CompletableResultCode shutdown() {
        waitUntilEveryCallHasEnded();
        return sendingProcessor.shutdown();
    }

    private static boolean isACallTheAppServes(ReadableSpan span) {
        return span.getKind() == SpanKind.SERVER;
    }

    private void countOpenCalls(int change) {
        lock.lock();
        try {
            openCalls += change;
            if (openCalls == 0) {
                everyCallHasEnded.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    private void waitUntilEveryCallHasEnded() {
        lock.lock();
        try {
            long timeLeft = LONGEST_WAIT.toNanos();
            while (openCalls > 0 && timeLeft > 0) {
                timeLeft = everyCallHasEnded.awaitNanos(timeLeft);
            }
        } catch (InterruptedException stopWaiting) {
            Thread.currentThread().interrupt();
        } finally {
            lock.unlock();
        }
    }
}
