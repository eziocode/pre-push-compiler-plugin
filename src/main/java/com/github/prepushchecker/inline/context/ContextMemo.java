package com.github.prepushchecker.inline.context;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Remembers the resolved symbol context of a caret scope for a short time. While the user types
 * inside one method the identifiers around the caret rarely change, so the expensive part (PSI
 * resolution) is skipped and the related block stays byte-identical, which keeps the provider's
 * prompt-prefix cache warm. The key holds the scope and its identifiers, so a new or removed
 * identifier, a different method or another file recomputes. Thread-safe.
 */
public final class ContextMemo<V> {

    static final long TTL_MS = 30_000;
    static final int CAPACITY = 16;

    private record Entry<V>(V value, long at) {}

    private final LongSupplier clock;
    private final Map<String, Entry<V>> entries = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry<V>> eldest) {
            return size() > CAPACITY;
        }
    };

    public ContextMemo() {
        this(System::currentTimeMillis);
    }

    ContextMemo(@NotNull LongSupplier clock) {
        this.clock = clock;
    }

    /** Key of a scope: file, scope start, and a hash of the identifiers in it (the one at the caret excluded). */
    public static @NotNull String key(@NotNull String path, int scopeStart, int identifiersHash) {
        return path + "#" + scopeStart + "#" + identifiersHash;
    }

    public synchronized @Nullable V get(@NotNull String key) {
        Entry<V> e = entries.get(key);
        if (e == null) return null;
        if (clock.getAsLong() - e.at() > TTL_MS) {
            entries.remove(key);
            return null;
        }
        return e.value();
    }

    public synchronized void put(@NotNull String key, @NotNull V value) {
        entries.put(key, new Entry<>(value, clock.getAsLong()));
    }

    public synchronized void clear() {
        entries.clear();
    }
}
