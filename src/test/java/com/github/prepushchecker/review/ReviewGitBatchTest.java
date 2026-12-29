package com.github.prepushchecker.review;

import junit.framework.TestCase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The batched git calls must answer exactly like one call per file, whatever the file is called or holds. */
public class ReviewGitBatchTest extends TestCase {

    private static final List<String> FILES = List.of("src/A.java", "src/with space.java", "src/x b/src/x.java",
        "src/é.java", "src/q\"uote.java", "src/[a].java", "src/Blank.java", "src/Moved.java", "src/Same.java", "bin.dat");
    private Path repo;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        repo = Files.createTempDirectory("review-batch").toRealPath();
        git("init", "-q", "-b", "main");
        git("config", "user.email", "t@example.com");
        git("config", "user.name", "t");
        git("config", "commit.gpgsign", "false");
        // User config that changes how diffs look must not break reading them.
        git("config", "diff.noprefix", "true");
        for (String f : FILES) write(f, body(f, 1));
        write("src/Old.java", body("src/Moved.java", 2));
        git("add", ".");
        git("commit", "-q", "-m", "init");
    }

    @Override
    protected void tearDown() throws Exception {
        try (var walk = Files.walk(repo)) {
            walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
        }
        super.tearDown();
    }

    public void testWorkingTreeDiffsEqualSingleFileDiffs() throws Exception {
        change();
        Map<String, String> batch = ReviewGit.diffsAgainstHead(repo, FILES);
        for (String f : FILES) assertEquals(f, ReviewGit.diffAgainstHead(repo, f), batch.get(f));
        assertEquals("unchanged file", "", batch.get("src/Same.java"));
        assertTrue(batch.get("src/with space.java").contains("+    int v = 2;"));
    }

    public void testConflictedFilesDiffLikeSingleFiles() throws Exception {
        git("checkout", "-qb", "feature");
        write("src/A.java", body("src/A.java", 5));
        write("src/[a].java", body("src/[a].java", 5));
        git("commit", "-qam", "ours");
        git("checkout", "-q", "main");
        write("src/A.java", body("src/A.java", 6));
        write("src/[a].java", body("src/[a].java", 6));
        write("src/é.java", body("src/é.java", 6));
        git("commit", "-qam", "theirs");
        git("checkout", "-q", "feature");
        assertFalse("the merge must conflict", 0 == run("merge", "-q", "main"));
        List<String> changed = ReviewGit.changedFiles(repo);
        assertEquals(Set.of("src/A.java", "src/[a].java", "src/é.java"), new HashSet<>(changed));
        Map<String, String> batch = ReviewGit.diffsAgainstHead(repo, FILES);
        for (String f : FILES) assertEquals(f, ReviewGit.diffAgainstHead(repo, f), batch.get(f));
        List<String> errors = new ArrayList<>();
        List<String> mergedIn = new ArrayList<>();
        assertEquals(3, ReviewService.workingTargets(repo, changed, false, mergedIn, errors).size());
        assertEquals(List.of(), mergedIn);
        assertEquals(2, ReviewService.workingTargets(repo, changed, true, mergedIn, errors).size());
        assertEquals(List.of("src/é.java"), mergedIn);
        assertEquals(List.of(), errors);
    }

    public void testRangeDiffsAndWhitespaceCheckEqualSingleFileCalls() throws Exception {
        String base = ReviewGit.headSha(repo);
        change();
        // Same content under another name: a batch that detected renames would report it differently.
        Files.delete(repo.resolve("src/Old.java"));
        git("add", "-A");
        git("commit", "-qm", "change");
        Map<String, String> batch = ReviewGit.diffRanges(repo, base, "HEAD", FILES);
        Set<String> blank = ReviewGit.whitespaceOnly(repo, base, "HEAD", FILES);
        for (String f : FILES) {
            assertEquals(f, ReviewGit.diffRange(repo, base, "HEAD", f), batch.get(f));
            assertEquals(f, ReviewGit.whitespaceOnly(repo, base, "HEAD", f), blank.contains(f));
        }
        assertTrue(blank.contains("src/Blank.java"));
    }

    public void testFailedBatchIsNotReadAsUnchanged() {
        Map<String, String> diffs = ReviewGit.diffsAgainstHead(repo.resolve("missing"), List.of("a", "b"));
        assertTrue(diffs.toString(), diffs.isEmpty());
    }

    public void testUnreadableHeaderIsRejected() {
        assertNull(ReviewGit.splitByFile("diff --git a/x b/y\n@@ -1 +1 @@\n"));
        assertEquals(Set.of("a b/a"), ReviewGit.splitByFile("diff --git a/a b/a b/a b/a\n@@ -1 +1 @@\n-x\n").keySet());
    }

    public void testBlobsKeepTheirExactContent() throws Exception {
        write("src/Lead.java", "\n\nclass Lead { String s = \"é…\"; }\n\n");
        write("src/Empty.java", "");
        List<String> files = List.of("src/Lead.java", "src/A.java", "src/Empty.java");
        Map<String, String> ids = ReviewGit.hashObjects(repo, files, true);
        List<String> asked = new ArrayList<>(ids.values());
        asked.add("0123456789012345678901234567890123456789");
        Map<String, String> blobs = ReviewGit.catBlobs(repo, asked);
        assertEquals(3, blobs.size());
        for (String f : files) assertEquals(f, Files.readString(repo.resolve(f)), blobs.get(ids.get(f)));
    }

    public void testOnRemoteEqualsSingleFileHistory() throws Exception {
        Path remote = Files.createTempDirectory("review-batch-remote").toRealPath();
        git("init", "-q", "--bare", remote.toString());
        git("remote", "add", "origin", remote.toString());
        change();
        git("commit", "-qam", "v2");
        git("push", "-q", "origin", "HEAD:refs/heads/main");
        git("fetch", "-q", "origin");
        git("revert", "--no-edit", "HEAD"); // back to pushed content
        write("src/A.java", body("src/A.java", 9)); // new content
        git("commit", "-qam", "own");
        Map<String, String> blobs = ReviewGit.blobsAt(repo, "HEAD", FILES);
        Set<String> expected = new HashSet<>();
        blobs.forEach((f, b) -> {
            if (ReviewGit.remoteBlobs(repo, f).contains(b)) expected.add(f);
        });
        assertFalse(expected.contains("src/A.java"));
        assertTrue(expected.contains("src/with space.java"));
        assertEquals(expected, ReviewGit.onRemote(repo, new LinkedHashMap<>(blobs)));
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void change() throws Exception {
        for (String f : FILES) {
            if (f.equals("src/Same.java")) continue;
            write(f, f.equals("src/Blank.java") ? body(f, 1).replace("    int", "\tint") : body(f, 2));
        }
    }

    private static String body(String name, int v) {
        if (name.endsWith(".dat")) return "\0binary" + v + "\n";
        StringBuilder sb = new StringBuilder("class X {\n    int v = " + v + ";\n");
        for (int i = 0; i < 20; i++) sb.append("    int f").append(i).append(";\n");
        return sb.append("    void m() {\n        call(").append(v).append(");\n    }\n}\n\n").toString();
    }

    private void write(String rel, String text) throws Exception {
        Files.createDirectories(repo.resolve(rel).getParent());
        Files.writeString(repo.resolve(rel), text);
    }

    private void git(String... args) throws Exception {
        assertEquals(String.join(" ", args), 0, run(args));
    }

    private int run(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(repo.toFile()).redirectErrorStream(true).start();
        new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return p.waitFor();
    }
}
