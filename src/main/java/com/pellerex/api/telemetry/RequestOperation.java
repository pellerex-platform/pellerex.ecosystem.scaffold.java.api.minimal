package com.pellerex.api.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.api.internal.HttpRouteState;

/**
 * The name of the request a record belongs to, such as {@code GET /v1/orders/{id}}: the method, a
 * space and the route, never the address as it was called, which can hold an id or a person's
 * details. Azure gives every record of a request its name by itself; on AWS only the app can, so the
 * extension writes it on the request's own span ({@link RequestNamingSpanExporter}), on every call the
 * app makes meanwhile ({@link RequestNamingSpanProcessor}) and on every line written meanwhile
 * ({@link AzureMatchingLogRecordProcessor}). Pellerex's Logs page finds and groups an app's records
 * by it, so the attribute's name and the value's form are the same in every API template (plan step
 * 1534, decided 25 Dec 2026).
 *
 * <p>While a request is served, its method and route are read from what the agent itself keeps of the
 * request in OpenTelemetry's context. The agent keeps it for a health call too, which has no span.
 */
final class RequestOperation {

    /** The attribute that carries the name, on a span and on a line. */
    static final AttributeKey<String> REQUEST_OPERATION = AttributeKey.stringKey("RequestOperation");

    /**
     * The route the agent gives a call before Spring has picked one: the web server's own mapping,
     * which sends every address to Spring. A call Spring finds no route for, such as one with a
     * method its address does not take (405), keeps it to the end.
     */
    private static final String ROUTE_NOT_PICKED = "/*";

    /** The route of Spring's own handler of static files, which takes every address no route of the app matches (404). */
    private static final String NO_ROUTE_MATCHED = "/**";

    private RequestOperation() {}

    /** The name of the request being served, or null outside a request and before the app knows the route. */
    static String whileServed(Context context) {
        HttpRouteState request = HttpRouteState.fromContextOrNull(context);
        if (request == null || request.getRoute() == null || request.getRoute().equals(ROUTE_NOT_PICKED)) {
            return null;
        }
        return onceAnswered(request.getMethod(), request.getRoute());
    }

    /** The name of the request just answered, whose route is known by now if it has one, or null outside a request. */
    static String onceAnswered(Context context) {
        HttpRouteState request = HttpRouteState.fromContextOrNull(context);
        return request == null ? null : onceAnswered(request.getMethod(), request.getRoute());
    }

    /** The name of an answered request: the method alone when it matched no route. */
    static String onceAnswered(String method, String route) {
        if (route == null || route.equals(ROUTE_NOT_PICKED) || route.equals(NO_ROUTE_MATCHED)) {
            return method;
        }
        return method + " " + withPlainVariables(route);
    }

    /**
     * The route with each variable as its name between braces: Spring also writes the pattern a
     * variable must match ({@code {number:[0-9]{3}}}) and marks one that takes the rest of the address
     * ({@code {*path}}).
     */
    private static String withPlainVariables(String route) {
        if (route.indexOf(':') < 0 && !route.contains("{*")) {
            return route;
        }

        StringBuilder plain = new StringBuilder();
        int openBraces = 0;
        boolean insidePattern = false;
        for (char character : route.replace("{*", "{").toCharArray()) {
            if (character == '{') {
                openBraces++;
            } else if (character == '}') {
                openBraces--;
            }
            // A pattern runs from its colon to the brace that closes its variable, and may hold braces itself
            insidePattern = openBraces > 0 && (insidePattern || character == ':');
            if (!insidePattern) {
                plain.append(character);
            }
        }
        return plain.toString();
    }
}
