package com.github.prepushchecker.inline.context;

import org.jetbrains.annotations.NotNull;

import java.util.regex.Pattern;

/**
 * The current file around the caret, cut on line boundaries, plus the file's import header when the
 * prefix window does not already reach it (the model then knows which types are in scope). Pure.
 */
public final class LocalScope {

    /** Lines that belong to a file's dependency header in most languages. */
    private static final Pattern HEADER_LINE = Pattern.compile(
        "^\\s*((package|import|using|require|use|namespace)\\b|#include|#import|from\\s+\\S+\\s+import\\b"
            + "|@file:|//|/\\*|\\*|\"use strict\"|'use strict').*");

    static final int HEADER_SCAN_LINES = 80;
    static final int MAX_HEADER_CHARS = 2_000;

    private LocalScope() {}

    /**
     * Text before {@code offset}: at most {@code max} chars, starting at a line start when the window
     * does not reach the file start (a raw cut when the window holds no line break).
     */
    public static @NotNull String prefix(@NotNull CharSequence text, int offset, int max) {
        int start = Math.max(0, offset - max);
        if (start > 0) {
            int nl = indexOf(text, '\n', start - 1, offset);
            if (nl >= 0 && nl + 1 < offset) start = nl + 1;
        }
        return text.subSequence(start, offset).toString();
    }

    /** Text after {@code offset}: at most {@code max} chars, ending at a line end when the window stops short of the file end. */
    public static @NotNull String suffix(@NotNull CharSequence text, int offset, int max) {
        int end = Math.min(text.length(), offset + max);
        if (end < text.length()) {
            int nl = lastIndexOf(text, '\n', offset, end);
            if (nl > offset) end = nl;
        }
        return text.subSequence(offset, end).toString();
    }

    /**
     * The file's leading package / import block (comments and blank lines included) when it ends
     * before {@code prefixStart}; "" when the prefix already shows it or the file has none.
     */
    public static @NotNull String header(@NotNull CharSequence text, int prefixStart) {
        if (prefixStart <= 0) return "";
        int pos = 0;
        int lastHeaderEnd = -1;
        boolean sawImport = false;
        for (int line = 0; line < HEADER_SCAN_LINES && pos < text.length(); line++) {
            int nl = indexOf(text, '\n', pos, text.length());
            int end = nl < 0 ? text.length() : nl;
            String l = text.subSequence(pos, end).toString();
            if (l.isBlank()) {
                pos = end + 1;
                continue;
            }
            if (!HEADER_LINE.matcher(l).matches()) break;
            if (!l.strip().startsWith("/") && !l.strip().startsWith("*")) sawImport = true;
            lastHeaderEnd = end;
            pos = end + 1;
        }
        if (!sawImport || lastHeaderEnd <= 0 || lastHeaderEnd >= prefixStart) return "";
        String header = text.subSequence(0, lastHeaderEnd).toString().strip();
        if (header.length() > MAX_HEADER_CHARS) {
            String cut = ContextBudget.cutAtLine(header, MAX_HEADER_CHARS);
            header = cut.isEmpty() ? "" : cut + "\n…";
        }
        return header;
    }

    /** The indentation unit used in {@code text}: a tab, or the smallest common leading-space step (default 4). */
    public static @NotNull String indentUnit(@NotNull CharSequence text) {
        int tabs = 0;
        int spaces = 0;
        int smallest = Integer.MAX_VALUE;
        int lineStart = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i < text.length() && text.charAt(i) != '\n') continue;
            int j = lineStart;
            while (j < i && text.charAt(j) == ' ') j++;
            int lead = j - lineStart;
            if (j < i && text.charAt(lineStart) == '\t') tabs++;
            else if (lead > 0 && j < i) {
                spaces++;
                smallest = Math.min(smallest, lead);
            }
            lineStart = i + 1;
        }
        if (tabs > spaces) return "\t";
        if (smallest == Integer.MAX_VALUE || smallest > 8) return "    ";
        return " ".repeat(smallest);
    }

    private static int indexOf(CharSequence s, char c, int from, int to) {
        for (int i = Math.max(0, from); i < to; i++) if (s.charAt(i) == c) return i;
        return -1;
    }

    private static int lastIndexOf(CharSequence s, char c, int from, int to) {
        for (int i = to - 1; i >= from; i--) if (s.charAt(i) == c) return i;
        return -1;
    }
}
