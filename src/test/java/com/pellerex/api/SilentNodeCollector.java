package com.pellerex.api;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A node collector that takes the agent's connection and then never answers, as a hung one does. */
final class SilentNodeCollector implements AutoCloseable {

    private final ServerSocket socket = new ServerSocket(0);
    private final List<Socket> connections = new CopyOnWriteArrayList<>();

    SilentNodeCollector() throws IOException {
        Thread.ofVirtual().start(() -> {
            while (!socket.isClosed()) {
                try {
                    connections.add(socket.accept());
                } catch (IOException closed) {
                    // The test is over
                }
            }
        });
    }

    String address() {
        return "http://127.0.0.1:" + socket.getLocalPort();
    }

    int connectionsTaken() {
        return connections.size();
    }

    @Override
    public void close() throws IOException {
        socket.close();
        for (Socket connection : connections) {
            connection.close();
        }
    }
}
