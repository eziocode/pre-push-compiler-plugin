package com.github.prepushchecker.review;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Narrows a unified diff to the developer's own lines. An added line that a merge brought in
 * becomes context; a hunk with no own added line is dropped, unless it only deletes. New-side line
 * numbers do not change, so findings still point at the right lines.
 */
final class ReviewDiffFilter {

    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@(.*)$");

    private ReviewDiffFilter() {}

    /**
     * @param diff     unified diff of one file
     * @param ownLines new-side line numbers written by the developer's own commits
     * @return the narrowed diff; blank when nothing of the developer's own is left
     */
    static @NotNull String keepOwn(@NotNull String diff, @NotNull Set<Integer> ownLines) {
        StringBuilder out = new StringBuilder();
        StringBuilder header = new StringBuilder();
        boolean any = false;
        boolean inHunk = false;
        int oldStart = 0;
        int newStart = 0;
        String tail = "";
        List<String> body = new ArrayList<>();
        for (String line : diff.replace("\r\n", "\n").split("\n", -1)) {
            Matcher m = HUNK.matcher(line);
            if (m.matches()) {
                if (inHunk) any |= flush(out, oldStart, newStart, tail, body, ownLines);
                oldStart = Integer.parseInt(m.group(1));
                newStart = Integer.parseInt(m.group(2));
                tail = m.group(3);
                body.clear();
                inHunk = true;
                continue;
            }
            if (!inHunk) {
                if (!line.isEmpty()) header.append(line).append('\n');
                continue;
            }
            if (line.isEmpty()) continue;
            char c = line.charAt(0);
            if (c == '+' || c == '-' || c == ' ' || c == '\\') {
                body.add(line);
            } else {
                any |= flush(out, oldStart, newStart, tail, body, ownLines);
                body.clear();
                inHunk = false;
                if (!line.isEmpty()) header.append(line).append('\n');
            }
        }
        if (inHunk) any |= flush(out, oldStart, newStart, tail, body, ownLines);
        return any ? header + out.toString() : "";
    }

    /** Appends the narrowed hunk when it still holds a change of the developer's own. */
    private static boolean flush(StringBuilder out, int oldStart, int newStart, String tail, List<String> body,
                                 Set<Integer> ownLines) {
        boolean ownAdded = false;
        boolean anyAdded = false;
        boolean anyDeleted = false;
        int newLine = newStart;
        List<String> kept = new ArrayList<>(body.size());
        int oldCount = 0;
        int newCount = 0;
        for (String l : body) {
            char c = l.charAt(0);
            if (c == '+') {
                anyAdded = true;
                if (ownLines.contains(newLine)) {
                    ownAdded = true;
                    kept.add(l);
                } else {
                    kept.add(" " + l.substring(1));
                    oldCount++;
                }
                newCount++;
                newLine++;
            } else if (c == '-') {
                anyDeleted = true;
                kept.add(l);
                oldCount++;
            } else if (c == ' ') {
                kept.add(l);
                oldCount++;
                newCount++;
                newLine++;
            } else {
                kept.add(l); // "\ No newline at end of file"
            }
        }
        // Deletions next to merged-in additions are the merge replacing code: not the developer's.
        if (!ownAdded && (anyAdded || !anyDeleted)) return false;
        out.append("@@ -").append(oldStart).append(',').append(oldCount)
            .append(" +").append(newStart).append(',').append(newCount).append(" @@").append(tail).append('\n');
        for (String l : kept) out.append(l).append('\n');
        return true;
    }

    /** A whole file as one all-added hunk, so {@link #keepOwn} can narrow a new file too. */
    static @NotNull String asAddedFile(@NotNull String content) {
        String[] lines = content.replace("\r\n", "\n").split("\n", -1);
        int count = lines.length > 0 && lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
        StringBuilder out = new StringBuilder("@@ -0,0 +1,").append(count).append(" @@\n");
        for (int i = 0; i < count; i++) out.append('+').append(lines[i]).append('\n');
        return out.toString();
    }
}
