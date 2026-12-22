package com.pellerex.api.model;

/**
 * The answer of {@code GET /health/database}: one word, {@code reached}, {@code not-reached} or
 * {@code none} ({@code DatabaseReach}). It never holds an error, a server name, a database name or
 * the connection string.
 */
public record DatabaseReachResponse(String database) {
}
