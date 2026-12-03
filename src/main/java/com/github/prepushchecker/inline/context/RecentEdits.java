package com.github.prepushchecker.inline.context;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Where the user edited last: file plus line range, newest first, merged when edits are close
 * together. Only locations are kept; the text is read from the document when a prompt is built, so
 * the model sees what those lines say now. Thread-safe.
 */
public final class RecentEdits {

    /** One edited region; {@code path} is the file's VirtualFile URL. Lines are 0-based and inclusive. */
    public record Region(@NotNull String path, int startLine, int endLine) {}

    static final int CAPACITY = 8;
    static final int MERGE_DISTANCE = 3;

    private final Deque<Region> regions = new ArrayDeque<>();

    /** Records an edit of lines {@code startLine..endLine} of {@code path}. */
    public synchronized void record(@NotNull String path, int startLine, int endLine) {
        Region head = regions.peekFirst();
        if (head != null && head.path().equals(path)
                && startLine <= head.endLine() + MERGE_DISTANCE && endLine >= head.startLine() - MERGE_DISTANCE) {
            regions.pollFirst();
            regions.addFirst(new Region(path, Math.min(head.startLine(), startLine), Math.max(head.endLine(), endLine)));
            return;
        }
        regions.removeIf(r -> r.path().equals(path) && r.startLine() <= endLine && r.endLine() >= startLine);
        regions.addFirst(new Region(path, startLine, endLine));
        while (regions.size() > CAPACITY) regions.pollLast();
    }

    /** Newest first. */
    public synchronized @NotNull List<Region> snapshot() {
        return new ArrayList<>(regions);
    }

    public synchronized void clear() {
        regions.clear();
    }
}
