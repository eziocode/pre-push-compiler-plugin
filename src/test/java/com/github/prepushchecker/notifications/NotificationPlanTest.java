package com.github.prepushchecker.notifications;

import com.github.prepushchecker.notifications.PluginNotifications.Category;
import com.github.prepushchecker.notifications.PluginNotifications.Plan;
import com.intellij.notification.NotificationDisplayType;
import com.intellij.notification.NotificationType;
import junit.framework.TestCase;

public class NotificationPlanTest extends TestCase {

    private static final String TIMED = PluginNotifications.GROUP_ID;
    private static final String KEPT = PluginNotifications.KEPT_GROUP_ID;

    private final NotificationTimingSettings.State state = new NotificationTimingSettings.State();

    private Plan plan(Category c, boolean actions) {
        return PluginNotifications.plan(c, actions, state, NotificationDisplayType.BALLOON);
    }

    public void testDefaultDelays() {
        assertEquals(new Plan(TIMED, false, 3), plan(Category.SUCCESS, false));
        assertEquals(new Plan(TIMED, false, 5), plan(Category.INFORMATION, false));
        assertEquals(new Plan(TIMED, false, 8), plan(Category.WARNING, false));
        assertTrue(plan(Category.ERROR, false).keep());
        assertEquals(KEPT, plan(Category.ERROR, false).groupId());
    }

    public void testAnActionKeepsEveryCategory() {
        for (Category c : Category.values()) {
            Plan p = plan(c, true);
            assertTrue(c.name(), p.keep());
            // Not the timed group: a later short message there would replace this one on screen.
            assertEquals(c.name(), KEPT, p.groupId());
        }
    }

    public void testChangedSettingsApplyToTheNextNotification() {
        state.set(Category.SUCCESS, 7, false);
        state.set(Category.INFORMATION, 5, true);
        state.set(Category.ERROR, 9, false);
        assertEquals(new Plan(TIMED, false, 7), plan(Category.SUCCESS, false));
        assertTrue(plan(Category.INFORMATION, false).keep());
        assertEquals(new Plan(TIMED, false, 9), plan(Category.ERROR, false));
    }

    /** The IDE closes a plain balloon after 10 seconds, so a longer delay needs the sticky group. */
    public void testLongDelayUsesTheGroupThePlatformDoesNotCutShort() {
        state.set(Category.WARNING, 10, false);
        assertEquals(new Plan(TIMED, false, 10), plan(Category.WARNING, false));
        state.set(Category.WARNING, 30, false);
        assertEquals(new Plan(KEPT, false, 30), plan(Category.WARNING, false));
    }

    public void testIdeLevelChoicesWin() {
        // "No popup" for the plugin's group also silences the messages that would be kept.
        assertEquals(TIMED, PluginNotifications.plan(Category.ERROR, true, state, NotificationDisplayType.NONE).groupId());
        // "Sticky balloon" picked by the user: never hidden by the plugin's timer.
        assertTrue(PluginNotifications.plan(Category.SUCCESS, false, state, NotificationDisplayType.STICKY_BALLOON).keep());
    }

    public void testCategoriesMapToPlatformTypes() {
        assertEquals(NotificationType.INFORMATION, Category.SUCCESS.type());
        assertEquals(NotificationType.INFORMATION, Category.INFORMATION.type());
        assertEquals(NotificationType.WARNING, Category.WARNING.type());
        assertEquals(NotificationType.ERROR, Category.ERROR.type());
    }
}
