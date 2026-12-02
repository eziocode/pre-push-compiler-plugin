package com.github.prepushchecker.commitgen.cli;

import com.github.prepushchecker.commitgen.CliPathResolver;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A long-lived CLI process spoken to line by line: JSON lines go in on stdin, stdout lines are
 * queued by a daemon reader thread, stderr is kept (last 16 KB) for error messages.
 *
 * <p>Used by {@link WarmClaudePool} (a pre-started {@code claude -p --input-format stream-json})
 * and {@link CodexAppServer} ({@code codex app-server --listen stdio://}): both pay process start,
 * config load and login before the request instead of during it.</p>
 */
final class CliChannel {

    /** Queued after the last stdout line once the process closed its stdout. */
    static final String EOF = "\u0000eof";

    private static final int STDERR_KEEP = 16 * 1024;
    private static final AtomicInteger THREADS = new AtomicInteger(1);

    private final Process process;
    private final OutputStream stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private final StringBuilder stderr = new StringBuilder();
    private final long startedAt = System.nanoTime();

    private CliChannel(@NotNull Process process) {
        this.process = process;
        this.stdin = process.getOutputStream();
    }

    /** Starts {@code command} in {@code workDir} with the login-shell PATH, {@code NO_COLOR=1} and {@code env}. */
    static @NotNull CliChannel start(@NotNull List<String> command, @NotNull Path workDir,
                                     @NotNull Map<String, String> env) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir.toFile());
        CliPathResolver.injectAugmentedPath(pb);
        pb.environment().put("NO_COLOR", "1");
        pb.environment().putAll(env);
        return start(pb);
    }

    /** Starts an already configured builder (tests use this to run a fake CLI). */
    static @NotNull CliChannel start(@NotNull ProcessBuilder pb) throws IOException {
        pb.redirectErrorStream(false);
        CliChannel channel = new CliChannel(pb.start());
        channel.pump(channel.process.getInputStream(), true);
        channel.pump(channel.process.getErrorStream(), false);
        return channel;
    }

    private void pump(@NotNull InputStream in, boolean out) {
        Thread t = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (out) {
                        lines.add(line);
                    } else {
                        synchronized (stderr) {
                            stderr.append(line).append('\n');
                            if (stderr.length() > STDERR_KEEP) stderr.delete(0, stderr.length() - STDERR_KEEP);
                        }
                    }
                }
            } catch (IOException ignored) {
                // process killed
            } finally {
                if (out) lines.add(EOF);
            }
        }, "PrePushChecker-AiCliChannel-" + THREADS.getAndIncrement());
        t.setDaemon(true);
        t.start();
    }

    /** Writes one line (a JSON message) and flushes. */
    synchronized void send(@NotNull String line) throws IOException {
        stdin.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
    }

    /** The next stdout line, {@link #EOF} once the process closed stdout, or {@code null} after {@code wait}. */
    @Nullable String poll(@NotNull Duration wait) throws InterruptedException {
        return lines.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
    }

    boolean isAlive() {
        return process.isAlive();
    }

    long ageMillis() {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    @NotNull String stderr() {
        synchronized (stderr) {
            return stderr.toString();
        }
    }

    /** Kills the process and everything it started (node CLIs spawn helpers). */
    void kill() {
        try {
            stdin.close();
        } catch (IOException ignored) {
            // already closed
        }
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
}
