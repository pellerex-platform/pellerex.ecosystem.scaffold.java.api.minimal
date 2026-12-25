package com.pellerex.api.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import com.pellerex.api.config.AppSecrets;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

/**
 * The database check: what it answers, the one line it writes, and how it reads the connection
 * string Pellerex gives the app. The build has no SQL Server, so a database that answers is a
 * stand-in; a server that refuses and one that never answers are real sockets on this machine,
 * reached through the real driver.
 */
class DatabaseReachTesterTest {

    /** An invented password, looked for in every line: it holds an equals sign, as Pellerex's may. */
    private static final String PASSWORD = "an-invented=password-7Qx";

    private final Logger testerLogger = (Logger) LoggerFactory.getLogger(DatabaseReachTester.class);
    private final ListAppender<ILoggingEvent> written = new ListAppender<>();

    @BeforeEach
    void captureLines() {
        written.start();
        testerLogger.addAppender(written);
    }

    @AfterEach
    void stopCapturing() {
        testerLogger.detachAppender(written);
    }

    /** The connection string in the form EngineeringOps writes it, for a server at this address. */
    private static String pellerexForm(String server) {
        return "Server=tcp:" + server + ";Initial Catalog=orders;Persist Security Info=False;"
                + "User ID=orders-user;Password=" + PASSWORD + ";MultipleActiveResultSets=True;"
                + "Encrypt=True;TrustServerCertificate=False;Connection Timeout=30;";
    }

    /** A tester that reaches the database through the real driver, with a short time limit. */
    private static DatabaseReachTester realDriver(String connectionString, Duration timeLimit) {
        return new DatabaseReachTester(
                new AppSecrets(connectionString), DatabaseReachTester::readConnectionString, timeLimit);
    }

    /** A tester whose database is the given stand-in, whatever the connection string says. */
    private static DatabaseReachTester standIn(DataSource database) {
        return new DatabaseReachTester(
                new AppSecrets(pellerexForm("orders-db.database.windows.net,1433")),
                connectionString -> database,
                Duration.ofSeconds(5));
    }

    /** The one line a single question wrote. */
    private ILoggingEvent onlyLine() {
        assertThat(written.list).as("one line per question").hasSize(1);
        return written.list.get(0);
    }

    /** The line holds neither the connection string nor its password, whatever failed. */
    private void expectNoSecretIn(ILoggingEvent line, String connectionString) {
        assertThat(line.getFormattedMessage()).doesNotContain(PASSWORD).doesNotContain(connectionString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void anAppWithNoConnectionStringAnswersThatItHasNoDatabaseAndWritesNoLine(String connectionString) {
        DatabaseReach reach = realDriver(connectionString, Duration.ofSeconds(5)).test();

        assertThat(reach).isEqualTo(DatabaseReach.NONE);
        assertThat(written.list).as("the call's request line shows it").isEmpty();
    }

    @Test
    void aDatabaseThatAnswersTheReadOnlyQueryIsReachedAndNoLineIsWritten() throws SQLException {
        DataSource database = mock(DataSource.class, RETURNS_DEEP_STUBS);

        DatabaseReach reach = standIn(database).test();

        assertThat(reach).isEqualTo(DatabaseReach.REACHED);
        assertThat(written.list).as("the call's request line shows it").isEmpty();
        Connection connection = database.getConnection();
        Statement statement = connection.createStatement();
        verify(statement).setQueryTimeout(5);
        verify(statement).executeQuery("SELECT 1");
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    void aServerThatRefusesTheConnectionIsNotReachedAndTheLineGivesTheDriversState() {
        // Nothing listens on port 1 of this machine, so the driver's connection is refused at once
        String connectionString = pellerexForm("127.0.0.1,1");

        DatabaseReach reach = realDriver(connectionString, Duration.ofSeconds(5)).test();

        assertThat(reach).isEqualTo(DatabaseReach.NOT_REACHED);
        assertThat(onlyLine().getLevel()).isEqualTo(Level.WARN);
        // The driver failed by itself, with no number from SQL Server: 08S01 is its state for no connection
        assertThat(onlyLine().getFormattedMessage())
                .isEqualTo("Database check: the database was not reached (SQL state 08S01)");
        expectNoSecretIn(onlyLine(), connectionString);
    }

    @Test
    void aServerThatNeverAnswersIsNotReachedOnceTheTimeLimitIsUp() throws Exception {
        // The machine takes the connection into the socket's queue, and nothing ever answers on it
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            String connectionString = pellerexForm("127.0.0.1," + silent.getLocalPort());
            Duration timeLimit = Duration.ofSeconds(2);
            long start = System.nanoTime();

            DatabaseReach reach = realDriver(connectionString, timeLimit).test();

            // The driver gives up by itself only once the tester's usual limit is up, so an answer
            // before then came from the shorter limit given here, however slow the machine is
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
                    .as("answered at the time limit, before the driver's own")
                    .isGreaterThanOrEqualTo(timeLimit.toMillis())
                    .isLessThan(DatabaseReachTester.TIME_LIMIT.toMillis());
            assertThat(reach).isEqualTo(DatabaseReach.NOT_REACHED);
            assertThat(onlyLine().getLevel()).isEqualTo(Level.WARN);
            assertThat(onlyLine().getFormattedMessage())
                    .isEqualTo("Database check: the database did not answer within 2 seconds");
            expectNoSecretIn(onlyLine(), connectionString);
        }
    }

    /**
     * A question that is still waiting when its time is up is interrupted. On a slow machine the time
     * can be up before the question has been asked: it is then never asked, so nothing is left waiting.
     */
    @Test
    void aQuestionThatRunsOutOfTimeIsNotLeftWaiting() throws Exception {
        AtomicBoolean asked = new AtomicBoolean(false);
        CountDownLatch interrupted = new CountDownLatch(1);
        DataSource hanging = mock(DataSource.class);
        when(hanging.getConnection()).thenAnswer(call -> {
            asked.set(true);
            try {
                Thread.sleep(Duration.ofMinutes(1));
            } catch (InterruptedException stopped) {
                interrupted.countDown();
            }
            throw new SQLException("stopped");
        });
        DatabaseReachTester tester = new DatabaseReachTester(
                new AppSecrets(pellerexForm("orders-db,1433")), connectionString -> hanging, Duration.ofSeconds(1));

        assertThat(tester.test()).isEqualTo(DatabaseReach.NOT_REACHED);
        // Waits for the interrupt first, so a question asked at the last moment is not missed
        assertThat(interrupted.await(5, TimeUnit.SECONDS) || !asked.get())
                .as("the question was interrupted, or never asked")
                .isTrue();
    }

    /** The app shuts down while a question waits: the question stops and the stop is kept for the app. */
    @Test
    void aQuestionStoppedAsTheAppShutsDownIsNotReached() throws Exception {
        DataSource hanging = mock(DataSource.class);
        when(hanging.getConnection()).thenAnswer(call -> {
            Thread.sleep(Duration.ofMinutes(1));
            return null;
        });
        DatabaseReachTester tester = new DatabaseReachTester(
                new AppSecrets(pellerexForm("orders-db,1433")), connectionString -> hanging, Duration.ofSeconds(5));

        Thread.currentThread().interrupt();
        DatabaseReach reach = tester.test();
        boolean stopKept = Thread.interrupted();

        assertThat(reach).isEqualTo(DatabaseReach.NOT_REACHED);
        assertThat(stopKept).as("the thread is still told to stop").isTrue();
        assertThat(onlyLine().getFormattedMessage())
                .isEqualTo("Database check: the database was not reached"
                        + " (the question was stopped as the app shut down)");
    }

    /** SQL Server's text for a refused sign-in names the user, so the line gives only its number. */
    @Test
    void aRefusedSignInIsWrittenByItsSqlErrorNumberWithoutTheUser() throws SQLException {
        DataSource refusing = mock(DataSource.class);
        when(refusing.getConnection())
                .thenThrow(new SQLException("Login failed for user 'orders-user'.", "S0001", 18456));

        DatabaseReach reach = standIn(refusing).test();

        assertThat(reach).isEqualTo(DatabaseReach.NOT_REACHED);
        assertThat(onlyLine().getFormattedMessage())
                .isEqualTo("Database check: the database was not reached (SQL error 18456)");
    }

    @Test
    void aSqlFailureWithNoNumberAndNoStateIsNamedByItsKind() throws SQLException {
        DataSource refusing = mock(DataSource.class);
        when(refusing.getConnection()).thenThrow(new SQLException("Login failed for user 'orders-user'."));

        standIn(refusing).test();

        assertThat(onlyLine().getFormattedMessage())
                .isEqualTo("Database check: the database was not reached (SQLException)");
    }

    /** A failure that is not SQL's is named by its kind too, and its text is left out. */
    @Test
    void anyOtherFailureIsNamedByItsKindWithoutItsText() throws SQLException {
        DataSource failing = mock(DataSource.class);
        when(failing.getConnection()).thenThrow(new IllegalStateException("password " + PASSWORD + " refused"));

        standIn(failing).test();

        assertThat(onlyLine().getFormattedMessage())
                .isEqualTo("Database check: the database was not reached (IllegalStateException)");
    }

    /** A string the check cannot read is not reached, and its line quotes no part of the string:
     *  a port that is not a number, or no server, database, user or password. */
    @ParameterizedTest
    @ValueSource(strings = {
            "Server=tcp:orders-db,not-a-port;Initial Catalog=orders;User ID=orders-user;Password=" + PASSWORD + ";",
            "Initial Catalog=orders;User ID=orders-user;Password=" + PASSWORD + ";",
            "Server=tcp:,1433;Initial Catalog=orders;User ID=orders-user;Password=" + PASSWORD + ";",
            "Server=tcp:orders-db,1433;User ID=orders-user;Password=" + PASSWORD + ";",
            "Server=tcp:orders-db,1433;Initial Catalog=orders;Password=" + PASSWORD + ";",
            "Server=tcp:orders-db,1433;Initial Catalog=orders;User ID=orders-user;Password=;"})
    void aConnectionStringThatCannotBeReadIsNotReachedAndTheLineQuotesNoneOfIt(String connectionString) {
        DatabaseReach reach = realDriver(connectionString, Duration.ofSeconds(5)).test();

        assertThat(reach).isEqualTo(DatabaseReach.NOT_REACHED);
        assertThat(onlyLine().getLevel()).isEqualTo(Level.WARN);
        assertThat(onlyLine().getFormattedMessage())
                .isEqualTo("Database check: the database was not reached (the connection string could not be read)");
        expectNoSecretIn(onlyLine(), connectionString);
    }

    @Test
    void theConnectionStringEngineeringOpsWritesIsReadIntoTheDriversSettings() {
        SQLServerDataSource database =
                DatabaseReachTester.readConnectionString(pellerexForm("orders-db.database.windows.net,1433"));

        assertThat(database.getServerName()).isEqualTo("orders-db.database.windows.net");
        assertThat(database.getPortNumber()).isEqualTo(1433);
        assertThat(database.getDatabaseName()).isEqualTo("orders");
        assertThat(database.getUser()).isEqualTo("orders-user");
        assertThat(database.getEncrypt()).isEqualTo("True");
        assertThat(database.getTrustServerCertificate()).isFalse();
        assertThat(database.getLoginTimeout()).as("the driver's own limit, in seconds").isEqualTo(5);
    }

    @Test
    void theLocalConnectionStringTheSetupScriptWritesIsReadIntoTheDriversSettings() {
        SQLServerDataSource database = DatabaseReachTester.readConnectionString(
                "Server=localhost;Database=orders;User Id=sa;Password=Your_password123;TrustServerCertificate=True;");

        assertThat(database.getServerName()).isEqualTo("localhost");
        assertThat(database.getPortNumber()).as("SQL Server's own port").isEqualTo(1433);
        assertThat(database.getDatabaseName()).isEqualTo("orders");
        assertThat(database.getUser()).isEqualTo("sa");
        assertThat(database.getTrustServerCertificate()).isTrue();
    }

    @Test
    void aValueIsReadWholeWhenItHoldsAnEqualsSign() {
        SQLServerDataSource database = DatabaseReachTester.readConnectionString(
                "server=orders-db;initial catalog=a=b;user id=orders-user;password=" + PASSWORD);

        assertThat(database.getServerName()).as("a name in lower case").isEqualTo("orders-db");
        assertThat(database.getDatabaseName()).isEqualTo("a=b");
    }

    @Test
    void aPartWithNoEqualsSignIsLeftOut() {
        SQLServerDataSource database =
                DatabaseReachTester.readConnectionString(
                        "Server=orders-db;;not-a-setting;Database=orders;User Id=sa;Password=" + PASSWORD);

        assertThat(database.getServerName()).isEqualTo("orders-db");
        assertThat(database.getDatabaseName()).isEqualTo("orders");
    }

    /** Pellerex's move job waits for these, so a change must fail a test. */
    @Test
    void aQuestionIsOneReadOnlyQueryWithFiveSeconds() {
        assertThat(DatabaseReachTester.TIME_LIMIT).isEqualTo(Duration.ofSeconds(5));
        assertThat(DatabaseReachTester.QUERY).isEqualTo("SELECT 1");
    }

    /** The health test runs every HealthCheck bean, so the database check must not be one. */
    @Test
    void theDatabaseCheckIsNotAHealthCheck() {
        assertThat(HealthCheck.class.isAssignableFrom(DatabaseReachTester.class)).isFalse();
    }
}
