package com.github.prepushchecker.inline;

/**
 * Builds the system and user prompts of an inline completion request. Pure.
 *
 * <p>The user prompt runs from most to least stable: file name, project context (identical while the
 * user types in one scope, see {@code ContextMemo}), recent edits, then the current file around the
 * cursor. Providers cache matching prompt prefixes, so the repeated part is cheap and fast to read;
 * {@link Prompt#stableChars()} marks where it ends for providers that need an explicit breakpoint.</p>
 */
public final class InlinePromptBuilder {

    public static final String CURSOR = "<CURSOR>";

    /** @param stableChars length of the leading part of {@code user} that repeats across keystrokes */
    public record Prompt(String system, String user, int stableChars) {
        public Prompt(String system, String user) {
            this(system, user, 0);
        }
    }

    private InlinePromptBuilder() {}

    public static Prompt build(InlineContext ctx, InlineSuggestSettings.State s) {
        StringBuilder sys = new StringBuilder();
        sys.append("You are a code completion engine. Reply with only the text to insert at ")
            .append(CURSOR).append(". ")
            .append("No explanation, no code fences, and do not repeat any text before or after the cursor. ")
            .append("Continue from the exact cursor column; indent any new lines with ")
            .append(describeIndent(ctx.indent())).append(" like the surrounding code. ")
            .append("Reference code is from elsewhere in the project: use its names, types and signatures, "
                + "never copy it as the answer. ");
        if (s.multiLine) {
            sys.append("Write at most ").append(s.maxLines).append(" lines.");
        } else {
            sys.append("Write one line only.");
        }
        if (s.extraInstructions != null && !s.extraInstructions.isBlank()) {
            sys.append("\n").append(s.extraInstructions.strip());
        }

        StringBuilder user = new StringBuilder();
        user.append("File: ").append(ctx.filePath()).append(" (").append(ctx.language()).append(")\n");
        if (ctx.related() != null && !ctx.related().isEmpty()) {
            for (InlineContext.Snippet sn : ctx.related()) {
                user.append("\n--- ").append(sn.title()).append(" ---\n").append(sn.text()).append('\n');
            }
        }
        int stable = ctx.related() == null || ctx.related().isEmpty() ? 0 : user.length();
        if (ctx.edits() != null && !ctx.edits().isEmpty()) {
            user.append("\n--- recently edited ---\n");
            for (InlineContext.Snippet sn : ctx.edits()) {
                user.append("// ").append(sn.title()).append('\n').append(sn.text()).append('\n');
            }
        }
        user.append("\n--- current file ---\n");
        if (ctx.header() != null && !ctx.header().isBlank()) {
            user.append(ctx.header()).append("\n…\n");
        }
        user.append(ctx.prefix()).append(CURSOR).append(ctx.suffix());
        return new Prompt(sys.toString(), user.toString(), stable);
    }

    static String describeIndent(String indent) {
        if (indent == null || indent.isEmpty()) return "the same indentation";
        if (indent.equals("\t")) return "tabs";
        return indent.length() + " spaces per level";
    }
}
