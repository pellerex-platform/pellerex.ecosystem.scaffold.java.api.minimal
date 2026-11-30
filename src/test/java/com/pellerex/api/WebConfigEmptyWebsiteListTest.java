package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.pellerex.api.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

/** With the website list the template ships (empty), the app starts and sends no origin header
 *  to a browser, whichever website the call comes from. */
@AutoConfigureRestTestClient
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class WebConfigEmptyWebsiteListTest {

    @Autowired
    private RestTestClient http;

    @Autowired
    private AppProperties appProperties;

    @Test
    void appStart_Succeeds_WhenTheWebsiteListIsEmpty() {
        assertThat(appProperties.getAllowedOrigins()).isEmpty();
        // Started and serving: the startup address answers, Healthy or not yet
        assertThat(http.get().uri("/health/startup").exchange().returnResult().getStatus().value())
                .isIn(200, 503);
    }

    @Test
    void reply_CarriesNoOriginHeader_WhenTheWebsiteListIsEmpty() {
        EntityExchangeResult<String> reply = http.get()
                .uri("/v1/hello")
                .headers(headers -> headers.setOrigin("https://example.com"))
                .exchange()
                .returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getResponseHeaders().containsHeader("Access-Control-Allow-Origin")).isFalse();
    }

    @Test
    void browserCheckBeforeACall_GetsNoOriginHeader_WhenTheWebsiteListIsEmpty() {
        EntityExchangeResult<String> reply = http.options()
                .uri("/v1/echo")
                .headers(headers -> {
                    headers.setOrigin("https://example.com");
                    headers.setAccessControlRequestMethod(HttpMethod.POST);
                })
                .exchange()
                .returnResult(String.class);

        assertThat(reply.getResponseHeaders().containsHeader("Access-Control-Allow-Origin")).isFalse();
    }
}
