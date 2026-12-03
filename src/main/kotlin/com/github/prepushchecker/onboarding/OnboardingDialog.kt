package com.github.prepushchecker.onboarding

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import javax.swing.Action
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants

/**
 * Step-by-step feature tour. Non-modal, so the user can try a feature while it is open. Skip,
 * Done, Esc and closing the window all count as seen.
 */
class OnboardingDialog(
    private val project: Project,
    private val steps: List<OnboardingSteps.Step>,
    firstRun: Boolean,
) : DialogWrapper(project, null, true, IdeModalityType.MODELESS) {

    private var index = 0
    private val counter = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
    private val icon = JBLabel().apply { verticalAlignment = SwingConstants.TOP }
    private val heading = JBLabel().apply { font = JBFont.h3().asBold() }
    private val body = JBLabel().apply { setAllowAutoWrapping(true); setCopyable(false) }
    private val link = ActionLink("") { steps[index].link().accept(project) }

    private val backAction = object : DialogWrapperAction("Back") {
        override fun doAction(e: ActionEvent?) = show(index - 1)
    }

    init {
        require(steps.isNotEmpty())
        title = if (firstRun) "Welcome to Pre-Push Checker" else "What's New in Pre-Push Checker"
        setCancelButtonText("Skip")
        init()
        show(0)
    }

    override fun createCenterPanel(): JComponent {
        val text = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(counter)
            add(javax.swing.Box.createVerticalStrut(JBUI.scale(6)))
            add(heading)
            add(javax.swing.Box.createVerticalStrut(JBUI.scale(8)))
            add(body)
            add(javax.swing.Box.createVerticalStrut(JBUI.scale(10)))
            add(link)
        }
        listOf(counter, heading, body, link).forEach { it.alignmentX = JComponent.LEFT_ALIGNMENT }
        return JPanel(BorderLayout(JBUI.scale(16), 0)).apply {
            border = JBUI.Borders.empty(8)
            preferredSize = JBUI.size(520, 200)
            add(icon, BorderLayout.WEST)
            add(text, BorderLayout.CENTER)
        }
    }

    override fun createActions(): Array<Action> = arrayOf(okAction, backAction, cancelAction)

    private fun show(i: Int) {
        index = i.coerceIn(0, steps.lastIndex)
        val step = steps[index]
        counter.text = "Step ${index + 1} of ${steps.size}"
        icon.icon = step.icon()
        heading.text = step.title()
        body.text = "<html>${step.body()}</html>"
        link.text = step.linkText()
        backAction.isEnabled = index > 0
        setOKButtonText(if (index == steps.lastIndex) "Done" else "Next")
    }

    override fun doOKAction() {
        if (index < steps.lastIndex) show(index + 1) else super.doOKAction()
    }

    override fun dispose() {
        OnboardingState.getInstance().markSeen()
        super.dispose()
    }
}
