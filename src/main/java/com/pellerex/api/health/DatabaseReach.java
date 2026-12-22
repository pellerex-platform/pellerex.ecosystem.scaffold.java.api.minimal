package com.pellerex.api.health;

/**
 * What the database check found ({@link DatabaseReachTester}), and the word {@code GET
 * /health/database} answers with for it. The words are the same in every API template (plan step
 * 1420, decided 2026-12-22), so Pellerex's move job reads one answer whatever language the app is
 * in.
 */
public enum DatabaseReach {

    /** The read-only query answered within the time limit. */
    REACHED("reached"),

    /** The connection or the query failed, or did not answer within the time limit. */
    NOT_REACHED("not-reached"),

    /** The app has no connection string, so it has no database to reach. */
    NONE("none");

    private final String word;

    DatabaseReach(String word) {
        this.word = word;
    }

    /** The word the answer carries, such as {@code not-reached}. */
    public String word() {
        return this.word;
    }
}
