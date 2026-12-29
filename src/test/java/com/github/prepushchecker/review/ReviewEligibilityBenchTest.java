package com.github.prepushchecker.review;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Times the review eligibility check on a real multi-file merge. Skipped unless {@code REVIEW_BENCH_DIR}
 * names a directory holding {@code repo} (merge committed, not pushed), {@code repo-inprogress} (merge
 * resolved, not committed) and {@code repo-conflicted} (conflict markers still in the files). Prints
 * {@code BENCH} lines and writes what was found eligible to {@code REVIEW_BENCH_OUT}, so two versions
 * of the check can be compared.
 *
 * <p>Create the directory with {@code src/test/bench/gen_merge_repo.py <dir>/repo 6000 4000 300 300 60 12}
 * and run {@code REVIEW_BENCH_DIR=<dir> ./gradlew test --rerun --tests '*ReviewEligibilityBenchTest*' -i | grep BENCH}.</p>
 */
public class ReviewEligibilityBenchTest extends BasePlatformTestCase {

    private static final String DIR = System.getenv("REVIEW_BENCH_DIR");
    private static final int ROUNDS = Integer.getInteger("bench.rounds", 2);

    public void testCommittedMergePush() throws Exception {
        if (DIR == null) return;
        Path repo = Path.of(DIR, "repo").toRealPath();
        ReviewSettings.setEnabled(getProject(), true);
        ReviewSettings.setConfirmFileThreshold(getProject(), 1);
        ReviewService service = ReviewService.getInstance(getProject());
        String base = ReviewGit.resolveCommit(repo, "origin/main");
        List<Path> pushed = new ArrayList<>();
        // What the hook sends: every file that differs from the remote's version of the branch point.
        for (String rel : lines(repo, "diff", "--name-only", "--diff-filter=ACMR", "HEAD^1~30", "HEAD")) pushed.add(repo.resolve(rel));
        for (String rangeBase : new String[]{null, base}) {
            String name = rangeBase == null ? "push-new-branch" : "push-with-base";
            List<String> eligible = new ArrayList<>();
            service.prompt = (project, files, timeout) -> {
                eligible.clear();
                eligible.addAll(files);
                return LargePushPrompt.Answer.SKIP;
            };
            for (int i = 0; i < ROUNDS; i++) {
                long s = System.nanoTime();
                service.checkPush(repo, pushed, rangeBase, null, null, Duration.ofSeconds(60));
                long check = System.nanoTime();
                List<String> unattributed = new ArrayList<>();
                List<ReviewService.Target> targets = service.pushTargets(repo, eligible, rangeBase, "HEAD", unattributed);
                long end = System.nanoTime();
                report(name, i, pushed.size(), check - s, end - check, eligible.size(), targets.size());
                dump(name, eligible, targets, unattributed);
            }
        }
    }

    /** Below {@link ReviewService#MAX_REMOTE_LOOKUPS} the check also searches remote history for each file. */
    public void testSmallerPushSearchesRemoteHistory() throws Exception {
        if (DIR == null) return;
        Path repo = Path.of(DIR, "repo").toRealPath();
        ReviewSettings.setEnabled(getProject(), true);
        ReviewSettings.setConfirmFileThreshold(getProject(), 1);
        ReviewService service = ReviewService.getInstance(getProject());
        List<Path> pushed = lines(repo, "diff", "--name-only", "--diff-filter=ACMR", "HEAD^1~30", "HEAD").stream()
            .limit(190).map(repo::resolve).toList();
        for (boolean ignoreMerges : new boolean[]{true, false}) {
            ReviewSettings.setIgnoreMergeChanges(getProject(), ignoreMerges);
            String name = "push-190-" + (ignoreMerges ? "own-changes" : "all-changes");
            List<String> eligible = new ArrayList<>();
            service.prompt = (project, files, timeout) -> {
                eligible.addAll(files);
                return LargePushPrompt.Answer.SKIP;
            };
            long s = System.nanoTime();
            service.checkPush(repo, pushed, null, null, null, Duration.ofSeconds(60));
            long check = System.nanoTime();
            List<ReviewService.Target> targets = service.pushTargets(repo, eligible, null, "HEAD", new ArrayList<>());
            report(name, 0, pushed.size(), check - s, System.nanoTime() - check, eligible.size(), targets.size());
            dump(name, eligible, targets, List.of());
        }
        ReviewSettings.setIgnoreMergeChanges(getProject(), true);
    }

    public void testMergeInProgress() throws Exception {
        if (DIR == null) return;
        for (String which : new String[]{"repo-inprogress", "repo-conflicted"}) for (boolean own : new boolean[]{true, false}) {
            Path repo = Path.of(DIR, which).toRealPath();
            String name = which + (own ? "-own-changes" : "");
            for (int i = 0; i < ROUNDS; i++) {
                long s = System.nanoTime();
                List<String> changed = ReviewGit.changedFiles(repo);
                ReviewRules rules = ReviewRules.load(repo, null);
                assertNotNull(rules);
                List<String> scoped = changed.stream().filter(rules::inScope).toList();
                long check = System.nanoTime();
                List<String> errors = new ArrayList<>();
                List<ReviewService.Target> targets = ReviewService.workingTargets(repo, scoped, own, new ArrayList<>(), errors);
                long end = System.nanoTime();
                report(name, i, changed.size(), check - s, end - check, scoped.size(), targets.size());
                dump(name, scoped, targets, errors);
            }
        }
    }

    private static void report(String name, int round, int files, long check, long collect, int eligible, int targets) {
        System.out.println("BENCH " + name + " round=" + round + " files=" + files + " check=" + check / 1_000_000
            + "ms collect=" + collect / 1_000_000 + "ms total=" + (check + collect) / 1_000_000 + "ms eligible="
            + eligible + " targets=" + targets);
    }

    private static void dump(String name, List<String> eligible, List<ReviewService.Target> targets, List<String> other)
            throws Exception {
        String out = System.getenv("REVIEW_BENCH_OUT");
        if (out == null) return;
        StringBuilder sb = new StringBuilder("eligible\n");
        for (String e : new TreeSet<>(eligible)) sb.append(e).append('\n');
        sb.append("other\n");
        for (String e : new TreeSet<>(other)) sb.append(e).append('\n');
        for (ReviewService.Target t : targets.stream()
                .sorted(java.util.Comparator.comparing(ReviewService.Target::relPath)).toList()) {
            sb.append("== ").append(t.relPath()).append(' ').append(t.contentId()).append('\n').append(t.numberedDiff());
        }
        Files.createDirectories(Path.of(out));
        Files.writeString(Path.of(out, name + ".txt"), sb.toString());
    }

    private static List<String> lines(Path repo, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(repo.toFile()).start();
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor());
        return out.lines().filter(l -> !l.isBlank()).toList();
    }
}
