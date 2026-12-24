package com.pellerex.loglinesapp;

import com.pellerex.api.Application;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The app, with routes and a filter the app made from the template does not have yet: they write
 * lines, call another service and ask a database, as a tenant's app does. The tests of the lines sent
 * to a node collector start it as the image starts the app (NodeCollectorLinesTest).
 *
 * <p>It sits outside com.pellerex.api, so neither the app's own scan nor any other test ever finds
 * its routes.
 */
public final class AppWithLinesAndCalls {

    /** The variable that gives the address of the stand-in service the app calls. */
    public static final String STAND_IN_SERVICE_ADDRESS = "STAND_IN_SERVICE_ADDRESS";

    /** How many errors, or failing queries, one call to a burst route makes. */
    public static final int BURST = 512;

    public static final String LINE_AS_THE_APP_STARTS = "The shop opens";
    public static final String LINE_BEFORE_THE_ROUTE_IS_KNOWN = "A call comes in";
    public static final String LINE_AFTER_THE_ANSWER = "A call is answered";
    public static final String LINE_OF_THE_ORDER_ROUTE = "Order read";
    public static final String LINE_BELOW_THE_LOWEST_LEVEL = "Order looked up in the cache first";
    public static final String LINE_OF_THE_INVOICE_ROUTE = "Invoice read";
    public static final String LINE_OF_A_CAUGHT_ERROR = "Order not read";
    public static final String LINE_OF_THE_BURST = "Order not read in the burst";
    public static final String MESSAGE_OF_THE_ERRORS = "the order is locked";

    public static final String LINE_BEFORE_THE_BROKEN_ONE = "An ordinary line before";
    public static final String LINE_AFTER_THE_BROKEN_ONE = "An ordinary line after";

    /** A text with half of a character pair in it, which UTF-8 has no form for. */
    public static final String BROKEN_TEXT = "a broken \ud800 character";

    /** The name of the value of the broken line that holds the same text. */
    public static final String BROKEN_VALUE_NAME = "BrokenValue";

    private static final Logger log = LoggerFactory.getLogger(AppWithLinesAndCalls.class);

    private AppWithLinesAndCalls() {}

    public static void main(String[] args) {
        SpringApplication.run(new Class<?>[] {Application.class, Routes.class, LinesAroundEveryCall.class}, args);
    }

    /** Calls the stand-in service with Spring's own HTTP client. */
    private static void callTheStandInService() {
        RestClient.create().get().uri(System.getenv(STAND_IN_SERVICE_ADDRESS) + "/v1/items").retrieve().toBodilessEntity();
    }

    @RestController
    public static class Routes {

        @Bean
        ApplicationRunner writeALineAsTheAppStarts() {
            return arguments -> log.info(LINE_AS_THE_APP_STARTS);
        }

        /** Writes a line, calls another service and asks the database, all in one call. */
        @GetMapping("/v1/orders/{id}")
        String readOrder(@PathVariable String id) throws SQLException {
            log.debug(LINE_BELOW_THE_LOWEST_LEVEL);
            log.info(LINE_OF_THE_ORDER_ROUTE);
            callTheStandInService();
            StandInDatabase.run("SELECT 1");
            return id;
        }

        /** A route whose variable must match a pattern, which Spring writes in the route. */
        @GetMapping("/v1/invoices/{number:[0-9]{3}}")
        String readInvoice(@PathVariable String number) {
            log.info(LINE_OF_THE_INVOICE_ROUTE);
            return number;
        }

        @GetMapping("/v1/caught-error")
        String writeACaughtError() {
            log.error(LINE_OF_A_CAUGHT_ERROR, LongStack.on(new IllegalStateException(MESSAGE_OF_THE_ERRORS)));
            return "caught";
        }

        @GetMapping("/v1/burst-of-errors")
        String writeABurstOfErrors() {
            for (int error = 0; error < BURST; error++) {
                log.error(LINE_OF_THE_BURST, LongStack.on(new IllegalStateException(MESSAGE_OF_THE_ERRORS)));
            }
            return "caught";
        }

        /** Writes a line with a broken character between two ordinary ones, and asks a query that fails with one. */
        @GetMapping("/v1/broken-character")
        String writeABrokenCharacter() {
            log.info(LINE_BEFORE_THE_BROKEN_ONE);
            try (MDC.MDCCloseable value = MDC.putCloseable(BROKEN_VALUE_NAME, BROKEN_TEXT)) {
                log.info(BROKEN_TEXT);
            }
            log.info(LINE_AFTER_THE_BROKEN_ONE);
            return askAFailingQuery();
        }

        /** Each failing query is a call the app makes that ends in an exception, which goes on its span. */
        @GetMapping("/v1/burst-of-failing-queries")
        String askABurstOfFailingQueries() {
            int failed = 0;
            for (int query = 0; query < BURST; query++) {
                if (askAFailingQuery().equals("failed")) {
                    failed++;
                }
            }
            return String.valueOf(failed);
        }

        private static String askAFailingQuery() {
            try {
                StandInDatabase.run(StandInDatabase.FAILING_QUERY);
                return "answered";
            } catch (SQLException expected) {
                return "failed";
            }
        }
    }

    /**
     * Writes a line before Spring has picked a call's route and one after the call was answered, and
     * calls another service while the health address Kubernetes calls once a minute is answered.
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class LinesAroundEveryCall extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
                throws ServletException, IOException {
            log.info(LINE_BEFORE_THE_ROUTE_IS_KNOWN);
            filterChain.doFilter(request, response);
            if (request.getRequestURI().equals("/health/live")) {
                callTheStandInService();
            }
            log.info(LINE_AFTER_THE_ANSWER);
        }
    }
}
