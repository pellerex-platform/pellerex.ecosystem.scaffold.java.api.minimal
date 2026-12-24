package com.pellerex.api.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.api.internal.HttpRouteState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The name of a request has one form in every API template: the method, a space and the route, with
 * each part that changes as its name in braces and nothing else.
 */
class RequestOperationTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "/v1/hello                                  | GET /v1/hello",
        "/v1/orders/{id}                            | GET /v1/orders/{id}",
        "/health/live                               | GET /health/live",
        "/v1/orders/{id:[0-9]+}                     | GET /v1/orders/{id}",
        "/v1/invoices/{number:[0-9]{3}}/lines/{line} | GET /v1/invoices/{number}/lines/{line}",
        "/v1/files/{*path}                          | GET /v1/files/{path}",
        "/v1/times/12:30/{id}                       | GET /v1/times/12:30/{id}",
        "/v1/files/**                               | GET /v1/files/**"
    })
    void aRequestThatMatchedARoute_IsNamedByItsMethodAndThatRoute_WhileServedAndOnceAnswered(String route, String name) {
        assertThat(RequestOperation.whileServed(aRequestOn(route))).isEqualTo(name);
        assertThat(RequestOperation.onceAnswered(aRequestOn(route))).isEqualTo(name);
        assertThat(RequestOperation.onceAnswered("GET", route)).isEqualTo(name);
    }

    /** Spring's handler of static files takes every address no route of the app matches. */
    @Test
    void aRequestThatMatchedNoRoute_IsNamedByItsMethodAlone_WhenItsAddressDoesNotExist() {
        assertThat(RequestOperation.whileServed(aRequestOn("/**"))).isEqualTo("GET");
        assertThat(RequestOperation.onceAnswered(aRequestOn("/**"))).isEqualTo("GET");
    }

    /** Before Spring has picked a route the agent knows none, or the web server's mapping of every address to Spring. */
    @Test
    void aRequestWhoseRouteIsNotKnown_HasNoNameWhileServed_AndItsMethodAloneOnceAnswered() {
        for (String route : new String[] {null, "/*"}) {
            assertThat(RequestOperation.whileServed(aRequestOn(route))).as("route %s", route).isNull();
            assertThat(RequestOperation.onceAnswered(aRequestOn(route))).as("route %s", route).isEqualTo("GET");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRecordOutsideARequest_HasNoName(boolean answered) {
        Context outside = Context.root();

        assertThat(answered ? RequestOperation.onceAnswered(outside) : RequestOperation.whileServed(outside)).isNull();
    }

    /** What the agent keeps of a request in OpenTelemetry's context. */
    static Context aRequestOn(String route) {
        return HttpRouteState.create("GET", route, 0).storeInContext(Context.root());
    }
}
