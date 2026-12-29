package com.github.prepushchecker.commitgen;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Checks a generated commit message against the rules the plugin itself states in the prompt
 * (subject length, prefix, Conventional Commits). A rules file's own decision tree cannot be
 * checked here and is left to the model. Pure.
 */
public final class CommitMessageValidator {

    /**
     * The checkable rules of one prompt.
     *
     * @param maxSubjectLength 0 for no limit
     * @param prefix           expanded prefix every subject must start with, "" for none
     * @param conventional     subject (after the prefix) must be {@code type(scope)!: text}
     * @param body             whether the message needs a body after the subject
     */
    public record Rules(int maxSubjectLength, @NotNull String prefix, boolean conventional, @NotNull Body body) {
        public static final Rules NONE = new Rules(0, "", false);

        public Rules(int maxSubjectLength, @NotNull String prefix, boolean conventional) {
            this(maxSubjectLength, prefix, conventional, Body.OPTIONAL);
        }
    }

    public enum Body {
        /** Not checked. */
        OPTIONAL,
        /** Asked for again when missing, but a message without one is accepted (the user's own rules may forbid it). */
        EXPECTED,
        /** Asked for again when missing; still missing is an error. */
        REQUIRED
    }

    static final String MISSING_BODY = "The body is missing. After the summary line, leave one blank line and write a "
        + "body that says what changed and why, covering every changed file. One or two sentences are enough for a "
        + "small change. Use only what the diff shows.";

    /** {@code true} when {@code message} has text after its first line that is not the first line again. */
    public static boolean hasBody(@NotNull String message) {
        String m = message.strip();
        int nl = m.indexOf('\n');
        if (nl < 0) return false;
        String body = m.substring(nl).strip();
        return !body.isEmpty() && !body.equalsIgnoreCase(m.substring(0, nl).strip());
    }

    static final Pattern CONVENTIONAL = Pattern.compile(
        "^(feat|fix|refactor|docs|test|tests|chore|style|perf|ci|build|revert)(\\([^()\\n]+\\))?!?: \\S.*");

    private CommitMessageValidator() {}

    /**
     * Fixes what needs no judgement: adds a missing prefix and the blank line between summary and body.
     * Everything else is left to {@link #violations} and the model.
     */
    public static @NotNull String autoFix(@NotNull String message, @NotNull Rules rules) {
        return withPrefix(separateBody(message), rules);
    }

    private static @NotNull String separateBody(@NotNull String message) {
        int nl = message.indexOf('\n');
        if (nl < 0 || message.substring(0, nl).isBlank()) return message;
        int next = message.indexOf('\n', nl + 1);
        String second = message.substring(nl + 1, next < 0 ? message.length() : next);
        return second.isBlank() ? message : message.substring(0, nl) + "\n\n" + message.substring(nl + 1);
    }

    private static @NotNull String withPrefix(@NotNull String message, @NotNull Rules rules) {
        if (rules.prefix().isBlank() || message.isBlank()) return message;
        String prefix = rules.prefix();
        if (message.startsWith(prefix) || message.startsWith(prefix.strip())) return message;
        boolean spaced = Character.isWhitespace(prefix.charAt(prefix.length() - 1));
        return prefix + (spaced ? "" : " ") + message.stripLeading();
    }

    /** Human-readable rule breaks of {@code message}; empty when it complies. */
    public static @NotNull List<String> violations(@NotNull String message, @NotNull Rules rules) {
        List<String> out = new ArrayList<>();
        String subject = message.strip().lines().findFirst().orElse("");
        if (subject.isEmpty()) {
            out.add("The message is empty.");
            return out;
        }
        if (rules.maxSubjectLength() > 0 && subject.length() > rules.maxSubjectLength()) {
            out.add("The subject line is " + subject.length() + " characters; it must be at most "
                + rules.maxSubjectLength() + ". Shorten it and move detail into the body.");
        }
        String rest = subject;
        if (!rules.prefix().isBlank()) {
            String prefix = rules.prefix().strip();
            if (!subject.startsWith(prefix)) {
                out.add("The subject must start with \"" + prefix + "\".");
            } else {
                rest = subject.substring(prefix.length()).strip();
            }
        }
        if (rules.conventional() && !CONVENTIONAL.matcher(rest).matches()) {
            out.add("The subject must follow Conventional Commits: <type>(<optional scope>): <subject>, "
                + "with type one of feat, fix, refactor, docs, test, chore, style, perf, ci, build, revert.");
        }
        if (rules.body() != Body.OPTIONAL && !hasBody(message)) {
            out.add(MISSING_BODY + (rules.body() == Body.EXPECTED
                ? " Leave it out only if the project's rules ask for a message without a body." : ""));
        }
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        if (message.contains("```")) out.add("Remove the code fences.");
        if (lower.contains("co-authored-by:") || lower.contains("signed-off-by:")) {
            out.add("Remove the Co-Authored-By / Signed-off-by trailers.");
        }
        return out;
    }

    /** The user prompt of the repair call: the original task, the answer and what it broke. */
    public static @NotNull String repairPrompt(@NotNull String originalUser, @NotNull String answer,
                                               @NotNull List<String> violations) {
        StringBuilder sb = new StringBuilder(originalUser.strip());
        sb.append("\n\n---\n\nYour previous commit message was:\n\n").append(answer.strip())
            .append("\n\nIt breaks these rules:\n");
        for (String v : violations) sb.append("- ").append(v).append('\n');
        sb.append("\nReturn the corrected commit message only. Keep everything that was already right.");
        return sb.toString();
    }
}
