package com.pellerex.api.health;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pellerex.api.config.AppSecrets;
import com.pellerex.api.controller.HealthController;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * GET /health/database answers one of three words, the same in every API template: reached (200),
 * not-reached (503) or none (200). The answer never holds an error, a server name, a database
 * name or the connection string, whatever failed: those go to the check's log line only.
 */
class DatabaseAddressTest {

    private static final String CONNECTION_STRING =
            "Server=tcp:orders-db.database.windows.net,1433;Initial Catalog=orders;"
                    + "User ID=orders-user;Password=an-invented-password;Encrypt=True;";

    private static MockMvc serve(DatabaseReachTester tester) {
        return MockMvcBuilders.standaloneSetup(new HealthController(new HealthTester(List.of()), tester))
                .build();
    }

    private static DatabaseReachTester testerWith(String connectionString, DataSource database) {
        return new DatabaseReachTester(
                new AppSecrets(connectionString), anyString -> database, Duration.ofSeconds(5));
    }

    private static void expect(DatabaseReachTester tester, int status, String answer) throws Exception {
        serve(tester).perform(get("/health/database"))
                .andExpect(status().is(status))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                // Written out on purpose: a change to the answer's words must fail a test
                .andExpect(content().json(answer, true));
    }

    @Test
    void databaseAddress_AnswersReached_WhenTheDatabaseAnswersTheQuery() throws Exception {
        expect(testerWith(CONNECTION_STRING, mock(DataSource.class, RETURNS_DEEP_STUBS)),
                200, "{\"database\":\"reached\"}");
    }

    @Test
    void databaseAddress_AnswersNone_WhenTheAppHasNoConnectionString() throws Exception {
        expect(testerWith("", mock(DataSource.class)), 200, "{\"database\":\"none\"}");
    }

    /** The driver's message names the server, the database and the user: none of it reaches the answer. */
    @Test
    void databaseAddress_AnswersNotReachedAndNothingElse_WhenTheDriverSaysWhy() throws Exception {
        DataSource refusing = mock(DataSource.class);
        when(refusing.getConnection()).thenThrow(new SQLException(
                "Cannot open database \"orders\" requested by the login. Login failed for user 'orders-user'"
                        + " on orders-db.database.windows.net"));

        expect(testerWith(CONNECTION_STRING, refusing), 503, "{\"database\":\"not-reached\"}");
    }

    @Test
    void databaseAddress_AnswersNotReachedAndNothingElse_WhenTheConnectionStringCannotBeRead() throws Exception {
        DatabaseReachTester tester = new DatabaseReachTester(
                new AppSecrets("Server=tcp:orders-db,not-a-port;Password=an-invented-password;"),
                DatabaseReachTester::readConnectionString,
                Duration.ofSeconds(5));

        expect(tester, 503, "{\"database\":\"not-reached\"}");
    }
}
