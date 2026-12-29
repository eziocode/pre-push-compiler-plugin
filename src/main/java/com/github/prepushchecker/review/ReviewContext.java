package com.github.prepushchecker.review;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds to each reviewed file the lines its diff does not show, so a rule about code elsewhere in the
 * file (a list, a field, an import) can be checked instead of guessed. Built once, before a provider
 * is involved: every provider gets the same text. Pure.
 */
final class ReviewContext {

    /** Most context for one file. */
    static final int MAX_CONTEXT_CHARS = 20_000;
    private static final int MIN_CONTEXT_CHARS = 200;
    private static final Pattern SHOWN = Pattern.compile("^ *(\\d+) [ +] ");

    private ReviewContext() {}

    /**
     * {@code batch} with context filled in from {@code contents} (display path to file content). Only
     * the room the diffs leave below {@code maxChars} is used, shared fairly, so diffs are never cut or
     * moved to another request because of it.
     */
    static @NotNull List<ReviewPrompt.FileDiff> fill(@NotNull List<ReviewPrompt.FileDiff> batch,
                                                     @NotNull Map<String, String> contents, int maxChars) {
        int room = maxChars;
        for (ReviewPrompt.FileDiff f : batch) room -= f.numberedDiff().length() + f.displayPath().length() + 200;
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) if (contents.containsKey(batch.get(i).displayPath())) order.add(i);
        order.sort(Comparator.comparingInt(i -> contents.get(batch.get(i).displayPath()).length()));
        List<ReviewPrompt.FileDiff> out = new ArrayList<>(batch);
        for (int k = 0; k < order.size(); k++) {
            int budget = Math.min(MAX_CONTEXT_CHARS, room / (order.size() - k)); // smallest first: leftovers go on
            if (budget < MIN_CONTEXT_CHARS) break;
            ReviewPrompt.FileDiff f = batch.get(order.get(k));
            String context = rest(contents.get(f.displayPath()), f.numberedDiff(), budget);
            room -= context.length();
            out.set(order.get(k), f.withContext(context));
        }
        return out;
    }

    /**
     * The numbered lines of {@code content} that {@code numberedDiff} does not show, within
     * {@code budget} characters. When not all fit, lines near the top of the file (imports, fields) and
     * near the changes are kept. Blank for a new file, or a diff cut for length (its unseen lines may
     * be changed ones).
     */
    static @NotNull String rest(@NotNull String content, @NotNull String numberedDiff, int budget) {
        if (numberedDiff.startsWith("@@ new file @@") || numberedDiff.endsWith(ReviewPrompt.CUT_MARK)) return "";
        TreeSet<Integer> shown = new TreeSet<>();
        for (String line : numberedDiff.split("\n")) {
            Matcher m = SHOWN.matcher(line);
            if (m.find()) shown.add(Integer.parseInt(m.group(1)));
        }
        String[] lines = content.replace("\r\n", "\n").split("\n", -1);
        int total = lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
        List<Integer> hidden = new ArrayList<>();
        for (int n = 1; n <= total; n++) if (!shown.contains(n)) hidden.add(n);
        hidden.sort(Comparator.comparingInt(n -> {
            Integer below = shown.floor(n);
            Integer above = shown.ceiling(n);
            int nearest = Math.min(below == null ? Integer.MAX_VALUE : n - below, above == null ? Integer.MAX_VALUE : above - n);
            return Math.min(n, nearest);
        }));
        TreeSet<Integer> kept = new TreeSet<>();
        int used = 0;
        for (int n : hidden) {
            used += lines[n - 1].length() + 9;
            if (used > budget) break;
            kept.add(n);
        }
        StringBuilder out = new StringBuilder();
        int previous = 0;
        for (int n : kept) {
            if (n != previous + 1) gap(out, previous + 1, n - 1, shown);
            out.append(String.format("%5d   ", n)).append(lines[n - 1]).append('\n');
            previous = n;
        }
        if (previous > 0 && previous < total) gap(out, previous + 1, total, shown);
        return out.toString();
    }

    private static void gap(StringBuilder out, int from, int to, TreeSet<Integer> shown) {
        boolean inDiff = shown.subSet(from, true, to, true).size() == to - from + 1;
        out.append("      … lines ").append(from).append('-').append(to)
            .append(inDiff ? " are in the diff above\n" : " are in the diff above or not shown\n");
    }
}
