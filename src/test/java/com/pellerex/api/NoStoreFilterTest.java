package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Every reply of the running app says Cache-Control: no-store and nothing else about caching,
 *  whatever answers it: a health address, a sample route, an unknown route, an error answered by
 *  GlobalExceptionHandler, or Spring's error page. Served over a real port, so the error page is
 *  reached the way Tomcat reaches it. */
@AutoConfigureRestTestClient
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(NoStoreFilterTest.NotFoundThroughTheErrorPage.class)
class NoStoreFilterTest {

    @Autowired
    private RestTestClient http;

    /** A route only this test has: it answers 404 through Spring's error page, the way Spring
     *  answers a not found it raises itself. */
    @RestController
    static class NotFoundThroughTheErrorPage {

        @GetMapping("/test-only/not-found")
        void answer(HttpServletResponse response) throws IOException {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health/startup", "/health/live", "/health/ready", "/health/database"})
    void reply_CarriesNoStore_WhenAHealthAddressAnswers(String path) {
        expectNoStore(http.get().uri(path).exchange().returnResult(String.class));
    }

    @Test
    void reply_CarriesNoStore_WhenTheSampleRouteAnswers() {
        EntityExchangeResult<String> reply = http.get().uri("/v1/hello").exchange().returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.OK);
        expectNoStore(reply);
    }

    @Test
    void reply_CarriesNoStore_WhenTheRouteDoesNotExist() {
        expectNoStore(http.get().uri("/no-such-route").exchange().returnResult(String.class));
    }

    @Test
    void reply_CarriesNoStore_WhenGlobalExceptionHandlerAnswersAnInvalidBody() {
        EntityExchangeResult<String> reply = http.post()
                .uri("/v1/echo")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\":\"\"}")
                .exchange()
                .returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(reply.getResponseBody()).contains("Validation failed");
        expectNoStore(reply);
    }

    @Test
    void reply_CarriesNoStore_WhenSpringErrorPageAnswersNotFound() {
        EntityExchangeResult<String> reply =
                http.get().uri("/test-only/not-found").exchange().returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        // The body is the error page's own, so the reply came through the error dispatch
        assertThat(reply.getResponseBody()).contains("\"path\":\"/test-only/not-found\"");
        expectNoStore(reply);
    }

    private static void expectNoStore(EntityExchangeResult<String> reply) {
        // Written out on purpose: a change to the header's words must fail a test
        assertThat(reply.getResponseHeaders().get("Cache-Control")).containsExactly("no-store");
        assertThat(reply.getResponseHeaders().containsHeader("Pragma")).isFalse();
        assertThat(reply.getResponseHeaders().containsHeader("Expires")).isFalse();
    }
}
