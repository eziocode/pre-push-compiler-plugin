package com.github.prepushchecker.commitgen.cli;

import com.github.prepushchecker.ProcessExecution;
import com.github.prepushchecker.commitgen.CliPathResolver;
import com.github.prepushchecker.commitgen.JsonUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Talks to one long-lived {@code codex app-server --listen stdio://} per binary instead of starting
 * {@code codex exec} for every request.
 *
 * <p>Measured on codex-cli 0.173.0: {@code codex exec} spends ~0.3 s starting and ~1.8 s setting up
 * its session (config, plugins, MCP servers, login) before the model is even asked, then ~2.7 s on a
 * 25k-token agent prompt. A warm app-server with an ephemeral thread, a short base prompt, no MCP
 * servers and the tool-bearing features disabled answers the same completion in ~2.3-2.9 s
 * (12-14k input tokens). The rest is Codex's backend; no setting found gets it lower.</p>
 *
 * <p>JSON-RPC 2.0, one message per line. Each request runs on its own ephemeral thread
 * ({@code thread/start} then {@code turn/start}), so requests never share context. Approval
 * requests from the server are declined (the sandbox is read-only and no tools are wanted).
 * When the app-server cannot be used, {@link #run} returns {@code null} and the caller falls back to
 * {@code codex exec}.</p>
 */
public final class CodexAppServer {

    private static final Logger LOG = Logger.getInstance(CodexAppServer.class);
    private static final Duration POLL = Duration.ofMillis(100);
    private static final Duration INIT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(10);
    private static final long IDLE_MILLIS = TimeUnit.MINUTES.toMillis(10);
    private static final long RETRY_UNAVAILABLE_MILLIS = TimeUnit.MINUTES.toMillis(10);
    private static final int MAX_REQUESTS_PER_SERVER = 500;

    /** Short base prompt replacing Codex's agent instructions; the task itself is in the user message. */
    static final String BASE_INSTRUCTIONS =
        "You are a non-interactive text generator called from an IDE plugin. Follow the instructions in the "
            + "user message exactly and reply with the requested text only. Do not run commands or edit files.";

    /** Config overrides for the server: no MCP servers, no repo docs, no web search. */
    static final List<String> SERVER_CONFIG = List.of(
        "mcp_servers={}",
        "project_doc_max_bytes=0",
        "web_search=\"disabled\"");

    /**
     * Features that add tools, prompts or background work to every turn. Only the ones the installed
     * version lists are disabled ({@code --disable} of an unknown name is a startup error).
     */
    static final List<String> FEATURES_OFF = List.of(
        "apps", "browser_use", "browser_use_external", "computer_use", "goals", "memories", "plugins",
        "multi_agent", "skill_search", "guardian_approval", "hooks", "shell_tool", "unified_exec",
        "code_mode_host", "image_generation", "in_app_browser", "sleep_tool", "view_image", "tool_suggest",
        "collaboration_modes", "shell_snapshot", "worktrees", "realtime_conversation", "mentions_v2",
        "workspace_dependencies");

    record Key(@NotNull String path, @NotNull Map<String, String> env) {}

    private static final Map<Key, Server> SERVERS = new ConcurrentHashMap<>();
    private static final Map<String, Long> UNAVAILABLE_UNTIL = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> SUPPORTED = new ConcurrentHashMap<>();
    private static final Map<String, Set<String>> FEATURES = new ConcurrentHashMap<>();
    private static volatile @Nullable Path workDir;
    private static volatile boolean shutDown;

    private static final ScheduledExecutorService REAPER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PrePushChecker-CodexAppServerReaper");
        t.setDaemon(true);
        return t;
    });

    static {
        REAPER.scheduleWithFixedDelay(CodexAppServer::reap, 60, 60, TimeUnit.SECONDS);
    }

    private CodexAppServer() {}

    /**
     * Runs one request on the app-server for {@code path}. Returns the answer text, or {@code null}
     * when the app-server is not available (old codex, failed start) so the caller uses {@code codex exec}.
     *
     * @param effort      reasoning effort for this turn, {@code null} for the user's configured default
     * @param serviceTier {@code "priority"} for Codex's fast tier, {@code null} for the default tier
     */
    public static @Nullable String run(@NotNull String label, @NotNull String path, @NotNull Map<String, String> env,
                                       @NotNull String prompt, @Nullable String model, @Nullable String effort,
                                       @Nullable String serviceTier, @NotNull Duration timeout,
                                       @NotNull String authHint, @Nullable Consumer<String> onPartial) throws Exception {
        if (shutDown || !isSupported(path)) return null;
        long created = System.nanoTime();
        Key key = new Key(path, Map.copyOf(env));
        Server server = obtain(key);
        if (server == null) return null;
        long[] first = {0};
        boolean ok = false;
        try {
            String text = server.request(label, prompt, model, effort, serviceTier, timeout, authHint, partial -> {
                if (first[0] == 0) first[0] = System.nanoTime();
                if (onPartial != null) onPartial.accept(partial);
            });
            ok = true;
            return text;
        } finally {
            LOG.info("AI CLI timing [" + label + " app-server] firstOutput="
                + (first[0] == 0 ? "-" : (first[0] - created) / 1_000_000 + "ms")
                + " total=" + (System.nanoTime() - created) / 1_000_000 + "ms" + (ok ? "" : " (failed)"));
        }
    }

    /**
     * Starts the app-server for {@code path} in the background. A newly started server also runs
     * one tiny warm-up turn: measured, the first turn of a fresh server takes ~5 s and later ones
     * ~2.5 s, so without it the user's first suggestion would pay that.
     */
    public static void prewarm(@NotNull String path, @NotNull Map<String, String> env, @Nullable String serviceTier) {
        if (shutDown) return;
        REAPER.execute(() -> {
            if (!isSupported(path)) return;
            Server server = obtain(new Key(path, Map.copyOf(env)));
            if (server == null || !server.claimWarmUp()) return;
            long started = System.nanoTime();
            try {
                server.request("Codex warm-up", "Reply with: OK", null, AiCliCommand.COMPLETION_EFFORT, serviceTier,
                    Duration.ofSeconds(60), "", text -> {});
                LOG.info("codex app-server warmed up in " + (System.nanoTime() - started) / 1_000_000 + "ms");
            } catch (Exception e) {
                LOG.debug("codex app-server warm-up failed", e);
            }
        });
    }

    private static @Nullable Server obtain(@NotNull Key key) {
        Long until = UNAVAILABLE_UNTIL.get(key.path());
        if (until != null && System.currentTimeMillis() < until) return null;
        synchronized (SERVERS) {
            Server existing = SERVERS.get(key);
            if (existing != null && existing.usable()) {
                existing.touch();
                return existing;
            }
            if (existing != null) {
                SERVERS.remove(key);
                existing.close();
            }
            try {
                Server started = Server.start(key, serverCommand(key.path(), features(key.path())), dir());
                SERVERS.put(key, started);
                return started;
            } catch (Exception e) {
                LOG.warn("codex app-server unavailable, using codex exec: " + e.getMessage());
                UNAVAILABLE_UNTIL.put(key.path(), System.currentTimeMillis() + RETRY_UNAVAILABLE_MILLIS);
                return null;
            }
        }
    }

    /** {@code codex app-server --listen stdio://} with the overrides above; package-private for tests. */
    static @NotNull List<String> serverCommand(@NotNull String path, @NotNull Set<String> knownFeatures) {
        List<String> cmd = new ArrayList<>(List.of(path, "app-server", "--listen", "stdio://"));
        for (String kv : SERVER_CONFIG) {
            cmd.add("-c");
            cmd.add(kv);
        }
        for (String feature : FEATURES_OFF) {
            if (!knownFeatures.contains(feature)) continue;
            cmd.add("--disable");
            cmd.add(feature);
        }
        return cmd;
    }

    /** {@code codex app-server --help} works and offers {@code --listen}; probed once per binary. */
    static boolean isSupported(@NotNull String path) {
        return SUPPORTED.computeIfAbsent(stamp(path), k -> {
            ProcessExecution.Result r = probe(List.of(path, "app-server", "--help"));
            return r != null && r.exitCode() == 0 && r.combinedOutput().contains("--listen");
        });
    }

    private static @NotNull Set<String> features(@NotNull String path) {
        return FEATURES.computeIfAbsent(stamp(path), k -> {
            ProcessExecution.Result r = probe(List.of(path, "features", "list"));
            return r == null || r.exitCode() != 0 ? Set.of() : parseFeatureNames(r.stdout());
        });
    }

    /** First column of {@code codex features list}. */
    static @NotNull Set<String> parseFeatureNames(@NotNull String output) {
        Set<String> names = new LinkedHashSet<>();
        for (String line : output.split("\n")) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            String name = t.split("\\s+", 2)[0];
            if (name.matches("[a-z0-9_]+")) names.add(name);
        }
        return names;
    }

    private static @Nullable ProcessExecution.Result probe(@NotNull List<String> cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            CliPathResolver.injectAugmentedPath(pb);
            pb.environment().put("NO_COLOR", "1");
            ProcessExecution.Result r = ProcessExecution.run(pb, PROBE_TIMEOUT);
            return r.timedOut() ? null : r;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Path plus modification time, so an upgraded binary is probed again. */
    private static @NotNull String stamp(@NotNull String path) {
        try {
            Path real = Path.of(path).toRealPath();
            return real + "@" + Files.getLastModifiedTime(real).toMillis();
        } catch (Exception e) {
            return path;
        }
    }

    private static void reap() {
        long now = System.currentTimeMillis();
        synchronized (SERVERS) {
            SERVERS.entrySet().removeIf(entry -> {
                Server s = entry.getValue();
                boolean drop = !s.usable() && s.idle() || now - s.lastUsedAt > IDLE_MILLIS && s.idle();
                if (drop) s.close();
                return drop;
            });
        }
    }

    /** Stops every app-server for good; on IDE exit and plugin unload. */
    public static void shutdown() {
        shutDown = true;
        stopServers();
        AiCliRunner.deleteQuietly(workDir);
        workDir = null;
    }

    /** Stops the running app-servers; the next request starts a fresh one (e.g. after sign-out). */
    public static void stopServers() {
        synchronized (SERVERS) {
            SERVERS.values().forEach(Server::close);
            SERVERS.clear();
        }
    }

    /** Forgets probes and the "unavailable" back-off; after "Detect Local CLIs". */
    public static void clearCache() {
        SUPPORTED.clear();
        FEATURES.clear();
        UNAVAILABLE_UNTIL.clear();
    }

    private static synchronized @NotNull Path dir() throws IOException {
        Path d = workDir;
        if (d == null || !d.toFile().isDirectory()) {
            d = AiCliRunner.createWorkDir();
            workDir = d;
        }
        return d;
    }

    // ------------------------------------------------------------------ one server

    /** One running app-server and its JSON-RPC bookkeeping. Package-private for tests. */
    static final class Server {
        private final CliChannel channel;
        private final Path cwd;
        private final AtomicLong ids = new AtomicLong(1);
        private final Map<Long, CompletableFuture<Map<?, ?>>> pending = new ConcurrentHashMap<>();
        private final Map<String, BlockingQueue<Map<?, ?>>> threads = new ConcurrentHashMap<>();
        private final AtomicLong served = new AtomicLong();
        private final java.util.concurrent.atomic.AtomicBoolean warmUpClaimed = new java.util.concurrent.atomic.AtomicBoolean();
        private volatile long lastUsedAt = System.currentTimeMillis();
        private volatile boolean dead;

        private Server(@NotNull CliChannel channel, @NotNull Path cwd) {
            this.channel = channel;
            this.cwd = cwd;
        }

        static @NotNull Server start(@NotNull Key key, @NotNull List<String> command, @NotNull Path cwd) throws Exception {
            return open(CliChannel.start(command, cwd, key.env()), cwd);
        }

        /** Wraps a started channel and runs the {@code initialize} handshake. */
        static @NotNull Server open(@NotNull CliChannel channel, @NotNull Path cwd) throws Exception {
            Server server = new Server(channel, cwd);
            Thread dispatcher = new Thread(server::dispatch, "PrePushChecker-CodexAppServer");
            dispatcher.setDaemon(true);
            dispatcher.start();
            try {
                Map<?, ?> init = server.call("initialize",
                    "{\"clientInfo\":{\"name\":\"pre-push-checker\",\"title\":\"Pre-Push Checker\",\"version\":\"1\"}}",
                    INIT_TIMEOUT);
                if (init.get("error") != null) throw new IOException("initialize failed: " + init.get("error"));
                channel.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
                return server;
            } catch (Exception e) {
                server.close();
                String err = channel.stderr().strip();
                throw new IOException(e.getMessage() + (err.isEmpty() ? "" : " — " + AiCliRunner.errorSummary(err)), e);
            }
        }

        boolean usable() {
            return !dead && channel.isAlive() && served.get() < MAX_REQUESTS_PER_SERVER;
        }

        /** {@code true} once, for a server that has served nothing yet. */
        boolean claimWarmUp() {
            return served.get() == 0 && warmUpClaimed.compareAndSet(false, true);
        }

        boolean idle() {
            return threads.isEmpty() && pending.isEmpty();
        }

        void touch() {
            lastUsedAt = System.currentTimeMillis();
        }

        void close() {
            dead = true;
            channel.kill();
            pending.values().forEach(f -> f.completeExceptionally(new IOException("codex app-server stopped")));
        }

        /** Reader loop: routes responses to callers, notifications to their thread, answers server requests. */
        private void dispatch() {
            try {
                while (!dead) {
                    String line = channel.poll(Duration.ofSeconds(1));
                    if (line == null) continue;
                    if (CliChannel.EOF.equals(line)) break;
                    if (!(JsonUtil.parse(line.strip()) instanceof Map<?, ?> msg)) continue;
                    Object method = msg.get("method");
                    Object id = msg.get("id");
                    if (method == null && id != null) {
                        CompletableFuture<Map<?, ?>> f = pending.remove(idOf(id));
                        if (f != null) f.complete(msg);
                    } else if (method != null && id != null) {
                        answerServerRequest(String.valueOf(method), id);
                    } else if (method != null && msg.get("params") instanceof Map<?, ?> params
                            && params.get("threadId") instanceof String tid) {
                        BlockingQueue<Map<?, ?>> q = threads.get(tid);
                        if (q != null) q.add(msg);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                dead = true;
                IOException gone = new IOException("codex app-server exited"
                    + (channel.stderr().isBlank() ? "" : ": " + AiCliRunner.errorSummary(channel.stderr())));
                pending.values().forEach(f -> f.completeExceptionally(gone));
                Map<String, Object> eof = Map.of("method", "\u0000eof");
                threads.values().forEach(q -> q.add(eof));
            }
        }

        private void answerServerRequest(@NotNull String method, @NotNull Object id) {
            String rawId = id instanceof String s ? JsonUtil.quoted(s) : String.valueOf(idOf(id));
            String body = method.endsWith("requestApproval") || method.endsWith("Approval")
                ? "\"result\":{\"decision\":\"decline\"}"
                : "\"error\":{\"code\":-32601,\"message\":\"not supported by this client\"}";
            try {
                channel.send("{\"jsonrpc\":\"2.0\",\"id\":" + rawId + "," + body + "}");
            } catch (IOException ignored) {
                // server gone; the dispatcher notices
            }
        }

        private static long idOf(@NotNull Object id) {
            if (id instanceof Number n) return n.longValue();
            try {
                return Long.parseLong(String.valueOf(id));
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        private @NotNull Map<?, ?> call(@NotNull String method, @NotNull String paramsJson, @NotNull Duration timeout)
                throws Exception {
            long id = ids.getAndIncrement();
            CompletableFuture<Map<?, ?>> f = new CompletableFuture<>();
            pending.put(id, f);
            try {
                channel.send("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":" + JsonUtil.quoted(method)
                    + ",\"params\":" + paramsJson + "}");
                long deadline = System.nanoTime() + timeout.toNanos();
                ProgressIndicator indicator = ProgressIndicatorProvider.getGlobalProgressIndicator();
                while (true) {
                    checkCancelled(indicator);
                    try {
                        return f.get(POLL.toMillis(), TimeUnit.MILLISECONDS);
                    } catch (java.util.concurrent.TimeoutException e) {
                        if (System.nanoTime() > deadline) throw new java.util.concurrent.TimeoutException(method);
                    } catch (java.util.concurrent.ExecutionException e) {
                        throw e.getCause() instanceof Exception ex ? ex : e;
                    }
                }
            } finally {
                pending.remove(id);
            }
        }

        private void notify(@NotNull String method, @NotNull String paramsJson) {
            try {
                channel.send("{\"jsonrpc\":\"2.0\",\"id\":" + ids.getAndIncrement() + ",\"method\":"
                    + JsonUtil.quoted(method) + ",\"params\":" + paramsJson + "}");
            } catch (IOException ignored) {
                // best effort
            }
        }

        @NotNull String request(@NotNull String label, @NotNull String prompt, @Nullable String model,
                                @Nullable String effort, @Nullable String serviceTier, @NotNull Duration timeout,
                                @NotNull String authHint, @NotNull Consumer<String> onText) throws Exception {
            touch();
            served.incrementAndGet();
            long deadline = System.nanoTime() + timeout.toNanos();
            StringBuilder start = new StringBuilder("{\"ephemeral\":true,\"approvalPolicy\":\"never\",\"sandbox\":\"read-only\"");
            start.append(",\"cwd\":").append(JsonUtil.quoted(cwd.toString()));
            start.append(",\"baseInstructions\":").append(JsonUtil.quoted(BASE_INSTRUCTIONS));
            if (model != null && !model.isBlank()) start.append(",\"model\":").append(JsonUtil.quoted(model.trim()));
            if (serviceTier != null) start.append(",\"serviceTier\":").append(JsonUtil.quoted(serviceTier));
            start.append('}');
            Map<?, ?> started = call("thread/start", start.toString(), timeout);
            String threadId = threadIdOf(started);
            if (threadId == null) throw failure(label, started, authHint);

            BlockingQueue<Map<?, ?>> events = new LinkedBlockingQueue<>();
            threads.put(threadId, events);
            String turnId = null;
            boolean finished = false;
            try {
                StringBuilder turn = new StringBuilder("{\"threadId\":").append(JsonUtil.quoted(threadId))
                    .append(",\"input\":[{\"type\":\"text\",\"text\":").append(JsonUtil.quoted(prompt)).append("}]");
                if (effort != null && !effort.isBlank()) turn.append(",\"effort\":").append(JsonUtil.quoted(effort.trim()));
                turn.append('}');
                Map<?, ?> turnStarted = call("turn/start", turn.toString(), timeout);
                if (turnStarted.get("error") != null) throw failure(label, turnStarted, authHint);
                turnId = turnIdOf(turnStarted);

                StringBuilder text = new StringBuilder();
                String finalText = null;
                String lastError = null;
                ProgressIndicator indicator = ProgressIndicatorProvider.getGlobalProgressIndicator();
                while (true) {
                    checkCancelled(indicator);
                    if (System.nanoTime() > deadline) {
                        throw new RuntimeException(label + " timed out after " + timeout.toSeconds() + " seconds.\n" + authHint);
                    }
                    Map<?, ?> event = events.poll(POLL.toMillis(), TimeUnit.MILLISECONDS);
                    if (event == null) continue;
                    String method = String.valueOf(event.get("method"));
                    Map<?, ?> params = event.get("params") instanceof Map<?, ?> p ? p : Map.of();
                    switch (method) {
                        case "\u0000eof" -> throw new RuntimeException(label + ": codex app-server exited.\n"
                            + AiCliRunner.errorSummary(channel.stderr()) + "\n" + authHint);
                        case "item/agentMessage/delta" -> {
                            if (params.get("delta") instanceof String d) {
                                text.append(d);
                                onText.accept(text.toString());
                            }
                        }
                        case "item/completed" -> {
                            if (params.get("item") instanceof Map<?, ?> item && "agentMessage".equals(item.get("type"))
                                    && item.get("text") instanceof String t) {
                                finalText = finalText == null ? t : finalText + "\n" + t;
                            }
                        }
                        case "error" -> {
                            if (!Boolean.TRUE.equals(params.get("willRetry"))) lastError = errorMessage(params.get("error"));
                        }
                        case "turn/completed" -> {
                            finished = true;
                            Map<?, ?> t = params.get("turn") instanceof Map<?, ?> m ? m : Map.of();
                            Object status = t.get("status");
                            if ("completed".equals(status)) {
                                return (finalText != null ? finalText : text.toString()).trim();
                            }
                            if ("interrupted".equals(status)) throw new ProcessCanceledException();
                            String message = errorMessage(t.get("error"));
                            throw new RuntimeException(label + ": "
                                + (message != null ? message : lastError != null ? lastError : "request failed")
                                + "\n\n" + authHint);
                        }
                        default -> { }
                    }
                }
            } finally {
                threads.remove(threadId);
                if (!finished && turnId != null) {
                    notify("turn/interrupt", "{\"threadId\":" + JsonUtil.quoted(threadId)
                        + ",\"turnId\":" + JsonUtil.quoted(turnId) + "}");
                }
                notify("thread/unsubscribe", "{\"threadId\":" + JsonUtil.quoted(threadId) + "}");
                touch();
            }
        }

        private static void checkCancelled(@Nullable ProgressIndicator indicator) throws InterruptedException {
            if (indicator != null && indicator.isCanceled()) throw new ProcessCanceledException();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        }

        private static @Nullable String threadIdOf(@NotNull Map<?, ?> response) {
            if (response.get("result") instanceof Map<?, ?> r && r.get("thread") instanceof Map<?, ?> t
                    && t.get("id") instanceof String id) return id;
            return null;
        }

        private static @Nullable String turnIdOf(@NotNull Map<?, ?> response) {
            if (response.get("result") instanceof Map<?, ?> r && r.get("turn") instanceof Map<?, ?> t
                    && t.get("id") instanceof String id) return id;
            return null;
        }

        private static @Nullable String errorMessage(@Nullable Object error) {
            if (error instanceof Map<?, ?> e && e.get("message") instanceof String m && !m.isBlank()) return m;
            return error instanceof String s && !s.isBlank() ? s : null;
        }

        private static @NotNull RuntimeException failure(@NotNull String label, @NotNull Map<?, ?> response,
                                                         @NotNull String authHint) {
            String message = errorMessage(response.get("error"));
            return new RuntimeException(label + ": " + (message != null ? message : "unexpected app-server reply")
                + "\n\n" + authHint);
        }
    }
}
