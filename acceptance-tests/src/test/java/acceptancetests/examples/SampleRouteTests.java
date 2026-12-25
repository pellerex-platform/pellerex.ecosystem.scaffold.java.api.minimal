package acceptancetests.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pellerex.testing.acceptance.AcceptanceConstants.TestTags;
import com.pellerex.testing.acceptance.TestRun;
import java.net.HttpURLConnection;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The app's sample route. Release and Acceptance: one light request that creates nothing, so it is
 * safe against the live app, and true wherever the app runs.
 */
@Tag(TestTags.RELEASE)
@Tag(TestTags.ACCEPTANCE)
class SampleRouteTests {

    private static final double SAMPLE_SCORE = 110;

    @Test
    void The_sample_route_answers_with_its_score() throws Exception {
        System.out.println("Asking the sample route for its score");
        HttpResponse<String> reply = TestRun.client().get("v1/hello");

        assertEquals(HttpURLConnection.HTTP_OK, reply.statusCode());
        assertEquals(SAMPLE_SCORE, new ObjectMapper().readTree(reply.body()).path("score").asDouble());
    }
}
