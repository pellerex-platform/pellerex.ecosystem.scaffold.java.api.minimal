package acceptancetests.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.pellerex.testing.acceptance.AcceptanceConstants.TestTags;
import com.pellerex.testing.acceptance.TestRun;
import java.net.HttpURLConnection;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The health routes the platform asks to know the app has started, is alive and is ready.
 * Acceptance only: the platform's probes reach a deployed app directly, while a request through the
 * platform's gateway to a health route gets the gateway's own answer. So these routes can be tested
 * only where the pack reaches the app directly, on a local copy.
 */
@Tag(TestTags.ACCEPTANCE)
class HealthRouteTests {

    private static final List<String> HEALTH_ROUTES = List.of("health/startup", "health/live", "health/ready");

    @Test
    void The_app_answers_healthy_on_its_three_health_routes() throws Exception {
        for (String route : HEALTH_ROUTES) {
            System.out.println("Asking " + route + " whether the app is healthy");
            HttpResponse<String> reply = TestRun.client().get(route);

            assertEquals(HttpURLConnection.HTTP_OK, reply.statusCode());
            assertEquals("Healthy", reply.body());
        }
    }
}
