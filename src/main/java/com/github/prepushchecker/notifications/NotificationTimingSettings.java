package com.github.prepushchecker.notifications;

import com.github.prepushchecker.notifications.PluginNotifications.Category;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;

/**
 * How long each kind of notification stays on screen. Application level: a preference of the user,
 * not of a project. Read for every notification, so a change applies to the next one.
 */
@com.intellij.openapi.components.State(name = "PrePushNotificationTiming", storages = @Storage("prePushNotifications.xml"))
public final class NotificationTimingSettings implements PersistentStateComponent<NotificationTimingSettings.State> {

    public static final int MIN_SECONDS = 1;
    public static final int MAX_SECONDS = 300;

    public static final class State {
        public int successSeconds = 3;
        public boolean successKeep = false;
        public int informationSeconds = 5;
        public boolean informationKeep = false;
        public int warningSeconds = 8;
        public boolean warningKeep = false;
        /** Used only when {@link #errorKeep} is switched off. */
        public int errorSeconds = 15;
        public boolean errorKeep = true;

        public int seconds(@NotNull Category c) {
            return switch (c) {
                case SUCCESS -> successSeconds;
                case INFORMATION -> informationSeconds;
                case WARNING -> warningSeconds;
                case ERROR -> errorSeconds;
            };
        }

        /** {@code true}: stays until the user dismisses it. */
        public boolean keep(@NotNull Category c) {
            return switch (c) {
                case SUCCESS -> successKeep;
                case INFORMATION -> informationKeep;
                case WARNING -> warningKeep;
                case ERROR -> errorKeep;
            };
        }

        public void set(@NotNull Category c, int seconds, boolean keep) {
            int s = clamp(seconds);
            switch (c) {
                case SUCCESS -> { successSeconds = s; successKeep = keep; }
                case INFORMATION -> { informationSeconds = s; informationKeep = keep; }
                case WARNING -> { warningSeconds = s; warningKeep = keep; }
                case ERROR -> { errorSeconds = s; errorKeep = keep; }
            }
        }
    }

    private volatile State state = new State();

    public static @NotNull NotificationTimingSettings getInstance() {
        return ApplicationManager.getApplication().getService(NotificationTimingSettings.class);
    }

    @Override
    public @NotNull State getState() {
        return state;
    }

    @Override
    public void loadState(@NotNull State s) {
        for (Category c : Category.values()) s.set(c, s.seconds(c), s.keep(c));
        state = s;
    }

    private static int clamp(int seconds) {
        return Math.max(MIN_SECONDS, Math.min(MAX_SECONDS, seconds));
    }
}
