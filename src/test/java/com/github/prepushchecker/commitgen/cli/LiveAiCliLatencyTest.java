package com.github.prepushchecker.commitgen.cli;

import com.github.prepushchecker.commitgen.CliPathResolver;
import junit.framework.TestCase;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Latency check against the real, signed-in {@code codex} and {@code claude} CLIs. Skipped unless
 * {@code LIVE_AI_CLI=1}; it sends a few tiny prompts (uses the account's quota). Prints timings:
 * {@code LIVE_AI_CLI=1 ./gradlew test --tests '*LiveAiCliLatencyTest*' -i | grep LIVE}
 */
public class LiveAiCliLatencyTest extends TestCase {

    private static final String PROMPT = "Complete the Java code. Reply with only the code that goes at <CURSOR>, "
        + "nothing else.\npublic int add(int a, int b) { <CURSOR>";

    private static boolean live() {
        return "1".equals(System.getenv("LIVE_AI_CLI"));
    }

    public void testCodexAppServer() throws Exception {
        if (!live()) return;
        String path = CliPathResolver.resolveOrNull(null, "codex");
        assertNotNull("codex not found", path);
        try {
            long w = System.nanoTime();
            CodexAppServer.prewarm(path, Map.of(), "priority");
            Thread.sleep(12_000); // the user is still typing the first lines
            System.out.println("LIVE codex prewarm window " + (System.nanoTime() - w) / 1_000_000 + "ms");
            for (int i = 0; i < 4; i++) {
                long s = System.nanoTime();
                String out = CodexAppServer.run("Codex", path, Map.of(), PROMPT, null, "low", "priority",
                    Duration.ofSeconds(60), "hint", null);
                System.out.println("LIVE codex app-server req" + i + " " + (System.nanoTime() - s) / 1_000_000
                    + "ms -> " + out);
                assertNotNull("app-server unavailable", out);
                assertTrue(out, out.contains("a + b"));
            }
        } finally {
            CodexAppServer.shutdown();
        }
    }

    private static final String RULES = "You are a code completion engine. Reply with only the text to insert at <CURSOR>. "
        + "No explanation, no code fences. Write one line only.";
    private static final String CODE = "File: Calc.java (JAVA)\n\n--- current file ---\npublic int add(int a, int b) { <CURSOR>";
    private static final String COMMIT_RULES = "You are a commit message writer. Return ONLY the commit message. "
        + "REQUIRED: Conventional Commits <type>(<scope>): <subject>. Keep the subject under 72 characters.";
    private static final String DIFF = "Git diff:\n```\ndiff --git a/src/Calc.java b/src/Calc.java\n@@ -1,3 +1,6 @@\n"
        + " class Calc {\n+    int add(int a, int b) {\n+        return a + b;\n+    }\n }\n```";
    private static final String COMMIT_SCHEMA = "{\"type\":\"object\",\"properties\":{\"subject\":{\"type\":\"string\"},"
        + "\"body\":{\"type\":\"string\",\"description\":\"Usually the empty string. Write a body only when the "
        + "rules ask for one or the subject alone cannot explain the change.\"}},\"required\":[\"subject\",\"body\"],\"additionalProperties\":false}";

    /** Old path (Codex default model, rules inside the input) against the new one, on one warm server. */
    public void testCodexBeforeAfter() throws Exception {
        if (!live()) return;
        String path = CliPathResolver.resolveOrNull(null, "codex");
        assertNotNull("codex not found", path);
        try {
            String fast = AiCliModels.codexFastModel(path);
            System.out.println("LIVE codex fast model: " + fast + ", developerInstructions accepted: "
                + CodexAppServer.acceptsDeveloperInstructions(path));
            CodexAppServer.prewarm(path, Map.of(), "priority");
            Thread.sleep(12_000);
            String combined = RULES + "\n\n---\n\n" + CODE;
            CodexAppServer.TurnOptions inline = new CodexAppServer.TurnOptions(RULES, null, true);
            long oldTotal = 0;
            long newTotal = 0;
            int n = 4;
            for (int i = 0; i < (System.getenv("LIVE_COMMIT_ONLY") != null ? 0 : n); i++) {
                long s = System.nanoTime();
                String before = CodexAppServer.run("Codex", path, Map.of(), combined, null, "low", "priority",
                    Duration.ofSeconds(60), "hint", null);
                long b = (System.nanoTime() - s) / 1_000_000;
                s = System.nanoTime();
                String after = CodexAppServer.run("Codex", path, Map.of(), CODE, fast, "low", "priority",
                    Duration.ofSeconds(60), "hint", null, inline);
                long a = (System.nanoTime() - s) / 1_000_000;
                oldTotal += b;
                newTotal += a;
                System.out.println("LIVE codex inline req" + i + " old=" + b + "ms [" + oneLine(before) + "]  new="
                    + a + "ms [" + oneLine(after) + "]");
                assertTrue(after, after.contains("a + b"));
            }
            System.out.println("LIVE codex inline avg old=" + oldTotal / n + "ms new=" + newTotal / n + "ms");

            for (int i = 0; i < 2; i++) {
                long s = System.nanoTime();
                String before = CodexAppServer.run("Codex", path, Map.of(), COMMIT_RULES + "\n\n---\n\n" + DIFF, null, "low",
                    "priority", Duration.ofSeconds(90), "hint", null);
                long b = (System.nanoTime() - s) / 1_000_000;
                s = System.nanoTime();
                String after = CodexAppServer.run("Codex", path, Map.of(), DIFF, fast, "low", "priority",
                    Duration.ofSeconds(90), "hint", null, new CodexAppServer.TurnOptions(COMMIT_RULES, COMMIT_SCHEMA, true));
                long a = (System.nanoTime() - s) / 1_000_000;
                System.out.println("LIVE codex commit req" + i + " old=" + b + "ms [" + oneLine(before) + "]  new="
                    + a + "ms [" + oneLine(after) + "]");
            }
        } finally {
            CodexAppServer.shutdown();
        }
    }

    private static String oneLine(String s) {
        return s == null ? "null" : s.replace('\n', ' ');
    }

    public void testClaudeWarmPool() throws Exception {
        if (!live()) return;
        String path = CliPathResolver.resolveOrNull(null, "claude");
        assertNotNull("claude not found", path);
        CliCapabilities caps = CliCapabilities.probe(path);
        assertTrue("claude lacks --input-format", WarmClaudePool.supported(caps));
        List<String> cmd = AiCliCommand.claudePooled(path, "haiku", null, "low", caps, false);
        WarmClaudePool.resetForTests();
        try {
            WarmClaudePool.prewarm(cmd, Map.of());
            for (int i = 0; i < 4; i++) {
                Thread.sleep(3_000); // the user types between suggestions; the spare finishes starting
                long s = System.nanoTime();
                String out = WarmClaudePool.run("Claude", cmd, Map.of(), PROMPT, Duration.ofSeconds(60), "hint", null);
                System.out.println("LIVE claude warm req" + i + " " + (System.nanoTime() - s) / 1_000_000
                    + "ms -> " + out.replace('\n', ' '));
                assertTrue(out, out.contains("a + b"));
            }
        } finally {
            WarmClaudePool.shutdown();
        }
    }
}
