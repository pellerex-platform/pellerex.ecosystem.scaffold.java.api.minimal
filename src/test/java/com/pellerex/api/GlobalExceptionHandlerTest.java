package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** A call the app cannot serve keeps the status Spring gives it, in the app's error envelope: a
 *  mistake in the call is a 4xx that says what was wrong, and only a fault of the app is a 500,
 *  with no detail of the fault. Served over a real port, so every answer comes the way a caller
 *  gets it, with the headers every reply carries. */
@AutoConfigureRestTestClient
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(GlobalExceptionHandlerTest.RoutesOnlyThisTestHas.class)
class GlobalExceptionHandlerTest {

    // Written out on purpose: a change to an answer's words must fail a test
    private static final String FAULT_ANSWER =
            "{\"status\":500,\"error\":\"Internal Server Error\","
                    + "\"message\":\"An unexpected error occurred\",\"details\":[]}";

    private static final String FAULT_ADDRESS = "/test-only/fault";
    private static final String ADDRESS_WITH_A_MISTAKE = "/test-only/no-id-in-the-address";

    @Autowired
    private RestTestClient http;

    /** Where a warning or an error about a call can come from: Spring's web layer and this app's. */
    private final List<Logger> callLoggers = List.of(
            (Logger) LoggerFactory.getLogger("org.springframework.web"),
            (Logger) LoggerFactory.getLogger("com.pellerex.api.web"));
    private final ListAppender<ILoggingEvent> warningsAndErrors = new ListAppender<>() {
        @Override
        protected void append(ILoggingEvent event) {
            // Spring's start-up lines on the first call are INFO; only a warning or worse is kept
            if (event.getLevel().isGreaterOrEqual(Level.WARN)) {
                // The request's entries leave the MDC when the request ends, so they are read now
                event.prepareForDeferredProcessing();
                super.append(event);
            }
        }
    };

    /** Routes only this test has, for the mistakes and faults the app's own routes cannot show. */
    @RestController
    static class RoutesOnlyThisTestHas {

        @GetMapping("/test-only/count")
        int count(@RequestParam int count) {
            return count;
        }

        @GetMapping(FAULT_ADDRESS)
        String fault() {
            throw new IllegalStateException("a detail of the fault that must not reach the caller");
        }

        // The address has no {id} for the parameter: a mistake in the app, which Spring finds
        @GetMapping(ADDRESS_WITH_A_MISTAKE)
        String noIdInTheAddress(@PathVariable String id) {
            return id;
        }

        @GetMapping("/test-only/already-paid")
        String alreadyPaid() {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The order is already paid");
        }

        @GetMapping("/test-only/already-paid-with-no-reason")
        String alreadyPaidWithNoReason() {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }

    @BeforeEach
    void captureWarningsAndErrors() {
        warningsAndErrors.start();
        callLoggers.forEach(logger -> logger.addAppender(warningsAndErrors));
    }

    @AfterEach
    void stopCapturing() {
        callLoggers.forEach(logger -> logger.detachAppender(warningsAndErrors));
    }

    @ParameterizedTest
    @MethodSource("addressesThatDoNotExist")
    void anAddressThatDoesNotExistIsAnswered404(String method, String path) {
        EntityExchangeResult<String> reply = http.method(HttpMethod.valueOf(method))
                .uri(path)
                .exchange()
                .returnResult(String.class);

        expectAnswer(reply, HttpStatus.NOT_FOUND, "Not Found", "This address does not exist");
    }

    private static Stream<Arguments> addressesThatDoNotExist() {
        return Stream.of(
                Arguments.of("GET", "/no-such-address"),
                Arguments.of("GET", "/v1/hello/extra"),
                Arguments.of("POST", "/no-such-address"));
    }

    @Test
    void aMethodTheAddressDoesNotTakeIsAnswered405WithTheMethodItTakes() {
        EntityExchangeResult<String> reply = http.delete().uri("/v1/hello").exchange().returnResult(String.class);

        expectAnswer(reply, HttpStatus.METHOD_NOT_ALLOWED, "Method Not Allowed",
                "Method 'DELETE' is not supported.");
        assertThat(reply.getResponseHeaders().get("Allow")).containsExactly("GET");
    }

    /** Spring's own answer writes a warning line for every such call; the app's writes none. */
    @Test
    void aMethodTheAddressDoesNotTakeWritesNoWarningLine() {
        http.get().uri("/v1/echo").exchange().returnResult(String.class);

        assertThat(warningsAndErrors.list).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("bodiesThatCannotBeRead")
    void aBodyThatCannotBeReadIsAnswered400(String body) {
        EntityExchangeResult<String> reply = http.post()
                .uri("/v1/echo")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .returnResult(String.class);

        expectAnswer(reply, HttpStatus.BAD_REQUEST, "Bad Request", "Failed to read request");
    }

    private static Stream<String> bodiesThatCannotBeRead() {
        return Stream.of("{not json", "", "{\"message\":{}}");
    }

    @Test
    void aContentTypeTheAddressDoesNotTakeIsAnswered415WithTheTypesItTakes() {
        EntityExchangeResult<String> reply = http.post()
                .uri("/v1/echo")
                .contentType(MediaType.TEXT_PLAIN)
                .body("hi")
                .exchange()
                .returnResult(String.class);

        expectAnswer(reply, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported Media Type",
                "Content-Type 'text/plain;charset=UTF-8' is not supported.");
        assertThat(reply.getResponseHeaders().get("Accept"))
                .containsExactly("application/json, application/*+json");
    }

    /** The caller cannot read the envelope, so the answer has no body, and no warning line is
     *  written for it. */
    @Test
    void aCallThatAcceptsNoTypeTheAppAnswersInIsAnswered406WithNoBody() {
        EntityExchangeResult<String> reply = http.get()
                .uri("/v1/hello")
                .accept(MediaType.APPLICATION_XML)
                .exchange()
                .returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.NOT_ACCEPTABLE);
        assertThat(reply.getResponseBody()).isNull();
        assertThat(reply.getResponseHeaders().get("Accept"))
                .containsExactly("application/json, application/*+json");
        expectTheHeadersEveryReplyCarries(reply);
        assertThat(warningsAndErrors.list).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("parametersMissingOrMalformed")
    void aParameterMissingOrMalformedIsAnswered400(String path, String message) {
        EntityExchangeResult<String> reply = http.get().uri(path).exchange().returnResult(String.class);

        expectAnswer(reply, HttpStatus.BAD_REQUEST, "Bad Request", message);
    }

    private static Stream<Arguments> parametersMissingOrMalformed() {
        return Stream.of(
                Arguments.of("/test-only/count", "Required parameter 'count' is not present."),
                Arguments.of("/test-only/count?count=abc", "Failed to convert 'count' with value: 'abc'"));
    }

    /** With the reason the app gives, or the status's name when it gives none. */
    @ParameterizedTest
    @MethodSource("statusesTheAppRaisesItself")
    void aStatusTheAppRaisesItselfIsKept(String path, String message) {
        EntityExchangeResult<String> reply = http.get().uri(path).exchange().returnResult(String.class);

        expectAnswer(reply, HttpStatus.CONFLICT, "Conflict", message);
    }

    private static Stream<Arguments> statusesTheAppRaisesItself() {
        return Stream.of(
                Arguments.of("/test-only/already-paid", "The order is already paid"),
                Arguments.of("/test-only/already-paid-with-no-reason", "Conflict"));
    }

    /** A fault of the app's own code, and a mistake in the app that Spring finds when it is called:
     *  both are the same 500, with no word of what failed. */
    @ParameterizedTest
    @MethodSource("addressesThatFail")
    void aFaultOfTheAppIsAnswered500WithNoDetail(String path) {
        EntityExchangeResult<String> reply = http.get().uri(path).exchange().returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(reply.getResponseBody()).isEqualTo(FAULT_ANSWER);
        expectTheHeadersEveryReplyCarries(reply);
    }

    /** The fault goes to the log instead, in one line at error level with the fault attached, under
     *  the request's correlation id, with the method and the path and never the query text. */
    @ParameterizedTest
    @MethodSource("faultsOfTheApp")
    void aFaultOfTheAppIsLoggedOnceAtErrorWithTheFaultUnderTheRequestsId(
            String path, Class<? extends Exception> fault) {
        EntityExchangeResult<String> reply =
                http.get().uri(path + "?name=a-value-of-the-caller").exchange().returnResult(String.class);

        assertThat(warningsAndErrors.list).hasSize(1);
        ILoggingEvent line = warningsAndErrors.list.get(0);
        assertThat(line.getLevel()).isEqualTo(Level.ERROR);
        assertThat(line.getFormattedMessage()).isEqualTo("Unhandled error on GET " + path);
        assertThat(line.getThrowableProxy().getClassName()).isEqualTo(fault.getName());
        assertThat(line.getMDCPropertyMap())
                .containsEntry("CorrelationId", reply.getResponseHeaders().getFirst("X-Correlation-Id"));
    }

    private static Stream<String> addressesThatFail() {
        return Stream.of(FAULT_ADDRESS, ADDRESS_WITH_A_MISTAKE);
    }

    private static Stream<Arguments> faultsOfTheApp() {
        return Stream.of(
                Arguments.of(FAULT_ADDRESS, IllegalStateException.class),
                Arguments.of(ADDRESS_WITH_A_MISTAKE, MissingPathVariableException.class));
    }

    @Test
    void anInvalidBodyIsStillAnswered400WithTheOffendingFields() {
        EntityExchangeResult<String> reply = http.post()
                .uri("/v1/echo")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\":\"\"}")
                .exchange()
                .returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(reply.getResponseBody()).isEqualTo(
                "{\"status\":400,\"error\":\"Bad Request\",\"message\":\"Validation failed\","
                        + "\"details\":[\"message: must not be blank\"]}");
        expectTheHeadersEveryReplyCarries(reply);
        assertThat(warningsAndErrors.list).isEmpty();
    }

    private void expectAnswer(
            EntityExchangeResult<String> reply, HttpStatus status, String error, String message) {
        assertThat(reply.getStatus()).isEqualTo(status);
        assertThat(reply.getResponseHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(reply.getResponseBody()).isEqualTo(
                "{\"status\":" + status.value() + ",\"error\":\"" + error + "\",\"message\":\"" + message
                        + "\",\"details\":[]}");
        expectTheHeadersEveryReplyCarries(reply);
        // A mistake in the call is no fault of the app: no warning and no error line
        assertThat(warningsAndErrors.list).isEmpty();
    }

    private static void expectTheHeadersEveryReplyCarries(EntityExchangeResult<String> reply) {
        assertThat(reply.getResponseHeaders().get("Cache-Control")).isEqualTo(List.of("no-store"));
        assertThat(reply.getResponseHeaders().getFirst("X-Correlation-Id")).isNotBlank();
    }
}
