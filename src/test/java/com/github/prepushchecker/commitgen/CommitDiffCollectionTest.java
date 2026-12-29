package com.github.prepushchecker.commitgen;

import junit.framework.TestCase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The commit prompt must hold the whole change of every selected file, however git tracks it. */
public class CommitDiffCollectionTest extends TestCase {

    private Path repo;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        repo = Files.createTempDirectory("commit-diff").toRealPath();
        git("init", "-q", "-b", "main");
        git("config", "user.email", "t@example.com");
        git("config", "user.name", "t");
        git("config", "commit.gpgsign", "false");
    }

    @Override
    protected void tearDown() throws Exception {
        try (var walk = Files.walk(repo)) {
            walk.sorted(java.util.Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
        }
        super.tearDown();
    }

    private void initial() throws Exception {
        write("a.txt", "a\n");
        write("b.txt", "b\n");
        write("old.txt", "1\n2\n3\n4\n5\n6\n");
        write("gone.txt", "gone\n");
        git("add", ".");
        git("commit", "-qm", "init");
    }

    public void testStagedUnstagedNewRenamedAndDeletedFilesAreAllThere() throws Exception {
        initial();
        write("a.txt", "a\nstaged\n");
        git("add", "a.txt");
        write("a.txt", "a\nstaged\nunstaged\n"); // partly staged
        write("b.txt", "b\nonly unstaged\n");
        write("added.txt", "added\n");
        git("add", "added.txt");
        git("mv", "old.txt", "new.txt");
        git("rm", "-q", "gone.txt");
        String d = CommitMessagePromptBuilder.diffForPaths(repo.toString(), List.of(List.of("a.txt"), List.of("b.txt"),
            List.of("added.txt"), List.of("old.txt", "new.txt"), List.of("gone.txt")), false);
        for (String expected : List.of("+staged", "+unstaged", "+only unstaged", "+added", "rename from old.txt", "rename to new.txt", "-gone")) {
            assertTrue(expected + " in\n" + d, d.contains(expected));
        }
        assertEquals(List.of("a.txt", "added.txt", "b.txt", "gone.txt", "new.txt"),
            CommitMessagePromptBuilder.parseFileNamesFromDiff(d).stream().sorted().toList());

        String index = CommitMessagePromptBuilder.diffForPaths(repo.toString(), List.of(List.of("a.txt")), true);
        assertTrue(index, index.contains("+staged") && !index.contains("+unstaged"));
    }

    public void testConflictResolvedOnDiskIsShownAndTheMergeIsNamed() throws Exception {
        initial();
        assertEquals("", CommitMessagePromptBuilder.mergeNote(repo.toString()));
        git("checkout", "-qb", "feature");
        write("a.txt", "ours\n");
        git("commit", "-qam", "ours");
        git("checkout", "-q", "main");
        write("a.txt", "theirs\n");
        write("b.txt", "b\nfrom main\n");
        git("commit", "-qam", "theirs");
        git("checkout", "-q", "feature");
        assertFalse(0 == run("merge", "-q", "main"));
        write("a.txt", "both\n"); // resolved, not staged: git still calls it unmerged
        String d = CommitMessagePromptBuilder.diffForPaths(repo.toString(), List.of(List.of("a.txt"), List.of("b.txt")), false);
        assertTrue(d, d.contains("-ours") && d.contains("+both") && d.contains("+from main"));
        String note = CommitMessagePromptBuilder.mergeNote(repo.toString());
        assertTrue(note, note.contains("Merge branch 'main' into feature") && note.contains("resolved in: a.txt."));
    }

    public void testFirstCommitUsesTheIndex() throws Exception {
        write("a.txt", "first\n");
        git("add", "a.txt");
        assertTrue(CommitMessagePromptBuilder.diffForPaths(repo.toString(), List.of(List.of("a.txt")), false).contains("+first"));
    }

    /** Git output is trimmed: the next header was glued to the last code line and that file went unnoticed. */
    public void testJoinedDiffsKeepEveryFileHeader() {
        String joined = CommitMessagePromptBuilder.join("diff --git a/A b/A\n@@ -1 +1 @@\n+}",
            CommitMessagePromptBuilder.newFileDiff("B", "x\n"));
        assertEquals(List.of("A", "B"), CommitMessagePromptBuilder.parseFileNamesFromDiff(joined));
        assertEquals("B", CommitMessagePromptBuilder.join("", "B"));
    }

    private void write(String rel, String text) throws Exception {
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
