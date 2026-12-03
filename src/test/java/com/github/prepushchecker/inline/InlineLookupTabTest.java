package com.github.prepushchecker.inline;

import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;

/**
 * Tab while both the completion popup and ghost text are showing. The popup binds Tab to Replace,
 * which overwrites the identifier after the caret: {@code b.|gamma()} lost {@code gamma}.
 */
public class InlineLookupTabTest extends LightJavaCodeInsightFixtureTestCase {

    private static final String REPLACE = "EditorChooseLookupItemReplace";
    private static final String B = "class B { B alpha1() { return this; } B alpha2() { return this; } int gamma() { return 0; } }\n";

    public void testTabWithPopupOpenAcceptsGhostAndKeepsCodeAfterCaret() {
        myFixture.configureByText("A.java", B + "class A { void f(B b) { b.<caret>gamma(); } }");
        myFixture.completeBasic();
        Editor editor = myFixture.getEditor();
        assertNotNull("lookup expected", LookupManager.getActiveLookup(editor));
        InlineGhostText.show(editor, myFixture.getCaretOffset(), "alpha1().");

        myFixture.performEditorAction(REPLACE);

        assertEquals(B + "class A { void f(B b) { b.alpha1().gamma(); } }", editor.getDocument().getText());
        assertNull("popup closed", LookupManager.getActiveLookup(editor));
        assertFalse(InlineGhostText.isShowing(editor));
    }

    public void testWithoutGhostAtCaretThePopupKeepsTab() {
        myFixture.configureByText("A.java", B + "class A { void f(B b) { b.<caret>gamma(); } }");
        myFixture.completeBasic();
        Editor editor = myFixture.getEditor();
        assertNotNull("lookup expected", LookupManager.getActiveLookup(editor));
        InlineGhostText.show(editor, 0, "zzz"); // not at the caret

        myFixture.performEditorAction(REPLACE);

        assertNull(LookupManager.getActiveLookup(editor));
        assertFalse(editor.getDocument().getText().startsWith("zzz"));
        assertFalse("the popup's own Replace still ran", editor.getDocument().getText().contains("b.gamma()"));
    }
}
