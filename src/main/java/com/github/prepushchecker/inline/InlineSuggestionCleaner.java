package com.github.prepushchecker.inline;

import com.github.prepushchecker.commitgen.AiOutputSanitizer;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Turns raw model output into the text to show as an inline suggestion. Pure. */
public final class InlineSuggestionCleaner {

    private static final int MIN_ECHO_LENGTH = 3;

    private InlineSuggestionCleaner() {}

    /** @return the text to insert; {@code ""} means show nothing */
    public static String clean(@Nullable String raw, String prefix, String suffix, boolean multiLine, int maxLines) {
        String text = AiOutputSanitizer.cleanCompletion(raw);
        if (text.isEmpty()) return "";

        String echoed = lastNonBlankLine(prefix);
        if (echoed.length() >= MIN_ECHO_LENGTH) {
            String lead = text.stripLeading();
            if (lead.startsWith(echoed) && lead.length() > echoed.length()) {
                text = lead.substring(echoed.length());
                if (!prefix.isEmpty() && Character.isWhitespace(prefix.charAt(prefix.length() - 1))) {
                    text = stripLeadingHorizontal(text);
                }
            }
        }

        if (!multiLine) {
            int nl = text.indexOf('\n');
            if (nl >= 0) text = text.substring(0, nl);
        } else {
            String[] lines = text.split("\n", -1);
            if (lines.length > maxLines) {
                text = String.join("\n", List.of(lines).subList(0, Math.max(maxLines, 0)));
            }
        }

        String next = firstNonBlankLine(suffix);
        if (!next.isEmpty()) {
            String stripped = stripTrailing(text);
            if (stripped.endsWith(next)) {
                String remainder = stripped.substring(0, stripped.length() - next.length());
                if (bracketBalance(remainder) <= 0) text = remainder;
            }
        }

        text = trimLineRestOverlap(stripTrailing(text), suffix);
        text = reindent(stripTrailing(text), prefix);
        return text.isBlank() ? "" : text;
    }

    static final int MIN_OVERLAP = 3;

    /**
     * Drops the end of a single-line answer that repeats code already after the cursor on this line:
     * at {@code s.|length();} the answer {@code trim().length();} becomes {@code trim().}, so accepting
     * it does not leave {@code length();} twice. Only an overlap of at least {@link #MIN_OVERLAP} chars
     * that starts on a token boundary counts.
     */
    static String trimLineRestOverlap(String text, String suffix) {
        if (text.indexOf('\n') >= 0) return text;
        int nl = suffix.indexOf('\n');
        String rest = (nl < 0 ? suffix : suffix.substring(0, nl)).stripTrailing();
        if (rest.isBlank()) return text;
        for (int k = Math.min(text.length(), rest.length()); k >= MIN_OVERLAP; k--) {
            int start = text.length() - k;
            if (!rest.startsWith(text.substring(start))) continue;
            if (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))
                    && Character.isJavaIdentifierPart(text.charAt(start))) continue; // mid-token
            return text.substring(0, start);
        }
        return text;
    }

    /**
     * Gives continuation lines the caret line's indentation when the model wrote them with none at all
     * (it saw the cursor column, not the line's indent). Only when no continuation line is indented
     * already, so intended dedents ({@code }} closing a block) are left as they are.
     */
    static String reindent(String text, String prefix) {
        int nl = text.indexOf('\n');
        if (nl < 0) return text;
        String base = leadingWhitespace(lastLine(prefix));
        if (base.isEmpty()) return text;
        String[] lines = text.split("\n", -1);
        for (int i = 1; i < lines.length; i++) {
            if (!lines[i].isBlank() && Character.isWhitespace(lines[i].charAt(0))) return text;
        }
        StringBuilder out = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            out.append('\n');
            if (!lines[i].isBlank()) out.append(base);
            out.append(lines[i]);
        }
        return out.toString();
    }

    private static String lastLine(String s) {
        int nl = s.lastIndexOf('\n');
        return nl < 0 ? s : s.substring(nl + 1);
    }

    private static String leadingWhitespace(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return line.substring(0, i);
    }

    /** Openers minus closers over {@code ()[]{}}. */
    private static int bracketBalance(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            switch (s.charAt(i)) {
                case '(', '[', '{' -> n++;
                case ')', ']', '}' -> n--;
                default -> { }
            }
        }
        return n;
    }

    private static String lastNonBlankLine(String s) {
        String[] lines = s.split("\n", -1);
        for (int i = lines.length - 1; i >= 0; i--) {
            if (!lines[i].isBlank()) return lines[i].trim();
        }
        return "";
    }

    private static String firstNonBlankLine(String s) {
        for (String line : s.split("\n", -1)) {
            if (!line.isBlank()) return line.trim();
        }
        return "";
    }

    private static String stripLeadingHorizontal(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return s.substring(i);
    }

    private static String stripTrailing(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) end--;
        return s.substring(0, end);
    }
}
