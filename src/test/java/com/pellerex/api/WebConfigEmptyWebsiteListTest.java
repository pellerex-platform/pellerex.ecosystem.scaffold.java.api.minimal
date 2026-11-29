package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.pellerex.api.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** With the website list the template ships (empty), the app starts and sends no origin header
 *  to a browser, whichever website the call comes from. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class WebConfigEmptyWebsiteListTest {

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private AppProperties appProperties;

    @Test
    void appStart_Succeeds_WhenTheWebsiteListIsEmpty() {
        assertThat(appProperties.getAllowedOrigins()).isEmpty();
        // Started and serving: the startup address answers, Healthy or not yet
        assertThat(http.getForEntity("/health/startup", String.class).getStatusCode().value())
                .isIn(200, 503);
    }

    @Test
    void reply_CarriesNoOriginHeader_WhenTheWebsiteListIsEmpty() {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin("https://example.com");

        ResponseEntity<String> reply =
                http.exchange("/v1/hello", HttpMethod.GET, new HttpEntity<>(headers), String.class);

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getHeaders()).doesNotContainKey("Access-Control-Allow-Origin");
    }

    @Test
    void browserCheckBeforeACall_GetsNoOriginHeader_WhenTheWebsiteListIsEmpty() {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin("https://example.com");
        headers.setAccessControlRequestMethod(HttpMethod.POST);

        ResponseEntity<String> reply =
                http.exchange("/v1/echo", HttpMethod.OPTIONS, new HttpEntity<>(headers), String.class);

        assertThat(reply.getHeaders()).doesNotContainKey("Access-Control-Allow-Origin");
    }
}
