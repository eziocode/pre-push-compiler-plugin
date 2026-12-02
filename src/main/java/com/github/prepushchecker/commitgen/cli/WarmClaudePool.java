package com.github.prepushchecker.commitgen.cli;

import com.github.prepushchecker.commitgen.JsonUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Pre-started {@code claude -p --input-format stream-json --output-format stream-json} processes.
 *
 * <p>Measured on claude 2.1.332 with haiku: a cold {@code claude -p} answers a one-line completion
 * in 3.7-6.8 s; a process started beforehand streams the whole answer in about 0.65 s. Two things
 * make the difference: process start, settings and login happen before the request, and the answer
 * is taken at the stream's {@code message_stop} instead of the final {@code result} event, which
 * claude sends about 2 s later (after a post-turn summary step the plugin does not need).</p>
 *
 * <p>Each process serves exactly one request and is then killed, so unrelated requests never share a
 * conversation. Taking a process starts its replacement in the background; a spare nobody used for
 * {@link #IDLE_MILLIS} is killed.</p>
 */
public final class WarmClaudePool {

    private static final Logger LOG = Logger.getInstance(WarmClaudePool.class);
    static final long IDLE_MILLIS = TimeUnit.MINUTES.toMillis(3);
    private static final Duration POLL = Duration.ofMillis(100);

    /** One spare per distinct command line and environment. */
    record Key(@NotNull List<String> command, @NotNull Map<String, String> env) {}

    private record Spare(@NotNull CliChannel channel, long lastUsedAt) {}

    private static final Map<Key, Spare> SPARES = new ConcurrentHashMap<>();
    private static final Map<Key, Long> LAST_USED = new ConcurrentHashMap<>();
    private static volatile @Nullable Path workDir;
    private static volatile boolean shutDown;

    private static final ScheduledExecutorService REAPER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PrePushChecker-WarmClaudeReaper");
        t.setDaemon(true);
        return t;
    });

    static {
        REAPER.scheduleWithFixedDelay(WarmClaudePool::reap, 30, 30, TimeUnit.SECONDS);
    }

    private WarmClaudePool() {}

    /** The streaming argv suffix a pooled process needs; {@link AiCliCommand#claude} adds the rest. */
    static final List<String> STREAM_INPUT_FLAGS = List.of(
        "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages");

    /** {@code true} when the installed claude can run as a pooled stream-json process. */
    public static boolean supported(@NotNull CliCapabilities caps) {
        return caps.supports("--input-format") && AiCliCommand.canStreamClaude(caps);
    }

    /**
     * Sends {@code prompt} to a ready process for {@code command} (or a new one) and returns the
     * answer text. {@code onPartial} receives the answer so far as it grows.
     */
    public static @NotNull String run(@NotNull String label, @NotNull List<String> command,
                                      @NotNull Map<String, String> env, @NotNull String prompt,
                                      @NotNull Duration timeout, @NotNull String authHint,
                                      @Nullable Consumer<String> onPartial) throws Exception {
        Key key = new Key(List.copyOf(command), Map.copyOf(env));
        long created = System.nanoTime();
        LAST_USED.put(key, System.currentTimeMillis());
        Spare spare = SPARES.remove(key);
        boolean warm = spare != null && spare.channel().isAlive();
        if (spare != null && !warm) spare.channel().kill();
        CliChannel channel;
        try {
            channel = warm ? spare.channel() : CliChannel.start(command, dir(), env);
        } catch (IOException e) {
            throw new RuntimeException("Cannot start " + label + " at '" + command.get(0) + "'.\n" + authHint, e);
        }
        refill(key);
        long[] firstText = {0};
        try {
            return exchange(label, channel, prompt, timeout, authHint, text -> {
                if (firstText[0] == 0) firstText[0] = System.nanoTime();
                if (onPartial != null) onPartial.accept(text);
            });
        } finally {
            channel.kill();
            long now = System.nanoTime();
            LOG.info("AI CLI timing [" + label + "] warm=" + warm
                + " firstOutput=" + (firstText[0] == 0 ? "-" : (firstText[0] - created) / 1_000_000 + "ms")
                + " total=" + (now - created) / 1_000_000 + "ms");
        }
    }

    /** Starts a spare for {@code command} now, so the first request of a session is warm too. */
    public static void prewarm(@NotNull List<String> command, @NotNull Map<String, String> env) {
        Key key = new Key(List.copyOf(command), Map.copyOf(env));
        LAST_USED.put(key, System.currentTimeMillis());
        Spare existing = SPARES.get(key);
        if (existing != null && existing.channel().isAlive()) return;
        refill(key);
    }

    /** One request/answer on {@code channel}; package-private for tests with a fake CLI. */
    static @NotNull String exchange(@NotNull String label, @NotNull CliChannel channel, @NotNull String prompt,
                                    @NotNull Duration timeout, @NotNull String authHint,
                                    @NotNull Consumer<String> onText) throws Exception {
        channel.send(userMessage(prompt));
        long deadline = System.nanoTime() + timeout.toNanos();
        ProgressIndicator indicator = ProgressIndicatorProvider.getGlobalProgressIndicator();
        StringBuilder text = new StringBuilder();
        String assistantText = null;
        StringBuilder transcript = new StringBuilder();
        while (true) {
            if (indicator != null && indicator.isCanceled()) throw new ProcessCanceledException();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (System.nanoTime() > deadline) {
                throw new RuntimeException(label + " timed out after " + timeout.toSeconds() + " seconds.\n" + authHint);
            }
            String line = channel.poll(POLL);
            if (line == null) continue;
            if (CliChannel.EOF.equals(line)) {
                if (text.length() > 0) return text.toString().trim();
                if (assistantText != null) return assistantText.trim();
                String detail = AiCliRunner.errorSummary(channel.stderr() + "\n" + transcript);
                throw new RuntimeException(label + " exited before answering"
                    + (detail.isBlank() ? "." : ":\n" + detail) + "\n\n" + authHint);
            }
            if (transcript.length() < 64 * 1024) transcript.append(line).append('\n');
            String t = line.strip();
            if (!t.startsWith("{")) continue;
            String delta = ClaudeStreamJson.delta(t);
            if (delta != null) {
                text.append(delta);
                onText.accept(text.toString());
                continue;
            }
            if (!(JsonUtil.parse(t) instanceof Map<?, ?> event)) continue;
            Object type = event.get("type");
            if ("stream_event".equals(type) && event.get("event") instanceof Map<?, ?> inner
                    && "message_stop".equals(inner.get("type"))) {
                // The whole answer is in; claude's result event follows only after a summary step.
                if (text.length() > 0 || assistantText != null) {
                    return (text.length() > 0 ? text.toString() : assistantText).trim();
                }
            } else if ("assistant".equals(type)) {
                String full = assistantText(event);
                if (full != null) assistantText = full;
            } else if ("result".equals(type)) {
                if (Boolean.TRUE.equals(event.get("is_error"))) {
                    throw new RuntimeException(label + ": " + event.get("result") + "\n" + authHint);
                }
                if (event.get("result") instanceof String result && !result.isBlank()) return result.trim();
                return (text.length() > 0 ? text.toString() : assistantText == null ? "" : assistantText).trim();
            }
        }
    }

    static @NotNull String userMessage(@NotNull String prompt) {
        return "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":"
            + JsonUtil.quoted(prompt) + "}]}}";
    }

    private static @Nullable String assistantText(@NotNull Map<?, ?> event) {
        if (!(event.get("message") instanceof Map<?, ?> message)
                || !(message.get("content") instanceof List<?> content)) return null;
        StringBuilder out = new StringBuilder();
        for (Object block : content) {
            if (block instanceof Map<?, ?> b && "text".equals(b.get("type")) && b.get("text") instanceof String s) {
                out.append(s);
            }
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static void refill(@NotNull Key key) {
        if (shutDown) return;
        REAPER.execute(() -> {
            if (shutDown || SPARES.containsKey(key)) return;
            try {
                CliChannel fresh = CliChannel.start(key.command(), dir(), key.env());
                Spare previous = SPARES.putIfAbsent(key, new Spare(fresh, System.currentTimeMillis()));
                if (previous != null || shutDown) fresh.kill();
            } catch (IOException e) {
                LOG.debug("Could not pre-start " + key.command().get(0), e);
            }
        });
    }

    private static void reap() {
        long now = System.currentTimeMillis();
        SPARES.forEach((key, spare) -> {
            long used = LAST_USED.getOrDefault(key, spare.lastUsedAt());
            if (!spare.channel().isAlive() || now - used > IDLE_MILLIS) {
                if (SPARES.remove(key, spare)) spare.channel().kill();
            }
        });
    }

    /** Kills every spare; on IDE exit and plugin unload. */
    public static void shutdown() {
        shutDown = true;
        SPARES.values().forEach(spare -> spare.channel().kill());
        SPARES.clear();
        AiCliRunner.deleteQuietly(workDir);
        workDir = null;
    }

    /** Spares currently alive; for tests. */
    static int spareCount() {
        return (int) SPARES.values().stream().filter(s -> s.channel().isAlive()).count();
    }

    /** Allows the pool to run again after {@link #shutdown()}; for tests. */
    static void resetForTests() {
        shutdown();
        LAST_USED.clear();
        shutDown = false;
    }

    private static synchronized @NotNull Path dir() throws IOException {
        Path d = workDir;
        if (d == null || !d.toFile().isDirectory()) {
            d = AiCliRunner.createWorkDir();
            workDir = d;
        }
        return d;
    }
}
