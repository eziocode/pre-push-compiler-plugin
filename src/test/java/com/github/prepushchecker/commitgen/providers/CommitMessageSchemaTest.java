package com.github.prepushchecker.commitgen.providers;

import junit.framework.TestCase;

public class CommitMessageSchemaTest extends TestCase {

    public void testSubjectAndBody() {
        assertEquals("feat(inline): add context engine\n\nRanks symbols near the caret.",
            CommitMessageSchema.toText("{\"subject\":\"feat(inline): add context engine\","
                + "\"body\":\"Ranks symbols near the caret.\"}"));
    }

    public void testEmptyBodyIsSubjectOnly() {
        assertEquals("fix: typo", CommitMessageSchema.toText("{\"subject\":\"fix: typo\",\"body\":\"\"}"));
    }

    public void testPlainTextPassesThrough() {
        assertEquals("fix: typo\n", CommitMessageSchema.toText("fix: typo\n"));
        assertEquals("{not json", CommitMessageSchema.toText("{not json"));
        assertEquals("{\"other\":1}", CommitMessageSchema.toText("{\"other\":1}"));
    }

    public void testRecognisesCodexModelRefusal() {
        assertTrue(CodexCliProvider.modelUnsupported(new RuntimeException("Codex CLI: The 'gpt-6-luna' model is not supported when using Codex with a ChatGPT account.")));
        assertTrue(CodexCliProvider.modelUnsupported(new IllegalStateException("wrapped", new RuntimeException("model does not exist"))));
        assertFalse(CodexCliProvider.modelUnsupported(new RuntimeException("usage limit reached")));
    }

    public void testPartialShowsTextWhileStreaming() {
        assertEquals("", CommitMessageSchema.partialText("{\"sub"));
        assertEquals("feat: add", CommitMessageSchema.partialText("{\"subject\":\"feat: add"));
        assertEquals("feat: add x", CommitMessageSchema.partialText("{\"subject\":\"feat: add x\",\"body\":\""));
        assertEquals("feat: add x\n\nline 1\nline",
            CommitMessageSchema.partialText("{\"subject\":\"feat: add x\",\"body\":\"line 1\\nline"));
        assertEquals("say \"hi\"", CommitMessageSchema.partialText("{\"subject\":\"say \\\"hi\\\"\"}"));
        assertEquals("plain text", CommitMessageSchema.partialText("plain text"));
    }
}
