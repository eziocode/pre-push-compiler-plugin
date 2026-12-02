package com.github.prepushchecker.commitgen;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Short-lived in-memory copy of PasswordSafe reads. Every AI request reads its provider's key, and
 * a keychain read on macOS takes tens of milliseconds (more when the keychain is locked), so the
 * value is kept for {@link #TTL_MILLIS}. Writers call {@link #invalidate} so a changed key is used
 * at once. Values never leave the IDE process.
 */
public final class SecretCache {

    static final long TTL_MILLIS = TimeUnit.MINUTES.toMillis(5);

    private record Entry(@Nullable String value, long expiresAt) {}

    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();

    private SecretCache() {}

    public static @Nullable String get(@NotNull String key, @NotNull Supplier<@Nullable String> load) {
        long now = System.currentTimeMillis();
        Entry e = CACHE.get(key);
        if (e != null && now < e.expiresAt()) return e.value();
        String value = load.get();
        CACHE.put(key, new Entry(value, now + TTL_MILLIS));
        return value;
    }

    public static void invalidate(@NotNull String key) {
        CACHE.remove(key);
    }
}
