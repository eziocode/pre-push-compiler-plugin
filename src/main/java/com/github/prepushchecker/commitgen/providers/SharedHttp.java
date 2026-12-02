package com.github.prepushchecker.commitgen.providers;

import org.jetbrains.annotations.NotNull;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One {@link HttpClient} per connect timeout, shared by the HTTP providers. A new client per
 * request opened a new TCP + TLS connection every time; a shared one keeps the connection to the
 * provider alive between inline suggestions.
 */
final class SharedHttp {

    private static final Map<Duration, HttpClient> CLIENTS = new ConcurrentHashMap<>();

    private SharedHttp() {}

    static @NotNull HttpClient client(@NotNull Duration connectTimeout) {
        return CLIENTS.computeIfAbsent(connectTimeout, t -> HttpClient.newBuilder().connectTimeout(t).build());
    }
}
