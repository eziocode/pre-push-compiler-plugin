package com.github.prepushchecker.commitgen;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;

/**
 * One request to an AI provider.
 *
 * <p>Commit messages are short free text. Reviews and fixes are longer and must come back as
 * a JSON object, so they get a larger output budget, a longer timeout and no commit-message
 * cleanup: the caller parses them with {@link AiOutputSanitizer#cleanStructured}.</p>
 */
public record AiRequest(@NotNull String system,
                        @NotNull String user,
                        @NotNull Kind kind,
                        int maxOutputTokens,
                        @NotNull Duration timeout,
                        @Nullable String model,
                        @Nullable java.util.function.Consumer<String> onPartial,
                        int stableUserChars) {

    /** Request without partial-answer updates. */
    public AiRequest(@NotNull String system, @NotNull String user, @NotNull Kind kind, int maxOutputTokens,
                     @NotNull Duration timeout, @Nullable String model) {
        this(system, user, kind, maxOutputTokens, timeout, model, null, 0);
    }

    public AiRequest(@NotNull String system, @NotNull String user, @NotNull Kind kind, int maxOutputTokens,
                     @NotNull Duration timeout, @Nullable String model,
                     @Nullable java.util.function.Consumer<String> onPartial) {
        this(system, user, kind, maxOutputTokens, timeout, model, onPartial, 0);
    }

    public enum Kind { COMMIT_MESSAGE, REVIEW, FIX, COMPLETION }

    public static final Duration COMPLETION_FAST_TIMEOUT = Duration.ofSeconds(15);
    public static final Duration COMPLETION_SLOW_TIMEOUT = Duration.ofSeconds(60);
    /** Claude / Codex CLI completions, served by a pre-started process. */
    public static final Duration COMPLETION_WARM_CLI_TIMEOUT = Duration.ofSeconds(20);

    public static @NotNull AiRequest commitMessage(@NotNull String system, @NotNull String user) {
        return new AiRequest(system, user, Kind.COMMIT_MESSAGE, 1500, Duration.ofSeconds(120), null);
    }

    public static @NotNull AiRequest review(@NotNull String system, @NotNull String user) {
        return new AiRequest(system, user, Kind.REVIEW, 8192, Duration.ofSeconds(240), null);
    }

    public static @NotNull AiRequest fix(@NotNull String system, @NotNull String user) {
        return new AiRequest(system, user, Kind.FIX, 4096, Duration.ofSeconds(180), null);
    }

    /** Short inline code completion; {@code model} overrides the provider's configured model. */
    public static @NotNull AiRequest completion(@NotNull String system, @NotNull String user,
                                                @Nullable String model, @NotNull Duration timeout) {
        return new AiRequest(system, user, Kind.COMPLETION, 256, timeout, model);
    }

    /** {@code true} when the answer must be a JSON object rather than plain text. */
    public boolean structured() {
        return kind == Kind.REVIEW || kind == Kind.FIX;
    }

    /**
     * The instructions every provider sends: {@link #system()} plus the closing "reply with only …"
     * rule. Completions go out without the rule on the APIs, whose answer needs no CLI-style cleanup.
     */
    public @NotNull String instructions() {
        return kind == Kind.COMPLETION ? system : com.github.prepushchecker.commitgen.cli.AiCliCommand.instructions(system, this);
    }

    /**
     * Fails when the model stopped at its output limit: a cut-off review or message must not be used as
     * if it were whole. Completions are exempt, a shorter suggestion is still a suggestion.
     */
    public void requireComplete(@NotNull String label, boolean cutOff) {
        if (!cutOff || kind == Kind.COMPLETION) return;
        throw new IllegalStateException(label + ": the answer was cut off at the model's output limit, so it was not used. "
            + "Try again with fewer files, or choose another model in " + CommitMessageSettings.SETTINGS_PATH + ".");
    }

    /** {@code true} for as-you-type completions, where a CLI should trade depth for latency. */
    public boolean lowLatency() {
        return kind == Kind.COMPLETION;
    }

    public @NotNull AiRequest withTimeout(@NotNull Duration newTimeout) {
        return new AiRequest(system, user, kind, maxOutputTokens, newTimeout, model, onPartial, stableUserChars);
    }

    /**
     * The same request, marking the first {@code chars} of {@link #user()} as stable across requests
     * (context that repeats while the user types). Providers with explicit prompt caching cache up to
     * there; others ignore it (their caching is automatic prefix matching).
     */
    public @NotNull AiRequest withStableUserChars(int chars) {
        int n = Math.max(0, Math.min(chars, user.length()));
        return new AiRequest(system, user, kind, maxOutputTokens, timeout, model, onPartial, n);
    }

    /**
     * The same request, with {@code listener} receiving the answer so far each time it grows
     * (providers that can stream call it; others never do). Called on a background thread.
     */
    public @NotNull AiRequest withPartial(@Nullable java.util.function.Consumer<String> listener) {
        return new AiRequest(system, user, kind, maxOutputTokens, timeout, model, listener, stableUserChars);
    }

    /** The per-request model when set, otherwise the provider's configured {@code fallback}. */
    public @NotNull String modelOr(@NotNull String fallback) {
        return model != null && !model.isBlank() ? model : fallback;
    }
}
