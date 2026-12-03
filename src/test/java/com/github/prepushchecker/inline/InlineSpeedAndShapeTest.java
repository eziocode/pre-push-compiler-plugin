package com.github.prepushchecker.inline;

import junit.framework.TestCase;

public class InlineSpeedAndShapeTest extends TestCase {

    public void testUnindentedContinuationGetsCaretIndent() {
        String prefix = "class A {\n    void f() {\n        ";
        assertEquals("if (x) {\n        return y;\n        }",
            InlineSuggestionCleaner.reindent("if (x) {\nreturn y;\n}", prefix));
    }

    public void testIndentedContinuationIsLeftAlone() {
        String prefix = "class A {\n    void f() {\n        ";
        String answer = "if (x) {\n            return y;\n        }";
        assertEquals(answer, InlineSuggestionCleaner.reindent(answer, prefix));
        assertEquals("a\nb", InlineSuggestionCleaner.reindent("a\nb", "top level "));
        assertEquals("one line", InlineSuggestionCleaner.reindent("one line", "    "));
    }

    public void testAnswerRepeatingTheRestOfTheLineIsTrimmed() {
        assertEquals("trim().", InlineSuggestionCleaner.trimLineRestOverlap("trim().length();", "length(); }\n}"));
        assertEquals("trim().", InlineSuggestionCleaner.clean("trim().length();", "s.", "length(); }\n}", true, 8));
        // whole answer already there: nothing to insert
        assertEquals("", InlineSuggestionCleaner.clean("length();", "s.", "length(); }\n}", true, 8));
        // "ength" is not a token start: kept
        assertEquals("xlength", InlineSuggestionCleaner.trimLineRestOverlap("xlength", "length()"));
        // too short an overlap to be sure
        assertEquals("a + b", InlineSuggestionCleaner.trimLineRestOverlap("a + b", "b)"));
        // multi-line answers are left to the suffix-line rule
        assertEquals("x\ny();", InlineSuggestionCleaner.trimLineRestOverlap("x\ny();", "y();"));
    }

    public void testCacheKeyIncludesRestOfLine() {
        InlineSuggestionCache cache = new InlineSuggestionCache();
        cache.put("/a", "foo(", ")", "x");
        assertEquals("x", cache.get("/a", "foo(", ")"));
        assertNull(cache.get("/a", "foo(", ""));
        cache.put("/a", "p", "y");
        assertEquals("y", cache.get("/a", "p"));
    }

    public void testDebounceIsShorterWhereASuggestionIsWanted() {
        assertEquals(350, InlineTriggerPolicy.debounceMs('a', true, 350));
        assertEquals(140, InlineTriggerPolicy.debounceMs('.', false, 350));
        assertEquals(140, InlineTriggerPolicy.debounceMs('\n', true, 350));
        assertEquals(140, InlineTriggerPolicy.debounceMs(' ', true, 350));
        assertEquals(350, InlineTriggerPolicy.debounceMs(' ', false, 350));    // a space mid-line
        assertEquals(InlineTriggerPolicy.MIN_DEBOUNCE_MS, InlineTriggerPolicy.debounceMs('(', false, 100));
    }
}
