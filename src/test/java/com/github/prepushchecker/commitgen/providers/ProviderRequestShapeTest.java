package com.github.prepushchecker.commitgen.providers;

import com.github.prepushchecker.commitgen.AiRequest;
import com.github.prepushchecker.commitgen.JsonUtil;
import com.github.prepushchecker.commitgen.cli.AiCliCommand;
import junit.framework.TestCase;

import java.util.List;
import java.util.Map;

/** Every provider sends the same instructions and input; only the envelope differs. */
public class ProviderRequestShapeTest extends TestCase {

    private static final AiRequest REVIEW = AiRequest.review("RULES", "DIFF");
    private static final AiRequest COMMIT = AiRequest.commitMessage("RULES", "DIFF");

    public void testInstructionsAreTheOnesTheCliPromptHolds() {
        for (AiRequest r : List.of(REVIEW, COMMIT, AiRequest.fix("RULES", "DIFF"))) {
            assertEquals(AiCliCommand.combinePrompt(r.system(), r.user(), r),
                r.instructions() + "\n\n---\n\n" + r.user() + "\n");
        }
        assertEquals("RULES", AiRequest.completion("RULES", "x", null, REVIEW.timeout()).instructions());
    }

    public void testChatBodyCarriesInstructionsAndInput() {
        String body = ChatCompletions.body(REVIEW, "m", ChatCompletions.Params.of(REVIEW));
        assertEquals(REVIEW.instructions(), JsonUtil.extractStringAtPath(body, "messages", 0, "content"));
        assertEquals("DIFF", JsonUtil.extractStringAtPath(body, "messages", 1, "content"));
        assertTrue(body, body.contains("\"temperature\":0") && body.contains("\"max_tokens\":8192"));
    }

    public void testRejectedParametersAreAdaptedOnce() {
        ChatCompletions.Params p = ChatCompletions.Params.of(REVIEW);
        ChatCompletions.Params reasoning = p.without("Unsupported parameter: 'max_tokens'. Use 'max_completion_tokens' instead.");
        assertTrue(reasoning.completionLimit() && reasoning.maxTokens() > REVIEW.maxOutputTokens());
        assertFalse(reasoning.without("'temperature' does not support 0").temperature());
        assertEquals(4096, p.without("max_tokens is too large: 8192").maxTokens());
        assertEquals("another error is not retried", p, p.without("invalid model"));
        ChatCompletions.Params last = reasoning.without("temperature");
        assertEquals("no endless retry", last, last.without("temperature max_tokens max_completion_tokens"));
    }

    public void testCutOffAnswerIsAnError() {
        String cut = "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"feat: x\"}}]}";
        try {
            ChatCompletions.content("OpenAI", COMMIT, cut);
            fail("a cut-off answer must not be used");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("cut off"));
        }
        assertEquals("feat: x", ChatCompletions.content("OpenAI", COMMIT, cut.replace("length", "stop")));
        assertEquals("feat: x", ChatCompletions.content("OpenAI",
            AiRequest.completion("s", "u", null, COMMIT.timeout()), cut));
    }

    public void testGeminiJoinsAllPartsAndSkipsThoughts() {
        assertEquals("feat: x\n\nBody.", GeminiProvider.answerText("{\"candidates\":[{\"content\":{\"parts\":["
            + "{\"text\":\"hm\",\"thought\":true},{\"text\":\"feat: x\\n\\n\"},{\"text\":\"Body.\"}]}}]}"));
        assertNull(GeminiProvider.answerText("{\"candidates\":[]}"));
    }

    public void testOllamaWindowHoldsTheWholePrompt() {
        AiRequest big = AiRequest.review("RULES", "x".repeat(90_000));
        assertTrue(OllamaProvider.contextWindow(big) > 90_000 / 3 + big.maxOutputTokens());
        assertTrue(OllamaProvider.options(COMMIT).contains("\"num_ctx\":4096"));
    }

    public void testSchemasAreValidJsonAndDoNotTalkTheBodyAway() {
        assertTrue(JsonUtil.parse(CommitMessageSchema.REVIEW_SCHEMA) instanceof Map<?, ?>);
        assertTrue(JsonUtil.parse(CommitMessageSchema.JSON_SCHEMA) instanceof Map<?, ?>);
        assertFalse(CommitMessageSchema.JSON_SCHEMA.contains("Usually"));
    }
}
