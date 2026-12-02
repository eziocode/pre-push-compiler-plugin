package com.github.prepushchecker.commitgen.cli;

import junit.framework.TestCase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class CodexAppServerTest extends TestCase {

    private Path dir;

    @Override
    protected void setUp() throws Exception {
        dir = AiCliRunner.createWorkDir();
    }

    @Override
    protected void tearDown() {
        AiCliRunner.deleteQuietly(dir);
    }

    /**
     * Minimal stand-in for {@code codex app-server}: answers initialize, thread/start and turn/start,
     * then streams the turn. {@code MODE=fail} ends the turn as failed; {@code MODE=approve} first asks
     * the client for an approval and records the reply.
     */
    private static final String FAKE_SERVER = String.join("\n",
        "import json, os, sys",
        "mode = os.environ.get('MODE', 'ok')",
        "log = open(os.environ['LOG'], 'a')",
        "def send(m):",
        "    sys.stdout.write(json.dumps(m) + '\\n'); sys.stdout.flush()",
        "for line in sys.stdin:",
        "    m = json.loads(line); log.write(line); log.flush()",
        "    meth, i = m.get('method'), m.get('id')",
        "    if meth == 'initialize': send({'id': i, 'result': {'userAgent': 'fake'}})",
        "    elif meth == 'thread/start': send({'id': i, 'result': {'thread': {'id': 't1'}}})",
        "    elif meth == 'turn/start':",
        "        send({'id': i, 'result': {'turn': {'id': 'u1', 'status': 'inProgress'}}})",
        "        if mode == 'approve': send({'id': 99, 'method': 'item/commandExecution/requestApproval', 'params': {'threadId': 't1'}})",
        "        if mode == 'fail':",
        "            send({'method': 'turn/completed', 'params': {'threadId': 't1', 'turn': {'id': 'u1', 'status': 'failed', 'error': {'message': 'usage limit reached'}}}})",
        "            continue",
        "        send({'method': 'item/agentMessage/delta', 'params': {'threadId': 't1', 'turnId': 'u1', 'itemId': 'a', 'delta': 'return a'}})",
        "        send({'method': 'item/agentMessage/delta', 'params': {'threadId': 'other', 'turnId': 'x', 'itemId': 'b', 'delta': 'NOT MINE'}})",
        "        send({'method': 'item/agentMessage/delta', 'params': {'threadId': 't1', 'turnId': 'u1', 'itemId': 'a', 'delta': ' + b;'}})",
        "        send({'method': 'item/completed', 'params': {'threadId': 't1', 'turnId': 'u1', 'item': {'type': 'agentMessage', 'id': 'a', 'text': 'return a + b;'}}})",
        "        send({'method': 'turn/completed', 'params': {'threadId': 't1', 'turn': {'id': 'u1', 'status': 'completed'}}})",
        "    elif i is not None and meth: send({'id': i, 'result': {}})");

    private CodexAppServer.Server fake(String mode, Path log) throws Exception {
        Path py = dir.resolve("fake_server.py");
        Files.writeString(py, FAKE_SERVER);
        ProcessBuilder pb = new ProcessBuilder("python3", "-I", py.toString()).directory(dir.toFile());
        pb.environment().put("MODE", mode);
        pb.environment().put("LOG", log.toString());
        return CodexAppServer.Server.open(CliChannel.start(pb), dir);
    }

    private static boolean hasPython() {
        try {
            return new ProcessBuilder("python3", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    public void testStreamsOneEphemeralTurn() throws Exception {
        if (!hasPython()) return;
        Path log = dir.resolve("log.jsonl");
        CodexAppServer.Server server = fake("ok", log);
        try {
            List<String> partials = new ArrayList<>();
            String out = server.request("Codex", "complete", "gpt-x", "low", "priority",
                Duration.ofSeconds(20), "hint", partials::add);
            assertEquals("return a + b;", out);
            assertEquals(List.of("return a", "return a + b;"), partials); // other thread's delta ignored
            String sent = Files.readString(log);
            assertTrue(sent, sent.contains("\"ephemeral\":true"));
            assertTrue(sent, sent.contains("\"baseInstructions\""));
            assertTrue(sent, sent.contains("\"serviceTier\":\"priority\""));
            assertTrue(sent, sent.contains("\"model\":\"gpt-x\""));
            assertTrue(sent, sent.contains("\"effort\":\"low\""));
            assertTrue(sent, sent.contains("\"method\":\"initialized\""));
            assertTrue(sent, sent.contains("thread/unsubscribe"));
            // A second request reuses the same process.
            assertEquals("return a + b;", server.request("Codex", "again", null, null, null,
                Duration.ofSeconds(20), "hint", s -> {}));
            assertTrue(server.usable());
        } finally {
            server.close();
        }
    }

    public void testFailedTurnReportsCodexError() throws Exception {
        if (!hasPython()) return;
        CodexAppServer.Server server = fake("fail", dir.resolve("log.jsonl"));
        try {
            server.request("Codex", "x", null, null, null, Duration.ofSeconds(20), "Run: codex login", s -> {});
            fail("expected failure");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("usage limit reached"));
            assertTrue(e.getMessage(), e.getMessage().contains("Run: codex login"));
        } finally {
            server.close();
        }
    }

    public void testApprovalRequestsAreDeclined() throws Exception {
        if (!hasPython()) return;
        Path log = dir.resolve("log.jsonl");
        CodexAppServer.Server server = fake("approve", log);
        try {
            server.request("Codex", "x", null, null, null, Duration.ofSeconds(20), "hint", s -> {});
            String sent = Files.readString(log);
            assertTrue(sent, sent.contains("\"id\":99") && sent.contains("\"decision\":\"decline\""));
        } finally {
            server.close();
        }
    }

    public void testServerCommandOnlyDisablesKnownFeatures() {
        List<String> cmd = CodexAppServer.serverCommand("/bin/codex", Set.of("plugins", "shell_tool", "something_else"));
        assertEquals(List.of("/bin/codex", "app-server", "--listen", "stdio://"), cmd.subList(0, 4));
        assertTrue(cmd.containsAll(List.of("-c", "mcp_servers={}")));
        assertEquals(2, java.util.Collections.frequency(cmd, "--disable"));
        assertTrue(cmd.contains("plugins") && cmd.contains("shell_tool"));
        assertFalse(cmd.contains("browser_use"));
    }

    public void testParsesFeatureList() {
        assertEquals(Set.of("apps", "shell_tool", "fast_mode"), CodexAppServer.parseFeatureNames(
            "apps                    stable             true\n"
                + "shell_tool              stable             true\n\n"
                + "fast_mode               stable             true\n"));
    }
}
