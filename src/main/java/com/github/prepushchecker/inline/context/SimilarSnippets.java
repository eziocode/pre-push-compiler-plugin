package com.github.prepushchecker.inline.context;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the parts of recently used files that look most like the code at the caret: Jaccard
 * similarity of identifier sets between the last lines before the caret and sliding windows of each
 * file. This is how the model learns the project's own patterns (how a service is called, how a test
 * is set up) without any index or token cost beyond the few windows that win.
 *
 * <p>Token sets per file are cached by modification stamp, so a request re-scores but does not
 * re-tokenize unchanged files.</p>
 */
public final class SimilarSnippets {

    public static final int WINDOW_LINES = 20;
    static final int STEP_LINES = 10;
    static final int QUERY_LINES = 20;
    static final double MIN_SCORE = 0.12;
    static final int MAX_FILE_CHARS = 300_000;
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]{2,}");

    /** Words too common to say anything about similarity. */
    private static final Set<String> STOP = Set.of(
        "the", "and", "for", "new", "return", "this", "that", "null", "true", "false", "public", "private",
        "protected", "static", "final", "void", "int", "long", "boolean", "String", "var", "val", "fun",
        "def", "self", "let", "const", "function", "class", "import", "package", "else", "while", "try",
        "catch", "throw", "throws", "override", "with", "from", "not", "None", "nil", "func");

    /** One scored window of one file. */
    public record Hit(@NotNull String path, int startLine, int endLine, @NotNull String text, double score) {}

    private record Window(int startLine, int endLine, int startOffset, int endOffset, Set<String> tokens) {}

    private record Indexed(long stamp, List<Window> windows) {}

    private static final int CACHE_FILES = 40;
    private static final Map<String, Indexed> CACHE = Collections.synchronizedMap(
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Indexed> eldest) {
                return size() > CACHE_FILES;
            }
        });

    private SimilarSnippets() {}

    /** Identifier tokens of {@code text}, without very common words. */
    public static @NotNull Set<String> tokens(@NotNull CharSequence text) {
        Set<String> out = new HashSet<>();
        Matcher m = IDENT.matcher(text);
        while (m.find()) {
            String t = m.group();
            if (!STOP.contains(t)) out.add(t);
        }
        return out;
    }

    /** The query: tokens of the last {@link #QUERY_LINES} lines of {@code prefix}. */
    public static @NotNull Set<String> query(@NotNull String prefix) {
        int pos = prefix.length();
        for (int i = 0; i < QUERY_LINES && pos > 0; i++) {
            pos = prefix.lastIndexOf('\n', pos - 1);
            if (pos < 0) {
                pos = 0;
                break;
            }
        }
        return tokens(prefix.substring(Math.max(0, pos)));
    }

    static double jaccard(@NotNull Set<String> a, @NotNull Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int inter = 0;
        Set<String> small = a.size() <= b.size() ? a : b;
        Set<String> large = small == a ? b : a;
        for (String t : small) if (large.contains(t)) inter++;
        return inter / (double) (a.size() + b.size() - inter);
    }

    /**
     * The best window of {@code text} for {@code query}, or {@code null} below {@link #MIN_SCORE}.
     * {@code stamp} keys the token cache ({@code -1}: do not cache).
     */
    public static Hit best(@NotNull String path, long stamp, @NotNull CharSequence text, @NotNull Set<String> query) {
        if (query.isEmpty() || text.length() > MAX_FILE_CHARS) return null;
        List<Window> windows = windows(path, stamp, text);
        Window best = null;
        double bestScore = 0;
        for (Window w : windows) {
            double s = jaccard(query, w.tokens());
            if (s > bestScore) {
                bestScore = s;
                best = w;
            }
        }
        if (best == null || bestScore < MIN_SCORE) return null;
        return new Hit(path, best.startLine(), best.endLine(),
            text.subSequence(best.startOffset(), best.endOffset()).toString(), bestScore);
    }

    /** The {@code max} best hits over several files, best first. */
    public static @NotNull List<Hit> top(@NotNull List<Hit> hits, int max) {
        List<Hit> sorted = new ArrayList<>(hits);
        sorted.sort(Comparator.comparingDouble(Hit::score).reversed());
        return sorted.size() > max ? sorted.subList(0, max) : sorted;
    }

    private static @NotNull List<Window> windows(@NotNull String path, long stamp, @NotNull CharSequence text) {
        if (stamp >= 0) {
            Indexed cached = CACHE.get(path);
            if (cached != null && cached.stamp() == stamp) return cached.windows();
        }
        List<Integer> lineStarts = new ArrayList<>();
        lineStarts.add(0);
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lineStarts.add(i + 1);
        int lines = lineStarts.size();
        List<Window> out = new ArrayList<>();
        for (int start = 0; start < lines; start += STEP_LINES) {
            int end = Math.min(lines, start + WINDOW_LINES);
            int so = lineStarts.get(start);
            int eo = end < lines ? lineStarts.get(end) - 1 : text.length();
            if (eo <= so) continue;
            out.add(new Window(start, end - 1, so, eo, tokens(text.subSequence(so, eo))));
            if (end == lines) break;
        }
        if (stamp >= 0) CACHE.put(path, new Indexed(stamp, out));
        return out;
    }
}
