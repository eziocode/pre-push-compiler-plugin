package com.github.prepushchecker.commitgen.providers;

import com.github.prepushchecker.commitgen.AiRequest;
import junit.framework.TestCase;

public class CompletionRequestShapeTest extends TestCase {

    public void testAnthropicCachesTheStablePrefix() {
        AiRequest r = AiRequest.completion("sys", "CONTEXTcurrent", null, AiRequest.COMPLETION_FAST_TIMEOUT)
            .withStableUserChars(7);
        assertEquals("[{\"type\":\"text\",\"text\":\"CONTEXT\",\"cache_control\":{\"type\":\"ephemeral\"}},"
            + "{\"type\":\"text\",\"text\":\"current\"}]", AnthropicProvider.userContent(r, r.user()));
    }

    public void testAnthropicPlainStringWithoutStablePrefix() {
        AiRequest r = AiRequest.commitMessage("sys", "diff");
        assertEquals("\"diff\"", AnthropicProvider.userContent(r, r.user()));
        AiRequest whole = AiRequest.completion("s", "abc", null, AiRequest.COMPLETION_FAST_TIMEOUT).withStableUserChars(99);
        assertEquals("\"abc\"", AnthropicProvider.userContent(whole, whole.user())); // clamped to the full text: no split
    }

    public void testOllamaCompletionOptions() {
        AiRequest c = AiRequest.completion("s", "u", null, AiRequest.COMPLETION_FAST_TIMEOUT);
        assertEquals("\"options\":{\"temperature\":0.1,\"num_predict\":256},", OllamaProvider.options(c));
        assertEquals("", OllamaProvider.options(AiRequest.commitMessage("s", "u")));
        assertTrue(OllamaProvider.options(AiRequest.review("s", "u")).contains("\"seed\":0"));
    }

    public void testStableCharsSurviveCopies() {
        AiRequest r = AiRequest.completion("s", "abcdef", null, AiRequest.COMPLETION_FAST_TIMEOUT).withStableUserChars(3);
        assertEquals(3, r.withPartial(x -> {}).withTimeout(AiRequest.COMPLETION_SLOW_TIMEOUT).stableUserChars());
    }
}
