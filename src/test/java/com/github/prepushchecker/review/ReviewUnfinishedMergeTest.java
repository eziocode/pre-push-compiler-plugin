package com.github.prepushchecker.review;

import junit.framework.TestCase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Reviewing local changes while a merge is not committed yet: only the developer's own code is sent. */
public class ReviewUnfinishedMergeTest extends TestCase {

    private static final String BOTH = "class Both {\n    int a = 1;\n    int f1;\n    int f2;\n    int f3;\n    int f4;\n"
        + "    int f5;\n    int f6;\n    int b = 1;\n}\n";

    private Path dir;
    private Path repo;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        dir = Files.createTempDirectory("review-merge").toRealPath();
        repo = Files.createDirectory(dir.resolve("work"));
        git("init", "-q");
        git("config", "user.email", "t@example.com");
        git("config", "user.name", "t");
        git("config", "commit.gpgsign", "false");
        git("init", "-q", "--bare", dir.resolve("remote").toString());
        git("remote", "add", "origin", dir.resolve("remote").toString());
        write("Both.java", BOTH);
        write("Conflict.java", "class Conflict {\n    int v = 0;\n}\n");
        write("Theirs.java", "class Theirs {}\n");
        write("Edited.java", "class Edited {\n    int e = 1;\n}\n");
        commit("base");
        git("push", "-q", "origin", "HEAD:refs/heads/main");
        git("fetch", "-q", "origin");

        git("checkout", "-q", "-b", "feature");
        write("Both.java", BOTH.replace("int a = 1;", "int a = 2; // mine"));
        write("Conflict.java", "class Conflict {\n    int v = 1; // mine\n}\n");
        commit("mine");

        git("checkout", "-q", "-b", "upstream", "origin/main");
        write("Both.java", BOTH.replace("int b = 1;", "int b = 2; // theirs"));
        write("Conflict.java", "class Conflict {\n    int v = 2; // theirs\n    int w = 2; // theirs\n}\n");
        write("Theirs.java", "class Theirs { int t; }\n");
        write("Edited.java", "class Edited {\n    int e = 2; // theirs\n}\n");
        write("TheirsNew.java", "class TheirsNew {}\n");
        commit("theirs");
        git("checkout", "-q", "feature");
    }

    @Override
    protected void tearDown() throws Exception {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
        }
        super.tearDown();
    }

    public void testFilesTheMergeBroughtInUnchangedAreNotReviewed() throws Exception {
        mergeUpstream();
        List<String> mergedIn = new ArrayList<>();
        Map<String, String> sent = review(true, mergedIn);
        assertFalse(sent.toString(), sent.containsKey("Theirs.java"));
        assertFalse(sent.toString(), sent.containsKey("TheirsNew.java"));
        assertFalse(sent.toString(), sent.containsKey("Edited.java"));
        assertEquals(List.of("Edited.java", "Theirs.java", "TheirsNew.java"), mergedIn.stream().sorted().toList());
    }

    /** The recorded result approves the whole file for the push, so earlier own lines must be in it too. */
    public void testConflictResolutionIsReviewedWithoutTheirLines() throws Exception {
        mergeUpstream();
        write("Conflict.java", "class Conflict {\n    int v = 3; // resolved\n    int w = 2; // theirs\n}\n");
        String diff = review(true, new ArrayList<>()).get("Conflict.java");
        assertNotNull(diff);
        assertTrue(diff, added(diff).contains("int v = 3; // resolved"));
        assertFalse(diff, added(diff).contains("int w"));
    }

    public void testFileBothSidesChangedKeepsOnlyOwnLines() throws Exception {
        mergeUpstream();
        String diff = review(true, new ArrayList<>()).get("Both.java");
        assertNotNull(diff);
        assertTrue(diff, added(diff).contains("// mine"));
        assertFalse(diff, added(diff).contains("// theirs"));
    }

    public void testEditMadeOnTopOfMergedInFileIsReviewed() throws Exception {
        mergeUpstream();
        write("Edited.java", "class Edited {\n    int e = 2; // theirs\n    int extra = 3;\n}\n");
        String diff = review(true, new ArrayList<>()).get("Edited.java");
        assertNotNull(diff);
        assertTrue(diff, added(diff).contains("int extra = 3;"));
        assertFalse(diff, added(diff).contains("// theirs"));
    }

    public void testNewFileAddedDuringTheMergeIsReviewed() throws Exception {
        mergeUpstream();
        write("Mine.java", "class Mine {}\n");
        assertTrue(review(true, new ArrayList<>()).containsKey("Mine.java"));
    }

    /** Own lines already on the remote are not new, as in a push. */
    public void testCleanlyMergedFileWithPushedOwnLinesIsNotReviewed() throws Exception {
        git("push", "-q", "origin", "feature");
        git("fetch", "-q", "origin");
        mergeUpstream();
        List<String> mergedIn = new ArrayList<>();
        assertFalse(review(true, mergedIn).containsKey("Both.java"));
        assertTrue(mergedIn.contains("Both.java"));
    }

    public void testReviewBeforeAndAfterTheMergeCommitSendTheSame() throws Exception {
        mergeUpstream();
        write("Conflict.java", "class Conflict {\n    int v = 3; // resolved\n    int w = 2; // theirs\n}\n");
        Map<String, String> before = review(true, new ArrayList<>());
        commit("merge");
        java.util.Set<String> own = ReviewGit.ownChangedFiles(repo, "HEAD");
        assertEquals(own, before.keySet());
        String parent = ReviewGit.resolveCommit(repo, "HEAD^2");
        java.util.Set<String> ownCommits = ReviewGit.ownCommits(repo, "HEAD");
        for (String rel : own) {
            String after = ReviewPrompt.numberDiff(ReviewDiffFilter.keepOwn(ReviewGit.diffRange(repo, parent, "HEAD", rel),
                ReviewGit.ownLines(repo, "HEAD", rel, ownCommits)));
            assertEquals(added(after), added(before.get(rel)));
        }
    }

    public void testSettingOffReviewsEverything() throws Exception {
        mergeUpstream();
        List<String> mergedIn = new ArrayList<>();
        Map<String, String> sent = review(false, mergedIn);
        assertTrue(sent.toString(), sent.keySet().containsAll(List.of("Theirs.java", "TheirsNew.java", "Edited.java",
            "Both.java", "Conflict.java")));
        assertTrue(added(sent.get("Both.java")).contains("// theirs"));
        assertEquals(List.of(), mergedIn);
    }

    public void testMergeInLinkedWorktreeIsRecognised() throws Exception {
        Path linked = dir.resolve("linked");
        git("checkout", "-q", "upstream");
        git("worktree", "add", "-q", linked.toString(), "feature");
        repo = linked;
        mergeUpstream();
        assertFalse(review(true, new ArrayList<>()).containsKey("Theirs.java"));
    }

    private Map<String, String> review(boolean ignoreMerges, List<String> mergedIn) {
        List<String> errors = new ArrayList<>();
        List<ReviewService.Target> targets = ReviewService.workingTargets(repo, ReviewGit.changedFiles(repo),
            ignoreMerges, mergedIn, errors);
        assertEquals(List.of(), errors);
        return targets.stream().collect(Collectors.toMap(ReviewService.Target::relPath, ReviewService.Target::numberedDiff));
    }

    /** The added lines of a numbered diff ("   12 + code"). */
    private static String added(String numbered) {
        return numbered.lines().filter(l -> l.matches("^\\s*\\d+ \\+.*")).map(l -> l.replaceFirst("^\\s*\\d+ ", ""))
            .collect(Collectors.joining("\n"));
    }

    private void write(String rel, String text) throws Exception {
        Files.writeString(repo.resolve(rel), text);
    }

    private void commit(String message) throws Exception {
        git("add", ".");
        git("commit", "-qm", message);
    }

    /** Conflicts in Conflict.java, so git stops before the commit. */
    private void mergeUpstream() throws Exception {
        assertEquals(1, run("merge", "-q", "--no-edit", "upstream"));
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
