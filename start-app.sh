#!/bin/sh
# Starts the app in its image (the Dockerfile's entrypoint) with one of two telemetry agents.
#
# - OTEL_EXPORTER_OTLP_ENDPOINT empty or not set (the chart leaves it out unless the shard's values
#   name a node collector): the Application Insights agent, exactly the command the image ran before
#   it had a choice.
# - OTEL_EXPORTER_OTLP_ENDPOINT set: the OpenTelemetry agent, which sends the app's traces and log
#   lines there, with its settings (opentelemetry.properties), the app's extension to it, and the
#   environment the app runs in (the first Spring profile) on every span and line as
#   deployment.environment.
#
# Every file sits beside this script (/app in the image). exec hands the script's place to Java, so
# Java gets the stop signal from Kubernetes itself and shuts down gracefully.
set -eu

cd "$(dirname "$0")"
app_folder="$(pwd)"

if [ -z "${OTEL_EXPORTER_OTLP_ENDPOINT:-}" ]; then
  exec java \
    "-javaagent:$app_folder/applicationinsights-agent-3.7.9.jar" \
    -XX:MaxRAMPercentage=75.0 \
    -jar application.jar
fi

# The first Spring profile names the environment: the agent reads a comma as the start of another
# attribute, so a list of profiles would not be one value.
spring_profiles="${SPRING_PROFILES_ACTIVE:-development}"
environment="${spring_profiles%%,*}"

exec java \
  "-javaagent:$app_folder/opentelemetry-javaagent.jar" \
  "-Dotel.javaagent.configuration-file=$app_folder/opentelemetry.properties" \
  "-Dotel.javaagent.extensions=$app_folder/opentelemetry-agent-extension.jar" \
  "-Dotel.resource.attributes=deployment.environment=$environment" \
  -XX:MaxRAMPercentage=75.0 \
  -jar application.jar
