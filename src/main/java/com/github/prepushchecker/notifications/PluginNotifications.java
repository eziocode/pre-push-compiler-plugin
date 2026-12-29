package com.github.prepushchecker.notifications;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationDisplayType;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.notification.NotificationsConfiguration;
import com.intellij.notification.NotificationsManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.Balloon;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.JBPopupListener;
import com.intellij.openapi.ui.popup.LightweightWindowEvent;
import com.intellij.openapi.util.Key;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Window;

/**
 * The only way this plugin shows a notification. The category decides how long the balloon stays
 * ({@link NotificationTimingSettings}); a notification with actions always stays until dismissed.
 *
 * <p>What the platform does on its own (2023.3 to 2026.3): a {@code BALLOON} fades 10 s and a
 * {@code STICKY_BALLOON} 5 min after the first mouse or key event that follows it, both paused while
 * the IDE is not active; and a new balloon replaces the one its <em>group</em> already shows. Hence:</p>
 * <ul>
 *   <li>messages that stay have their own sticky group, so a short message never replaces them;</li>
 *   <li>shorter delays are counted here, from the moment the balloon shows;</li>
 *   <li>a balloon that must stay is shown again when the platform's 5 minutes are over.</li>
 * </ul>
 *
 * <p>Balloons are hidden with {@code balloon.hide(true)}: the entry in the Notifications tool window
 * stays and its actions keep working. {@code expire()} disables them, and so does {@code hideBalloon()}
 * for a sticky group.</p>
 */
public final class PluginNotifications {

    public enum Category {
        /** Something the user started went as expected. */
        SUCCESS(NotificationType.INFORMATION),
        INFORMATION(NotificationType.INFORMATION),
        WARNING(NotificationType.WARNING),
        ERROR(NotificationType.ERROR);

        private final NotificationType type;

        Category(NotificationType type) {
            this.type = type;
        }

        public @NotNull NotificationType type() {
            return type;
        }
    }

    /** Messages that hide by themselves. The group the plugin always had, so IDE settings made for it stay. */
    public static final String GROUP_ID = "Pre-Push Compilation Checker";
    /** Messages that stay until dismissed. */
    public static final String KEPT_GROUP_ID = "Pre-Push Compilation Checker: needs attention";

    /** The platform's own limit for a {@code BALLOON} group. */
    static final int PLATFORM_BALLOON_SECONDS = 10;
    private static final long PLATFORM_STICKY_MILLIS = 300_000;

    private static final int TICK_MILLIS = 100;
    /** How long to wait for a balloon (project still opening, notifications paused) before giving up. */
    private static final long APPEAR_LIMIT_MILLIS = 300_000;

    /** The notification last shown in {@link #KEPT_GROUP_ID} for a project; an older one is not brought back. */
    private static final Key<Notification> LAST_KEPT = Key.create("prepushchecker.notifications.lastKept");

    private PluginNotifications() {}

    /** How one notification is shown: its group and, unless {@code keep}, the seconds it stays. */
    record Plan(@NotNull String groupId, boolean keep, int seconds) {}

    /**
     * @param ideSetting what the user (or the default) set for {@link #GROUP_ID} in the IDE's
     *                   notification settings; "No popup" and "Sticky balloon" there win
     */
    static @NotNull Plan plan(@NotNull Category category, boolean hasActions,
                              @NotNull NotificationTimingSettings.State settings,
                              @NotNull NotificationDisplayType ideSetting) {
        int seconds = settings.seconds(category);
        boolean stays = hasActions || settings.keep(category);
        if (ideSetting == NotificationDisplayType.NONE) return new Plan(GROUP_ID, stays, seconds);
        if (stays) return new Plan(KEPT_GROUP_ID, true, seconds);
        if (ideSetting == NotificationDisplayType.STICKY_BALLOON) return new Plan(GROUP_ID, true, seconds);
        return new Plan(seconds > PLATFORM_BALLOON_SECONDS ? KEPT_GROUP_ID : GROUP_ID, false, seconds);
    }

    /**
     * Shows a notification; any thread. {@code title} may be empty. {@code title} and {@code content}
     * are HTML: escape text that is not a constant.
     */
    public static @NotNull Notification show(@NotNull Project project, @NotNull Category category,
                                             @NotNull String title, @NotNull String content,
                                             @NotNull NotificationAction... actions) {
        NotificationsConfiguration ide = NotificationsConfiguration.getNotificationsConfiguration();
        Plan plan = plan(category, actions.length > 0, NotificationTimingSettings.getInstance().getState(),
            ide.getDisplayType(GROUP_ID));
        Notification notification = NotificationGroupManager.getInstance().getNotificationGroup(plan.groupId())
            .createNotification(title, content, category.type());
        for (NotificationAction action : actions) notification.addAction(action);
        notification.notify(project);

        NotificationDisplayType shownAs = ide.getDisplayType(plan.groupId());
        boolean balloon = shownAs == NotificationDisplayType.BALLOON || shownAs == NotificationDisplayType.STICKY_BALLOON;
        if (balloon && ide.areNotificationsEnabled() && !ApplicationManager.getApplication().isHeadlessEnvironment()) {
            // Only watches and hides the balloon, no model change: any() is right here.
            ApplicationManager.getApplication().invokeLater(() -> new Watch(project, notification, plan).start(),
                ModalityState.any());
        }
        return notification;
    }

    /** Follows one notification's balloon from its appearance to its end. EDT only. */
    private static final class Watch {
        private final Project project;
        private final Notification notification;
        private final Plan plan;
        private final long created = now();
        private final Timer timer = new Timer(TICK_MILLIS, e -> tick());
        private @Nullable Balloon balloon;
        private @Nullable BalloonClock clock;

        Watch(@NotNull Project project, @NotNull Notification notification, @NotNull Plan plan) {
            this.project = project;
            this.notification = notification;
            this.plan = plan;
        }

        void start() {
            tick();
            if (balloon == null || clock != null) timer.start();
        }

        private void tick() {
            if (project.isDisposed() || notification.isExpired()) {
                timer.stop();
                return;
            }
            if (balloon == null) {
                balloon = notification.getBalloon();
                if (balloon == null) {
                    if (now() - created > APPEAR_LIMIT_MILLIS) timer.stop();
                    return;
                }
                if (plan.groupId().equals(KEPT_GROUP_ID)) project.putUserData(LAST_KEPT, notification);
                if (plan.keep()) {
                    timer.stop();
                    showAgainWhenTimedOut(balloon);
                    return;
                }
                clock = new BalloonClock(plan.seconds() * 1000L, now());
                return;
            }
            if (balloon.isDisposed()) {
                timer.stop();
                return;
            }
            boolean paused = !ApplicationManager.getApplication().isActive() || pointerIsOver(balloon);
            if (clock != null && clock.tick(now(), paused)) {
                timer.stop();
                balloon.setAnimationEnabled(true); // fade out as the platform does
                balloon.hide(true);
            }
        }

        /**
         * The platform closes even a sticky balloon after a while. {@code isOk()} is false when the user
         * closed it; a balloon closed earlier than that limit was replaced by a newer one.
         */
        private void showAgainWhenTimedOut(@NotNull Balloon shown) {
            long since = now();
            shown.addListener(new JBPopupListener() {
                @Override
                public void onClosed(@NotNull LightweightWindowEvent event) {
                    if (!event.isOk() || now() - since < PLATFORM_STICKY_MILLIS - 1_000) return;
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (project.isDisposed() || notification.isExpired()
                            || project.getUserData(LAST_KEPT) != notification) return;
                        NotificationsManager.getNotificationsManager().showNotification(notification, project);
                        new Watch(project, notification, plan).start();
                    }, ModalityState.any());
                }
            });
        }
    }

    private static boolean pointerIsOver(@NotNull Balloon balloon) {
        PointerInfo pointer = MouseInfo.getPointerInfo();
        if (pointer == null) return false;
        for (Window window : Window.getWindows()) {
            if (!window.isShowing()) continue;
            Point p = pointer.getLocation();
            SwingUtilities.convertPointFromScreen(p, window);
            if (!window.contains(p)) continue;
            Component c = SwingUtilities.getDeepestComponentAt(window, p.x, p.y);
            if (c != null && JBPopupFactory.getInstance().getParentBalloonFor(c) == balloon) return true;
        }
        return false;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }
}
