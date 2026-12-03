package com.github.prepushchecker.inline.context;

import com.github.prepushchecker.inline.InlineContext;
import junit.framework.TestCase;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Pure parts of the inline context engine. */
public class ContextPartsTest extends TestCase {

    // ── ContextBudget ─────────────────────────────────────────────────────────

    public void testBudgetHonoursPriorityAndCutsAtLines() {
        String big = "line\n".repeat(200); // 1000 chars
        List<InlineContext.Snippet> out = ContextBudget.allocate(List.of(
            new ContextBudget.Candidate("similar", "s".repeat(50), ContextBudget.SIMILAR),
            new ContextBudget.Candidate("big", big, ContextBudget.CARET_SYMBOLS),
            new ContextBudget.Candidate("recv", "r".repeat(100), ContextBudget.RECEIVER)), 600);
        assertEquals(List.of("recv", "big"), out.stream().map(InlineContext.Snippet::title).toList());
        String cut = out.get(1).text();
        assertTrue(cut.endsWith(ContextBudget.CUT_MARKER));
        assertTrue(cut.length() <= 500);
        assertTrue(cut.startsWith("line\nline\n"));
        assertTrue(out.stream().mapToInt(s -> s.text().length()).sum() <= 600);
    }

    public void testBudgetSkipsDuplicatesAndKeepsSmallLaterSnippets() {
        List<InlineContext.Snippet> out = ContextBudget.allocate(List.of(
            new ContextBudget.Candidate("a", "x".repeat(90), 1),
            new ContextBudget.Candidate("a", "y".repeat(10), 1),
            new ContextBudget.Candidate("huge-one-line", "z".repeat(5000), 2),
            new ContextBudget.Candidate("tiny", "t", 3)), 100);
        assertEquals(List.of("a", "tiny"), out.stream().map(InlineContext.Snippet::title).toList());
    }

    // ── LocalScope ────────────────────────────────────────────────────────────

    public void testPrefixAndSuffixAreLineAligned() {
        String text = "aaaa\nbbbb\ncccc|dddd\neeee\nffff";
        int caret = text.indexOf('|');
        String t = text.replace("|", "");
        assertEquals("cccc", LocalScope.prefix(t, caret, 8));           // "bbb\ncccc" would start mid-line
        assertEquals("bbbb\ncccc", LocalScope.prefix(t, caret, 9));
        assertEquals("dddd", LocalScope.suffix(t, caret, 8));
        assertEquals(t.substring(0, caret), LocalScope.prefix(t, caret, 1000));
        assertEquals("xx", LocalScope.prefix("xxxxxx", 6, 2)); // no line break: raw cut
    }

    public void testHeaderOnlyWhenPrefixMissesIt() {
        String file = "package a;\n\nimport b.C;\nimport d.E;\n\npublic class X {\n" + "  int f;\n".repeat(50) + "}";
        assertEquals("package a;\n\nimport b.C;\nimport d.E;", LocalScope.header(file, 200));
        assertEquals("", LocalScope.header(file, 5));
        assertEquals("", LocalScope.header("public class X {}\n" + "x\n".repeat(100), 150));
        assertEquals("", LocalScope.header("user = 1\nuse_count = 2\n" + "x\n".repeat(100), 150));
    }

    public void testIndentUnit() {
        assertEquals("  ", LocalScope.indentUnit("a {\n  b {\n    c\n  }\n}"));
        assertEquals("\t", LocalScope.indentUnit("a {\n\tb\n\tc\n}"));
        assertEquals("    ", LocalScope.indentUnit("no indentation"));
    }

    // ── SimilarSnippets ───────────────────────────────────────────────────────

    public void testBestWindowFindsTheSimilarCode() {
        StringBuilder other = new StringBuilder();
        for (int i = 0; i < 40; i++) other.append("unrelatedThing").append(i).append(" = compute(").append(i).append(");\n");
        other.append("orderRepository.save(order);\nauditLog.record(order, customer);\nnotifier.sendReceipt(customer, order);\n");
        for (int i = 0; i < 40; i++) other.append("moreNoise").append(i).append(" = other(").append(i).append(");\n");
        Set<String> query = SimilarSnippets.query("void place(Order order, Customer customer) {\n  orderRepository.save(order);\n  auditLog.");
        SimilarSnippets.Hit hit = SimilarSnippets.best("/p/Other.java", -1, other, query);
        assertNotNull(hit);
        assertTrue(hit.text(), hit.text().contains("notifier.sendReceipt(customer, order);"));
        assertNull(SimilarSnippets.best("/p/Other.java", -1, "nothing in common here at all", query));
    }

    public void testTokensDropCommonWords() {
        assertEquals(Set.of("orderService", "place"), SimilarSnippets.tokens("return this.orderService.place(null);"));
    }

    // ── RecentEdits ───────────────────────────────────────────────────────────

    public void testRecentEditsMergeAndOrder() {
        RecentEdits edits = new RecentEdits();
        edits.record("/a", 10, 10);
        edits.record("/a", 11, 12);          // close: merged
        edits.record("/b", 5, 5);
        edits.record("/a", 40, 40);
        assertEquals(List.of(new RecentEdits.Region("/a", 40, 40), new RecentEdits.Region("/b", 5, 5),
            new RecentEdits.Region("/a", 10, 12)), edits.snapshot());
        for (int i = 0; i < 20; i++) edits.record("/c" + i, 0, 0);
        assertEquals(RecentEdits.CAPACITY, edits.snapshot().size());
    }

    // ── ContextMemo ───────────────────────────────────────────────────────────

    public void testMemoExpires() {
        AtomicLong now = new AtomicLong(1_000);
        ContextMemo<String> memo = new ContextMemo<>(now::get);
        String key = ContextMemo.key("/a", 10, 42);
        memo.put(key, "v");
        assertEquals("v", memo.get(key));
        assertNull(memo.get(ContextMemo.key("/a", 10, 43)));
        now.addAndGet(ContextMemo.TTL_MS + 1);
        assertNull(memo.get(key));
    }

    // ── NameLookup ────────────────────────────────────────────────────────────

    public void testTypedClassName() {
        assertEquals("OrderSer", NameLookup.typedClassName("var s = new OrderSer"));
        assertEquals("", NameLookup.typedClassName("fooBar"));          // camelCase tail is not a type
        assertEquals("", NameLookup.typedClassName("new Or"));           // too short
        assertEquals("", NameLookup.typedClassName("x."));
    }
}
