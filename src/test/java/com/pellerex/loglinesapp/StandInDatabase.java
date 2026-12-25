package com.pellerex.loglinesapp;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * A database stood in for behind Java's own database interfaces, so a call to it is a database call to
 * the telemetry agent, with no database and no driver on the machine running the tests. A query
 * answers nothing, and {@link #FAILING_QUERY} fails with the longest stack a test needs.
 *
 * <p>The interfaces below are not public on purpose: Java then makes their stand-ins in this package,
 * and the agent, which reads no class of Java's own, reads these.
 */
final class StandInDatabase {

    /** The query that fails, with a broken character in its message and a stack of at least {@link LongStack#CHARACTERS} characters. */
    static final String FAILING_QUERY = "SELECT failing FROM orders";

    interface StandInConnection extends Connection {}

    interface StandInStatement extends Statement {}

    interface StandInMetaData extends DatabaseMetaData {}

    private StandInDatabase() {}

    /** Runs one query, as an app does: a connection, a statement, the query. */
    static void run(String query) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.executeQuery(query);
        }
    }

    private static Connection connect() {
        DatabaseMetaData metaData = standIn(StandInMetaData.class, (self, method, arguments) ->
                method.getName().equals("getURL") ? "jdbc:sqlserver://orders-database:1433;databaseName=orders" : nothing(method.getReturnType()));
        return standIn(StandInConnection.class, (self, method, arguments) -> switch (method.getName()) {
            case "createStatement" -> statementOf((Connection) self);
            case "getMetaData" -> metaData;
            case "hashCode" -> System.identityHashCode(self);
            case "equals" -> self == arguments[0];
            default -> nothing(method.getReturnType());
        });
    }

    private static Statement statementOf(Connection connection) {
        return standIn(StandInStatement.class, (self, method, arguments) -> switch (method.getName()) {
            case "executeQuery" -> answer((String) arguments[0]);
            case "getConnection" -> connection;
            case "hashCode" -> System.identityHashCode(self);
            case "equals" -> self == arguments[0];
            default -> nothing(method.getReturnType());
        });
    }

    private static ResultSet answer(String query) throws SQLException {
        if (query.equals(FAILING_QUERY)) {
            throw LongStack.on(new SQLException(AppWithLinesAndCalls.BROKEN_TEXT));
        }
        return null;
    }

    private static <T> T standIn(Class<T> type, InvocationHandler answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, answers));
    }

    /** What a call with nothing to say returns: false or 0 where Java needs a value, else null. */
    private static Object nothing(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        return type == int.class ? (Object) 0 : type == long.class ? (Object) 0L : null;
    }
}
