package com.github.prepushchecker.commitgen;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.github.prepushchecker.ProcessExecution;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Assembles the system prompt (rules) and user prompt (git diff) that are
 * passed to whichever AI provider is configured.
 *
 * <h3>Diff collection</h3>
 * Uses IntelliJ's {@link GitRepositoryManager} to enumerate <em>all</em> git
 * repositories in the project (handles multi-root projects, submodules, and
 * repos whose root differs from {@code project.getBasePath()}). For each repo:
 * <ul>
 *   <li>Files checked in the commit panel: what the commit will contain, i.e. their whole change
 *       against HEAD, staged or not (only the staged part when the IDE commits from the staging area).</li>
 *   <li>No selection: the staged changes, or all local changes when nothing is staged.</li>
 * </ul>
 * Results from all repos are concatenated.
 */
final class CommitMessagePromptBuilder {

    static final int MAX_DIFF_CHARS = 40_000;

    /** The format every provider is asked for; {@link CommitMessageValidator} checks that the body is there. */
    static final String MESSAGE_FORMAT = """
        Message format:
        <summary line>
        <blank line>
        <body>
        - The summary line says in one line what the change as a whole does.
        - The body is required, also for a small change or a single file; one or two sentences are enough then. \
        Say what changed and why. Take both from the diff: when it does not show the reason, describe the effect of \
        the change instead. Never invent a reason, ticket, number or test, and do not write about the diff itself or \
        what it leaves open.
        - The body accounts for every file in the file list. With several files use "- " bullets; related files can \
        share one. Do not describe files or changes that are not in the diff.
        """;

    private static final List<String> DEFAULT_RULE_FILE_CANDIDATES = List.of(
        ".github/commit-instructions.md",
        ".github/git-commit-instructions.md",
        "COMMIT_RULES.md"
    );

    private CommitMessagePromptBuilder() {}

    /** The prompts plus the rules of {@code system} that {@link CommitMessageValidator} can check. */
    record Prompt(@NotNull String system, @NotNull String user, @NotNull CommitMessageValidator.Rules rules) {
        Prompt(@NotNull String system, @NotNull String user) {
            this(system, user, CommitMessageValidator.Rules.NONE);
        }
    }

    /** Two context lines instead of git's three: a smaller prompt, and the AI answers sooner. */
    static final String DIFF_CONTEXT = "--unified=2";
    private record DiffContext(@NotNull String diff,
                               @Nullable String branchName,
                               @Nullable String repoRoot) {}

    static @NotNull Prompt build(@NotNull Project project) throws Exception {
        return build(project, Collections.emptyList());
    }

    /**
     * Builds the prompt using only the {@code selectedChanges} (checked files in the
     * commit panel). When {@code selectedChanges} is empty the diff falls back to all
     * staged/unstaged changes, preserving the original "generate for everything" behaviour.
     */
    static @NotNull Prompt build(@NotNull Project project,
                                 @NotNull List<Change> selectedChanges) throws Exception {
        return build(project, selectedChanges, List.of());
    }

    /**
     * Like {@link #build(Project, List)}, plus checked unversioned (new, not yet added) files,
     * which {@code git diff} does not show. They are added to the prompt as new-file diffs.
     */
    static @NotNull Prompt build(@NotNull Project project,
                                 @NotNull List<Change> selectedChanges,
                                 @NotNull List<Path> unversioned) throws Exception {
        flushOpenDocuments();
        DiffContext diffContext;
        if (selectedChanges.isEmpty() && !unversioned.isEmpty()) {
            diffContext = null;
        } else {
            diffContext = selectedChanges.isEmpty()
                ? collectDiff(project)
                : collectDiffForChanges(project, selectedChanges);
        }
        if (diffContext != null) {
            diffContext = new DiffContext(SensitivePaths.dropExcluded(diffContext.diff()),
                diffContext.branchName(), diffContext.repoRoot());
        }
        String newFiles = newFilesDiff(project, unversioned);
        if (!newFiles.isEmpty()) {
            diffContext = diffContext == null
                ? new DiffContext(newFiles, resolveBranchName(project), project.getBasePath())
                : new DiffContext(join(diffContext.diff(), newFiles), diffContext.branchName(), diffContext.repoRoot());
        }
        if (diffContext == null || diffContext.diff().isBlank()) {
            throw new IllegalStateException(
                "No staged or uncommitted changes found to generate a commit message from.\n"
                    + "Stage or modify at least one file, then try again.");
        }
        return buildForDiff(project, diffContext.diff(), diffContext.branchName(), diffContext.repoRoot(),
            diffContext.repoRoot() == null ? "" : mergeNote(diffContext.repoRoot()));
    }

    /** Two diffs as one. Git output arrives trimmed, so the second header needs its line break back. */
    static @NotNull String join(@NotNull String first, @NotNull String second) {
        return first.isEmpty() || first.endsWith("\n") ? first + second : first + "\n" + second;
    }

    /**
     * For a commit that completes a merge: which merge, and which files had conflicts, from the message
     * git prepared. "" when no merge is in progress. The diff alone reads like the author wrote all of it.
     */
    static @NotNull String mergeNote(@NotNull String repoRoot) {
        String paths = runGitInDir(repoRoot, "rev-parse", "--git-path", "MERGE_HEAD", "--git-path", "MERGE_MSG");
        if (paths == null) return "";
        String[] p = paths.split("\n");
        Path root = Path.of(repoRoot);
        if (p.length != 2 || !Files.isRegularFile(root.resolve(p[0].strip()))) return "";
        String what = "";
        List<String> conflicts = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(root.resolve(p[1].strip()), StandardCharsets.UTF_8)) {
                if (line.startsWith("#\t")) conflicts.add(line.substring(2).strip());
                else if (what.isEmpty() && !line.isBlank() && !line.startsWith("#")) what = line.strip();
            }
        } catch (Exception ignored) {
            // no prepared message: the merge itself is still worth stating
        }
        return "This commit completes a merge" + (what.isEmpty() ? "" : " (" + what + ")") + ". The diff is what the merge "
            + "changes on the current branch: say what it brings in"
            + (conflicts.isEmpty() ? "." : ", and how the conflicts were resolved in: " + String.join(", ", conflicts) + ".");
    }

    static final int MAX_NEW_FILE_CHARS = 20_000;

    /** Unified "new file" diffs for unversioned files (text files only, capped). */
    static @NotNull String newFilesDiff(@NotNull Project project, @NotNull List<Path> files) {
        StringBuilder sb = new StringBuilder();
        String base = project.getBasePath();
        for (Path file : files) {
            try {
                if (SensitivePaths.isExcluded(file.toString())) continue;
                if (!Files.isRegularFile(file) || Files.size(file) > 2_000_000) continue;
                byte[] bytes = Files.readAllBytes(file);
                boolean binary = false;
                for (int i = 0; i < Math.min(bytes.length, 8000); i++) if (bytes[i] == 0) { binary = true; break; }
                String rel = base != null && file.toAbsolutePath().startsWith(Path.of(base).toAbsolutePath())
                    ? Path.of(base).toAbsolutePath().relativize(file.toAbsolutePath()).toString().replace('\\', '/')
                    : file.getFileName().toString();
                if (binary) {
                    sb.append("diff --git a/").append(rel).append(" b/").append(rel)
                        .append("\nnew file mode 100644\nBinary files /dev/null and b/").append(rel).append(" differ\n");
                    continue;
                }
                sb.append(newFileDiff(rel, new String(bytes, StandardCharsets.UTF_8)));
            } catch (Exception ignored) {
                // unreadable file: leave it out of the prompt
            }
        }
        return sb.toString();
    }

    static @NotNull String newFileDiff(@NotNull String rel, @NotNull String content) {
        String text = content.replace("\r\n", "\n");
        boolean cut = text.length() > MAX_NEW_FILE_CHARS;
        if (cut) text = text.substring(0, MAX_NEW_FILE_CHARS);
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) lines.remove(lines.size() - 1);
        StringBuilder sb = new StringBuilder();
        sb.append("diff --git a/").append(rel).append(" b/").append(rel).append('\n')
            .append("new file mode 100644\n--- /dev/null\n+++ b/").append(rel).append('\n')
            .append("@@ -0,0 +1,").append(lines.size()).append(" @@\n");
        for (String line : lines) sb.append('+').append(line).append('\n');
        if (cut) sb.append("+… (file cut for length)\n");
        return sb.toString();
    }

    static @NotNull Prompt buildForDiff(@NotNull Project project, @NotNull String diff) {
        return buildForDiff(project, diff, resolveBranchName(project), null);
    }

    static @NotNull Prompt buildForDiff(@NotNull Project project,
                                        @NotNull String diff,
                                        @Nullable String currentBranch,
                                        @Nullable String repoRoot) {
        return buildForDiff(project, diff, currentBranch, repoRoot, "");
    }

    static @NotNull Prompt buildForDiff(@NotNull Project project,
                                        @NotNull String diff,
                                        @Nullable String currentBranch,
                                        @Nullable String repoRoot,
                                        @NotNull String mergeNote) {
        if (diff.isBlank()) throw new IllegalArgumentException("No diff content.");
        // Every file stays listed and keeps its header and first hunks; the rules' file-type gates
        // need all of them, not just whatever fit before a head cut.
        List<String> files = parseFileNamesFromDiff(diff);
        CommitMessageSettings.State s = CommitMessageSettings.getInstance().settings();
        String branch = normalizeBranchForPrompt(currentBranch);
        String system = buildSystemPrompt(project, s, branch, repoRoot);
        int room = CommitMessageGeneratorService.resolveProvider().maxPromptChars() - system.length()
            - files.stream().mapToInt(f -> f.length() + 3).sum() - 1_000;
        diff = fitDiff(diff, Math.max(4_000, Math.min(MAX_DIFF_CHARS, room)));

        StringBuilder user = new StringBuilder();
        if (branch != null && !branch.isBlank() && !branch.equals("HEAD")) {
            user.append("Current branch: ").append(branch).append("\n\n");
        }
        if (!mergeNote.isEmpty()) user.append(mergeNote).append("\n\n");
        if (!files.isEmpty()) {
            user.append("Staged files:\n");
            files.forEach(f -> user.append("- ").append(f).append("\n"));
            user.append("\n");
        }
        user.append("Git diff:\n```\n").append(diff).append("\n```");

        String mdRules = loadMarkdownRules(project, s.customRulesFilePath);
        boolean hasCustomRules = mdRules != null && !mdRules.isBlank();
        CommitMessageValidator.Rules rules = new CommitMessageValidator.Rules(
            Math.max(0, s.maxSubjectLength), expandedPrefix(s, branch), s.useConventionalCommits && !hasCustomRules,
            bodyRule(mdRules, s.extraInstructions));
        return new Prompt(system, user.toString(), rules);
    }

    private static final java.util.regex.Pattern NO_BODY = java.util.regex.Pattern.compile(
        "(?i)\\b(?:(?:single|one)[- ]line (?:commit |message|only)|(?:subject|summary|title)(?: line)? only"
            + "|(?:no|without(?: an?)?|omit the|skip the) (?:commit |message )?(?:body|description))\\b");

    /**
     * Whether the message must have a body. Rules the team or user wrote win over the plugin's format:
     * they may ask for a subject only, which only the clear wordings of {@link #NO_BODY} tell apart in
     * code, so with rules of their own a missing body is asked for once more but never an error.
     */
    static @NotNull CommitMessageValidator.Body bodyRule(@Nullable String rulesFile, @Nullable String extraInstructions) {
        String own = (rulesFile == null ? "" : rulesFile) + "\n" + (extraInstructions == null ? "" : extraInstructions);
        if (own.isBlank()) return CommitMessageValidator.Body.REQUIRED;
        return NO_BODY.matcher(own).find() ? CommitMessageValidator.Body.OPTIONAL : CommitMessageValidator.Body.EXPECTED;
    }

    /**
     * Fits {@code diff} into {@code max} characters without dropping any file: each file keeps its
     * header (up to the first {@code @@}); the rest of the budget is shared fairly (small files are
     * kept whole, large ones share what is left) and each body is cut at a line boundary with a
     * note of how many lines were left out. Pure.
     */
    static @NotNull String fitDiff(@NotNull String diff, int max) {
        if (diff.length() <= max) return diff;
        List<String> sections = splitByFile(diff);
        int n = sections.size();
        String[] headers = new String[n];
        String[] bodies = new String[n];
        int headerTotal = 0;
        for (int i = 0; i < n; i++) {
            String sec = sections.get(i);
            int hunk = sec.startsWith("@@") ? 0 : sec.indexOf("\n@@");
            int split = hunk < 0 ? sec.length() : hunk == 0 ? 0 : hunk + 1;
            headers[i] = sec.substring(0, split);
            bodies[i] = sec.substring(split);
            headerTotal += headers[i].length();
        }
        int remaining = Math.max(0, max - headerTotal);
        // Water-filling: visit bodies smallest first, each gets min(its size, fair share of what is left).
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, java.util.Comparator.comparingInt(i -> bodies[i].length()));
        int[] budget = new int[n];
        for (int k = 0; k < n; k++) {
            int i = order[k];
            int share = remaining / (n - k);
            budget[i] = Math.min(bodies[i].length(), share);
            remaining -= budget[i];
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) {
            out.append(headers[i]);
            String body = bodies[i];
            if (body.length() <= budget[i]) {
                out.append(body);
                continue;
            }
            int cut = body.lastIndexOf('\n', Math.max(0, budget[i] - 1));
            String kept = cut <= 0 ? "" : body.substring(0, cut + 1);
            int dropped = (int) body.substring(kept.length()).chars().filter(c -> c == '\n').count();
            out.append(kept).append("… (").append(Math.max(1, dropped)).append(" more lines of this file not shown)\n");
        }
        return out.toString();
    }

    /** Splits a unified diff into one section per {@code diff --git} header (text before the first kept as-is). */
    private static @NotNull List<String> splitByFile(@NotNull String diff) {
        List<String> out = new ArrayList<>();
        int start = 0;
        int from = diff.startsWith("diff --git ") ? 1 : 0;
        while (true) {
            int next = diff.indexOf("\ndiff --git ", from);
            if (next < 0) break;
            out.add(diff.substring(start, next + 1));
            start = next + 1;
            from = next + 1;
        }
        out.add(diff.substring(start));
        return out;
    }

    // ── Diff collection ───────────────────────────────────────────────────────

    private static void flushOpenDocuments() {
        // A modal dialog (e.g. the commit dialog) must not block the save and hang this task.
        com.github.prepushchecker.WriteSafeEdt.saveAllDocuments();
    }

    /**
     * Collects the combined diff across all git repositories in the project.
     * Uses {@link GitRepositoryManager} so that multi-root projects, repos
     * whose root differs from {@code project.getBasePath()}, and repos opened
     * as a module root are all handled correctly.
     */
    @Nullable
    private static DiffContext collectDiff(@NotNull Project project) throws Exception {
        // Primary: use GitRepositoryManager to find all real git repo roots
        List<GitRepository> repos = GitRepositoryManager.getInstance(project).getRepositories();
        if (!repos.isEmpty()) {
            StringBuilder combined = new StringBuilder();
            String branch = null;
            String diffRepoRoot = null;
            for (GitRepository repo : repos) {
                String root = repo.getRoot().getPath();
                int beforeLength = combined.length();
                // 1. staged changes
                String staged = runGitInDir(root, "diff", DIFF_CONTEXT, "--cached");
                if (staged != null && !staged.isBlank()) {
                    append(combined, staged);
                } else {
                    // 2. unstaged (working tree vs HEAD)
                    String unstaged = runGitInDir(root, "diff", DIFF_CONTEXT);
                    if (unstaged != null && !unstaged.isBlank()) {
                        append(combined, unstaged);
                    } else {
                        // 3. last resort: HEAD diff (handles initial commit edge case)
                        String head = runGitInDir(root, "diff", DIFF_CONTEXT, "HEAD");
                        if (head != null && !head.isBlank()) append(combined, head);
                    }
                }
                if (combined.length() > beforeLength && diffRepoRoot == null) {
                    diffRepoRoot = root;
                    branch = resolveBranchName(repo);
                }
            }
            if (!combined.toString().isBlank()) {
                return new DiffContext(combined.toString(), branch, diffRepoRoot);
            }
        }

        // Fallback: run from project.getBasePath() (single-repo or non-git4idea context)
        String basePath = project.getBasePath();
        if (basePath == null) return null;
        String staged = runGitInDir(basePath, "diff", DIFF_CONTEXT, "--cached");
        if (staged != null && !staged.isBlank()) {
            return new DiffContext(staged, resolveBranchName(basePath), basePath);
        }
        String head = runGitInDir(basePath, "diff", DIFF_CONTEXT, "HEAD");
        if (head != null && !head.isBlank()) {
            return new DiffContext(head, resolveBranchName(basePath), basePath);
        }
        return null;
    }

    /**
     * Collects diff scoped to the given {@code selectedChanges} (the checked files in
     * the commit panel). For each git repository, maps each change to a repo-relative
     * path and runs {@code git diff} with those paths as operands: see
     * {@link #diffForPaths}.
     */
    @Nullable
    private static DiffContext collectDiffForChanges(@NotNull Project project,
                                                @NotNull List<Change> selectedChanges) throws Exception {
        List<GitRepository> repos = GitRepositoryManager.getInstance(project).getRepositories();
        if (!repos.isEmpty()) {
            StringBuilder combined = new StringBuilder();
            String branch = null;
            String diffRepoRoot = null;
            for (GitRepository repo : repos) {
                String root = repo.getRoot().getPath();
                if (appendDiffForChanges(combined, root, selectedChanges) && diffRepoRoot == null) {
                    diffRepoRoot = root;
                    branch = resolveBranchName(repo);
                }
            }
            if (!combined.toString().isBlank()) {
                return new DiffContext(combined.toString(), branch, diffRepoRoot);
            }
        }

        // Fallback: single-repo or non-git4idea context
        String basePath = project.getBasePath();
        if (basePath == null) return null;
        StringBuilder sb = new StringBuilder();
        boolean appended = appendDiffForChanges(sb, basePath, selectedChanges);
        String result = sb.toString();
        return result.isBlank()
            ? null
            : new DiffContext(result, appended ? resolveBranchName(basePath) : null, basePath);
    }

    /** Appends the scoped diff for {@code changes} in the repo rooted at {@code root}. */
    private static boolean appendDiffForChanges(@NotNull StringBuilder combined,
                                                @NotNull String root,
                                                @NotNull List<Change> changes) {
        String diff = diffForPaths(root, extractRelativePaths(root, changes),
            git4idea.config.GitVcsApplicationSettings.getInstance().isStagingAreaEnabled());
        if (diff.isBlank()) return false;
        append(combined, diff);
        return true;
    }

    private static final int PATHS_PER_CALL = 200;

    /**
     * What committing the checked files records: their change from HEAD to the file on disk, whether or not
     * it is staged. A staged-only diff would lose the unstaged part, every file that is not staged when
     * another one is, and shows an unmerged file as one line without content. With
     * {@code stagingArea} on, the IDE commits the index instead, so only the staged part counts.
     *
     * @param changes one entry per change: its path, or both paths of a rename or move
     */
    static @NotNull String diffForPaths(@NotNull String root, @NotNull List<List<String>> changes, boolean stagingArea) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < changes.size(); i += PATHS_PER_CALL) {
            List<String> paths = changes.subList(i, Math.min(changes.size(), i + PATHS_PER_CALL)).stream()
                .flatMap(List::stream).distinct().toList();
            String staged = null;
            if (stagingArea) staged = runGitInDir(root, diffArgs(List.of("--cached", "--"), paths));
            String diff = staged != null && !staged.isBlank() ? staged : runGitInDir(root, diffArgs(List.of("HEAD", "--"), paths));
            // No commit yet: everything is new and only the index can be compared.
            if (diff == null || diff.isBlank()) diff = runGitInDir(root, diffArgs(List.of("--cached", "--"), paths));
            if (diff != null && !diff.isBlank()) append(out, diff);
        }
        return out.toString();
    }

    /** {@code git diff} whose output reads the same whatever the user's git config says. */
    private static String[] diffArgs(@NotNull List<String> what, @NotNull List<String> paths) {
        List<String> args = new ArrayList<>(List.of("-c", "core.quotepath=off", "diff", "--no-color", "--no-ext-diff",
            "-M", "--src-prefix=a/", "--dst-prefix=b/", DIFF_CONTEXT));
        args.addAll(what);
        return buildArgs(args, paths);
    }

    private static void append(@NotNull StringBuilder combined, @NotNull String diff) {
        if (combined.length() > 0 && combined.charAt(combined.length() - 1) != '\n') combined.append('\n');
        combined.append(diff);
    }

    /**
     * Paths of {@code changes} that belong to the repo at {@code root}, relative to it. A rename gives both
     * its paths: with the new one alone git shows a file that appeared from nowhere.
     */
    private static @NotNull List<List<String>> extractRelativePaths(@NotNull String root,
                                                                    @NotNull List<Change> changes) {
        Path rootPath = Path.of(root);
        List<List<String>> out = new ArrayList<>();
        for (Change change : changes) {
            java.util.Set<String> paths = new java.util.LinkedHashSet<>();
            for (ContentRevision rev : new ContentRevision[]{change.getBeforeRevision(), change.getAfterRevision()}) {
                if (rev == null) continue;
                Path file = Path.of(rev.getFile().getPath());
                if (file.startsWith(rootPath)) paths.add(rootPath.relativize(file).toString().replace('\\', '/'));
            }
            if (!paths.isEmpty()) out.add(List.copyOf(paths));
        }
        return out;
    }

    /** Concatenates {@code prefix} and {@code suffix} into a single {@code String[]}. */
    private static String[] buildArgs(@NotNull List<String> prefix, @NotNull List<String> suffix) {
        List<String> all = new ArrayList<>(prefix);
        all.addAll(suffix);
        return all.toArray(new String[0]);
    }

    // ── System prompt ─────────────────────────────────────────────────────────

    @NotNull
    static String buildSystemPrompt(@NotNull Project project,
                                    @NotNull CommitMessageSettings.State s) {
        return buildSystemPrompt(project, s, resolveBranchName(project));
    }

    @NotNull
    static String buildSystemPrompt(@NotNull Project project,
                                    @NotNull CommitMessageSettings.State s,
                                    @Nullable String currentBranch) {
        return buildSystemPrompt(project, s, currentBranch, null);
    }

    @NotNull
    static String buildSystemPrompt(@NotNull Project project,
                                    @NotNull CommitMessageSettings.State s,
                                    @Nullable String currentBranch,
                                    @Nullable String repoRoot) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are a commit message writer. ")
          .append("Generate a single, ready-to-use git commit message for the provided diff. ")
          .append("Return ONLY the commit message text — no explanations, no markdown fences, no surrounding quotes. ")
          .append("Never add trailers or attribution such as Co-Authored-By, Signed-off-by or 'Generated with …'.\n\n");

        // ── Project rules (loaded first so they take highest priority) ──────────
        String mdRules = loadMarkdownRules(project, s.customRulesFilePath);
        boolean hasCustomRules = mdRules != null && !mdRules.isBlank();

        if (hasCustomRules) {
            String fileName = resolvedRuleFileName(project, s.customRulesFilePath);
            sb.append("=== Project commit rules (from ")
              .append(fileName != null ? fileName : "rules file")
              .append(") — these rules OVERRIDE all generic guidance below. "
                    + "Follow them EXACTLY, including any decision tree, branch gate, or file-type gate. ===\n")
              .append(mdRules.trim()).append("\n")
              .append("=== End of project commit rules ===\n\n");

            // Provide the concrete git FACTS the rules may reference (current branch,
            // repository default branch) so the model can execute the rules' own
            // decision tree without having to shell out to git — which it cannot do.
            //
            // IMPORTANT: nothing here is hardcoded to any specific project's branch
            // names or prefixes. We only surface neutral, factual context and let the
            // rules file drive every decision (branch gate, prefix selection, file-type
            // gates, etc.). This keeps the tool generic across any team/rule set, exactly
            // like the reference GitHub commit-message generator.
            String factsBlock = buildGitFactsBlock(project, s, currentBranch, repoRoot);
            if (!factsBlock.isBlank()) {
                sb.append(factsBlock).append("\n");
            }
        }

        if (hasCustomRules || !s.extraInstructions.isBlank()) {
            sb.append("Use this format wherever the project's rules or additional instructions do not say otherwise.\n");
        }
        sb.append(MESSAGE_FORMAT).append('\n');

        // ── Generic fallback instructions (ignored when rules file is present) ──
        if (s.useConventionalCommits && !hasCustomRules) {
            sb.append("REQUIRED: Follow the Conventional Commits spec: ")
              .append("<type>(<optional scope>): <subject>. ")
              .append("Allowed types: feat, fix, refactor, docs, test, chore, style, perf, ci, build, revert.\n");
        }
        if (s.maxSubjectLength > 0) {
            sb.append("Keep the subject line under ").append(s.maxSubjectLength).append(" characters.\n");
        }
        String prefix = expandedPrefix(s, currentBranch);
        if (!prefix.isBlank()) {
            sb.append("Prepend every commit subject with: ").append(prefix).append("\n");
        }
        if (!s.language.isBlank()) {
            sb.append("Write in ").append(s.language).append(".\n");
        }
        if (s.autoDetectScope && !hasCustomRules) {
            sb.append("Auto-detect the scope from the changed file paths (e.g. the module or package name).\n");
        }
        if (!s.extraInstructions.isBlank()) {
            sb.append("Additional instructions: ").append(s.extraInstructions).append("\n");
        }

        return sb.toString().trim();
    }

    /** The prefix template with {@code {branch}} filled in; "" when none applies. */
    static @NotNull String expandedPrefix(@NotNull CommitMessageSettings.State s, @Nullable String currentBranch) {
        if (s.prefixTemplate == null || s.prefixTemplate.isBlank()) return "";
        String prefix = s.prefixTemplate;
        if (prefix.contains("{branch}")) {
            String branch = (currentBranch != null && !currentBranch.isBlank()
                && !currentBranch.equals("HEAD")) ? currentBranch : "";
            prefix = prefix.replace("{branch}", branch);
        }
        return prefix.isBlank() ? "" : prefix;
    }

    // ── Branch resolution ─────────────────────────────────────────────────────

    /**
     * Returns the short name of the currently checked-out branch (e.g. {@code feature/PROJ-123}).
     * Returns {@code null} when the HEAD is detached, the project has no git repository,
     * or the branch name cannot be determined.
     */
    @Nullable
    private static String resolveBranchName(@NotNull String repoRoot) {
        // Use the exact command the rules file references so the resolved value
        // matches what a user running it manually would see. This reads the real
        // .git state for the repo that owns the diff instead of a cached/default project root.
        String name = runGitInDir(repoRoot, "branch", "--show-current");
        if (name == null || name.isBlank() || name.equals("HEAD")) {
            name = runGitInDir(repoRoot, "rev-parse", "--abbrev-ref", "HEAD");
        }
        return normalizeBranchForPrompt(name);
    }

    /**
     * Resolves the current branch for a git4idea {@link GitRepository} using IntelliJ's
     * own Git integration as the <b>authoritative primary source</b>.
     *
     * <p>git4idea's {@link GitRepository#getCurrentBranch()} is backed by the IDE's live
     * repository model (it watches {@code .git/HEAD}), so it reports exactly the branch the
     * user has checked out — the same value IntelliJ shows in its own status bar and the
     * value the reference GitHub Copilot generator sees. A raw {@code git} subprocess is
     * only used as a fallback for the rare case where the in-memory model has not been
     * populated yet (e.g. immediately after project open).</p>
     */
    @Nullable
    private static String resolveBranchName(@NotNull GitRepository repo) {
        // Primary: IntelliJ's Git integration (live, authoritative, repository-agnostic).
        var branch = repo.getCurrentBranch();
        String name = branch == null ? null : normalizeBranchForPrompt(branch.getName());
        if (name != null) return name;
        // The model may be momentarily stale (e.g. just after open) — force a refresh.
        repo.update();
        branch = repo.getCurrentBranch();
        name = branch == null ? null : normalizeBranchForPrompt(branch.getName());
        if (name != null) return name;
        // Fallback: git subprocess against the repo's real root (detached HEAD or
        // non-populated model). Uses the exact command the rules file references so the
        // resolved value matches what a user running it manually would see.
        return resolveBranchName(repo.getRoot().getPath());
    }

    /**
     * Resolves the current branch for {@code project}, preferring IntelliJ's Git
     * integration ({@link GitRepositoryManager}) over any subprocess or base-path guess.
     *
     * <p>The previous implementation queried {@code project.getBasePath()} with a raw
     * {@code git} subprocess <em>first</em>. In multi-root projects — or whenever the
     * project base path is not the actual repository root that owns the changes — that
     * returned the wrong (or a stale) branch, so the rules-file branch gate selected the
     * wrong prefix. Consulting {@link GitRepositoryManager} first fixes that regression
     * without hardcoding any branch name: the IDE's live model is the source of truth,
     * exactly as the reference Copilot generator behaves.</p>
     */
    static String resolveBranchName(@NotNull Project project) {
        // Primary: IntelliJ's Git integration for every repo root in the project.
        List<GitRepository> repos = GitRepositoryManager.getInstance(project).getRepositories();
        for (GitRepository repo : repos) {
            String branch = resolveBranchName(repo);
            if (branch != null) return branch;
        }
        // Fallback: subprocess against the project base path (non-git4idea contexts,
        // e.g. the test sandbox where the repository model is not registered).
        String basePath = project.getBasePath();
        if (basePath != null) {
            String branch = resolveBranchName(basePath);
            if (branch != null) return branch;
        }
        return null;
    }

    @Nullable
    private static String normalizeBranchForPrompt(@Nullable String branch) {
        if (branch == null) return null;
        String trimmed = branch.trim();
        return trimmed.isBlank() || trimmed.equals("HEAD") ? null : trimmed;
    }

    /**
     * Builds a neutral, factual git-context block that the rules file can reference when
     * executing its own decision tree (branch gate, file-type gates, etc.). The AI cannot
     * run git itself, so we surface the facts it would otherwise have to shell out for:
     * the current branch, the repository default branch, and whether the two match.
     *
     * <p><b>No project-specific branch names or prefixes are hardcoded.</b> This method
     * only reports observed git state and defers every decision to the rules file — so the
     * tool works identically for any team's rule set. It mirrors how the reference GitHub
     * commit-message generator behaves: rules-driven, context-fed, no baked-in policy.</p>
     *
     * <p>The default branch is resolved from (1) the optional Settings override
     * {@code s.defaultBranchName} — useful when {@code origin/HEAD} is unset locally or
     * points elsewhere — then (2) git auto-detection. When neither is available we simply
     * omit the default-branch fact and let the rules file's own Step 0 (e.g.
     * {@code git branch --show-current}) instruction stand, using the current branch we
     * provide.</p>
     */
    @NotNull
    static String buildGitFactsBlock(@NotNull Project project,
                                     @NotNull CommitMessageSettings.State s,
                                     @Nullable String currentBranch) {
        return buildGitFactsBlock(project, s, currentBranch, null);
    }

    @NotNull
    static String buildGitFactsBlock(@NotNull Project project,
                                     @NotNull CommitMessageSettings.State s,
                                     @Nullable String currentBranch,
                                     @Nullable String repoRoot) {
        boolean haveBranch = currentBranch != null && !currentBranch.isBlank()
            && !currentBranch.equals("HEAD");
        if (!haveBranch) return "";

        String defaultBranch = resolveConfiguredOrDetectedDefaultBranch(project, s, repoRoot);

        StringBuilder b = new StringBuilder();
        b.append("=== Git context (facts for evaluating the rules above — do NOT run git yourself) ===\n");
        b.append("- Current branch (`git branch --show-current`): ").append(currentBranch).append("\n");
        if (defaultBranch != null) {
            boolean isDefault = branchNamesMatch(currentBranch, defaultBranch);
            b.append("- Repository default branch: ").append(defaultBranch).append("\n");
            b.append("- Current branch is the default branch: ")
             .append(isDefault ? "YES" : "NO").append("\n");
        }
        b.append("Use these facts to execute the rules file's decision tree exactly as written "
               + "(branch gate first, then the remaining steps against the staged files listed "
               + "in the user message). Let the rules file decide the final prefix.\n");
        b.append("=== End of git context ===\n");
        return b.toString();
    }

    /**
     * Resolves the repository default branch from the optional Settings override first
     * (authoritative when set), then falls back to git auto-detection. Returns {@code null}
     * when neither is available.
     */
    @Nullable
    static String resolveConfiguredOrDetectedDefaultBranch(@NotNull Project project,
                                                           @NotNull CommitMessageSettings.State s) {
        return resolveConfiguredOrDetectedDefaultBranch(project, s, null);
    }

    @Nullable
    static String resolveConfiguredOrDetectedDefaultBranch(@NotNull Project project,
                                                           @NotNull CommitMessageSettings.State s,
                                                           @Nullable String repoRoot) {
        String configured = s.defaultBranchName == null ? "" : s.defaultBranchName.trim();
        if (!configured.isBlank()) return configured;
        return resolveDefaultBranchName(project, repoRoot);
    }

    /**
     * Compares two branch names. Matching is case-insensitive and tolerant of a
     * {@code refs/heads/} / {@code refs/remotes/} / {@code origin/} prefix on either side,
     * since the current branch and the configured/detected default may be expressed
     * differently.
     */
    static boolean branchNamesMatch(@Nullable String a, @Nullable String b) {
        String na = normalizeBranchName(a);
        String nb = normalizeBranchName(b);
        return na != null && na.equalsIgnoreCase(nb);
    }

    @Nullable
    private static String normalizeBranchName(@Nullable String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.isEmpty()) return null;
        if (n.startsWith("refs/heads/")) n = n.substring("refs/heads/".length());
        else if (n.startsWith("refs/remotes/")) n = n.substring("refs/remotes/".length());
        if (n.startsWith("origin/")) n = n.substring("origin/".length());
        return n.isBlank() ? null : n;
    }

    /**
     * Resolves the repository's default branch name (e.g. {@code main}, {@code master},
     * or a team-specific default) so the branch gate can be evaluated deterministically
     * in code instead of being guessed by the AI. Resolution order:
     * <ol>
     *   <li>{@code git symbolic-ref --short refs/remotes/origin/HEAD} → strip {@code origin/}</li>
     *   <li>{@code git rev-parse --abbrev-ref origin/HEAD} → strip {@code origin/}</li>
     * </ol>
     * Returns {@code null} when it cannot be determined (in which case the caller keeps
     * the classification {@code UNKNOWN} and lets the AI run Step 0 itself).
     */
    @Nullable
    static String resolveDefaultBranchName(@NotNull Project project) {
        return resolveDefaultBranchName(project, null);
    }

    @Nullable
    static String resolveDefaultBranchName(@NotNull Project project, @Nullable String repoRoot) {
        String basePath = repoRoot;
        if (basePath == null || basePath.isBlank()) {
            basePath = project.getBasePath();
        }
        if (basePath == null || basePath.isBlank()) {
            List<GitRepository> repos = GitRepositoryManager.getInstance(project).getRepositories();
            if (repos.isEmpty()) return null;
            basePath = repos.get(0).getRoot().getPath();
        }
        String head = runGitInDir(basePath, "symbolic-ref", "--short", "refs/remotes/origin/HEAD");
        String stripped = stripOriginPrefix(head);
        if (stripped != null) return stripped;

        head = runGitInDir(basePath, "rev-parse", "--abbrev-ref", "origin/HEAD");
        stripped = stripOriginPrefix(head);
        if (stripped != null) return stripped;

        return null;
    }

    @Nullable
    private static String stripOriginPrefix(@Nullable String ref) {
        if (ref == null) return null;
        String trimmed = ref.trim();
        if (trimmed.isEmpty() || trimmed.equals("origin/HEAD")) return null;
        if (trimmed.startsWith("origin/")) trimmed = trimmed.substring("origin/".length());
        return trimmed.isBlank() ? null : trimmed;
    }

    /**
     * Parses the file paths touched by the diff from {@code diff --git a/X b/X} header lines.
     * Used to surface a concise "Staged files:" list in the user prompt so the AI can
     * evaluate decision-tree steps without scanning the full diff body.
     */
    @NotNull
    static List<String> parseFileNamesFromDiff(@NotNull String diff) {
        List<String> files = new ArrayList<>();
        for (String line : diff.split("\n")) {
            if (line.startsWith("diff --git ")) {
                // "diff --git a/path/to/file.java b/path/to/file.java"
                // Use the b/ path (after-side); handles renames gracefully.
                int bIdx = line.lastIndexOf(" b/");
                if (bIdx != -1) {
                    String path = line.substring(bIdx + 3).trim();
                    if (!path.isEmpty()) files.add(path);
                }
            }
        }
        return files;
    }

    // ── Rules file ────────────────────────────────────────────────────────────

    @Nullable
    static String loadMarkdownRules(@NotNull Project project, @Nullable String configuredPath) {
        String basePath = project.getBasePath();
        if (basePath == null) return null;
        List<String> candidates = (configuredPath != null && !configuredPath.isBlank())
            ? List.of(configuredPath) : DEFAULT_RULE_FILE_CANDIDATES;
        for (String candidate : candidates) {
            Path file = Path.of(basePath).resolve(candidate);
            if (Files.isRegularFile(file)) {
                try { return stripFrontMatter(Files.readString(file, StandardCharsets.UTF_8)); }
                catch (Exception ignored) {}
            }
        }
        return null;
    }

    /**
     * Removes a leading YAML front-matter block (delimited by {@code ---} on its own
     * line at the very start of the file, e.g. {@code --- apply: always ---}) so it is
     * not fed to the AI as rule content. Only a front-matter block at the very top of
     * the file is stripped; {@code ---} horizontal rules elsewhere in the body are
     * left untouched.
     */
    @NotNull
    static String stripFrontMatter(@NotNull String content) {
        // Tolerate a leading BOM / blank lines before the opening delimiter.
        String working = content.startsWith("\uFEFF") ? content.substring(1) : content;
        String[] lines = working.split("\n", -1);
        int idx = 0;
        while (idx < lines.length && lines[idx].trim().isEmpty()) idx++;
        if (idx >= lines.length || !lines[idx].trim().equals("---")) {
            return content; // no front-matter block at the top
        }
        // Find the closing delimiter.
        for (int j = idx + 1; j < lines.length; j++) {
            if (lines[j].trim().equals("---")) {
                StringBuilder rest = new StringBuilder();
                for (int k = j + 1; k < lines.length; k++) {
                    rest.append(lines[k]);
                    if (k < lines.length - 1) rest.append('\n');
                }
                return rest.toString().stripLeading();
            }
        }
        // Unterminated front-matter — leave content unchanged to be safe.
        return content;
    }

    @Nullable
    static String resolvedRuleFileName(@NotNull Project project, @Nullable String configuredPath) {
        String basePath = project.getBasePath();
        if (basePath == null) return null;
        List<String> candidates = (configuredPath != null && !configuredPath.isBlank())
            ? List.of(configuredPath) : DEFAULT_RULE_FILE_CANDIDATES;
        for (String candidate : candidates) {
            if (Files.isRegularFile(Path.of(basePath).resolve(candidate))) return candidate;
        }
        return null;
    }

    // ── Git subprocess ────────────────────────────────────────────────────────

    /**
     * Runs {@code git <args>} in the given directory and returns stdout.
     * Returns {@code null} on error (non-zero exit, exception, or timeout).
     */
    private static final Duration GIT_TIMEOUT = Duration.ofSeconds(30);

    @Nullable
    static String runGitInDir(@NotNull String dir, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(Path.of(dir).toFile());
            pb.redirectErrorStream(false);
            CliPathResolver.injectAugmentedPath(pb);
            // Output is drained on separate threads, so the timeout holds even when git
            // writes more than the pipe buffer or hangs (e.g. on an index lock).
            ProcessExecution.Result result = ProcessExecution.run(pb, GIT_TIMEOUT);
            return result.isSuccess() ? result.stdout() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Legacy helper used by CommitMessageGeneratorService.generateForDiff(). */
    @Nullable
    static String runGit(@NotNull Project project, String... args) {
        String basePath = project.getBasePath();
        if (basePath == null) return null;
        return runGitInDir(basePath, args);
    }
}
