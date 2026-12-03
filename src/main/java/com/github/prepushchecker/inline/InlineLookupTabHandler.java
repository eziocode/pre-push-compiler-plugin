package com.github.prepushchecker.inline;

import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Tab while the completion popup is open runs the popup's Replace, which overwrites the identifier
 * after the caret ({@code s.|length()} loses {@code length}). When ghost text is showing at the caret,
 * the user is looking at that suggestion: Tab closes the popup and accepts the ghost text instead,
 * inserting it without touching the code after the caret. Enter still picks the popup item.
 */
public final class InlineLookupTabHandler extends EditorActionHandler {
    private final EditorActionHandler original;

    public InlineLookupTabHandler(EditorActionHandler original) {
        this.original = original;
    }

    static boolean ghostAtCaret(@NotNull Editor editor) {
        return InlineGhostText.isShowing(editor)
            && editor.getCaretModel().getCaretCount() == 1
            && InlineGhostText.offset(editor) == editor.getCaretModel().getOffset();
    }

    @Override
    protected boolean isEnabledForCaret(@NotNull Editor editor, @NotNull Caret caret, DataContext dataContext) {
        return ghostAtCaret(editor) || original.isEnabled(editor, caret, dataContext);
    }

    @Override
    public boolean executeInCommand(@NotNull Editor editor, DataContext dataContext) {
        // Accept opens its own named command; the popup's action decides for itself otherwise.
        return !ghostAtCaret(editor) && original.executeInCommand(editor, dataContext);
    }

    @Override
    protected void doExecute(@NotNull Editor editor, @Nullable Caret caret, DataContext dataContext) {
        if (ghostAtCaret(editor)) {
            Project project = editor.getProject();
            if (project != null && LookupManager.getActiveLookup(editor) != null) {
                LookupManager.getInstance(project).hideActiveLookup();
            }
            if (InlineGhostText.accept(editor)) return;
        }
        original.execute(editor, caret, dataContext);
    }
}
