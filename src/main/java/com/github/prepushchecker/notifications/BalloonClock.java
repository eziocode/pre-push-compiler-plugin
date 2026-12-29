package com.github.prepushchecker.notifications;

/**
 * Counts how long a balloon has been readable. Time while the IDE is not the active application, or
 * while the pointer is over the balloon, does not count. Pure; times are milliseconds.
 */
final class BalloonClock {

    /** Least time left after a pause, so a balloon does not vanish the moment the pointer leaves it. */
    static final long GRACE_MILLIS = 1_000;

    private final long delay;
    private long last;
    private long elapsed;
    private boolean wasPaused;

    BalloonClock(long delayMillis, long now) {
        this.delay = delayMillis;
        this.last = now;
    }

    /** Advances to {@code now}; {@code true} once the balloon was readable for the whole delay. */
    boolean tick(long now, boolean paused) {
        if (!paused) {
            elapsed += now - last;
            if (wasPaused) elapsed = Math.min(elapsed, Math.max(0, delay - GRACE_MILLIS));
        }
        wasPaused = paused;
        last = now;
        return !paused && elapsed >= delay;
    }
}
