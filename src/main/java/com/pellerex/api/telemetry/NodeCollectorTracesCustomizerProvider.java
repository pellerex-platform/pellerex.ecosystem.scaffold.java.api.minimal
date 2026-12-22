package com.pellerex.api.telemetry;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;

/**
 * The app's extension to the OpenTelemetry agent, which the image starts the app with when its shard
 * names a node collector (start-app.sh; everywhere else the app runs with the Application Insights
 * agent and this class is never loaded). It makes the traces the agent sends keep to the same rules
 * as the Application Insights agent's settings (applicationinsights.json):
 *
 * <ul>
 *   <li>calls to the three health addresses are left out ({@link HealthCallsLeftOutSampler}), in place
 *       of the sampler the agent would set up, and every other call is kept;
 *   <li>no span keeps query text ({@link QueryTextRemovingSpanExporter}), wrapped around the OTLP
 *       exporter the agent sets up from opentelemetry.properties.
 * </ul>
 *
 * <p>The agent finds it through the file that names it in META-INF/services, in the extension's own
 * jar (pom.xml), and loads it once, as it starts.
 */
public final class NodeCollectorTracesCustomizerProvider implements AutoConfigurationCustomizerProvider {

    @Override
    public void customize(AutoConfigurationCustomizer autoConfiguration) {
        autoConfiguration
                .addSamplerCustomizer((configuredSampler, settings) -> new HealthCallsLeftOutSampler())
                .addSpanExporterCustomizer((otlpExporter, settings) -> new QueryTextRemovingSpanExporter(otlpExporter));
    }
}
