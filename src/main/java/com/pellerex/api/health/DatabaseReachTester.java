package com.pellerex.api.health;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import com.pellerex.api.config.AppSecrets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Answers whether the app reaches its database, for {@code GET /health/database}
 * ({@code HealthController}). Before Pellerex's move job moves an app's compute to its other cloud,
 * it asks the app's copy there this question (plan step 1420).
 *
 * <p>Each question opens a new connection to the database the app's connection string names, runs
 * one read-only query, {@code SELECT 1}, and closes the connection, all within 5 seconds. A
 * question that does not reach the database writes one warning line saying why, in the words every
 * API template writes; why is in that line only, never in the answer. The line never holds the
 * connection string, the user or the password: it gives SQL Server's error number, or the driver's
 * SQL state, never their text, since SQL Server's texts name the user and some the caller's
 * address. One that reaches it, or finds no connection string, writes none: the call's request
 * line shows it ({@code CorrelationIdFilter}).
 *
 * <p>It is not a {@link HealthCheck}, so the health test never runs it: a database that is down
 * never restarts the app's copies or takes them out of service. Only Pellerex's move job is meant
 * to ask it, and refusing everyone else is the front door's job (ProxyApi), so the app itself
 * checks no caller.
 */
@Component
public class DatabaseReachTester {

    /** How long one question may take. A database that has not answered by then is not reached. */
    static final Duration TIME_LIMIT = Duration.ofSeconds(5);

    /** The one read-only query a question runs. */
    static final String QUERY = "SELECT 1";

    /**
     * The driver's own limits for signing in and for the query, so a question that ran out of
     * time stops by itself soon after, rather than after the driver's default of 30 seconds.
     */
    private static final int DRIVER_TIME_LIMIT_SECONDS = (int) TIME_LIMIT.toSeconds();

    private static final Logger log = LoggerFactory.getLogger(DatabaseReachTester.class);

    private final AppSecrets appSecrets;
    private final Function<String, DataSource> databaseFor;
    private final Duration timeLimit;
    // A question that runs out of time holds only a virtual thread, until the driver's limits end it
    private final ExecutorService questionRunner = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public DatabaseReachTester(AppSecrets appSecrets) {
        this(appSecrets, DatabaseReachTester::readConnectionString, TIME_LIMIT);
    }

    DatabaseReachTester(
            AppSecrets appSecrets, Function<String, DataSource> databaseFor, Duration timeLimit) {
        this.appSecrets = appSecrets;
        this.databaseFor = databaseFor;
        this.timeLimit = timeLimit;
    }

    /** Asks the app's database the read-only query and says whether it answered in time. */
    public DatabaseReach test() {
        if (!this.appSecrets.hasDbConnectionString()) {
            return DatabaseReach.NONE;
        }

        DataSource database;
        try {
            database = this.databaseFor.apply(this.appSecrets.getDbConnectionString());
        } catch (IllegalArgumentException unreadable) {
            // What went wrong could quote part of the connection string, so the line says only this
            return answerNotReached("the connection string could not be read");
        }

        Future<Void> answer = this.questionRunner.submit(() -> {
            askQuery(database);
            return null;
        });
        try {
            answer.get(this.timeLimit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            answer.cancel(true);
            log.warn("Database check: the database did not answer within {} seconds", this.timeLimit.toSeconds());
            return DatabaseReach.NOT_REACHED;
        } catch (ExecutionException failed) {
            // The database is outside the app, so what the driver throws is the answer, not an error of the app
            return answerNotReached(describeFailure(failed.getCause()));
        } catch (InterruptedException stopped) {
            // The app is shutting down while the question runs
            answer.cancel(true);
            Thread.currentThread().interrupt();
            return answerNotReached("the question was stopped as the app shut down");
        }

        return DatabaseReach.REACHED;
    }

    /**
     * The driver's settings for a connection string in the form Pellerex writes it, SQL Server's
     * ADO.NET form, which the Java driver does not read:
     * {@code Server=tcp:host,1433;Initial Catalog=orders;User ID=orders-user;Password=...;Encrypt=True;
     * TrustServerCertificate=False;Connection Timeout=30;}. EngineeringOps writes that one (its
     * database connection string pattern), and {@code start/setup-secrets.sh} writes a local one with
     * {@code Database} and {@code User Id}. Names are read in any case. A value runs from the first
     * {@code =} of its part to the next {@code ;}, so a password may hold {@code =}; the passwords
     * EngineeringOps makes never hold {@code ;}. The other parts, Connection Timeout among them, are
     * left out: the check has its own time limit.
     *
     * @throws IllegalArgumentException when the string names no server, database, user or password,
     *     or its port is not a number
     */
    static SQLServerDataSource readConnectionString(String connectionString) {
        Map<String, String> parts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String part : connectionString.split(";")) {
            int equals = part.indexOf('=');
            if (equals > 0) {
                parts.put(part.substring(0, equals).trim(), part.substring(equals + 1).trim());
            }
        }

        SQLServerDataSource database = new SQLServerDataSource();
        setServer(database, parts.getOrDefault("Server", ""));
        // The check asks the database the string names, as its own user: without them it would ask another
        database.setDatabaseName(
                requireValue(parts.getOrDefault("Initial Catalog", parts.get("Database")), "database"));
        database.setUser(requireValue(parts.get("User ID"), "user"));
        database.setPassword(requireValue(parts.get("Password"), "password"));
        Optional.ofNullable(parts.get("Encrypt")).ifPresent(database::setEncrypt);
        Optional.ofNullable(parts.get("TrustServerCertificate"))
                .ifPresent(trust -> database.setTrustServerCertificate(Boolean.parseBoolean(trust)));
        database.setLoginTimeout(DRIVER_TIME_LIMIT_SECONDS);
        return database;
    }

    /** The server part, {@code tcp:host,1433}, {@code host,1433} or {@code host}, as host and port. */
    private static void setServer(SQLServerDataSource database, String server) {
        String address = server.regionMatches(true, 0, "tcp:", 0, 4) ? server.substring(4) : server;
        int comma = address.indexOf(',');
        database.setServerName(requireValue((comma < 0 ? address : address.substring(0, comma)).trim(), "server"));
        if (comma >= 0) {
            database.setPortNumber(Integer.parseInt(address.substring(comma + 1).trim()));
        }
    }

    /** The value of a part the check cannot do without, such as the database's name. */
    private static String requireValue(String value, String part) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("The connection string names no " + part);
        }

        return value;
    }

    /** Opens a new connection, runs the read-only query, and closes the connection. */
    private static void askQuery(DataSource database) throws SQLException {
        try (Connection connection = database.getConnection();
                Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(DRIVER_TIME_LIMIT_SECONDS);
            statement.executeQuery(QUERY);
        }
    }

    /**
     * Why a question failed, with no text of the failure: SQL Server's error number when the server
     * answered with one ({@code SQL error 18456}, a refused sign-in), else the driver's SQL state
     * when the driver failed by itself ({@code SQL state 08S01}, no connection), else the kind of
     * failure.
     */
    private static String describeFailure(Throwable failure) {
        if (failure instanceof SQLException sqlFailure && sqlFailure.getErrorCode() > 0) {
            return "SQL error " + sqlFailure.getErrorCode();
        }

        if (failure instanceof SQLException sqlFailure && sqlFailure.getSQLState() != null) {
            return "SQL state " + sqlFailure.getSQLState();
        }

        return failure.getClass().getSimpleName();
    }

    /** Writes the line of a question that did not reach the database, and says so. */
    private static DatabaseReach answerNotReached(String why) {
        log.warn("Database check: the database was not reached ({})", why);
        return DatabaseReach.NOT_REACHED;
    }
}
