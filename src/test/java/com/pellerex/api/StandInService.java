package com.pellerex.api;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Another service, stood in for, that the app under test calls: it answers "items" to anything. */
final class StandInService implements AutoCloseable {

    private final HttpServer server;

    /** Open unless a test holds the answer. */
    private volatile CountDownLatch mayAnswer = new CountDownLatch(0);

    private final CountDownLatch aCallIsHeld = new CountDownLatch(1);

    private StandInService(HttpServer server) {
        this.server = server;
    }

    static StandInService start() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        StandInService service = new StandInService(server);
        server.createContext("/", exchange -> {
            service.waitUntilItMayAnswer();
            byte[] body = "items".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return service;
    }

    /** Holds every answer until {@link #answer()}, so the app's own call stays open meanwhile. */
    void holdItsAnswers() {
        mayAnswer = new CountDownLatch(1);
    }

    /** Whether the app's call has come in and waits for its answer. */
    boolean awaitTheHeldCall(Duration timeLimit) throws InterruptedException {
        return aCallIsHeld.await(timeLimit.toMillis(), TimeUnit.MILLISECONDS);
    }

    void answer() {
        mayAnswer.countDown();
    }

    private void waitUntilItMayAnswer() {
        if (mayAnswer.getCount() == 0) {
            return;
        }
        aCallIsHeld.countDown();
        try {
            mayAnswer.await();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    String address() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        // A held call would keep the server from stopping
        answer();
        server.stop(0);
    }
}
