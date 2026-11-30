package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

/** With one website on the list, a browser call from that website gets its origin header, with
 *  any method and any header and never credentials, and a call from any other website is refused
 *  without one. */
@AutoConfigureRestTestClient
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "app.allowed-origins=" + WebConfigOneWebsiteListedTest.LISTED_WEBSITE)
class WebConfigOneWebsiteListedTest {

    static final String LISTED_WEBSITE = "https://www.example.com";

    @Autowired
    private RestTestClient http;

    @Test
    void reply_CarriesTheOriginHeader_WhenTheWebsiteIsListed() {
        EntityExchangeResult<String> reply = getHelloFrom(LISTED_WEBSITE);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getResponseHeaders().getAccessControlAllowOrigin()).isEqualTo(LISTED_WEBSITE);
        assertThat(reply.getResponseHeaders().containsHeader("Access-Control-Allow-Credentials")).isFalse();
    }

    /** Spring refuses a browser call from a website not on the list, so the app's answer is not
     *  served to it at all. */
    @Test
    void reply_IsRefusedWithoutAnOriginHeader_WhenTheWebsiteIsNotListed() {
        EntityExchangeResult<String> reply = getHelloFrom("https://other.example.com");

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(reply.getResponseHeaders().containsHeader("Access-Control-Allow-Origin")).isFalse();
    }

    @Test
    void browserCheckBeforeACall_AllowsAnyMethodAndAnyHeaderWithoutCredentials_WhenTheWebsiteIsListed() {
        EntityExchangeResult<String> reply = http.options()
                .uri("/v1/echo")
                .headers(headers -> {
                    headers.setOrigin(LISTED_WEBSITE);
                    headers.setAccessControlRequestMethod(HttpMethod.DELETE);
                    headers.set("Access-Control-Request-Headers", "Authorization, X-Tenant-Note");
                })
                .exchange()
                .returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getResponseHeaders().getAccessControlAllowOrigin()).isEqualTo(LISTED_WEBSITE);
        assertThat(reply.getResponseHeaders().getAccessControlAllowMethods()).contains(HttpMethod.DELETE);
        assertThat(reply.getResponseHeaders().getAccessControlAllowHeaders())
                .containsExactlyInAnyOrder("Authorization", "X-Tenant-Note");
        assertThat(reply.getResponseHeaders().containsHeader("Access-Control-Allow-Credentials")).isFalse();
    }

    private EntityExchangeResult<String> getHelloFrom(String website) {
        return http.get()
                .uri("/v1/hello")
                .headers(headers -> headers.setOrigin(website))
                .exchange()
                .returnResult(String.class);
    }
}
