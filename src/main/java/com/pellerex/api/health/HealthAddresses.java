package com.pellerex.api.health;

import java.util.Set;

/**
 * The three health addresses the chart's Kubernetes checks call once a minute ({@code
 * HealthController}). The health test writes its own line each minute, so neither a request line
 * ({@code CorrelationIdFilter}) nor a trace ({@code HealthCallsLeftOutSampler}) is kept for a call
 * to them. The Application Insights agent reads no Java, so its settings (applicationinsights.json)
 * list the same three addresses themselves.
 *
 * <p>The database check's address is not one of them: only Pellerex's move job calls it, now and
 * then, and its request line and trace are what show the answer.
 *
 * <p>The app's extension to the OpenTelemetry agent carries this class in its own jar (pom.xml), so
 * it uses nothing but the JDK.
 */
public final class HealthAddresses {

    /** The paths, exactly as a call names them, with no query text. */
    public static final Set<String> CALLED_BY_KUBERNETES =
            Set.of("/health/startup", "/health/live", "/health/ready");

    private HealthAddresses() {}
}
