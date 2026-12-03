package com.github.prepushchecker.commitgen;

import junit.framework.TestCase;

import java.util.List;

public class CommitDiffBudgetTest extends TestCase {

    private static String file(String name, int lines) {
        StringBuilder sb = new StringBuilder("diff --git a/" + name + " b/" + name + "\n--- a/" + name + "\n+++ b/" + name + "\n@@ -1 +1 @@\n");
        for (int i = 0; i < lines; i++) sb.append("+line ").append(i).append(" of ").append(name).append('\n');
        return sb.toString();
    }

    public void testSmallDiffUnchanged() {
        String d = file("A.java", 3);
        assertEquals(d, CommitMessagePromptBuilder.fitDiff(d, 10_000));
    }

    public void testEveryFileKeepsItsHeaderAndSomeBody() {
        String big = file("Big.java", 2000);
        String small1 = file("Small.kt", 3);
        String small2 = file("docs/README.md", 2);
        String fitted = CommitMessagePromptBuilder.fitDiff(big + small1 + small2, 4000);
        assertTrue(fitted.length() < 4600);
        assertEquals(List.of("Big.java", "Small.kt", "docs/README.md"), CommitMessagePromptBuilder.parseFileNamesFromDiff(fitted));
        assertTrue("small files kept whole", fitted.contains(small1) && fitted.contains(small2));
        assertTrue(fitted.contains("+line 0 of Big.java"));
        assertTrue(fitted.contains("more lines of this file not shown"));
        assertFalse(fitted.contains("+line 1999 of Big.java"));
    }

    public void testCutsAtLineBoundaries() {
        String fitted = CommitMessagePromptBuilder.fitDiff(file("A.java", 500) + file("B.java", 500), 3000);
        for (String line : fitted.split("\n")) {
            if (line.startsWith("+line")) assertTrue(line, line.matches("\\+line \\d+ of [AB]\\.java"));
        }
    }
}
