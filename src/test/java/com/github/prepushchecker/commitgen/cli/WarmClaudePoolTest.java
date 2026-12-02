package com.github.prepushchecker.commitgen.cli;

import junit.framework.TestCase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class WarmClaudePoolTest extends TestCase {

    private Path dir;

    @Override
    protected void setUp() throws Exception {
        dir = AiCliRunner.createWorkDir();
        WarmClaudePool.resetForTests();
    }

    @Override
    protected void tearDown() {
        WarmClaudePool.resetForTests();
        AiCliRunner.deleteQuietly(dir);
    }

    private Path script(String name, String body) throws Exception {
        Path p = dir.resolve(name);
        Files.writeString(p, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    /** Waits for one message, streams an answer, then stalls like claude's post-turn summary step. */
    private static final String ANSWER_THEN_STALL = String.join("\n",
        "read line",
        "echo '{\"type\":\"system\",\"subtype\":\"init\"}'",
        "echo '{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"return a\"}}}'",
        "echo '{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\" + b;\"}}}'",
        "echo '{\"type\":\"stream_event\",\"event\":{\"type\":\"message_stop\"}}'",
        "sleep 30",
        "echo '{\"type\":\"result\",\"subtype\":\"success\",\"result\":\"late\"}'");

    public void testAnswersAtMessageStopWithoutWaitingForResult() throws Exception {
        Path cli = script("fake-claude", ANSWER_THEN_STALL);
        List<String> partials = new ArrayList<>();
        long start = System.nanoTime();
        String out = WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "complete this",
            Duration.ofSeconds(20), "hint", partials::add);
        assertEquals("return a + b;", out);
        assertEquals(List.of("return a", "return a + b;"), partials);
        assertTrue("must not wait for the result event", (System.nanoTime() - start) / 1_000_000 < 10_000);
    }

    public void testPromptIsSentAsOneJsonUserMessage() throws Exception {
        Path seen = dir.resolve("seen.txt");
        Path cli = script("fake-claude", "read -r line; printf '%s' \"$line\" > '" + seen + "'\n"
            + "echo '{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok\"}'");
        assertEquals("ok", WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "line 1\n\"q\"",
            Duration.ofSeconds(20), "hint", null));
        assertEquals(WarmClaudePool.userMessage("line 1\n\"q\""), Files.readString(seen));
        assertTrue(Files.readString(seen).contains("\\n") && Files.readString(seen).contains("\\\"q\\\""));
    }

    public void testStartsASpareForTheNextRequest() throws Exception {
        Path cli = script("fake-claude", ANSWER_THEN_STALL);
        WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "x", Duration.ofSeconds(20), "hint", null);
        long deadline = System.currentTimeMillis() + 5_000;
        while (WarmClaudePool.spareCount() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertEquals(1, WarmClaudePool.spareCount());
        // The spare answers the next request.
        assertEquals("return a + b;", WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "y",
            Duration.ofSeconds(20), "hint", null));
    }

    public void testErrorResultIsReported() throws Exception {
        Path cli = script("fake-claude", "read line\n"
            + "echo '{\"type\":\"result\",\"subtype\":\"error\",\"is_error\":true,\"result\":\"Not logged in\"}'");
        try {
            WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "x", Duration.ofSeconds(20), "Run: claude", null);
            fail("expected failure");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Not logged in"));
            assertTrue(e.getMessage(), e.getMessage().contains("Run: claude"));
        }
    }

    public void testExitWithoutAnswerShowsStderr() throws Exception {
        Path cli = script("fake-claude", "echo 'Error: invalid api key' >&2; exit 1");
        try {
            WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "x", Duration.ofSeconds(20), "hint", null);
            fail("expected failure");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("invalid api key"));
        }
    }

    public void testTimeout() throws Exception {
        Path cli = script("fake-claude", "read line; sleep 30");
        long start = System.nanoTime();
        try {
            WarmClaudePool.run("Fake", List.of(cli.toString()), Map.of(), "x", Duration.ofSeconds(1), "hint", null);
            fail("expected timeout");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("timed out"));
        }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 8_000);
    }

    public void testShutdownKillsSpares() throws Exception {
        Path cli = script("fake-claude", "read line; sleep 30");
        WarmClaudePool.prewarm(List.of(cli.toString()), Map.of());
        long deadline = System.currentTimeMillis() + 5_000;
        while (WarmClaudePool.spareCount() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertEquals(1, WarmClaudePool.spareCount());
        WarmClaudePool.shutdown();
        assertEquals(0, WarmClaudePool.spareCount());
    }
}
