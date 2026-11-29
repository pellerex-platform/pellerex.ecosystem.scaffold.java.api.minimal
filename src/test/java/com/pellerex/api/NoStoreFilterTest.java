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
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Every reply of the running app says Cache-Control: no-store and nothing else about caching,
 *  whatever answers it: a health address, a sample route, an unknown route, an error answered by
 *  GlobalExceptionHandler, or Spring's error page. Served over a real port, so the error page is
 *  reached the way Tomcat reaches it. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(NoStoreFilterTest.NotFoundThroughTheErrorPage.class)
class NoStoreFilterTest {

    @Autowired
    private TestRestTemplate http;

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
    @ValueSource(strings = {"/health/startup", "/health/live", "/health/ready"})
    void reply_CarriesNoStore_WhenAHealthAddressAnswers(String path) {
        expectNoStore(http.getForEntity(path, String.class));
    }

    @Test
    void reply_CarriesNoStore_WhenTheSampleRouteAnswers() {
        ResponseEntity<String> reply = http.getForEntity("/v1/hello", String.class);

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.OK);
        expectNoStore(reply);
    }

    @Test
    void reply_CarriesNoStore_WhenTheRouteDoesNotExist() {
        expectNoStore(http.getForEntity("/no-such-route", String.class));
    }

    @Test
    void reply_CarriesNoStore_WhenGlobalExceptionHandlerAnswersAnInvalidBody() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<String> reply = http.postForEntity(
                "/v1/echo", new HttpEntity<>("{\"message\":\"\"}", headers), String.class);

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(reply.getBody()).contains("Validation failed");
        expectNoStore(reply);
    }

    @Test
    void reply_CarriesNoStore_WhenSpringErrorPageAnswersNotFound() {
        ResponseEntity<String> reply = http.getForEntity("/test-only/not-found", String.class);

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // The body is the error page's own, so the reply came through the error dispatch
        assertThat(reply.getBody()).contains("\"path\":\"/test-only/not-found\"");
        expectNoStore(reply);
    }

    private static void expectNoStore(ResponseEntity<String> reply) {
        // Written out on purpose: a change to the header's words must fail a test
        assertThat(reply.getHeaders().get("Cache-Control")).containsExactly("no-store");
        assertThat(reply.getHeaders()).doesNotContainKeys("Pragma", "Expires");
    }
}
