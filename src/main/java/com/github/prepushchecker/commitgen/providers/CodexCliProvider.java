package com.github.prepushchecker.commitgen.providers;

import com.github.prepushchecker.commitgen.AiRequest;
import com.github.prepushchecker.commitgen.ChatGPTOAuthFlow;
import com.github.prepushchecker.commitgen.CliPathResolver;
import com.github.prepushchecker.commitgen.CommitMessageProvider;
import com.github.prepushchecker.commitgen.CommitMessageSettings;
import com.github.prepushchecker.commitgen.cli.AiCliCommand;
import com.github.prepushchecker.commitgen.cli.AiCliModels;
import com.github.prepushchecker.commitgen.cli.AiCliRunner;
import com.github.prepushchecker.commitgen.cli.CliCapabilities;
import com.github.prepushchecker.commitgen.cli.CodexAppServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Delegates to the local <b>Codex CLI</b>: a persistent {@code codex app-server}
 * ({@link CodexAppServer}) when the installed version has one and no extra args are set,
 * otherwise {@code codex exec} per request as below.
 *
 * <ol>
 *   <li>Resolves the {@code codex} binary via {@link CliPathResolver}.</li>
 *   <li>Runs {@code codex exec --sandbox read-only … -} in an empty temp dir with
 *       the prompt on stdin, using the CLI's own login ({@code codex login}). Never the bare
 *       {@code codex} command, which starts the interactive terminal UI.</li>
 *   <li>Reads the final answer from {@code --output-last-message}, falling back
 *       to stdout.</li>
 *   <li>A manual API key saved in Settings is exported as {@code OPENAI_API_KEY}
 *       / {@code CODEX_API_KEY} for the subprocess.</li>
 * </ol>
 */
public final class CodexCliProvider implements CommitMessageProvider {

    public static final String CLI_NAME = "codex";
    private static final String LABEL = "Codex CLI";
    private static final String AUTH_HINT =
        "Make sure Codex is installed and signed in: codex login\n"
            + "Install: npm install -g @openai/codex";

    @Override
    public @NotNull String generate(@NotNull AiRequest request) throws Exception {
        CommitMessageSettings.State s = CommitMessageSettings.getInstance().settings();
        return run(LABEL, request, s.codexCliPath, request.modelOr(s.codexModel), s.codexExtraArgs,
            AiCliCommand.effortFor(request, s.codexEffort));
    }

    static @NotNull String run(@NotNull String label, @NotNull AiRequest request,
                               @Nullable String configuredPath, @Nullable String model,
                               @Nullable String extraArgs) throws Exception {
        return run(label, request, configuredPath, model, extraArgs, null);
    }

    /** Runs {@code codex exec} with explicit settings; also used by the "Other CLI" provider. */
    /** The {@code --output-last-message} file when it has text; codex can leave it empty, so stdout otherwise. */
    static @NotNull String lastMessageOrStdout(@NotNull Path lastMessage, @Nullable String stdout) throws java.io.IOException {
        if (Files.isRegularFile(lastMessage)) {
            String text = Files.readString(lastMessage, StandardCharsets.UTF_8);
            if (!text.isBlank()) return text;
        }
        return stdout == null ? "" : stdout;
    }

    static @NotNull String run(@NotNull String label, @NotNull AiRequest request,
                               @Nullable String configuredPath, @Nullable String model,
                               @Nullable String extraArgs, @Nullable String effort) throws Exception {
        CommitMessageSettings cfg = CommitMessageSettings.getInstance();
        long resolveStarted = System.nanoTime();
        String path = CliPathResolver.resolveOrNull(configuredPath, CLI_NAME);
        if (path == null) {
            throw new IllegalStateException(
                label + " not found.\n" + AUTH_HINT
                    + "\n\nOr set its path in " + CommitMessageSettings.SETTINGS_PATH + ".");
        }

        Map<String, String> env = env(cfg);
        // Blank model: the catalogue's small tier for completions and commit messages (Claude's
        // counterpart is haiku). Never blocks; unknown on the very first call, then cached.
        String resolved = AiCliCommand.codexModelFor(request, model, AiCliModels.codexFastModelCached(path));
        boolean autoPicked = resolved != null && (model == null || model.isBlank());
        try {
            return runWith(label, request, path, env, resolved, extraArgs, effort, cfg, resolveStarted);
        } catch (RuntimeException e) {
            if (!autoPicked || !modelUnsupported(e)) throw e;
            // The login cannot use the picked fast model: forget it and use Codex's default from now on.
            AiCliModels.rejectCodexFastModel(path);
            return runWith(label, request, path, env, null, extraArgs, effort, cfg, resolveStarted);
        }
    }

    /** {@code true} when {@code e} (or a cause) is Codex refusing the model for this login. */
    static boolean modelUnsupported(@NotNull Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String m = String.valueOf(t.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (m.contains("model") && (m.contains("not supported") || m.contains("not available")
                || m.contains("does not exist"))) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    private static @NotNull String runWith(@NotNull String label, @NotNull AiRequest request, @NotNull String path,
                                           @NotNull Map<String, String> env, @Nullable String model,
                                           @Nullable String extraArgs, @Nullable String effort,
                                           @NotNull CommitMessageSettings cfg, long resolveStarted) throws Exception {
        if (extraArgs == null || extraArgs.isBlank()) {
            // Persistent app-server: no process start or session setup per request (extra args only
            // apply to `codex exec`, so a user who set them keeps the exec path).
            String effectiveEffort = request.lowLatency() ? AiCliCommand.COMPLETION_EFFORT : effort;
            String tier = fastTier(request, cfg.settings()) ? FAST_TIER : null;
            String out;
            try {
                boolean split = CodexAppServer.acceptsDeveloperInstructions(path);
                String prompt = split ? request.user().strip()
                    : AiCliCommand.combinePrompt(request.system(), request.user(), request);
                boolean commit = request.kind() == AiRequest.Kind.COMMIT_MESSAGE;
                CodexAppServer.TurnOptions options = new CodexAppServer.TurnOptions(
                    split ? AiCliCommand.instructions(request.system(), request) : null,
                    commit ? CommitMessageSchema.JSON_SCHEMA
                        : request.kind() == AiRequest.Kind.REVIEW ? CommitMessageSchema.REVIEW_SCHEMA : null,
                    commit || request.kind() == AiRequest.Kind.COMPLETION);
                java.util.function.Consumer<String> partial = request.onPartial();
                if (commit && partial != null) {
                    java.util.function.Consumer<String> raw = partial;
                    partial = text -> raw.accept(CommitMessageSchema.partialText(text));
                }
                out = CodexAppServer.run(label, path, env, prompt,
                    model, effectiveEffort, tier, request.timeout(), AUTH_HINT, partial, options);
            } catch (RuntimeException e) {
                throw modelHint(label, model, e);
            }
            if (out != null) {
                if (request.kind() == AiRequest.Kind.COMMIT_MESSAGE) out = CommitMessageSchema.toText(out);
                return AiCliRunner.finish(label, out, AUTH_HINT, request);
            }
        }

        Path workDir = AiCliRunner.createWorkDir();
        try {
            Path lastMessage = workDir.resolve("last-message.txt");
            CliCapabilities caps = CliCapabilities.probe(path);
            List<String> cmd = AiCliCommand.codex(path, model, extraArgs, lastMessage, request.lowLatency(), effort, caps);
            AiCliRunner.noteResolve(resolveStarted);
            String stdout;
            try {
                stdout = AiCliRunner.run(label, cmd,
                    AiCliCommand.combinePrompt(request.system(), request.user(), request),
                    workDir, env, request.timeout(), AUTH_HINT);
            } catch (RuntimeException e) {
                throw modelHint(label, model, e);
            }
            String result = lastMessageOrStdout(lastMessage, stdout);
            return AiCliRunner.finish(label, result, AUTH_HINT, request);
        } finally {
            AiCliRunner.deleteQuietly(workDir);
        }
    }

    /** Codex's "Fast" service tier id, as listed by {@code codex debug models}. */
    static final String FAST_TIER = "priority";

    /** Fast tier for the short, interactive requests only (it uses more of the plan's usage). */
    static boolean fastTier(@NotNull AiRequest request, @NotNull CommitMessageSettings.State s) {
        return s.codexFastTier
            && (request.kind() == AiRequest.Kind.COMPLETION || request.kind() == AiRequest.Kind.COMMIT_MESSAGE);
    }

    private static @NotNull RuntimeException modelHint(@NotNull String label, @Nullable String model,
                                                       @NotNull RuntimeException e) {
        String msg = String.valueOf(e.getMessage());
        if (model != null && !model.isBlank() && msg.contains("model") && msg.contains("not supported")) {
            return new IllegalStateException(label + ": the model '" + model.trim() + "' is not available "
                + "for this Codex login.\nClear the Model field (codex then uses its default) or pick "
                + "another model in " + CommitMessageSettings.SETTINGS_PATH + ".", e);
        }
        return e;
    }

    private static @NotNull Map<String, String> env(@NotNull CommitMessageSettings cfg) {
        Map<String, String> env = new HashMap<>();
        String manualKey = ChatGPTOAuthFlow.loadManualKey();
        if (manualKey == null || manualKey.isBlank()) manualKey = cfg.loadApiKey(Id.CODEX_CLI);
        if (manualKey != null && !manualKey.isBlank()) {
            env.put("OPENAI_API_KEY", manualKey);
            env.put("CODEX_API_KEY", manualKey);
        }
        return env;
    }

    /**
     * Starts the app-server in the background so the first suggestion or commit message does not pay
     * its start, its capability probes or the slower first turn. Also resolves the fast model.
     */
    public static void prewarm() {
        CommitMessageSettings cfg = CommitMessageSettings.getInstance();
        CommitMessageSettings.State s = cfg.settings();
        String path = CliPathResolver.resolveOrNull(s.codexCliPath, CLI_NAME);
        if (path == null) return;
        AiCliModels.codexFastModelCached(path);
        if (s.codexExtraArgs != null && !s.codexExtraArgs.isBlank()) return;
        CodexAppServer.prewarm(path, env(cfg), s.codexFastTier ? FAST_TIER : null);
    }

    @Override
    public @NotNull Id id() { return Id.CODEX_CLI; }
}
