package acceptancetests.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.pellerex.testing.acceptance.AcceptanceConstants.TestTags;
import com.pellerex.testing.acceptance.AppClient;
import com.pellerex.testing.acceptance.TestData;
import com.pellerex.testing.acceptance.TestRun;
import java.net.HttpURLConnection;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A caller's correlation id, which ties every log line of its request together. Release only: it
 * guards the path a deployed caller's request takes, through the platform's gateway to the app and
 * back, so a support engineer can find a call in the logs by the id its caller holds. On a local copy
 * there is no gateway, and the sample route's test already covers the app.
 */
@Tag(TestTags.RELEASE)
class CorrelationIdTests {

    private static final String CORRELATION_ID_HEADER = "X-Correlation-Id";

    @Test
    void A_callers_correlation_id_comes_back_on_the_reply() throws Exception {
        // The id is named like a record the run creates, so the app's logs show the run's id.
        String correlationId = TestData.name("cid");
        System.out.println("Calling the sample route as " + correlationId);
        AppClient client = TestRun.client();
        HttpResponse<String> reply =
                client.send(client.request("v1/hello").header(CORRELATION_ID_HEADER, correlationId).build());

        assertEquals(HttpURLConnection.HTTP_OK, reply.statusCode());
        assertEquals(correlationId, String.join(", ", reply.headers().allValues(CORRELATION_ID_HEADER)));
    }
}
