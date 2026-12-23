package com.pellerex.outgoingcallapp;

import com.pellerex.api.Application;
import org.springframework.boot.SpringApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

/**
 * The app, with one route the app made from the template does not have yet: one that calls another
 * service, so a call to it gives the trace both a served call and a call the app makes. The tests of
 * the node collector path start it as the image starts the app (NodeCollectorTracesTest).
 *
 * <p>It sits outside com.pellerex.api, so neither the app's own scan nor any other test ever finds
 * its route.
 */
public final class AppWithAnOutgoingCall {

    /** The variable that gives the address of the stand-in service the route calls. */
    public static final String STAND_IN_SERVICE_ADDRESS = "STAND_IN_SERVICE_ADDRESS";

    /** The route that calls the stand-in service. */
    public static final String OUTGOING_CALL_PATH = "/v1/outgoing-call";

    /** The address the route calls, with query text, as a tenant's call to another service may have. */
    public static final String CALLED_PATH_AND_QUERY = "/v1/items?Key=Value&page=2";

    private AppWithAnOutgoingCall() {}

    public static void main(String[] args) {
        SpringApplication.run(new Class<?>[] {Application.class, OutgoingCallRoute.class}, args);
    }

    /** Calls the stand-in service with Spring's own HTTP client and answers with what it said. */
    @RestController
    public static class OutgoingCallRoute {

        @GetMapping(OUTGOING_CALL_PATH)
        String callTheStandInService() {
            return RestClient.create()
                    .get()
                    .uri(System.getenv(STAND_IN_SERVICE_ADDRESS) + CALLED_PATH_AND_QUERY)
                    .retrieve()
                    .body(String.class);
        }
    }
}
