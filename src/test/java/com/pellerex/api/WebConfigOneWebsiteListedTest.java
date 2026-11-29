package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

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

/** With one website on the list, a browser call from that website gets its origin header, with
 *  any method and any header and never credentials, and a call from any other website is refused
 *  without one. */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "app.allowed-origins=" + WebConfigOneWebsiteListedTest.LISTED_WEBSITE)
class WebConfigOneWebsiteListedTest {

    static final String LISTED_WEBSITE = "https://www.example.com";

    @Autowired
    private TestRestTemplate http;

    @Test
    void reply_CarriesTheOriginHeader_WhenTheWebsiteIsListed() {
        ResponseEntity<String> reply = getHelloFrom(LISTED_WEBSITE);

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getHeaders().getAccessControlAllowOrigin()).isEqualTo(LISTED_WEBSITE);
        assertThat(reply.getHeaders()).doesNotContainKey("Access-Control-Allow-Credentials");
    }

    /** Spring refuses a browser call from a website not on the list, so the app's answer is not
     *  served to it at all. */
    @Test
    void reply_IsRefusedWithoutAnOriginHeader_WhenTheWebsiteIsNotListed() {
        ResponseEntity<String> reply = getHelloFrom("https://other.example.com");

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(reply.getHeaders()).doesNotContainKey("Access-Control-Allow-Origin");
    }

    @Test
    void browserCheckBeforeACall_AllowsAnyMethodAndAnyHeaderWithoutCredentials_WhenTheWebsiteIsListed() {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(LISTED_WEBSITE);
        headers.setAccessControlRequestMethod(HttpMethod.DELETE);
        headers.set("Access-Control-Request-Headers", "Authorization, X-Tenant-Note");

        ResponseEntity<String> reply =
                http.exchange("/v1/echo", HttpMethod.OPTIONS, new HttpEntity<>(headers), String.class);

        assertThat(reply.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getHeaders().getAccessControlAllowOrigin()).isEqualTo(LISTED_WEBSITE);
        assertThat(reply.getHeaders().getAccessControlAllowMethods()).contains(HttpMethod.DELETE);
        assertThat(reply.getHeaders().getAccessControlAllowHeaders())
                .containsExactlyInAnyOrder("Authorization", "X-Tenant-Note");
        assertThat(reply.getHeaders()).doesNotContainKey("Access-Control-Allow-Credentials");
    }

    private ResponseEntity<String> getHelloFrom(String website) {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(website);

        return http.exchange("/v1/hello", HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }
}
