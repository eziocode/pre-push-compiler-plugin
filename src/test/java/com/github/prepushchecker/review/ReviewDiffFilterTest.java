package com.github.prepushchecker.review;

import junit.framework.TestCase;

import java.util.Set;

public class ReviewDiffFilterTest extends TestCase {

    private static final String DIFF = """
        diff --git a/A.java b/A.java
        --- a/A.java
        +++ b/A.java
        @@ -1,3 +1,5 @@ class A {
         line1
        +own
         line2
        +merged
         line3
        @@ -10,2 +12,3 @@
         line10
        +merged2
         line11
        """;

    public void testMergedInAdditionsBecomeContext() {
        String out = ReviewDiffFilter.keepOwn(DIFF, Set.of(2));
        assertTrue(out, out.contains("+own\n"));
        assertTrue(out, out.contains(" merged\n"));
        assertFalse(out, out.contains("+merged"));
        assertTrue(out, out.startsWith("diff --git"));
        // second hunk holds only merged-in additions: dropped
        assertFalse(out, out.contains("line10"));
        assertTrue(out, out.contains("@@ -1,4 +1,5 @@ class A {"));
    }

    public void testNumberingStaysOnNewSide() {
        String numbered = ReviewPrompt.numberDiff(ReviewDiffFilter.keepOwn(DIFF, Set.of(2)));
        assertTrue(numbered, numbered.contains("    2 + own"));
        assertTrue(numbered, numbered.contains("    4   merged"));
    }

    public void testNothingOwnLeavesBlank() {
        assertEquals("", ReviewDiffFilter.keepOwn(DIFF, Set.of()));
    }

    public void testAllOwnKeepsEverything() {
        String out = ReviewDiffFilter.keepOwn(DIFF, Set.of(2, 4, 13));
        assertTrue(out, out.contains("+own"));
        assertTrue(out, out.contains("+merged\n"));
        assertTrue(out, out.contains("+merged2"));
    }

    public void testDeletionOnlyHunkIsKept() {
        String diff = "@@ -1,3 +1,2 @@\n a\n-b\n c\n";
        assertTrue(ReviewDiffFilter.keepOwn(diff, Set.of()).contains("-b"));
    }

    public void testDeletionReplacedByMergedCodeIsDropped() {
        String diff = "@@ -1,3 +1,3 @@\n a\n-b\n+B\n c\n";
        assertEquals("", ReviewDiffFilter.keepOwn(diff, Set.of()));
    }

    public void testNewFileNarrowed() {
        String added = ReviewDiffFilter.asAddedFile("x\ny\nz\n");
        String out = ReviewDiffFilter.keepOwn(added, Set.of(3));
        assertTrue(out, out.contains("+z"));
        assertTrue(out, out.contains(" x"));
        assertFalse(out, out.contains("+x"));
    }
}
