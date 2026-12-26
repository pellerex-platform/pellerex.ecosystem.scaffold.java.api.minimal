package com.pellerex.api.telemetry;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;

/**
 * The app's extension to the OpenTelemetry agent, which the image starts the app with when its shard
 * names a node collector (start-app.sh; everywhere else the app runs with the Application Insights
 * agent and this class is never loaded). This part looks after the app's traces, and {@link
 * NodeCollectorLinesCustomizerProvider} after its log lines. It makes the traces the agent sends keep
 * to the same rules as the Application Insights agent's settings (applicationinsights.json):
 *
 * <ul>
 *   <li>calls to the three health addresses are left out ({@link HealthCallsLeftOutSampler}), in place
 *       of the sampler the agent would set up, and every other call is kept;
 *   <li>no span keeps query text ({@link QueryTextRemovingSpanExporter}), wrapped around the OTLP
 *       exporter the agent sets up from opentelemetry.properties.
 * </ul>
 *
 * <p>And to two rules of the node collector's own:
 *
 * <ul>
 *   <li>a call the app serves and each call it makes meanwhile carry the name of the request, which
 *       Azure adds by itself ({@link RequestNamingSpanExporter}, {@link RequestNamingSpanProcessor});
 *   <li>no value is too long for the collector ({@link ValueCuttingSpanExporter}).
 * </ul>
 *
 * <p>When the app is told to stop, the agent waits for the calls the app still serves before it sends
 * its last records ({@link OpenCallAwaitingSpanProcessor}).
 *
 * <p>The agent finds both parts through the file that names them in META-INF/services, in the
 * extension's own jar (pom.xml), and loads each once, as it starts.
 */
public final class NodeCollectorTracesCustomizerProvider implements AutoConfigurationCustomizerProvider {

    @Override
    public void customize(AutoConfigurationCustomizer autoConfiguration) {
        autoConfiguration
                .addSamplerCustomizer((configuredSampler, settings) -> new HealthCallsLeftOutSampler())
                .addTracerProviderCustomizer((tracerProvider, settings) ->
                        tracerProvider.addSpanProcessor(new RequestNamingSpanProcessor()))
                .addSpanProcessorCustomizer((sendingProcessor, settings) -> new OpenCallAwaitingSpanProcessor(sendingProcessor))
                // A span passes from the outermost to the OTLP exporter, so its values are cut last
                .addSpanExporterCustomizer((otlpExporter, settings) -> new QueryTextRemovingSpanExporter(
                        new RequestNamingSpanExporter(new ValueCuttingSpanExporter(otlpExporter))));
    }
}
