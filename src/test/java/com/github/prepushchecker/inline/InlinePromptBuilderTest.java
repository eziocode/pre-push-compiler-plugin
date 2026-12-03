package com.github.prepushchecker.inline;

import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class InlinePromptBuilderTest {

    private final InlineContext ctx = new InlineContext("src/A.java", "JAVA", "int a = ", ";\n}",
        List.of(new InlineContext.Snippet("B.java", "class B { int size(); }")));

    @Test
    public void userPromptHasCursorBetweenPrefixAndSuffix() {
        var p = InlinePromptBuilder.build(ctx, new InlineSuggestSettings.State());
        assertTrue(p.user().contains("int a = <CURSOR>;\n}"));
        assertTrue(p.user().contains("--- B.java ---"));
        assertTrue(p.user().contains("File: src/A.java (JAVA)"));
        assertTrue(p.user().indexOf("--- B.java ---") < p.user().indexOf("--- current file ---"));
    }

    @Test
    public void stablePartComesFirstAndHeaderAndEditsAreShown() {
        InlineContext full = new InlineContext("src/A.java", "JAVA", "int a = ", ";\n}",
            List.of(new InlineContext.Snippet("p.B", "class B { int size(); }")),
            "import p.B;", List.of(new InlineContext.Snippet("src/C.java:3-4", "c();")), "\t");
        var p = InlinePromptBuilder.build(full, new InlineSuggestSettings.State());
        String stable = p.user().substring(0, p.stableChars());
        assertTrue(stable.contains("class B { int size(); }"));
        assertTrue(!stable.contains("c();") && !stable.contains("<CURSOR>"));
        assertTrue(p.user().indexOf("--- recently edited ---") < p.user().indexOf("--- current file ---"));
        assertTrue(p.user().contains("--- current file ---\nimport p.B;\n…\nint a = <CURSOR>"));
        assertTrue(p.system().contains("indent any new lines with tabs"));
        // No related context: nothing stable to mark.
        assertTrue(InlinePromptBuilder.build(new InlineContext("a", "x", "p", "s", List.of()),
            new InlineSuggestSettings.State()).stableChars() == 0);
    }

    @Test
    public void systemPromptReflectsSettings() {
        var s = new InlineSuggestSettings.State();
        s.maxLines = 5;
        s.extraInstructions = "Use tabs.";
        String sys = InlinePromptBuilder.build(ctx, s).system();
        assertTrue(sys.contains("at most 5 lines"));
        assertTrue(sys.contains("Use tabs."));
        s.multiLine = false;
        assertTrue(InlinePromptBuilder.build(ctx, s).system().contains("one line only"));
    }
}
