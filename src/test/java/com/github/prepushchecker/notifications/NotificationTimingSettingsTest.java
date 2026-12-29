package com.github.prepushchecker.notifications;

import com.github.prepushchecker.PrePushGeneralConfigurable;
import com.github.prepushchecker.notifications.PluginNotifications.Category;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationDisplayType;
import com.intellij.notification.Notifications;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.xmlb.XmlSerializer;

import javax.swing.JComponent;
import javax.swing.JTextField;
import java.util.ArrayList;
import java.util.List;

public class NotificationTimingSettingsTest extends BasePlatformTestCase {

    @Override
    protected void tearDown() throws Exception {
        try {
            NotificationTimingSettings.getInstance().loadState(new NotificationTimingSettings.State());
            com.intellij.ide.util.PropertiesComponent.getInstance(getProject()).unsetValue("prepushchecker.smartBuild.enabled");
        } catch (Throwable t) {
            addSuppressedException(t);
        } finally {
            super.tearDown();
        }
    }

    public void testStateSurvivesSaveAndLoad() {
        NotificationTimingSettings.State s = new NotificationTimingSettings.State();
        s.set(Category.SUCCESS, 12, false);
        s.set(Category.WARNING, 4, true);
        s.set(Category.ERROR, 20, false);
        NotificationTimingSettings.State back =
            XmlSerializer.deserialize(XmlSerializer.serialize(s), NotificationTimingSettings.State.class);
        NotificationTimingSettings.getInstance().loadState(back);
        NotificationTimingSettings.State now = NotificationTimingSettings.getInstance().getState();
        assertEquals(12, now.seconds(Category.SUCCESS));
        assertFalse(now.keep(Category.SUCCESS));
        assertEquals(4, now.seconds(Category.WARNING));
        assertTrue(now.keep(Category.WARNING));
        assertEquals(20, now.seconds(Category.ERROR));
        assertFalse(now.keep(Category.ERROR));
        assertEquals(5, now.seconds(Category.INFORMATION)); // untouched
    }

    public void testBadStoredValuesAreClamped() {
        NotificationTimingSettings.State s = new NotificationTimingSettings.State();
        s.successSeconds = 0;
        s.informationSeconds = -4;
        s.warningSeconds = 1_000_000;
        NotificationTimingSettings.getInstance().loadState(s);
        NotificationTimingSettings.State now = NotificationTimingSettings.getInstance().getState();
        assertEquals(NotificationTimingSettings.MIN_SECONDS, now.seconds(Category.SUCCESS));
        assertEquals(NotificationTimingSettings.MIN_SECONDS, now.seconds(Category.INFORMATION));
        assertEquals(NotificationTimingSettings.MAX_SECONDS, now.seconds(Category.WARNING));
    }

    public void testGroupsAreRegisteredWithTheirDisplayType() {
        assertEquals(NotificationDisplayType.BALLOON, NotificationGroupManager.getInstance()
            .getNotificationGroup(PluginNotifications.GROUP_ID).getDisplayType());
        assertEquals(NotificationDisplayType.STICKY_BALLOON, NotificationGroupManager.getInstance()
            .getNotificationGroup(PluginNotifications.KEPT_GROUP_ID).getDisplayType());
    }

    public void testShownNotificationsUseTheGroupOfTheirCategory() {
        List<Notification> seen = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(Notification n) {
                seen.add(n);
            }
        });
        PluginNotifications.show(getProject(), Category.SUCCESS, "Copied", "abc");
        PluginNotifications.show(getProject(), Category.ERROR, "Failed", "why");
        PluginNotifications.show(getProject(), Category.INFORMATION, "Pick", "one",
            NotificationAction.createSimpleExpiring("Open", () -> {}));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(3, seen.size());
        assertEquals(PluginNotifications.GROUP_ID, seen.get(0).getGroupId());
        assertEquals(PluginNotifications.KEPT_GROUP_ID, seen.get(1).getGroupId());
        assertEquals(PluginNotifications.KEPT_GROUP_ID, seen.get(2).getGroupId());
        assertEquals(1, seen.get(2).getActions().size());
        assertFalse(seen.get(0).isExpired());
        seen.forEach(Notification::expire);
    }

    public void testSettingsPageAppliesResetsAndRejectsBadValues() throws Exception {
        // Apply also tells the smart build about its switch; keep it from building this shared test project.
        com.intellij.ide.util.PropertiesComponent.getInstance(getProject())
            .setValue("prepushchecker.smartBuild.enabled", false, true);
        PrePushGeneralConfigurable page = new PrePushGeneralConfigurable(getProject());
        JComponent root = page.createComponent();
        try {
            page.reset();
            JTextField success = field(root, Category.SUCCESS);
            assertEquals("3", success.getText());
            success.setText("6");
            assertTrue(page.isModified());
            page.apply();
            assertEquals(6, NotificationTimingSettings.getInstance().getState().seconds(Category.SUCCESS));

            success.setText("0");
            try {
                page.apply();
                fail("0 seconds must be rejected");
            } catch (com.intellij.openapi.options.ConfigurationException expected) {
                assertEquals(6, NotificationTimingSettings.getInstance().getState().seconds(Category.SUCCESS));
            }

            page.resetNotificationDefaults();
            assertEquals("3", success.getText());
            // Like every other control: nothing is stored until Apply.
            assertEquals(6, NotificationTimingSettings.getInstance().getState().seconds(Category.SUCCESS));
            page.apply();
            assertEquals(3, NotificationTimingSettings.getInstance().getState().seconds(Category.SUCCESS));
        } finally {
            page.disposeUIResources();
        }
    }

    private static JTextField field(JComponent root, Category c) {
        for (JTextField f : UIUtil.findComponentsOfType(root, JTextField.class)) {
            if (("prepushchecker.notifications." + c.name()).equals(f.getName())) return f;
        }
        fail("no field for " + c);
        return null;
    }
}
