package com.github.prepushchecker.review;

import com.github.prepushchecker.ProcessExecution;
import com.intellij.openapi.diagnostic.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/** The few git commands the review needs. Stdout only; no prompts; short timeouts. */
final class ReviewGit {
    private static final Logger LOG = Logger.getInstance(ReviewGit.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final int BATCH = 200;

    private ReviewGit() {}

    /** The working tree root containing {@code file}, or {@code null}. */
    static @Nullable Path repoRoot(@NotNull Path file) {
        Path dir = Files.isDirectory(file) ? file : file.getParent();
        while (dir != null) {
            if (Files.exists(dir.resolve(".git"))) return dir;
            dir = dir.getParent();
        }
        return null;
    }

    /** Real path of {@code root} (symlinks resolved), so IDE and hook paths give the same key. */
    static @NotNull Path canonical(@NotNull Path root) {
        try {
            return root.toRealPath();
        } catch (Exception e) {
            return root.toAbsolutePath().normalize();
        }
    }

    static @NotNull String relative(@NotNull Path root, @NotNull Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /** Blob ids git would store for the working-tree files (filters applied, like {@code git add}). */
    static @NotNull Map<String, String> hashObjects(@NotNull Path root, @NotNull List<String> relPaths) {
        return hashObjects(root, relPaths, false);
    }

    /**
     * Like {@link #hashObjects(Path, List)}; with {@code write} the blobs are also stored in the
     * object database (as {@code git add} would), so a later {@link #diffBlobs} can read them.
     */
    static @NotNull Map<String, String> hashObjects(@NotNull Path root, @NotNull List<String> relPaths, boolean write) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> existing = new ArrayList<>();
        for (String p : relPaths) if (Files.isRegularFile(root.resolve(p))) existing.add(p);
        for (int i = 0; i < existing.size(); i += BATCH) {
            List<String> batch = existing.subList(i, Math.min(existing.size(), i + BATCH));
            List<String> cmd = new ArrayList<>(write ? List.of("hash-object", "-w", "--") : List.of("hash-object", "--"));
            cmd.addAll(batch);
            String stdout = git(root, cmd);
            if (stdout == null) continue;
            String[] lines = stdout.strip().split("\n");
            if (lines.length != batch.size()) continue;
            for (int j = 0; j < lines.length; j++) out.put(batch.get(j), lines[j].trim());
        }
        return out;
    }

    /** Blob ids of {@code relPaths} in commit {@code rev}; files missing there are absent. */
    static @NotNull Map<String, String> blobsAt(@NotNull Path root, @NotNull String rev, @NotNull List<String> relPaths) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < relPaths.size(); i += BATCH) {
            List<String> batch = relPaths.subList(i, Math.min(relPaths.size(), i + BATCH));
            List<String> cmd = new ArrayList<>(List.of("ls-tree", "-r", "-z", rev, "--"));
            cmd.addAll(batch);
            String stdout = git(root, cmd);
            if (stdout == null) continue;
            for (String entry : stdout.split("\0")) {
                int tab = entry.indexOf('\t');
                if (tab < 0) continue;
                String[] meta = entry.substring(0, tab).split(" ");
                if (meta.length == 3 && meta[1].equals("blob")) out.put(entry.substring(tab + 1), meta[2]);
            }
        }
        return out;
    }

    /** The subset of {@code relPaths} that git tracks. */
    static @NotNull java.util.Set<String> tracked(@NotNull Path root, @NotNull List<String> relPaths) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (int i = 0; i < relPaths.size(); i += BATCH) {
            List<String> batch = relPaths.subList(i, Math.min(relPaths.size(), i + BATCH));
            List<String> cmd = new ArrayList<>(List.of("ls-files", "-z", "--"));
            cmd.addAll(batch);
            String stdout = git(root, cmd);
            if (stdout == null) continue;
            for (String p : stdout.split("\0")) if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    static boolean isTracked(@NotNull Path root, @NotNull String relPath) {
        return git(root, List.of("ls-files", "--error-unmatch", "--", relPath)) != null;
    }

    /** {@code rev} resolved to a commit id, or {@code null} when git does not have that commit. */
    static @Nullable String resolveCommit(@NotNull Path root, @NotNull String rev) {
        String out = git(root, List.of("rev-parse", "--verify", "-q", rev + "^{commit}"));
        return out == null || out.isBlank() ? null : out.trim();
    }

    static final int REMOTE_HISTORY_COMMITS = 50;

    /**
     * Blob ids {@code relPath} has had in remote-tracking history: before and after each of the
     * last {@link #REMOTE_HISTORY_COMMITS} remote commits that touched it. Content with one of
     * these ids is already on the remote (a revert, or a merge of the remote's own changes).
     */
    static @NotNull java.util.Set<String> remoteBlobs(@NotNull Path root, @NotNull String relPath) {
        java.util.Set<String> out = new java.util.HashSet<>();
        String stdout = git(root, List.of("log", "--remotes", "-n", String.valueOf(REMOTE_HISTORY_COMMITS),
            "--format=", "--raw", "--no-abbrev", "--no-renames", "--", relPath));
        if (stdout == null) return out;
        for (String line : stdout.split("\n")) {
            if (!line.startsWith(":")) continue;
            int tab = line.indexOf('\t');
            String[] meta = (tab < 0 ? line : line.substring(0, tab)).split(" ");
            if (meta.length < 4) continue;
            for (String id : new String[]{meta[2], meta[3]}) {
                if (!id.isEmpty() && !id.chars().allMatch(c -> c == '0')) out.add(id);
            }
        }
        return out;
    }

    /**
     * The files of {@code blobs} (path to blob id) whose content {@link #remoteBlobs} knows, i.e. that
     * is already on the remote. One {@code git log} over all paths finds the candidates: it does not
     * prune merges, so it lists every commit the per-file log can list. Only files it matches are then
     * confirmed one by one, so the answer is the same as asking for each file.
     */
    static @NotNull Set<String> onRemote(@NotNull Path root, @NotNull Map<String, String> blobs) {
        Set<String> candidates = new LinkedHashSet<>();
        for (List<String> batch : batches(new ArrayList<>(blobs.keySet()))) {
            if (batch.size() == 1) {
                candidates.addAll(batch);
                continue;
            }
            List<String> cmd = new ArrayList<>(List.of("log", "--remotes", "--full-history", "--format=", "--raw",
                "--no-abbrev", "--no-renames", "-z", "--"));
            cmd.addAll(batch);
            String stdout = git(root, cmd);
            if (stdout == null) {
                candidates.addAll(batch); // too large or failed: ask per file
                continue;
            }
            // -z: ":modes ids status" NUL path NUL …
            String[] parts = stdout.split("\0");
            for (int i = 0; i + 1 < parts.length; i++) {
                String meta = parts[i].strip();
                if (!meta.startsWith(":")) continue;
                String[] m = meta.split(" ");
                String path = parts[++i];
                String blob = blobs.get(path);
                if (m.length >= 4 && blob != null && (blob.equals(m[2]) || blob.equals(m[3]))) candidates.add(path);
            }
        }
        Map<String, Boolean> confirmed = parallel(candidates, p -> remoteBlobs(root, p).contains(blobs.get(p)));
        Set<String> out = new LinkedHashSet<>();
        confirmed.forEach((p, known) -> {
            if (known) out.add(p);
        });
        return out;
    }

    static @Nullable String headSha(@NotNull Path root) {
        String out = git(root, List.of("rev-parse", "--verify", "-q", "HEAD"));
        return out == null || out.isBlank() ? null : out.trim();
    }

    /**
     * Working tree vs HEAD for one tracked file: empty when unchanged, {@code null} when git
     * failed. A failure must not be read as "no changes", or the file silently skips review.
     */
    static @Nullable String diffAgainstHead(@NotNull Path root, @NotNull String relPath) {
        return git(root, withFunctionContext(diffCommand(List.of("-U5", "-W", "HEAD"), List.of(relPath))));
    }

    /** {@link #diffAgainstHead} for many files with one git call per {@link #BATCH}. */
    static @NotNull Map<String, String> diffsAgainstHead(@NotNull Path root, @NotNull List<String> relPaths) {
        return diffsAgainst(root, "HEAD", relPaths);
    }

    /** {@link #diffRange} for many files with one git call per {@link #BATCH}; "" when unchanged or git failed. */
    static @NotNull Map<String, String> diffRanges(@NotNull Path root, @NotNull String base, @NotNull String head,
                                                   @NotNull List<String> relPaths) {
        return diffAll(root, List.of("-U5", "-W", base, head), relPaths, p -> diffRange(root, base, head, p));
    }

    /**
     * {@code git diff} that reads the same whatever the user's git config says. Without renames: a
     * single-file diff never pairs two paths, so a batch must not either.
     */
    private static @NotNull List<String> diffCommand(@NotNull List<String> args, @NotNull List<String> paths) {
        List<String> cmd = new ArrayList<>(List.of("diff", "--no-color", "--no-ext-diff", "--no-renames",
            "--src-prefix=a/", "--dst-prefix=b/"));
        cmd.addAll(args);
        cmd.add("--");
        cmd.addAll(paths);
        return cmd;
    }

    /**
     * Runs one {@code git diff} per batch of files and splits the output per file, trimmed as a
     * single-file call returns it. Files whose name git would quote, and batches git could not
     * answer in full, go through {@code single}, one call each.
     */
    private static @NotNull Map<String, String> diffAll(@NotNull Path root, @NotNull List<String> args,
                                                        @NotNull List<String> relPaths,
                                                        @NotNull Function<String, String> single) {
        Map<String, String> out = new HashMap<>();
        List<String> alone = new ArrayList<>();
        List<String> plain = new ArrayList<>();
        for (String p : relPaths) (isPlainName(p) ? plain : alone).add(p);
        for (List<String> batch : batches(plain)) {
            String stdout = batch.size() == 1 ? null
                : git(root, withFunctionContext(diffCommand(args, batch)), true);
            Map<String, String> sections = stdout == null ? null : splitByFile(stdout);
            if (sections == null) {
                alone.addAll(batch);
                continue;
            }
            for (String p : batch) out.put(p, sections.getOrDefault(p, "").trim());
        }
        out.putAll(parallel(alone, single));
        return out;
    }

    /**
     * Sections of a multi-file diff without renames, by path; {@code null} when a header cannot be read.
     * Every content line starts with a space, {@code +}, {@code -} or {@code \}, so a header is never
     * mistaken for code.
     */
    static @Nullable Map<String, String> splitByFile(@NotNull String diff) {
        Map<String, StringBuilder> out = new HashMap<>();
        StringBuilder current = null;
        for (String line : diff.split("\n", -1)) {
            String path = null;
            if (line.startsWith("* Unmerged path ")) {
                path = line.substring("* Unmerged path ".length());
            } else if (line.startsWith("diff --git ")) {
                // "a/P b/P" with the same P on both sides: split by length, P may contain " b/".
                String names = line.substring("diff --git ".length());
                int half = (names.length() - 1) / 2;
                if (names.length() < 7 || !names.startsWith("a/") || !names.substring(half + 1).startsWith("b/")
                    || !names.substring(2, half).equals(names.substring(half + 3))) return null;
                path = names.substring(2, half);
            }
            if (path != null) current = out.computeIfAbsent(path, k -> new StringBuilder());
            if (current != null) current.append(line).append('\n');
        }
        Map<String, String> text = new HashMap<>();
        out.forEach((p, sb) -> text.put(p, sb.toString()));
        return text;
    }

    /** {@code false} for names git quotes in diff headers even with {@code core.quotepath=off}. */
    private static boolean isPlainName(@NotNull String path) {
        return path.chars().noneMatch(c -> c < 0x20 || c == 0x7f || c == '"' || c == '\\');
    }

    private static @NotNull List<List<String>> batches(@NotNull List<String> items) {
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i += BATCH) out.add(items.subList(i, Math.min(items.size(), i + BATCH)));
        return out;
    }

    /** Git processes at once for work git can only do one file at a time (blame, log). */
    private static final int PARALLEL = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));

    /** {@code fn} for every item, {@link #PARALLEL} at a time; items it returns {@code null} for are absent. */
    static <T> @NotNull Map<String, T> parallel(@NotNull Collection<String> items, @NotNull Function<String, T> fn) {
        Map<String, T> out = new LinkedHashMap<>();
        if (items.size() < 2) {
            for (String i : items) {
                T value = fn.apply(i);
                if (value != null) out.put(i, value);
            }
            return out;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(PARALLEL, items.size()), r -> {
            Thread t = new Thread(r, "PrePushChecker-ReviewGit");
            t.setDaemon(true);
            return t;
        });
        try {
            Map<String, Future<T>> running = new LinkedHashMap<>();
            for (String i : items) running.put(i, pool.submit(() -> fn.apply(i)));
            for (Map.Entry<String, Future<T>> e : running.entrySet()) {
                T value = e.getValue().get();
                if (value != null) out.put(e.getKey(), value);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOG.warn("git worker failed", e);
        } finally {
            pool.shutdownNow();
        }
        return out;
    }

    /**
     * Files with local changes (staged, unstaged or untracked, not deleted and not ignored), as
     * git sees them on disk now. Unlike the IDE's change list this is never behind a save.
     */
    static @NotNull List<String> changedFiles(@NotNull Path root) {
        // Not "git status --porcelain": its fixed-column format does not survive the trimmed stdout.
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        String tracked = headSha(root) == null
            ? git(root, List.of("ls-files", "-z", "--cached"))
            : git(root, List.of("diff", "--name-only", "-z", "--no-renames", "--diff-filter=d", "HEAD", "--"));
        String untracked = git(root, List.of("ls-files", "-z", "--others", "--exclude-standard"));
        for (String stdout : new String[]{tracked, untracked}) {
            if (stdout == null) continue;
            for (String p : stdout.split("\0")) {
                if (!p.isBlank()) out.add(p);
            }
        }
        return new ArrayList<>(out);
    }

    /** {@code base..head} for one file. */
    static @NotNull String diffRange(@NotNull Path root, @NotNull String base, @NotNull String head,
                                     @NotNull String relPath) {
        String out = git(root, withFunctionContext(diffCommand(List.of("-U5", "-W", base, head), List.of(relPath))));
        return out == null ? "" : out;
    }

    /**
     * Unified diff between two blobs, or {@code null} when either is not in the object database.
     * With {@code ignoreWhitespace} whitespace-only changes are left out.
     */
    static @Nullable String diffBlobs(@NotNull Path root, @NotNull String from, @NotNull String to,
                                      boolean ignoreWhitespace) {
        List<String> cmd = new ArrayList<>(List.of("diff", "--no-color", "--no-ext-diff", "-U5"));
        if (ignoreWhitespace) cmd.add("-w");
        cmd.add(from);
        cmd.add(to);
        return git(root, cmd);
    }

    /** Content of a blob, or {@code null} when it is not in the object database. */
    static @Nullable String catBlob(@NotNull Path root, @NotNull String blob) {
        return git(root, List.of("cat-file", "blob", blob));
    }

    /**
     * Exact content of many blobs with one {@code git cat-file --batch} per {@link #BATCH}; ids that are
     * not in the object database are absent.
     */
    static @NotNull Map<String, String> catBlobs(@NotNull Path root, @NotNull Collection<String> ids) {
        Map<String, String> out = new HashMap<>();
        for (List<String> batch : batches(new ArrayList<>(new LinkedHashSet<>(ids)))) {
            String stdout;
            try {
                // Sizes are in bytes: read one char per byte, decode each blob on its own.
                ProcessExecution.Result r = ProcessExecution.runWithCompleteOutput(
                    builder(root, List.of("cat-file", "--batch")), TIMEOUT, String.join("\n", batch) + "\n",
                    StandardCharsets.ISO_8859_1);
                stdout = r.isSuccess() ? r.stdout() : null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return out;
            } catch (Exception e) {
                LOG.debug("git cat-file --batch failed in " + root, e);
                stdout = null;
            }
            if (stdout == null) {
                out.putAll(parallel(batch, id -> catBlob(root, id)));
                continue;
            }
            int at = 0;
            while (at < stdout.length()) {
                int nl = stdout.indexOf('\n', at);
                if (nl < 0) break;
                String[] header = stdout.substring(at, nl).split(" "); // "<id> blob <size>" or "<id> missing"
                at = nl + 1;
                if (header.length != 3) continue;
                int end = at + Integer.parseInt(header[2]);
                if (end > stdout.length()) break;
                if (header[1].equals("blob")) {
                    out.put(header[0], new String(stdout.substring(at, end).getBytes(StandardCharsets.ISO_8859_1),
                        StandardCharsets.UTF_8));
                }
                at = end + 1;
            }
        }
        return out;
    }

    static final int MAX_MERGES = 20;

    /**
     * Parents of the not-yet-pushed merge commits in {@code head}'s history that are already on a
     * remote: the code a {@code git merge main} brought in. Diffing a file against such a parent
     * shows only what the developer's own side changed. Empty when there are no such merges.
     */
    static @NotNull List<String> mergedRemoteParents(@NotNull Path root, @NotNull String head) {
        String merges = git(root, List.of("rev-list", "--merges", "--parents", "-n", String.valueOf(MAX_MERGES),
            head, "--not", "--remotes"));
        if (merges == null || merges.isBlank()) return List.of();
        String local = git(root, List.of("rev-list", head, "--not", "--remotes"));
        java.util.Set<String> unpushed = new java.util.HashSet<>();
        if (local != null) for (String l : local.split("\n")) if (!l.isBlank()) unpushed.add(l.trim());
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String line : merges.split("\n")) {
            String[] ids = line.trim().split("\\s+");
            // ids[0] is the merge itself; a parent not in the unpushed set is already on a remote.
            for (int i = 1; i < ids.length; i++) if (!ids[i].isEmpty() && !unpushed.contains(ids[i])) out.add(ids[i]);
        }
        return new ArrayList<>(out);
    }

    /** The commits being merged in by a merge that is not committed yet; empty when there is none. */
    static @NotNull List<String> unfinishedMergeParents(@NotNull Path root) {
        String path = git(root, List.of("rev-parse", "--git-path", "MERGE_HEAD"));
        if (path == null || path.isBlank()) return List.of();
        Path file = root.resolve(path.strip());
        if (!Files.isRegularFile(file)) return List.of();
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8).stream().map(String::strip)
                .filter(l -> !l.isEmpty()).toList();
        } catch (Exception e) {
            LOG.warn("cannot read " + file, e);
            return List.of();
        }
    }

    /** Working tree vs {@code rev} for many files: "" when unchanged, absent when git failed for that file. */
    static @NotNull Map<String, String> diffsAgainst(@NotNull Path root, @NotNull String rev,
                                                     @NotNull List<String> relPaths) {
        List<String> args = List.of("-U5", "-W", rev);
        return diffAll(root, args, relPaths, p -> git(root, withFunctionContext(diffCommand(args, List.of(p)))));
    }

    /** {@code true} when the unpushed history of {@code head} contains a merge commit. */
    static boolean hasUnpushedMerge(@NotNull Path root, @NotNull String head) {
        String out = git(root, List.of("rev-list", "--merges", "-n", "1", head, "--not", "--remotes"));
        return out != null && !out.isBlank();
    }

    /**
     * Files the developer changed themselves in the unpushed history of {@code head}: files touched
     * by non-merge commits on the first-parent chain, plus files a merge changed relative to
     * <em>all</em> its parents (conflict resolutions). Code a {@code git merge} brought in from a
     * second parent is not included, whether or not that parent is known to a remote. {@code null}
     * when git failed (the caller must not narrow anything then).
     */
    static @Nullable java.util.Set<String> ownChangedFiles(@NotNull Path root, @NotNull String head) {
        // Two calls whatever the history length: a cap here would let merged-in code through.
        // log shows the root commit's files (log.showRoot), so a first push keeps them.
        String plain = git(root, List.of("log", "--first-parent", "--no-merges", "--format=", "--name-only", "-z",
            "--no-renames", "--diff-filter=ACMR", head, "--not", "--remotes"));
        if (plain == null) return null;
        // --cc lists only files a merge changed relative to all its parents: conflict resolutions.
        String merges = git(root, List.of("log", "--first-parent", "--merges", "--format=", "--cc", "--name-only",
            "-z", head, "--not", "--remotes"));
        if (merges == null) return null;
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String stdout : new String[]{plain, merges}) {
            for (String p : stdout.split("\0")) {
                String name = p.strip();
                if (!name.isEmpty()) out.add(name);
            }
        }
        return out;
    }

    /**
     * The developer's own commits in {@code head}: the first-parent chain not on any remote, merges
     * included (their own lines are conflict resolutions). Commits a merge brought in from a second
     * parent are not included, pushed or not. {@code null} when git failed.
     */
    static @Nullable java.util.Set<String> ownCommits(@NotNull Path root, @NotNull String head) {
        String out = git(root, List.of("rev-list", "--first-parent", head, "--not", "--remotes"));
        if (out == null) return null;
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (String l : out.split("\n")) if (!l.isBlank()) ids.add(l.trim());
        return ids;
    }

    private static final java.util.regex.Pattern BLAME_HEADER =
        java.util.regex.Pattern.compile("^([0-9a-f]{40}) \\d+ (\\d+)(?: \\d+)?$");

    /**
     * Line numbers of {@code relPath} at {@code rev} last written by one of {@code own}. Blame stops
     * at remote history, so lines older than the push belong to a boundary commit and are not own.
     * {@code null} when git failed.
     */
    static @Nullable java.util.Set<Integer> ownLines(@NotNull Path root, @NotNull String rev, @NotNull String relPath,
                                                      @NotNull java.util.Set<String> own) {
        return blamedLines(root, List.of("blame", "--porcelain", rev, "--not", "--remotes", "--", relPath), own);
    }

    /** The commit id blame gives lines that are not committed yet. */
    private static final String NOT_COMMITTED = "0".repeat(40);

    /**
     * {@link #ownLines} for the file on disk: also the lines not committed yet. During a merge blame
     * counts the commits being merged in as parents, so their lines are not own.
     */
    static @Nullable java.util.Set<Integer> ownWorkingLines(@NotNull Path root, @NotNull String relPath,
                                                             @NotNull java.util.Set<String> own) {
        java.util.Set<String> ids = new java.util.HashSet<>(own);
        ids.add(NOT_COMMITTED);
        return blamedLines(root, List.of("blame", "--porcelain", "--not", "--remotes", "--", relPath), ids);
    }

    private static @Nullable java.util.Set<Integer> blamedLines(@NotNull Path root, @NotNull List<String> blame,
                                                                @NotNull java.util.Set<String> own) {
        String out = git(root, blame);
        if (out == null) return null;
        java.util.Set<Integer> lines = new java.util.HashSet<>();
        for (String l : out.split("\n")) {
            if (l.startsWith("\t")) continue;
            java.util.regex.Matcher m = BLAME_HEADER.matcher(l);
            if (m.matches() && own.contains(m.group(1))) lines.add(Integer.parseInt(m.group(2)));
        }
        return lines;
    }

    /** {@code true} when {@code base..head} changes only whitespace in {@code relPath}. */
    static boolean whitespaceOnly(@NotNull Path root, @NotNull String base, @NotNull String head,
                                  @NotNull String relPath) {
        String all = git(root, List.of("diff", "--no-ext-diff", "--numstat", base, head, "--", relPath));
        if (all == null || all.isBlank()) return false; // no change at all, or git failed: not this case
        String real = git(root, List.of("diff", "--no-ext-diff", "-w", "--ignore-blank-lines", "--no-color", "-U0",
            base, head, "--", relPath));
        return real != null && !real.lines().anyMatch(l -> l.startsWith("@@"));
    }

    /** The files of {@code relPaths} for which {@link #whitespaceOnly} holds, with two git calls per {@link #BATCH}. */
    static @NotNull Set<String> whitespaceOnly(@NotNull Path root, @NotNull String base, @NotNull String head,
                                               @NotNull List<String> relPaths) {
        Set<String> out = new HashSet<>();
        Map<String, String> real = diffAll(root, List.of("-w", "--ignore-blank-lines", "-U0", base, head), relPaths,
            p -> whitespaceOnly(root, base, head, p) ? "" : "@@");
        List<String> noRealChange = new ArrayList<>();
        real.forEach((p, diff) -> {
            if (diff.lines().noneMatch(l -> l.startsWith("@@"))) noRealChange.add(p);
        });
        // Blobs differ: something changed, and it was only whitespace. Equal: no change at all.
        Map<String, String> before = blobsAt(root, base, noRealChange);
        Map<String, String> after = blobsAt(root, head, noRealChange);
        for (String p : noRealChange) {
            if (!java.util.Objects.equals(before.get(p), after.get(p))) out.add(p);
        }
        return out;
    }

    /** Unpushed and uncommitted files of {@code root}: what can still need a review. */
    static @Nullable java.util.Set<String> pendingFiles(@NotNull Path root) {
        String status = git(root, List.of("status", "--porcelain=v1", "-z", "--no-renames", "--untracked-files=all"));
        if (status == null) return null;
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String entry : status.split("\0")) {
            if (entry.length() > 3) out.add(entry.substring(3));
        }
        String head = git(root, List.of("rev-parse", "--revs-only", "HEAD"));
        if (head == null) return null;
        if (head.isBlank()) return out; // Valid repository before its first commit.
        String first = git(root, List.of("rev-list", "--reverse", head.trim(), "--not", "--remotes"));
        if (first == null) return null;
        String oldest = first.lines().filter(l -> !l.isBlank()).findFirst().orElse(null);
        if (oldest == null) return out; // everything committed is on a remote
        String base = resolveCommit(root, oldest.trim() + "^");
        String names = base == null
            ? git(root, List.of("ls-tree", "-r", "-z", "--name-only", "HEAD"))
            : git(root, List.of("diff", "--name-only", "-z", "--no-renames", base, "HEAD", "--"));
        if (names == null) return null;
        for (String p : names.split("\0")) if (!p.isBlank()) out.add(p);
        return out;
    }

    /** Merge base of HEAD and its upstream, or {@code null} when there is no upstream. */
    static @Nullable String upstreamBase(@NotNull Path root) {
        String out = git(root, List.of("merge-base", "HEAD", "@{upstream}"));
        return out == null || out.isBlank() ? null : out.trim();
    }

    /**
     * {@code -W} shows the whole changed method, so a description list far below the added
     * lines is still in the diff. Git's built-in Java/Kotlin function patterns are enabled with
     * an attributes file; the repository's own {@code .gitattributes} still applies on top.
     */
    private static List<String> withFunctionContext(List<String> diffArgs) {
        Path attributes = functionAttributesFile();
        if (attributes == null) return diffArgs;
        List<String> out = new ArrayList<>(List.of("-c", "core.attributesFile=" + attributes));
        out.addAll(diffArgs);
        return out;
    }

    private static volatile Path functionAttributes;

    private static @Nullable Path functionAttributesFile() {
        Path p = functionAttributes;
        if (p != null && Files.isRegularFile(p)) return p;
        try {
            p = Files.createTempFile("prepushchecker-review", ".gitattributes");
            Files.writeString(p, "*.java diff=java\n*.kt diff=kotlin\n*.kts diff=kotlin\n*.groovy diff=java\n*.scala diff=java\n");
            p.toFile().deleteOnExit();
            functionAttributes = p;
            return p;
        } catch (Exception e) {
            LOG.debug("cannot write review attributes file", e);
            return null;
        }
    }

    private static @Nullable String git(@NotNull Path root, @NotNull List<String> args) {
        return git(root, args, args.contains("-z") || args.contains("rev-list") || args.contains("blame"));
    }

    private static @NotNull ProcessBuilder builder(@NotNull Path root, @NotNull List<String> args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-c");
        cmd.add("core.quotepath=off");
        cmd.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile());
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().put("GIT_ASKPASS", "");
        pb.environment().put("SSH_ASKPASS", "");
        return pb;
    }

    /** {@code complete}: exact stdout, and {@code null} instead of cut-off output when it is too large. */
    private static @Nullable String git(@NotNull Path root, @NotNull List<String> args, boolean complete) {
        try {
            ProcessBuilder pb = builder(root, args);
            ProcessExecution.Result r = complete
                ? ProcessExecution.runWithCompleteOutput(pb, TIMEOUT) : ProcessExecution.run(pb, TIMEOUT);
            return r.isSuccess() ? r.stdout() : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            LOG.debug("git " + args + " failed in " + root, e);
            return null;
        }
    }
}
