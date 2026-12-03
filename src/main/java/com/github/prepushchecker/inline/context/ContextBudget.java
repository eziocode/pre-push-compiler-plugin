package com.github.prepushchecker.inline.context;

import com.github.prepushchecker.inline.InlineContext;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shares the related-context character budget between candidate snippets by priority. A snippet
 * that does not fit whole is cut at a line boundary (with a marker) instead of being dropped, as
 * long as a useful part of it fits. Duplicate titles are kept once. Pure.
 */
public final class ContextBudget {

    /** Lower {@code priority} comes first; ties keep their insertion order. */
    public record Candidate(@NotNull String title, @NotNull String text, int priority) {}

    /** Priorities, most important first. */
    public static final int RECEIVER = 0;
    public static final int ENCLOSING_TYPES = 1;
    public static final int CARET_SYMBOLS = 2;
    public static final int NAME_LOOKUP = 3;
    public static final int SIMILAR = 4;

    /** A cut snippet must keep at least this much to be worth sending. */
    static final int MIN_USEFUL = 160;
    static final String CUT_MARKER = "  … (cut)";

    private ContextBudget() {}

    public static @NotNull List<InlineContext.Snippet> allocate(@NotNull List<Candidate> candidates, int budget) {
        List<Candidate> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparingInt(Candidate::priority)); // stable
        List<InlineContext.Snippet> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int remaining = budget;
        for (Candidate c : ordered) {
            if (remaining <= 0) break;
            if (c.text().isBlank() || !seen.add(c.title())) continue;
            if (c.text().length() <= remaining) {
                out.add(new InlineContext.Snippet(c.title(), c.text()));
                remaining -= c.text().length();
                continue;
            }
            if (remaining < MIN_USEFUL) continue; // a smaller, later snippet may still fit whole
            String cut = cutAtLine(c.text(), remaining - CUT_MARKER.length() - 1);
            if (cut.length() < MIN_USEFUL / 2) continue;
            String text = cut + "\n" + CUT_MARKER;
            out.add(new InlineContext.Snippet(c.title(), text));
            remaining -= text.length();
        }
        return out;
    }

    /** The longest prefix of {@code text} ending at a line end and at most {@code max} chars. */
    static @NotNull String cutAtLine(@NotNull String text, int max) {
        if (max <= 0) return "";
        if (text.length() <= max) return text;
        int nl = text.lastIndexOf('\n', max);
        return nl <= 0 ? "" : text.substring(0, nl);
    }
}
