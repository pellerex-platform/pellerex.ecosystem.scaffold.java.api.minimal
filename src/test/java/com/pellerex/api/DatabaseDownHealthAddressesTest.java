package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.pellerex.api.health.HealthCheck;
import com.pellerex.api.health.HealthTester;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * A database that is down never restarts the app's copies or takes them out of service: the
 * database check is not part of the health test, so startup, live and ready answer as before while
 * /health/database answers not-reached. The whole app runs over a real port, with a connection
 * string, in Pellerex's form, whose server refuses every connection.
 */
@AutoConfigureRestTestClient
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class DatabaseDownHealthAddressesTest {

    @Autowired
    private RestTestClient http;

    @Autowired
    private HealthTester healthTester;

    @Autowired
    private ApplicationContext app;

    /** Nothing listens on port 1 of this machine, so every connection to it is refused. */
    @DynamicPropertySource
    static void aDatabaseThatIsDown(DynamicPropertyRegistry properties) {
        properties.add("DbConnectionString", () -> "Server=tcp:127.0.0.1,1;Initial Catalog=orders;"
                + "Persist Security Info=False;User ID=orders-user;Password=an-invented-password;"
                + "MultipleActiveResultSets=True;Encrypt=True;TrustServerCertificate=False;Connection Timeout=30;");
    }

    /** Waits up to 5 seconds for the first health test of the app that has just started. */
    private void waitForTheFirstTest() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!healthTester.started() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    @Test
    void databaseAddress_AnswersNotReached_WhenTheDatabaseIsDown() {
        EntityExchangeResult<String> reply =
                http.get().uri("/health/database").exchange().returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(reply.getResponseHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(reply.getResponseBody()).isEqualTo("{\"database\":\"not-reached\"}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health/startup", "/health/live", "/health/ready"})
    void healthAddress_AnswersHealthyAsBefore_WhenTheDatabaseIsDown(String path) throws InterruptedException {
        waitForTheFirstTest();
        assertThat(http.get().uri("/health/database").exchange().returnResult(String.class).getStatus())
                .as("the database has just been asked, and is down")
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        EntityExchangeResult<String> reply = http.get().uri(path).exchange().returnResult(String.class);

        assertThat(reply.getStatus()).isEqualTo(HttpStatus.OK);
        assertThat(reply.getResponseBody()).isEqualTo("Healthy");
    }

    /** The health test runs every HealthCheck bean: an app with a database still has none. */
    @Test
    void healthTest_HasNothingToTest_WhenTheAppHasADatabase() {
        assertThat(app.getBeansOfType(HealthCheck.class)).isEmpty();
    }
}
