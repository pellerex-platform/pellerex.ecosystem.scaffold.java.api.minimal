package com.pellerex.api;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Starts the app the way its image does, for the tests of the node collector path: start-app.sh, from
 * a folder laid out as /app is in the image, with the OpenTelemetry agent, its settings and the app's
 * extension to it beside the script under the names the Dockerfile gives them.
 *
 * <p>application.jar here only names the main class and the test's classpath (the app's classes and
 * libraries), not the layered jar the image extracts, which the tests' build has not made yet. The
 * test classes stay off it, so the app finds none of the other tests' own routes and settings, and
 * the main class's package alone is added.
 */
final class AppStartedAsTheImageStartsIt implements AutoCloseable {

    private static final Path START_SCRIPT = Path.of("start-app.sh");
    private static final Path OPENTELEMETRY_SETTINGS = Path.of("opentelemetry.properties");
    private static final Path OPENTELEMETRY_AGENT = Path.of("target/opentelemetry/opentelemetry-javaagent.jar");
    private static final Path AGENT_EXTENSION = Path.of("target/application-opentelemetry-agent-extension.jar");
    private static final Path TEST_CLASSES = Path.of("target/test-classes");

    /** Variables of the machine running the tests that would change how the app or its agent starts. */
    private static final List<String> VARIABLES_LEFT_OUT = List.of(
            "OTEL_", "APPLICATIONINSIGHTS_", "SPRING_", "SERVER_", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS");

    private static final Duration START_TIME_LIMIT = Duration.ofSeconds(90);

    /** How long one call may take. */
    private static final Duration CALL_TIME_LIMIT = Duration.ofSeconds(10);

    /** More than the app can take when it does as it should: 20 seconds for its open calls, 10 for its last sends. */
    private static final Duration STOP_TIME_LIMIT = Duration.ofSeconds(60);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Process app;
    private final Path output;
    private final int port;

    private AppStartedAsTheImageStartsIt(Process app, Path output, int port) {
        this.app = app;
        this.output = output;
        this.port = port;
    }

    /** Skips the test when the build has not made the agent's files, as a build with only pom.xml and src/ has not. */
    static void assumeTheImageFilesAreInThisBuild() {
        for (Path file : List.of(START_SCRIPT, OPENTELEMETRY_SETTINGS, OPENTELEMETRY_AGENT, AGENT_EXTENSION)) {
            assumeTrue(Files.exists(file), file + " is not in this build");
        }
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")), "this machine has no /bin/sh to run start-app.sh");
    }

    /**
     * Lays out the folder, starts the app with the given variables on a free port, and waits until
     * its startup address answers. The app's own output goes to app-output.log in the folder.
     */
    static AppStartedAsTheImageStartsIt start(Path folder, Class<?> mainClass, Map<String, String> variables)
            throws IOException, InterruptedException, URISyntaxException {
        Files.copy(START_SCRIPT, folder.resolve("start-app.sh"));
        Files.copy(OPENTELEMETRY_SETTINGS, folder.resolve("opentelemetry.properties"));
        Files.copy(OPENTELEMETRY_AGENT, folder.resolve("opentelemetry-javaagent.jar"));
        Files.copy(AGENT_EXTENSION, folder.resolve("opentelemetry-agent-extension.jar"));
        writeApplicationJar(folder, mainClass);

        int port = freePort();
        Path output = folder.resolve("app-output.log");
        ProcessBuilder script = new ProcessBuilder("/bin/sh", folder.resolve("start-app.sh").toString())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile());
        Map<String, String> environment = script.environment();
        environment.keySet().removeIf(name -> VARIABLES_LEFT_OUT.stream().anyMatch(name::startsWith));
        // The same Java the tests run on, as the image has one Java
        environment.put("PATH", Path.of(System.getProperty("java.home"), "bin") + File.pathSeparator + environment.get("PATH"));
        environment.put("SERVER_PORT", String.valueOf(port));
        environment.put("LOG_FILE_DIRECTORY", folder.resolve("logs").toString());
        environment.putAll(variables);

        AppStartedAsTheImageStartsIt started = new AppStartedAsTheImageStartsIt(script.start(), output, port);
        started.waitUntilItAnswers();
        return started;
    }

    HttpResponse<String> get(String pathAndQuery) throws IOException, InterruptedException {
        return call("GET", pathAndQuery);
    }

    HttpResponse<String> call(String method, String pathAndQuery) throws IOException, InterruptedException {
        return http.send(request(method, pathAndQuery), HttpResponse.BodyHandlers.ofString());
    }

    /** Makes one call and does not wait for its reply. */
    CompletableFuture<HttpResponse<String>> startGetting(String path) {
        return http.sendAsync(request("GET", path), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String method, String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + pathAndQuery))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .timeout(CALL_TIME_LIMIT)
                .build();
    }

    /**
     * Makes one call and returns the whole reply as text once the app's server is done with the call.
     * A reply can arrive a moment before that, while the server still ends the call's span. So the
     * call asks the server to close the connection, which it does only after it has ended the call.
     */
    String getAndWaitUntilTheCallIsOver(String path) throws IOException {
        try (Socket connection = new Socket("127.0.0.1", port)) {
            connection.setSoTimeout((int) CALL_TIME_LIMIT.toMillis());
            String request = "GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n";
            connection.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** What the app has written so far, for a failure message. */
    String outputSoFar() throws IOException {
        return Files.readString(output);
    }

    /** What the telemetry agent has written so far about itself, for a failure message: the app's own output can be long. */
    String agentsOwnMessages() throws IOException {
        return outputSoFar().lines()
                .filter(line -> line.startsWith("[otel.javaagent") || line.startsWith("Exception in thread") || line.startsWith("\tat "))
                .limit(60)
                .collect(Collectors.joining("\n"));
    }

    /** Tells the app to stop as Kubernetes does, with the stop signal, and does not wait for it to end. */
    void tellToStop() {
        app.destroy();
    }

    /** Stops the app and waits for it to end. */
    @Override
    public void close() throws InterruptedException {
        tellToStop();
        if (!app.waitFor(STOP_TIME_LIMIT.toSeconds(), TimeUnit.SECONDS)) {
            app.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    private void waitUntilItAnswers() throws IOException, InterruptedException {
        long deadline = System.nanoTime() + START_TIME_LIMIT.toNanos();
        String lastTry = "no reply";
        while (System.nanoTime() < deadline) {
            if (!app.isAlive()) {
                throw new IllegalStateException("the app stopped as it started:\n" + outputSoFar());
            }
            try {
                int status = get("/health/startup").statusCode();
                if (status == 200) {
                    return;
                }
                lastTry = "status " + status;
            } catch (IOException notListeningYet) {
                // Tomcat has not opened its port yet
                lastTry = notListeningYet.toString();
            }
            Thread.sleep(250);
        }
        IllegalStateException noAnswer = new IllegalStateException(
                "the app did not answer within " + START_TIME_LIMIT + ", the last try got " + lastTry + ":\n" + outputSoFar());
        // The test never gets this app, so nothing else would stop it
        close();
        throw noAnswer;
    }

    /** A jar of nothing but a manifest: the main class, and the classpath it runs on. */
    private static void writeApplicationJar(Path folder, Class<?> mainClass) throws IOException, URISyntaxException {
        Path mainPackage = folder.resolve("main-class-package");
        String packagePath = mainClass.getPackageName().replace('.', '/');
        copyFolder(TEST_CLASSES.resolve(packagePath), mainPackage.resolve(packagePath));

        List<String> classpath = new ArrayList<>();
        classpath.add(mainPackage.toUri().toString());
        Path testClasses = TEST_CLASSES.toAbsolutePath().normalize();
        List<Path> testClasspath = testClasspath().stream().map(entry -> Path.of(entry).toAbsolutePath().normalize()).toList();
        // Else the classpath was not the one read here, and the app would find the other tests' routes and settings
        if (!testClasspath.contains(testClasses)) {
            throw new IllegalStateException("the test classes are not on the classpath read: " + testClasspath);
        }
        testClasspath.stream().filter(path -> !path.equals(testClasses)).forEach(path -> classpath.add(path.toUri().toString()));

        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, mainClass.getName());
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, String.join(" ", classpath));
        try (OutputStream jar = new JarOutputStream(Files.newOutputStream(folder.resolve("application.jar")), manifest)) {
            jar.flush();
        }
    }

    /** The test run's classpath: Surefire names it apart when it starts the tests through a jar of its own. */
    private static List<String> testClasspath() {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        return Arrays.stream(classpath.split(File.pathSeparator)).filter(entry -> !entry.isBlank()).toList();
    }

    private static void copyFolder(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path file : files.toList()) {
                Path copy = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(copy);
                } else {
                    Files.copy(file, copy);
                }
            }
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
