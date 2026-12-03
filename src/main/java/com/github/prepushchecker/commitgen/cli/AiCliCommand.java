package com.github.prepushchecker.commitgen.cli;

import com.github.prepushchecker.commitgen.AiRequest;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds argument vectors for the local AI CLIs. Pure functions — no I/O. */
public final class AiCliCommand {

    /** Matches {@code {model?...}} conditional segments (no nested braces other than {model}). */
    private static final Pattern MODEL_CONDITIONAL =
        Pattern.compile("\\{model\\?((?:[^{}]|\\{model\\})*)\\}");

    private AiCliCommand() {}

    /** {@code claude -p --output-format text [--model M] [extra…]}; prompt goes on stdin. */
    public static @NotNull List<String> claude(@NotNull String path, @Nullable String model,
                                               @Nullable String extraArgs) {
        return claude(path, model, extraArgs, false);
    }

    /**
     * As {@link #claude(String, String, String)}; {@code lowLatency} (inline completions) turns off
     * tools, MCP servers and session saving, which roughly halves the time to answer. The user's
     * extra args come after and can still override these.
     */
    public static @NotNull List<String> claude(@NotNull String path, @Nullable String model,
                                               @Nullable String extraArgs, boolean lowLatency) {
        return claude(path, model, extraArgs, lowLatency, null);
    }

    /**
     * As {@link #claude(String, String, String, boolean)}; a non-blank {@code effort} adds
     * {@code --effort <effort>} before the user's extra args, which can still override it.
     */
    public static @NotNull List<String> claude(@NotNull String path, @Nullable String model,
                                               @Nullable String extraArgs, boolean lowLatency,
                                               @Nullable String effort) {
        return claude(path, model, extraArgs, lowLatency, effort, CliCapabilities.UNKNOWN, false, true);
    }

    /**
     * Full form. When the installed CLI's {@code --help} was probed ({@code caps.known()}), every
     * request gets the overhead-stripping flags it lists ({@link #CLAUDE_LEAN}): no tools, no MCP
     * servers, no saved session, no slash commands, no user settings (hooks, plugins) and a short
     * system prompt instead of Claude Code's agent prompt and tool schemas. Unprobed, only inline
     * completions get the original three flags. {@code stream} switches to {@code stream-json}
     * with partial messages (read with {@link ClaudeStreamJson}). {@code withSettings == false}
     * adds {@code --setting-sources ""}.
     */
    public static @NotNull List<String> claude(@NotNull String path, @Nullable String model,
                                               @Nullable String extraArgs, boolean lowLatency,
                                               @Nullable String effort, @NotNull CliCapabilities caps,
                                               boolean stream, boolean withSettings) {
        boolean streaming = stream && canStreamClaude(caps);
        List<String> cmd = new ArrayList<>(List.of(path, "-p", "--output-format", streaming ? "stream-json" : "text"));
        if (streaming) {
            cmd.add("--verbose");
            cmd.add("--include-partial-messages");
        }
        if (!isBlank(model)) {
            cmd.add("--model");
            cmd.add(model.trim());
        }
        if (caps.known()) {
            for (List<String> flag : CLAUDE_LEAN) {
                if (!caps.supports(flag.get(0))) continue;
                if (withSettings && flag.get(0).equals("--setting-sources")) continue;
                cmd.addAll(flag);
            }
        } else if (lowLatency) {
            cmd.addAll(CLAUDE_LOW_LATENCY);
        }
        if (!isBlank(effort)) {
            cmd.add("--effort");
            cmd.add(effort.trim());
        }
        cmd.addAll(tokenize(extraArgs));
        return cmd;
    }

    /**
     * Argv for a {@link WarmClaudePool} process: the lean {@link #claude} command with
     * {@code --input-format stream-json} and streamed JSON output, so the prompt is sent as a JSON
     * message after the process has started.
     */
    public static @NotNull List<String> claudePooled(@NotNull String path, @Nullable String model,
                                                     @Nullable String extraArgs, @Nullable String effort,
                                                     @NotNull CliCapabilities caps, boolean withSettings) {
        List<String> cmd = claude(path, model, extraArgs, true, effort, caps, true, withSettings);
        cmd.addAll(2, List.of("--input-format", "stream-json"));
        return cmd;
    }

    /** {@code true} when the CLI can print partial answers as JSON events. */
    public static boolean canStreamClaude(@NotNull CliCapabilities caps) {
        return caps.supports("--include-partial-messages") && caps.supports("--verbose");
    }

    /**
     * Replaces Claude Code's agent system prompt: the real instructions travel in the user
     * message (see {@link #combinePrompt}), so this only needs to keep the model on task.
     */
    public static final String LEAN_SYSTEM_PROMPT =
        "You are a non-interactive text generator called from an IDE plugin. Follow the instructions "
            + "in the user message exactly and reply with the requested text only. You have no tools.";

    /** Flags (option first) added when the installed claude lists the option. */
    static final List<List<String>> CLAUDE_LEAN = List.of(
        List.of("--tools", ""),
        List.of("--strict-mcp-config"),
        List.of("--no-session-persistence"),
        List.of("--disable-slash-commands"),
        List.of("--setting-sources", ""),
        List.of("--system-prompt", LEAN_SYSTEM_PROMPT));

    /** Default claude model for commit messages when none is set: fast and plenty for the task. */
    public static final String CLAUDE_FAST_MODEL = "haiku";

    /**
     * The model to run: the configured one, else {@code haiku} for inline completions and commit
     * messages. Review and fix keep the CLI's default (they need the depth).
     */
    public static @Nullable String claudeModelFor(@NotNull AiRequest request, @Nullable String configured) {
        if (!isBlank(configured)) return configured;
        return request.kind() == AiRequest.Kind.COMPLETION || request.kind() == AiRequest.Kind.COMMIT_MESSAGE
            ? CLAUDE_FAST_MODEL : configured;
    }

    /**
     * Codex counterpart of {@link #claudeModelFor}: the configured model, else {@code fast} (the
     * catalogue's small tier, see {@link AiCliModels#codexFastModelCached}) for inline completions and
     * commit messages. Review and fix keep Codex's default. {@code null} means Codex's default.
     */
    public static @Nullable String codexModelFor(@NotNull AiRequest request, @Nullable String configured,
                                                 @Nullable String fast) {
        if (!isBlank(configured)) return configured.trim();
        boolean quick = request.kind() == AiRequest.Kind.COMPLETION || request.kind() == AiRequest.Kind.COMMIT_MESSAGE;
        return quick && !isBlank(fast) ? fast.trim() : null;
    }

    /**
     * Speed flags for catalog CLIs run through an args template, inserted right after the binary
     * and only when the installed version lists them (copilot: no built-in MCP servers, no repo
     * instructions; gemini / qwen: no extensions).
     */
    public static @NotNull List<String> leanTemplateFlags(@Nullable AiCli cli, @NotNull CliCapabilities caps) {
        List<String> out = new ArrayList<>();
        if (cli == null || !caps.known()) return out;
        switch (cli) {
            case COPILOT -> {
                if (caps.supports("--disable-builtin-mcps")) out.add("--disable-builtin-mcps");
                if (caps.supports("--no-custom-instructions")) out.add("--no-custom-instructions");
            }
            case GEMINI, QWEN -> {
                if (caps.supports("--extensions")) {
                    out.add("--extensions");
                    out.add("none");
                }
            }
            default -> { }
        }
        return out;
    }

    /**
     * The configured reasoning effort applies to commit messages; inline completions always run at
     * {@code low} (fastest level every current CLI accepts); review and fix keep the CLI's own
     * default (they need the depth).
     */
    public static @Nullable String effortFor(@NotNull AiRequest request, @Nullable String configured) {
        return switch (request.kind()) {
            case COMMIT_MESSAGE -> configured;
            case COMPLETION -> COMPLETION_EFFORT;
            default -> null;
        };
    }

    /** Reasoning effort for inline completions. */
    public static final String COMPLETION_EFFORT = "low";

    /** Flags added for inline completions when the CLI was not probed: no tools, no MCP servers, no saved session. */
    static final List<String> CLAUDE_LOW_LATENCY =
        List.of("--tools", "", "--strict-mcp-config", "--no-session-persistence");

    /** Config override that makes {@code codex exec} answer faster; used for inline completions only. */
    static final String CODEX_LOW_EFFORT = "model_reasoning_effort=\"low\"";

    /**
     * {@code codex exec --skip-git-repo-check --sandbox read-only --color never
     * [-m M] --output-last-message <file> [extra…] -}; prompt goes on stdin.
     */
    public static @NotNull List<String> codex(@NotNull String path, @Nullable String model,
                                              @Nullable String extraArgs,
                                              @NotNull Path lastMessageFile) {
        return codex(path, model, extraArgs, lastMessageFile, false);
    }

    /**
     * As {@link #codex(String, String, String, Path)}; {@code lowLatency} adds
     * {@code -c model_reasoning_effort="low"} before the user's extra args, which can still override it.
     */
    public static @NotNull List<String> codex(@NotNull String path, @Nullable String model,
                                              @Nullable String extraArgs,
                                              @NotNull Path lastMessageFile, boolean lowLatency) {
        return codex(path, model, extraArgs, lastMessageFile, lowLatency, null);
    }

    /**
     * As {@link #codex(String, String, String, Path, boolean)}; a non-blank {@code effort} (and not
     * {@code lowLatency}, which already forces low) adds {@code -c model_reasoning_effort="<effort>"}.
     */
    public static @NotNull List<String> codex(@NotNull String path, @Nullable String model,
                                              @Nullable String extraArgs,
                                              @NotNull Path lastMessageFile, boolean lowLatency,
                                              @Nullable String effort) {
        return codex(path, model, extraArgs, lastMessageFile, lowLatency, effort, CliCapabilities.UNKNOWN);
    }

    /**
     * Full form. When the probed CLI lists {@code --ephemeral}, every request runs without a saved
     * session and with no MCP servers ({@code -c mcp_servers={}}), which codex otherwise starts
     * before answering.
     */
    public static @NotNull List<String> codex(@NotNull String path, @Nullable String model,
                                              @Nullable String extraArgs,
                                              @NotNull Path lastMessageFile, boolean lowLatency,
                                              @Nullable String effort, @NotNull CliCapabilities caps) {
        List<String> cmd = new ArrayList<>(List.of(
            path, "exec", "--skip-git-repo-check", "--sandbox", "read-only", "--color", "never"));
        if (!isBlank(model)) {
            cmd.add("-m");
            cmd.add(model.trim());
        }
        cmd.add("--output-last-message");
        cmd.add(lastMessageFile.toString());
        boolean lean = caps.known() && caps.supports("--ephemeral");
        if (lean || lowLatency) cmd.add("--ephemeral");
        if (lean) {
            cmd.add("-c");
            cmd.add(CODEX_NO_MCP);
        }
        if (lowLatency) {
            cmd.add("-c");
            cmd.add(CODEX_LOW_EFFORT);
        } else if (!isBlank(effort)) {
            cmd.add("-c");
            cmd.add("model_reasoning_effort=\"" + effort.trim() + "\"");
        }
        cmd.addAll(tokenize(extraArgs));
        cmd.add("-");
        return cmd;
    }

    /** Config override that starts no MCP servers. */
    static final String CODEX_NO_MCP = "mcp_servers={}";

    /**
     * Expands a user args template for a generic CLI.
     * <ul>
     *   <li>{@code {model?...}} — kept (with {@code {model}} substituted) only when a model is set.</li>
     *   <li>{@code {model}} — the model name as a single argument.</li>
     *   <li>{@code {prompt}} — the full prompt as a single argument. When absent the
     *       caller sends the prompt on stdin.</li>
     * </ul>
     */
    public static @NotNull List<String> fromTemplate(@NotNull String path, @Nullable String template,
                                                     @Nullable String model, @NotNull String prompt) {
        String expanded = expandModelConditionals(template == null ? "" : template, model);
        List<String> cmd = new ArrayList<>();
        cmd.add(path);
        for (String token : tokenize(expanded)) {
            String value = token
                .replace("{model}", model == null ? "" : model.trim())
                .replace("{prompt}", prompt);
            cmd.add(value);
        }
        return cmd;
    }

    /** {@code true} when {@code template} passes the prompt as an argument. */
    public static boolean usesPromptArg(@Nullable String template) {
        return template != null && template.contains("{prompt}");
    }

    static @NotNull String expandModelConditionals(@NotNull String template, @Nullable String model) {
        Matcher m = MODEL_CONDITIONAL.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(isBlank(model) ? "" : m.group(1)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Splits on whitespace, honouring single and double quotes. */
    public static @NotNull List<String> tokenize(@Nullable String args) {
        List<String> out = new ArrayList<>();
        if (args == null || args.isBlank()) return out;
        StringBuilder cur = new StringBuilder();
        boolean inToken = false;
        char quote = 0;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0; else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                inToken = true;
            } else if (Character.isWhitespace(c)) {
                if (inToken) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    inToken = false;
                }
            } else {
                cur.append(c);
                inToken = true;
            }
        }
        if (inToken) out.add(cur.toString());
        return out;
    }

    /** Joins system and user prompts into one block for CLIs that take a single prompt. */
    public static @NotNull String combinePrompt(@NotNull String systemPrompt, @NotNull String userPrompt) {
        return combinePrompt(systemPrompt, userPrompt, false);
    }

    /**
     * Joins the prompts for a single-prompt CLI. {@code structured} requests ask for the JSON
     * object only; commit messages ask for plain text only. Both forbid running tools.
     */
    public static @NotNull String combinePrompt(@NotNull String systemPrompt, @NotNull String userPrompt,
                                                boolean structured) {
        return systemPrompt.strip() + "\n\n" + replyRule(structured) + "\n\n---\n\n" + userPrompt.strip() + "\n";
    }

    private static @NotNull String replyRule(boolean structured) {
        return structured
            ? "Reply with ONLY the JSON object described above — no prose, no explanation, "
                + "do not run tools or edit files."
            : "Reply with ONLY the commit message text — no preamble, no code fences, "
                + "do not run tools or edit files.";
    }

    /**
     * Request-aware overload: completions ask for the code to insert only; every other kind
     * uses {@link #combinePrompt(String, String, boolean)} unchanged.
     */
    public static @NotNull String combinePrompt(@NotNull String systemPrompt, @NotNull String userPrompt,
                                                @NotNull AiRequest request) {
        return systemPrompt.strip() + "\n\n" + replyRule(request) + "\n\n---\n\n" + userPrompt.strip() + "\n";
    }

    /**
     * The system prompt plus the reply rule, for a CLI that takes instructions apart from the task
     * (codex app-server {@code developerInstructions}). The user prompt then goes alone as the input.
     */
    public static @NotNull String instructions(@NotNull String systemPrompt, @NotNull AiRequest request) {
        return systemPrompt.strip() + "\n\n" + replyRule(request);
    }

    /** The closing "reply with only \u2026" rule for {@code request}'s kind. */
    public static @NotNull String replyRule(@NotNull AiRequest request) {
        if (request.kind() == AiRequest.Kind.COMPLETION) {
            return "Reply with ONLY the code to insert \u2014 no explanation, no code fences, "
                + "do not run tools or edit files.";
        }
        return replyRule(request.structured());
    }

    private static boolean isBlank(@Nullable String s) {
        return s == null || s.isBlank();
    }
}
