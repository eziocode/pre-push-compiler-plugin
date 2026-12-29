package com.github.prepushchecker.review;

import com.github.prepushchecker.commitgen.CommitMessageGeneratorService;
import com.github.prepushchecker.commitgen.CommitMessageProvider;
import com.github.prepushchecker.commitgen.CommitMessageSettings;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.vcsUtil.VcsUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs review and commit message generation end to end against the real, signed-in CLIs on three git
 * working trees: one file, many files (staged, unstaged, new, renamed, deleted) and a merge with
 * resolved conflicts. Skipped unless {@code LIVE_AI_QUALITY} names the provider ({@code CLAUDE_CLI},
 * {@code CODEX_CLI}, {@code GH_COPILOT} or {@code CUSTOM_CLI:copilot}); uses the account's quota.
 * {@code LIVE_MODEL} sets the model of a {@code CUSTOM_CLI}, {@code LIVE_CLI_PATH} overrides the binary, e.g. with a wrapper that records what it receives.
 * <pre>LIVE_AI_QUALITY=CODEX_CLI ./gradlew test --rerun --tests '*LiveAiQualityTest*' -i | grep LIVE</pre>
 */
public class LiveAiQualityTest extends HeavyPlatformTestCase {

    private static final String PROVIDER = System.getenv("LIVE_AI_QUALITY");
    private static final String RULES = """
        ---
        mandatory: true
        paths: ["**/*.java"]
        ---
        1. OPERATIONS: every public method of a class named *Service must be listed by name in that
           class's OPERATIONS constant. Flag an added public method that is missing there.
        2. NO-SLEEP: do not call Thread.sleep.
        """;

    private Path repo;

    public void testOneFile() throws Exception {
        if (PROVIDER == null) return;
        init();
        // "refund" is listed in OPERATIONS, "audit" is not: only the file above the hunk can tell them apart.
        write("src/OrderService.java", service("OrderService", true));
        runCase("one", List.of("src/OrderService.java"), List.of(), "OrderService.java OPERATIONS audit");
    }

    public void testManyFiles() throws Exception {
        if (PROVIDER == null) return;
        init();
        write("src/OrderService.java", service("OrderService", true));
        git("add", "src/OrderService.java"); // staged; the files below are not
        write("src/PriceCache.java", cache(true));
        write("src/RetryPolicy.java", "class RetryPolicy {\n    static final int MAX_ATTEMPTS = 5;\n"
            + "    static final long TIMEOUT_MS = 30_000;\n}\n");
        write("src/InvoiceExporter.java", "class InvoiceExporter {\n    String export(String id) {\n"
            + "        if (id == null || id.isBlank()) throw new IllegalArgumentException(\"id\");\n"
            + "        return \"invoice-\" + id + \".csv\";\n    }\n}\n");
        git("mv", "src/Util.java", "src/TextUtil.java");
        write("src/TextUtil.java", Files.readString(repo.resolve("src/TextUtil.java")).replace("class Util", "class TextUtil"));
        git("rm", "-q", "src/LegacyMailer.java");
        runCase("many", List.of("src/OrderService.java", "src/PriceCache.java", "src/RetryPolicy.java",
            "src/Util.java>src/TextUtil.java", "src/LegacyMailer.java"), List.of("src/InvoiceExporter.java"),
            "OrderService.java OPERATIONS audit; PriceCache.java NO-SLEEP");
    }

    public void testMerge() throws Exception {
        if (PROVIDER == null) return;
        init();
        git("checkout", "-qb", "feature");
        write("src/RetryPolicy.java", "class RetryPolicy {\n    static final int MAX_ATTEMPTS = 5;\n    static final long TIMEOUT_MS = 10_000;\n}\n");
        git("commit", "-qam", "raise attempts");
        git("checkout", "-q", "main");
        write("src/RetryPolicy.java", "class RetryPolicy {\n    static final int MAX_ATTEMPTS = 4;\n    static final long TIMEOUT_MS = 20_000;\n}\n");
        write("src/OrderService.java", service("OrderService", true));
        write("src/PriceCache.java", cache(true));
        git("commit", "-qam", "main work");
        git("checkout", "-q", "feature");
        gitMayFail("merge", "-q", "--no-commit", "main");
        // The planted problems are in main's files: review those too.
        ReviewSettings.setIgnoreMergeChanges(getProject(), false);
        // Conflict resolved on disk, not staged yet: what the commit panel shows before "Mark as resolved".
        write("src/RetryPolicy.java", "class RetryPolicy {\n    static final int MAX_ATTEMPTS = 5;\n    static final long TIMEOUT_MS = 20_000;\n}\n");
        runCase("merge", List.of("src/OrderService.java", "src/PriceCache.java", "src/RetryPolicy.java"), List.of(),
            "OrderService.java OPERATIONS audit; PriceCache.java NO-SLEEP");
    }

    private void runCase(String name, List<String> changed, List<String> unversioned, String expected) throws Exception {
        CommitMessageSettings.State s = CommitMessageSettings.getInstance().settings();
        String[] id = PROVIDER.split(":");
        s.selectedProvider = CommitMessageProvider.Id.valueOf(id[0]).name();
        if (id.length > 1) s.customCliBinary = id[1];
        if (System.getenv("LIVE_MODEL") != null) s.customCliModel = System.getenv("LIVE_MODEL");
        String path = System.getenv("LIVE_CLI_PATH");
        if (path != null) {
            s.codexCliPath = path;
            s.claudeCliPath = path;
            s.customCliPath = path;
        }
        String tag = "LIVE " + PROVIDER + " " + name + " ";
        String only = System.getenv("LIVE_ONLY");
        List<Path> files = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        for (String c : changed) {
            String[] p = c.split(">");
            Path before = repo.resolve(p[0]);
            Path after = repo.resolve(p[p.length - 1]);
            boolean exists = Files.exists(after);
            changes.add(new Change(revision(before), exists ? revision(after) : null));
            if (exists) files.add(after);
        }
        for (String u : unversioned) files.add(repo.resolve(u));

        if (!"commit".equals(only)) onPooledThread(() -> {
            ReviewStateStore store = ReviewStateStore.getInstance(getProject());
            store.clear();
            List<String> errors = new ArrayList<>();
            long t = System.nanoTime();
            ReviewService service = ReviewService.getInstance(getProject());
            ReviewService.RunResult r = service.review(service.workingTargets(files, new ArrayList<>(), errors), null, null);
            System.out.println(tag + "review " + (System.nanoTime() - t) / 1_000_000 + "ms expected=[" + expected
                + "] reviewed=" + r.reviewed() + " errors=" + errors + r.errors());
            for (ReviewStateStore.FileReview f : store.reviews()) {
                for (ReviewFinding x : f.findings) {
                    System.out.println(tag + "finding " + Path.of(x.path).getFileName() + ":" + x.line + " [" + x.rule + "] " + x.message);
                }
            }
        });
        if (!"review".equals(only)) onPooledThread(() -> {
            List<Path> untracked = unversioned.stream().map(repo::resolve).toList();
            long t = System.nanoTime();
            String message;
            try {
                message = CommitMessageGeneratorService.getInstance(getProject()).generate(changes, untracked);
            } catch (Exception e) {
                message = "ERROR " + e.getMessage();
            }
            System.out.println(tag + "commit " + (System.nanoTime() - t) / 1_000_000 + "ms");
            for (String line : message.split("\n", -1)) System.out.println(tag + "| " + line);
        });
    }

    private interface Body {
        void run() throws Exception;
    }

    /** Off the EDT as in the product; the EDT keeps pumping so the document flush can run. */
    private static void onPooledThread(Body body) throws Exception {
        var f = com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(() -> {
            body.run();
            return null;
        });
        long end = System.currentTimeMillis() + 400_000;
        while (!f.isDone() && System.currentTimeMillis() < end) {
            com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            Thread.sleep(20);
        }
        f.get(1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private CurrentContentRevision revision(Path p) {
        return new CurrentContentRevision(VcsUtil.getFilePath(p.toString(), false));
    }

    // ── Repository ───────────────────────────────────────────────────────────

    private void init() throws Exception {
        // The CLI processes and their threads are kept for the next request on purpose.
        com.intellij.testFramework.common.ThreadLeakTracker.longRunningThreadCreated(
            com.intellij.openapi.application.ApplicationManager.getApplication(), "PrePushChecker-");
        repo = Path.of(getProject().getBasePath());
        Files.createDirectories(repo.resolve("src"));
        repo = repo.toRealPath();
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Tester");
        git("config", "user.email", "test@example.com");
        git("config", "commit.gpgsign", "false");
        write(ReviewRules.DEFAULT_FILE_NAME, RULES);
        write("src/OrderService.java", service("OrderService", false));
        write("src/PriceCache.java", cache(false));
        write("src/RetryPolicy.java", "class RetryPolicy {\n    static final int MAX_ATTEMPTS = 3;\n    static final long TIMEOUT_MS = 10_000;\n}\n");
        write("src/Util.java", "class Util {\n    static String trim(String s) { return s == null ? \"\" : s.strip(); }\n"
            + "    static boolean blank(String s) { return trim(s).isEmpty(); }\n    static String lower(String s) { return trim(s).toLowerCase(); }\n}\n");
        write("src/LegacyMailer.java", "class LegacyMailer {\n    void send(String to) { }\n}\n");
        git("add", ".prepush-review.md", "src");
        git("commit", "-qm", "initial");
    }

    private static String service(String name, boolean changed) {
        StringBuilder sb = new StringBuilder("import java.util.List;\n\npublic class " + name + " {\n"
            + "    static final List<String> OPERATIONS = List.of(\"create\", \"cancel\", \"refund\");\n\n");
        for (int i = 0; i < 25; i++) sb.append("    private int step").append(i).append("(int a) {\n        return a + ").append(i).append(";\n    }\n\n");
        sb.append("    public void create(String id) {\n        step0(1);\n    }\n\n    public void cancel(String id) {\n        step1(1);\n    }\n");
        if (changed) sb.append("\n    public void refund(String id) {\n        step2(1);\n    }\n\n    public void audit(String id) {\n        step3(1);\n    }\n");
        return sb.append("}\n").toString();
    }

    private static String cache(boolean changed) {
        return "class PriceCache {\n    private int price;\n\n    int load() {\n" + (changed
            ? "        try {\n            Thread.sleep(200);\n        } catch (InterruptedException e) {\n            Thread.currentThread().interrupt();\n        }\n" : "")
            + "        return price;\n    }\n}\n";
    }

    private void write(String rel, String text) throws Exception {
        Files.writeString(repo.resolve(rel), text);
    }

    private void git(String... args) throws Exception {
        assertEquals(String.join(" ", args), 0, gitMayFail(args));
    }

    private int gitMayFail(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(repo.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        if (rc != 0) System.out.println("git " + String.join(" ", args) + ": " + out);
        return rc;
    }
}
