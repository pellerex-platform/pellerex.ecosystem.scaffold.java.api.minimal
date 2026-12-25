package com.pellerex.api.telemetry;

import com.pellerex.api.web.CorrelationIdFilter;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.ReadWriteLogRecord;

/**
 * Makes the lines sent to the node collector the ones the Application Insights agent sends on Azure,
 * so Pellerex's Logs page reads an app the same on either cloud:
 *
 * <ul>
 *   <li>the same lines: a line below the lowest level is left out, before it takes a place in the
 *       queue of lines to send;
 *   <li>the same names: the names of the class that wrote the line and of its thread, spelled as that
 *       agent spells them. The agent itself adds what the app puts beside a line's text, such as
 *       CorrelationId (opentelemetry.properties);
 *   <li>the name of the request the line was written in ({@link RequestOperation}), which Azure adds
 *       by itself.
 * </ul>
 *
 * <p>It wraps the agent's own processor, which holds the lines and sends them in the background. It
 * runs on the thread that writes the line, as the line is written, which is when the request and the
 * thread can be told.
 */
final class AzureMatchingLogRecordProcessor implements LogRecordProcessor {

    /** The lowest level sent, the one applicationinsights.json gives the Application Insights agent. */
    private static final Severity LOWEST_LEVEL = Severity.INFO;

    /** The name of the class that wrote the line, spelled as on Azure. */
    private static final AttributeKey<String> LOGGER_NAME = AttributeKey.stringKey("LoggerName");

    /** The name of the thread that wrote the line, spelled as on Azure. */
    private static final AttributeKey<String> THREAD_NAME = AttributeKey.stringKey("ThreadName");

    /** What wrote the line, spelled as on Azure, where it is {@link #LOGGER} on every line. */
    private static final AttributeKey<String> SOURCE_TYPE = AttributeKey.stringKey("SourceType");

    private static final String LOGGER = "Logger";

    /**
     * The answer's status, which only the line {@link CorrelationIdFilter} writes once a request is
     * answered carries. By then the route is known if there is one, so that line of a call that
     * matched none carries the method alone. Java copies the name in as it compiles, so the filter
     * itself is not in the extension's jar.
     */
    private static final AttributeKey<String> STATUS_CODE = AttributeKey.stringKey(CorrelationIdFilter.STATUS_CODE_MDC_KEY);

    private final LogRecordProcessor sendingProcessor;

    AzureMatchingLogRecordProcessor(LogRecordProcessor sendingProcessor) {
        this.sendingProcessor = sendingProcessor;
    }

    @Override
    public void onEmit(Context context, ReadWriteLogRecord line) {
        if (isBelowTheLowestLevel(line.getSeverity())) {
            return;
        }

        line.setAttribute(LOGGER_NAME, line.getInstrumentationScopeInfo().getName());
        line.setAttribute(THREAD_NAME, Thread.currentThread().getName());
        line.setAttribute(SOURCE_TYPE, LOGGER);

        String operation = line.getAttribute(STATUS_CODE) == null
                ? RequestOperation.whileServed(context)
                : RequestOperation.onceAnswered(context);
        if (operation != null) {
            line.setAttribute(RequestOperation.REQUEST_OPERATION, operation);
        }

        sendingProcessor.onEmit(context, line);
    }

    /** A record with no level at all, which no logger writes, is not below it. */
    private static boolean isBelowTheLowestLevel(Severity level) {
        return level != Severity.UNDEFINED_SEVERITY_NUMBER && level.getSeverityNumber() < LOWEST_LEVEL.getSeverityNumber();
    }

    @Override
    public CompletableResultCode forceFlush() {
        return sendingProcessor.forceFlush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return sendingProcessor.shutdown();
    }
}
