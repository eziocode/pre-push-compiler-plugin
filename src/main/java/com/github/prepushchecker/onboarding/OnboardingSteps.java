package com.github.prepushchecker.onboarding;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import java.util.List;
import java.util.function.Consumer;

/**
 * The onboarding tour. To introduce a feature, add a step with {@code sinceRevision} one higher
 * than {@link #CURRENT_REVISION} and raise that constant: existing users then see only the new
 * step. Bug-fix releases add nothing, so nothing is shown.
 */
public final class OnboardingSteps {

    /** Highest {@link Step#sinceRevision()} below. */
    public static final int CURRENT_REVISION = 2;

    private static final String TOOL_WINDOW_ID = "Compilation Checker";

    /**
     * @param id            stable id, unique across revisions
     * @param sinceRevision first tour revision that shows this step
     * @param body          HTML fragment, without {@code <html>}
     * @param linkText      text of the step's link; the link runs {@code link}
     */
    public record Step(@NotNull String id, int sinceRevision, @NotNull String title, @NotNull String body,
                       @NotNull Icon icon, @NotNull String linkText, @NotNull Consumer<Project> link) {}

    private OnboardingSteps() {}

    public static @NotNull List<Step> all() {
        return List.of(
            new Step("push-guard", 1, "Every push is checked first",
                "Pre-Push Checker installs a managed <b>pre-push</b> git hook. Pushes from IntelliJ, the terminal "
                    + "or any Git client compile the changed code first, and a push with compile errors is stopped "
                    + "before it reaches the remote.",
                AllIcons.Actions.Commit, "Open the Compilation Checker", OnboardingSteps::openToolWindow),
            new Step("tool-window", 1, "The Compilation Checker tool window",
                "Errors from the last check are listed here; click one to jump to it. The toolbar runs a check now, "
                    + "repairs git hooks, edits and runs the cross-layer import check, and shows push stats. "
                    + "Settings > Tools > Pre-Push Checker sets the compile scope, smart background build and ignored files.",
                IconLoader.getIcon("/icons/toolWindowCompilation.svg", OnboardingSteps.class),
                "Open Pre-Push Checker settings", p -> openSettings(p, "Pre-Push Checker")),
            new Step("ai-review", 1, "AI code review on push",
                "Turn on AI review and every push reviews the changed files against your repository's rule file "
                    + "(<b>.prepush-review.md</b>). By default it runs on push and blocks the push until findings are "
                    + "resolved. After a merge, only your own commits are reviewed, never the merged-in code.",
                AllIcons.Actions.ShowCode, "Open Code Review settings", p -> openSettings(p, "Code Review")),
            new Step("commit-message", 1, "AI commit messages",
                "The <b>Generate</b> button in the commit message toolbar writes a message from your staged changes, "
                    + "using Claude, Codex, a local model or your own CLI. Pick the provider on the AI Provider page.",
                AllIcons.Actions.Lightning, "Open AI Provider settings", p -> openSettings(p, "AI Provider")),
            new Step("inline-suggestions", 1, "Inline AI suggestions",
                "Ghost-text suggestions as you type, or on demand with <b>Alt+\\</b>. Tab accepts. Off by default; "
                    + "the status bar widget turns it on and off.",
                IconLoader.getIcon("/icons/inlineSuggest.svg", OnboardingSteps.class),
                "Open Inline Suggestions settings", p -> openSettings(p, "Inline Suggestions")),
            new Step("notification-delays", 2, "Notifications that get out of the way",
                "Success messages hide after 3 seconds, information after 5 and warnings after 8. Errors and messages "
                    + "with a button stay until you dismiss them. Everything remains in the Notifications tool window. "
                    + "Settings > Tools > Pre-Push Checker > Notifications changes the times.",
                AllIcons.Toolwindows.Notifications, "Open Pre-Push Checker settings",
                p -> openSettings(p, "Pre-Push Checker"))
        );
    }

    /** Steps a user who has seen {@code seenRevision} has not seen yet, in tour order. */
    public static @NotNull List<Step> pending(int seenRevision) {
        return all().stream().filter(s -> s.sinceRevision() > seenRevision).toList();
    }

    private static void openToolWindow(@NotNull Project project) {
        ToolWindow tw = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID);
        if (tw != null) tw.activate(null);
    }

    private static void openSettings(@NotNull Project project, @NotNull String page) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, page);
    }
}
