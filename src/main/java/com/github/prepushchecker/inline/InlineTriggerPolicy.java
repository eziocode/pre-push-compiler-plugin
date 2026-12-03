package com.github.prepushchecker.inline;

import org.jetbrains.annotations.NotNull;

/** Pure decision table: whether an editor event may request, reuse a cached, or skip a suggestion. */
public final class InlineTriggerPolicy {

    public enum Event { TYPED, ENTER, BACKSPACE, OTHER }

    public enum Decision { REQUEST, CACHE_ONLY, NONE }

    /**
     * Editor state gathered on the EDT at the moment of the event. {@code lookupActive} is informational:
     * an open completion popup does not block suggestions (Copilot shows both).
     */
    public record EditorFacts(boolean focused, int caretCount, boolean hasSelection, boolean writable,
                              boolean lookupActive, boolean templateActive, boolean inProject,
                              boolean extensionDisabled, boolean sensitive) {
    }

    private InlineTriggerPolicy() {
    }

    /** Shortest wait before a request, whatever the setting. */
    static final int MIN_DEBOUNCE_MS = 75;

    /**
     * The wait before asking, given the character before the caret: the configured value mid-word
     * (more letters are likely coming), less than half of it where a suggestion is most wanted
     * (after {@code . ( { , =}, a new line, or a space at the end of a line).
     */
    public static int debounceMs(char before, boolean atLineEnd, int configured) {
        boolean eager = switch (before) {
            case '.', '(', '{', ',', '=', '\n', ':' -> true;
            case ' ' -> atLineEnd;
            default -> false;
        };
        return eager ? Math.max(MIN_DEBOUNCE_MS, configured * 2 / 5) : configured;
    }

    public static boolean eligible(@NotNull EditorFacts f) {
        return f.focused() && f.caretCount() == 1 && !f.hasSelection() && f.writable()
            && !f.templateActive() && f.inProject()
            && !f.extensionDisabled() && !f.sensitive();
    }

    public static @NotNull Decision decide(@NotNull Event e, @NotNull EditorFacts f, boolean enabled,
                                           @NotNull InlineSuggestSettings.Trigger effective, boolean paused) {
        if (!enabled || !eligible(f)) {
            return Decision.NONE;
        }
        return switch (e) {
            case BACKSPACE -> Decision.CACHE_ONLY;
            case TYPED, ENTER -> effective == InlineSuggestSettings.Trigger.AUTO && !paused
                ? Decision.REQUEST : Decision.CACHE_ONLY;
            case OTHER -> Decision.NONE;
        };
    }
}
