package com.github.prepushchecker.review;

import junit.framework.TestCase;

import java.util.List;
import java.util.Map;

public class ReviewContextTest extends TestCase {

    private static final String FILE = "import a.B;\nclass A {\n  List OPS = of(\"x\");\n  void a() {}\n  void x() {}\n  void z() {}\n}\n";
    private static final String DIFF = "@@ -4,1 +4,2 @@\n    4     void a() {}\n    5 +   void x() {}\n      -   void old() {}\n";

    public void testShowsExactlyTheLinesTheDiffDoesNot() {
        assertEquals("    1   import a.B;\n    2   class A {\n    3     List OPS = of(\"x\");\n"
            + "      … lines 4-5 are in the diff above\n    6     void z() {}\n    7   }\n",
            ReviewContext.rest(FILE, DIFF, 10_000));
    }

    public void testNewAndCutFilesGetNoContext() {
        assertEquals("", ReviewContext.rest("a\nb\n", ReviewPrompt.numberNewFile("a\nb\n"), 1000));
        String cut = ReviewPrompt.numberDiff("@@ -1 +1 @@\n+" + "y".repeat(ReviewPrompt.MAX_FILE_CHARS + 10));
        assertEquals("", ReviewContext.rest(FILE, cut, 1000)); // its unseen lines may be changed ones
    }

    public void testTightBudgetKeepsTheTopAndTheLinesAroundTheChange() {
        StringBuilder file = new StringBuilder();
        for (int i = 1; i <= 1000; i++) file.append("line ").append(i).append('\n');
        String rest = ReviewContext.rest(file.toString(), "@@ -500 +500 @@\n  500 + line 500\n", 1_000);
        assertTrue(rest, rest.length() < 1_300);
        assertTrue(rest, rest.contains("    1   line 1\n") && rest.contains("  499   line 499\n") && rest.contains("  501   line 501\n"));
        assertFalse(rest, rest.contains("line 250\n"));
        assertTrue(rest, rest.contains("not shown"));
    }

    public void testContextOnlyUsesRoomTheDiffsLeave() {
        ReviewPrompt.FileDiff big = new ReviewPrompt.FileDiff("Big.java", DIFF + "x".repeat(5_000));
        ReviewPrompt.FileDiff small = new ReviewPrompt.FileDiff("A.java", DIFF, List.of("note"));
        List<ReviewPrompt.FileDiff> none = ReviewContext.fill(List.of(big), Map.of("Big.java", FILE), 5_000);
        assertEquals("", none.get(0).context());
        List<ReviewPrompt.FileDiff> filled = ReviewContext.fill(List.of(small, big), Map.of("A.java", FILE), 90_000);
        assertTrue(filled.get(0).context().contains("OPS"));
        assertEquals("order, diff and notes are untouched", List.of(small.numberedDiff(), big.numberedDiff()),
            filled.stream().map(ReviewPrompt.FileDiff::numberedDiff).toList());
        assertEquals(List.of("note"), filled.get(0).resolved());
        assertEquals("", filled.get(1).context());
    }

    public void testPromptSetsContextApartFromTheDiff() {
        String p = ReviewPrompt.reviewUserPrompt(ReviewContext.fill(
            List.of(new ReviewPrompt.FileDiff("A.java", DIFF)), Map.of("A.java", FILE), 90_000));
        int diff = p.indexOf("```diff");
        int rest = p.indexOf("Rest of A.java, not changed (context only):");
        assertTrue(p, diff > 0 && rest > diff && p.indexOf("OPS") > rest);
        assertFalse(ReviewPrompt.reviewUserPrompt(List.of(new ReviewPrompt.FileDiff("A.java", DIFF))).contains("Rest of"));
    }
}
