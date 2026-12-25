package com.pellerex.api.telemetry;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;

/**
 * The part of the app's extension to the OpenTelemetry agent that looks after its log lines, as
 * {@link NodeCollectorTracesCustomizerProvider} looks after its traces, which also says when the
 * extension is loaded. It puts two things around what the agent sets up from opentelemetry.properties:
 *
 * <ul>
 *   <li>the lines are the ones the app sends on Azure, each with the name of its request ({@link
 *       AzureMatchingLogRecordProcessor});
 *   <li>no value is too long for the collector ({@link ValueCuttingLogRecordExporter}).
 * </ul>
 */
public final class NodeCollectorLinesCustomizerProvider implements AutoConfigurationCustomizerProvider {

    @Override
    public void customize(AutoConfigurationCustomizer autoConfiguration) {
        autoConfiguration
                .addLogRecordProcessorCustomizer((sendingProcessor, settings) -> new AzureMatchingLogRecordProcessor(sendingProcessor))
                .addLogRecordExporterCustomizer((otlpExporter, settings) -> new ValueCuttingLogRecordExporter(otlpExporter));
    }
}
