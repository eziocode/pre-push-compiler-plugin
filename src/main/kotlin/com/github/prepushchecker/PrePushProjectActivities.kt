package com.github.prepushchecker

import com.github.prepushchecker.onboarding.OnboardingDialog
import com.github.prepushchecker.onboarding.OnboardingState
import com.github.prepushchecker.review.ReviewDefaultsNotice
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.startup.ProjectActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Kotlin [ProjectActivity] bridges that delegate to the existing Java startup logic.
 *
 * IntelliJ 2026.1 no longer dispatches to Java implementations of the Kotlin
 * `suspend fun ProjectActivity.execute(project: Project)` interface (earlier IDEs only
 * logged a "Migrate ... to ProjectActivity" warning but still ran them). Implementing
 * the activity in Kotlin restores invocation across all supported IDE versions while
 * keeping the existing Java logic unchanged.
 */
class PrePushProjectActivities {

    class GitHookInstallerActivity : ProjectActivity {
        override suspend fun execute(project: Project) {
            // Subscribe to repository events before anything slow runs, so a Git root
            // registered while the hook is being installed is still picked up.
            RepositoryStateMonitor.runStartup(project)
            withContext(Dispatchers.IO) {
                GitHookInstaller.runStartup(project)
            }
            // Repositories are only registered once VCS mappings are initialised; this is the
            // pass that tells the user (with an install button) if the hook is still missing.
            ProjectLevelVcsManager.getInstance(project).runAfterInitialization {
                ApplicationManager.getApplication().executeOnPooledThread {
                    GitHookInstaller.checkProjectHooks(project, true)
                }
            }
        }
    }

    class ExternalPushErrorLoaderActivity : ProjectActivity {
        override suspend fun execute(project: Project) {
            withContext(Dispatchers.IO) {
                ExternalPushErrorLoader.runStartup(project)
            }
        }
    }

    class PrePushLocalServerActivity : ProjectActivity {
        override suspend fun execute(project: Project) {
            withContext(Dispatchers.IO) {
                PrePushLocalServer.runStartup(project)
            }
        }
    }

    /** One-time notices: the 3.5.0 review defaults, then the feature tour (once per user). */
    class OnboardingActivity : ProjectActivity {
        override suspend fun execute(project: Project) {
            withContext(Dispatchers.IO) {
                ReviewDefaultsNotice.maybeNotify(project)
            }
            val app = ApplicationManager.getApplication()
            if (app.isUnitTestMode || app.isHeadlessEnvironment) return
            val state = OnboardingState.getInstance()
            val firstRun = state.seenRevision() == 0
            val steps = state.claimPending()
            if (steps.isEmpty()) return
            // Pure UI: the tour changes no model, and waits until no modal dialog is open.
            app.invokeLater({
                if (project.isDisposed) state.release() else OnboardingDialog(project, steps, firstRun).show()
            }, ModalityState.nonModal())
        }
    }

    class RepositoryStateMonitorActivity : ProjectActivity {
        override suspend fun execute(project: Project) {
            RepositoryStateMonitor.runStartup(project)
            SmartBuildService.runStartup(project)
        }
    }

}
