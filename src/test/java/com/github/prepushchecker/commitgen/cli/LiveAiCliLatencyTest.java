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
