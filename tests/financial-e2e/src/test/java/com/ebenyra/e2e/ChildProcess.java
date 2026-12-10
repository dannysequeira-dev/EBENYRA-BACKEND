package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One service in its own JVM. */
final class ChildProcess implements AutoCloseable {

    /** What the kernel reports for a process ended by SIGKILL. */
    private static final int KILLED = 128 + 9;

    /** The ready line arrives inside whatever format the service logs in. */
    private static final Pattern READY_LINE = Pattern.compile(Pattern.quote(ChildService.READY) + "([0-9]+);");

    private final Process process;
    private final Path marker;
    private final URI uri;

    private ChildProcess(Process process, Path marker, URI uri) {
        this.process = process;
        this.marker = marker;
        this.uri = uri;
    }

    static ChildProcess start(String service, List<String> arguments) {
        try {
            Path directory = Files.createTempDirectory("ebenyra-child-" + service);
            Path marker = directory.resolve("shutdown-hook-ran");
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            List<String> command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Xmx384m",
                    "-D" + ChildService.MARKER_PROPERTY + "=" + marker,
                    "-cp",
                    classpath,
                    ChildService.class.getName(),
                    service));
            command.addAll(arguments);
            Process process =
                    new ProcessBuilder(command).redirectErrorStream(true).start();
            CompletableFuture<Integer> port = new CompletableFuture<>();
            ConcurrentLinkedDeque<String> tail = new ConcurrentLinkedDeque<>();
            Thread.ofVirtual().start(() -> follow(process, port, tail));
            try {
                int ready = port.get(120, TimeUnit.SECONDS);
                return new ChildProcess(process, marker, URI.create("http://127.0.0.1:" + ready));
            } catch (ExecutionException | TimeoutException e) {
                process.destroyForcibly();
                throw new IllegalStateException(service + " did not start:\n" + String.join("\n", tail), e);
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void follow(Process process, CompletableFuture<Integer> port, ConcurrentLinkedDeque<String> tail) {
        try (BufferedReader output =
                new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line = output.readLine(); line != null; line = output.readLine()) {
                Matcher ready = READY_LINE.matcher(line);
                if (ready.find()) {
                    port.complete(Integer.parseInt(ready.group(1)));
                }
                tail.add(line);
                if (tail.size() > 60) {
                    tail.poll();
                }
            }
        } catch (IOException e) {
            // The stream of a killed process may close in the middle of a line.
        }
        port.completeExceptionally(new IllegalStateException("The process ended before it was ready"));
    }

    URI uri() {
        return uri;
    }

    /** Ends the process at once. No shutdown hook, drain or connection close of its own runs. */
    void kill() {
        process.destroyForcibly();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        assertThat(process.exitValue()).as("ended by SIGKILL").isEqualTo(KILLED);
        assertThat(marker).as("no shutdown hook ran").doesNotExist();
    }

    @Override
    public void close() {
        process.destroyForcibly();
    }
}
