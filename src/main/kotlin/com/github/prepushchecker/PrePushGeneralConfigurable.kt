package com.github.prepushchecker

import com.github.prepushchecker.notifications.NotificationTimingSettings
import com.github.prepushchecker.notifications.PluginNotifications.Category
import com.github.prepushchecker.stats.SharedStats
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.DEFAULT_COMMENT_WIDTH
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.layout.not

/**
 * Settings → Tools → Pre-Push Checker: what the push check does. The AI pages are children of
 * this one. Before 2.10.0 these controls lived inside the Compilation Checker tool window.
 */
class PrePushGeneralConfigurable(private val project: Project) :
    BoundSearchableConfigurable("Pre-Push Checker", "prepushchecker.settings", ID) {

    companion object {
        const val ID = "prepushchecker.settings"
    }

    private var ignoredFiles: IgnoredFilesEditor? = null

    private var hookPaths: com.intellij.ui.components.JBTextArea? = null

    private fun refreshHookPaths() {
        val field = hookPaths ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            if (project.isDisposed) return@executeOnPooledThread
            val text = GitHookInstaller.projectRoots(project).joinToString("\n\n") { root ->
                val inspection = GitHookInstaller.inspect(root)
                val path = inspection.hooksDirectory()?.resolve(GitHookInstaller.MANAGED_HOOK_NAME)
                val label = when {
                    path == null -> "Hook location unavailable"
                    inspection.issues().contains(GitHookInstaller.HookIssue.MANAGED_HOOK_MISSING) -> "Install destination"
                    inspection.isHealthy -> "Installed"
                    else -> "Needs repair"
                }
                "$root\n$label" + (path?.let { " · " + it.toAbsolutePath().normalize() } ?: "")
            }.ifEmpty { "No Git roots found." }
            ApplicationManager.getApplication().invokeLater({
                if (!project.isDisposed && field === hookPaths) field.text = text
            }, com.intellij.openapi.application.ModalityState.any())
        }
    }

    private val delayFields = mutableMapOf<Category, JBTextField>()
    private val keepBoxes = mutableMapOf<Category, JBCheckBox>()

    private fun Panel.notificationsGroup() = group("Notifications") {
        val timing = NotificationTimingSettings.getInstance()
        for (category in Category.values()) {
            row(categoryLabel(category)) {
                val seconds = intTextField(NotificationTimingSettings.MIN_SECONDS..NotificationTimingSettings.MAX_SECONDS)
                    .columns(4)
                    .bindIntText(
                        { timing.state.seconds(category) },
                        { timing.state.set(category, it, timing.state.keep(category)) })
                    .applyToComponent { name = "prepushchecker.notifications.${category.name}" }
                label("seconds")
                val keep = checkBox("Keep until dismissed")
                    .bindSelected(
                        { timing.state.keep(category) },
                        { timing.state.set(category, timing.state.seconds(category), it) })
                seconds.enabledIf(keep.selected.not())
                delayFields[category] = seconds.component
                keepBoxes[category] = keep.component
            }
        }
        row {
            link("Reset to defaults") { resetNotificationDefaults() }
        }
        row {
            comment("Notifications with a button always stay until dismissed. Hidden ones remain in the Notifications " +
                "tool window. The time runs only while the IDE is active and the pointer is not over the message. " +
                "Popups turned off in Appearance & Behavior | Notifications stay off.", DEFAULT_COMMENT_WIDTH)
        }
    }

    private fun categoryLabel(category: Category) = when (category) {
        Category.SUCCESS -> "Success and confirmations:"
        Category.INFORMATION -> "Information:"
        Category.WARNING -> "Warnings:"
        Category.ERROR -> "Errors:"
    }

    /** Puts the default timing into the controls; Apply stores it, as for every other control. */
    fun resetNotificationDefaults() {
        val defaults = NotificationTimingSettings.State()
        for (category in Category.values()) {
            delayFields[category]?.text = defaults.seconds(category).toString()
            keepBoxes[category]?.isSelected = defaults.keep(category)
        }
    }

    override fun createPanel() = panel {
        group("Push Check") {
            row {
                checkBox("Strict A/B dependency guard")
                    .bindSelected(
                        { PrePushCheckerSettings.isStrictSnapshotGuardEnabled(project) },
                        { PrePushCheckerSettings.setStrictSnapshotGuardEnabled(project, it) })
                    .comment("Compiles the committed HEAD in a clean worktree when local edits could hide a broken push.")
            }
            row {
                checkBox("Smart background build")
                    .bindSelected(
                        { PrePushCheckerSettings.isSmartBuildEnabled(project) },
                        { PrePushCheckerSettings.setSmartBuildEnabled(project, it) })
                    .comment("Compiles changes while the IDE is idle, so the push can reuse the result.")
            }
            row {
                checkBox("Skip the check when IntelliJ is closed")
                    .bindSelected(
                        { PrePushCheckerSettings.isBuildToolFallbackDisabled(project) },
                        { PrePushCheckerSettings.setBuildToolFallbackDisabled(project, it) })
                    .comment("Terminal pushes go through without a Maven/Gradle build. A mandatory AI review still blocks.")
            }
            row {
                checkBox("Cross-layer import check")
                    .bindSelected(
                        { PrePushCheckerSettings.isLayerCheckEnabled(project) },
                        { PrePushCheckerSettings.setLayerCheckEnabled(project, it) })
                    .comment("Uses ${LayerRules.FILE_NAME} at the repository root. Edit layers from the Layers menu in the Compilation Checker tool window.")
            }
        }

        group("Git Hooks") {
            row {
                val paths = com.intellij.ui.components.JBTextArea("Checking Git roots…")
                paths.isEditable = false
                paths.lineWrap = true
                paths.isOpaque = false
                hookPaths = paths
                cell(paths).align(Align.FILL)
            }
        }

        group("Commit SHA") {
            lateinit var copy: com.intellij.ui.dsl.builder.Cell<com.intellij.ui.components.JBCheckBox>
            row {
                copy = checkBox("Copy the commit SHA to the clipboard")
                    .bindSelected(
                        { PrePushCheckerSettings.isCopyCommitShaEnabled(project) },
                        { PrePushCheckerSettings.setCopyCommitShaEnabled(project, it) })
            }
            indent {
                buttonsGroup {
                    row("Format:") {
                        radioButton("Full", PrePushCheckerSettings.ShaFormat.FULL)
                        radioButton("Short (7)", PrePushCheckerSettings.ShaFormat.SHORT)
                    }
                }.bind(
                    { PrePushCheckerSettings.getCopyCommitShaFormat(project) },
                    { PrePushCheckerSettings.setCopyCommitShaFormat(project, it) })
                buttonsGroup {
                    row("Copy after:") {
                        radioButton("Push", PrePushCheckerSettings.ShaTrigger.AFTER_PUSH)
                        radioButton("Commit", PrePushCheckerSettings.ShaTrigger.AFTER_COMMIT)
                    }
                }.bind(
                    { PrePushCheckerSettings.getCopyCommitShaTrigger(project) },
                    { PrePushCheckerSettings.setCopyCommitShaTrigger(project, it) })
            }.enabledIf(copy.selected)
        }

        notificationsGroup()

        group("Ignored Files") {
            row {
                comment("Checked files still compile, but their errors do not block pushes. Changes here are saved immediately.")
            }
            row {
                val editor = IgnoredFilesEditor(project)
                ignoredFiles = editor
                cell(editor.component).align(Align.FILL)
            }.resizableRow()
        }

        group("Usage Statistics") {
            row {
                checkBox("Share anonymous counts")
                    .bindSelected(
                        { SharedStats.getInstance().isSharing },
                        { SharedStats.getInstance().setSharingFromSettings(it) })
                    .comment("Adds this IDE's Push Stats counts to the public total: checks passed, pushes blocked, plugin and IDE version. No code, file names or paths.")
            }
        }
    }

    override fun reset() {
        super.reset()
        ignoredFiles?.refresh()
        refreshHookPaths()
    }

    /** The number fields mark a bad value but Apply would still go through: stop it here. */
    @Throws(ConfigurationException::class)
    private fun checkNotificationDelays() {
        val range = NotificationTimingSettings.MIN_SECONDS..NotificationTimingSettings.MAX_SECONDS
        for ((category, field) in delayFields) {
            if ((field.text.trim().toIntOrNull() ?: -1) in range) continue
            if (keepBoxes[category]?.isSelected == true) {
                // Not used while the message is kept: put the stored value back.
                field.text = NotificationTimingSettings.getInstance().state.seconds(category).toString()
                continue
            }
            throw ConfigurationException("Enter a whole number of seconds from ${range.first} to ${range.last}.",
                "Notifications: " + categoryLabel(category).removeSuffix(":"))
        }
    }

    @Throws(ConfigurationException::class)
    override fun apply() {
        checkNotificationDelays()
        super.apply()
        SmartBuildService.getInstance(project).settingChanged()
        ApplicationManager.getApplication().executeOnPooledThread {
            PrePushCheckerSettings.syncSettingsFile(project)
        }
    }

    override fun disposeUIResources() {
        hookPaths = null
        ignoredFiles = null
        delayFields.clear()
        keepBoxes.clear()
        super.disposeUIResources()
    }
}
