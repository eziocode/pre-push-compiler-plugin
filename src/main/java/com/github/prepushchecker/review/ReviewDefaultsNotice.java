package com.github.prepushchecker.review;

import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/**
 * Tells a project that already had review on, but never stored mode or mandate, that 3.5.0's
 * defaults now apply to it: review on push, push blocked until findings are resolved. Once.
 */
public final class ReviewDefaultsNotice {

    private ReviewDefaultsNotice() {}

    /** Call off the EDT at project startup. */
    public static void maybeNotify(@NotNull Project project) {
        if (project.isDisposed() || !ReviewSettings.claimDefaultsNotice(project)) return;
        NotificationGroupManager.getInstance().getNotificationGroup("Pre-Push Compilation Checker")
            .createNotification("AI review now runs on push",
                "Pushes are now reviewed by AI and blocked until every finding is resolved. "
                    + "Choose 'On demand' or untick 'Block pushes' in Code Review settings to change this.",
                NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Open Code Review Settings",
                () -> ShowSettingsUtil.getInstance().showSettingsDialog(project, "Code Review")))
            .notify(project);
    }
}
