package com.github.prepushchecker;

import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class GitHookInstallerTest extends BasePlatformTestCase {
    public void testDetectBuildToolPrefersGradleWrapper() throws IOException {
        File tempDir = createTempDir("prepushchecker-gradle");
        assertTrue(new File(tempDir, "gradlew").createNewFile());
        assertTrue(new File(tempDir, "pom.xml").createNewFile());

        assertEquals(GitHookInstaller.BuildTool.GRADLE_WRAPPER, GitHookInstaller.detectBuildTool(tempDir.getAbsolutePath()));
    }

    public void testManagedHookUsesFastSkipAndOverrideCommand() {
        String script = GitHookInstaller.buildManagedHookScript();

        assertTrue(script.contains("PRE_PUSH_CHECKER_COMMAND"));
        assertTrue(script.contains("No source or build changes detected. Skipping compilation check."));
        assertTrue(script.contains("run_build_tool_command"));
        assertTrue(script.contains("./gradlew --console=plain --quiet --parallel --build-cache --configure-on-demand $_off_g $_gradle_tasks"));
        assertTrue(script.contains("mvn -q $_off_m -T1C -Dmaven.javadoc.skip=true \"$_maven_goal\""));
        assertTrue(script.contains("mvn -q -Dmaven.javadoc.skip=true clean \"$_maven_goal\""));
        assertFalse(script.contains("maven.compiler.useIncrementalCompilation=false"));
        assertTrue(script.contains("setup_maven_java_home"));
        assertTrue(script.contains("preferredJavaHome="));
        assertTrue(script.contains("try_ide_compile_with_retry"));
        assertTrue(script.contains("IntelliJ appears to be running; waiting briefly for IDE compiler service"));
        assertTrue(script.contains("IntelliJ incremental compile unavailable"));
        assertFalse(script.contains("retrying IntelliJ incremental compile once before aborting"));
        assertTrue(script.contains("FALLBACK_LOCK_DIR"));
        assertTrue(script.contains("FALLBACK_WAIT_SECONDS=300"));
        assertTrue(script.contains("publish_run_result"));
        assertTrue(script.contains("Reusing result from the same in-flight fallback validation"));
        assertFalse(script.contains("FALLBACK_SUCCESS_TTL_SECONDS"));
        assertFalse(script.contains("publish_success_result"));
        assertTrue(script.contains("CHECK 2"));
        assertTrue(script.contains("Offline build could not resolve dependencies; retrying once online."));
        assertTrue(script.contains("Pre-Push Checker plugin is disabled in IntelliJ"));
        // Disabled check reads only the installing IDE profile recorded in the marker (line 2).
        assertTrue(script.contains("sed -n '2p' \"$GLOBAL_MARKER\""));
        // 'Skip the check when IntelliJ is closed' must be decided before the mandatory review block.
        assertTrue(script.indexOf("Compilation check and AI review skipped")
            < script.indexOf("AI review is mandatory for this repository"));
        assertTrue(script.contains("ROOT=%s"));
        assertTrue(script.contains("HEAD=%s"));
        assertTrue(script.contains("UPDATES=%s"));
        assertTrue(script.contains("IDE_BOOTSTRAP_RETRIES=1"));
        assertTrue(script.contains("IntelliJ validation timed out"));
        assertTrue(script.contains("extract_error_records"));
        assertTrue(script.contains("looks_like_stale_or_parallel_failure"));
        assertTrue(script.contains("bad class file:"));
        assertTrue(script.contains("NoSuchFileException:"));
        assertTrue(script.contains("package[[:space:]]+[^[:space:]]+[[:space:]]+does not exist"));
        assertTrue(script.contains("cannot access[[:space:]]"));
        assertTrue(script.contains("mvnd -q $_off_m -T1C -Dmaven.javadoc.skip=true"));
        assertTrue(script.contains("mvnd -q -T1 -Dmaven.javadoc.skip=true clean"));
        assertFalse(script.contains("if [ $rc -ne 0 ] && suppression_hard_gate_allows"));
        assertTrue(script.contains("git -C \"$REPO_ROOT\" worktree add --detach"));
        assertTrue(script.contains("git -C \"$REPO_ROOT\" worktree remove --force"));
        assertTrue(script.contains("Running build-tool fallback in isolated HEAD worktree."));
        assertFalse(script.contains("git stash push"));
        assertFalse(script.contains("STASH_RESTORE_FAILED"));
        assertFalse(script.contains("git checkout -- ."));
        assertFalse(script.contains("git clean -fd"));
    }

    public void testManagedHookScriptHasValidShellSyntax() throws Exception {
        Path script = Files.createTempFile("prepushchecker-managed-hook-", ".sh");
        script.toFile().deleteOnExit();
        Files.writeString(script, GitHookInstaller.buildManagedHookScript(), StandardCharsets.UTF_8);

        Process process = new ProcessBuilder("sh", "-n", script.toString())
            .redirectErrorStream(true)
            .start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 0, process.exitValue());
    }

    public void testManagedHookSelfCleanupPreservesForeignSharedHookLogic() throws Exception {
        File repo = createTempDir("prepushchecker-self-cleanup-shared");
        runGit(repo, "init");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        Path mainHook = hooksDir.resolve("pre-push");
        Files.writeString(mainHook,
            "#!/usr/bin/env sh\n"
                + "echo foreign-before\n"
                + GitHookInstaller.HOOK_BLOCK_BEGIN + "\n"
                + "echo modified-owned-content\n"
                + "\"$(dirname \"$0\")/" + GitHookInstaller.MANAGED_HOOK_NAME + "\" \"$@\" || exit $?\n"
                + GitHookInstaller.HOOK_BLOCK_END + "\n"
                + "echo foreign-after\nexit 37\n",
            StandardCharsets.UTF_8);
        assertTrue(mainHook.toFile().setExecutable(true));

        Path managedHook = hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        Files.writeString(managedHook, GitHookInstaller.buildManagedHookScript(), StandardCharsets.UTF_8);
        assertTrue(managedHook.toFile().setExecutable(true, false));

        Path fakeHome = repoPath.resolve("fake-home");
        Path fakeBin = repoPath.resolve("fake-bin");
        Files.createDirectories(fakeHome);
        Files.createDirectories(fakeBin);
        Path fakePgrep = fakeBin.resolve("pgrep");
        Files.writeString(fakePgrep, "#!/usr/bin/env sh\nexit 1\n", StandardCharsets.UTF_8);
        assertTrue(fakePgrep.toFile().setExecutable(true, false));

        ProcessBuilder processBuilder = new ProcessBuilder(mainHook.toString())
            .directory(repo)
            .redirectErrorStream(true);
        processBuilder.environment().put("HOME", fakeHome.toString());
        processBuilder.environment().put("PATH",
            fakeBin + File.pathSeparator + System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        Process process = processBuilder.start();
        process.getOutputStream().close();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 37, process.exitValue());
        assertTrue(output.contains("foreign-after"));

        assertFalse(Files.exists(managedHook));
        assertTrue(Files.exists(mainHook));
        String cleaned = Files.readString(mainHook, StandardCharsets.UTF_8);
        assertTrue(cleaned.contains("echo foreign-before"));
        assertTrue(cleaned.contains("echo foreign-after"));
        assertFalse(cleaned.contains("modified-owned-content"));
        assertFalse(cleaned.contains(GitHookInstaller.HOOK_MARKER));
    }

    public void testManagedHookContainsBypassTokenCheck() {
        String script = GitHookInstaller.buildManagedHookScript();

        assertTrue("Hook should check for bypass-token file",
            script.contains("bypass-token"));
        assertTrue("Hook should skip compilation when bypass is active",
            script.contains("Force-push bypass active. Skipping compilation check."));
    }

    public void testBypassTokenIsKeptWhileSwitchIsOn() {
        String script = GitHookInstaller.buildManagedHookScript();
        int activeBranch = script.indexOf("-lt 3600");
        int expiredBranch = script.indexOf("  else", activeBranch);
        assertTrue(activeBranch > 0 && expiredBranch > activeBranch);

        String active = script.substring(activeBranch, expiredBranch);
        assertFalse("Active bypass must not consume the token, so it covers every push",
            active.contains("rm -f \"$BYPASS_TOKEN\""));
        assertTrue("Expired bypass token should be removed",
            script.substring(expiredBranch, script.indexOf("fi", expiredBranch))
                .contains("rm -f \"$BYPASS_TOKEN\""));
    }

    public void testDelegatingSnippetCallsManagedHook() {
        String snippet = GitHookInstaller.buildDelegatingSnippet();

        assertTrue(snippet.contains(GitHookInstaller.MANAGED_HOOK_NAME));
        assertTrue(snippet.contains(GitHookInstaller.HOOK_BLOCK_BEGIN));
        assertTrue(snippet.contains(GitHookInstaller.HOOK_BLOCK_END));
        assertEquals(1, GitHookInstaller.countMarkerOccurrences(snippet));
    }

    public void testPushWithMissingHelperStillRunsRepositoryHook() throws Exception {
        File repo = createTempDir("prepushchecker-partial-uninstall");
        runGit(repo, "init");
        File remote = createTempDir("prepushchecker-remote");
        runGit(remote, "init", "--bare");
        runGit(repo, "-c", "user.name=Tester", "-c", "user.email=test@example.com",
            "commit", "--allow-empty", "-m", "first");
        Path hook = repo.toPath().resolve(".git/hooks/pre-push");
        Files.writeString(hook, GitHookInstaller.buildWrapperHookScript());
        assertTrue(hook.toFile().setExecutable(true));
        runGit(repo, "push", remote.getAbsolutePath(), "HEAD:refs/heads/wrapper");

        Files.writeString(hook, "#!/bin/sh\n" + GitHookInstaller.buildDelegatingSnippet()
            + "cat > push-input\nexit 1\n");
        Process process = new ProcessBuilder("git", "push", remote.getAbsolutePath(), "HEAD:refs/heads/shared")
            .directory(repo).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertTrue("repository hook should reject the push", process.exitValue() != 0);
        assertTrue(Files.readString(repo.toPath().resolve("push-input")).contains("refs/heads/shared"));

        Files.writeString(hook, "#!/bin/sh\nfalse\n" + GitHookInstaller.buildDelegatingSnippet());
        Process implicitFailure = new ProcessBuilder("git", "push", remote.getAbsolutePath(), "HEAD:refs/heads/shared")
            .directory(repo).redirectErrorStream(true).start();
        assertTrue(implicitFailure.waitFor(10, TimeUnit.SECONDS));
        assertTrue("the user's final command can also reject a push", implicitFailure.exitValue() != 0);
    }

    public void testStripManagedHookSectionsPreservesForeignContentAroundModifiedOwnedBlock() {
        String content = "#!/usr/bin/env sh\n"
            + "echo before\n"
            + GitHookInstaller.HOOK_BLOCK_BEGIN + "\n"
            + "echo modified-by-another-tool-inside-owned-block\n"
            + "\"$SCRIPT_DIR/" + GitHookInstaller.MANAGED_HOOK_NAME + "\" \"$@\"\n"
            + GitHookInstaller.HOOK_BLOCK_END + "\n"
            + "echo after\n";

        String stripped = GitHookInstaller.stripManagedHookSections(content);

        assertTrue(stripped.contains("echo before"));
        assertTrue(stripped.contains("echo after"));
        assertFalse(stripped.contains("modified-by-another-tool-inside-owned-block"));
        assertFalse(stripped.contains(GitHookInstaller.HOOK_MARKER));
        assertFalse(stripped.contains(GitHookInstaller.MANAGED_HOOK_NAME));
    }

    public void testStripManagedHookSectionsPreservesUnterminatedBlockConservatively() {
        String content = "#!/usr/bin/env sh\n"
            + "echo before\n"
            + GitHookInstaller.HOOK_BLOCK_BEGIN + "\n"
            + "echo possibly-foreign\n";

        assertEquals(content, GitHookInstaller.stripManagedHookSections(content));
    }

    public void testRepairRestoresOverwrittenHookWhileKeepingUserLogic() throws Exception {
        File repo = createTempDir("prepushchecker-repair-overwritten");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        Path mainHook = hooksDir.resolve("pre-push");
        String userHook = "#!/usr/bin/env sh\n" +
            "echo \"user-hook\"\n";
        Files.writeString(mainHook, userHook, StandardCharsets.UTF_8);

        GitHookInstaller.HookRepairResult result = GitHookInstaller.repair(repo.getAbsolutePath());
        try {
            assertTrue(result.statusText(), result.isSuccess());

            assertTrue(Files.exists(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
            String repaired = Files.readString(mainHook, StandardCharsets.UTF_8);
            assertTrue(repaired.contains("echo \"user-hook\""));
            assertTrue(repaired.contains(GitHookInstaller.MANAGED_HOOK_NAME));
            assertEquals(1, GitHookInstaller.countMarkerOccurrences(repaired));
        } finally {
            GitHookInstaller.uninstall(repo.getAbsolutePath());
        }
    }

    public void testRepairNormalizesDuplicateSnippetsAndPreservesUserHook() throws Exception {
        File repo = createTempDir("prepushchecker-repair-duplicates");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        Path mainHook = hooksDir.resolve("pre-push");
        String originalUserLogic = "#!/usr/bin/env sh\necho \"user-hook\"\n";
        String duplicated = originalUserLogic + GitHookInstaller.buildDelegatingSnippet()
            + GitHookInstaller.buildDelegatingSnippet() + "echo \"tail\"\n";
        Files.writeString(mainHook, duplicated, StandardCharsets.UTF_8);
        Files.writeString(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME), "edited\n",
            StandardCharsets.UTF_8);

        GitHookInstaller.HookRepairResult result = GitHookInstaller.repair(repo.getAbsolutePath());
        try {
            assertTrue(result.statusText(), result.isSuccess());

            String repaired = Files.readString(mainHook, StandardCharsets.UTF_8);
            assertTrue(repaired.contains("echo \"user-hook\""));
            assertTrue(repaired.contains("echo \"tail\""));
            assertEquals(1, GitHookInstaller.countMarkerOccurrences(repaired));
            assertEquals(GitHookInstaller.buildManagedHookScript(),
                Files.readString(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME), StandardCharsets.UTF_8));
        } finally {
            GitHookInstaller.uninstall(repo.getAbsolutePath());
        }
    }

    public void testRepairMigratesLegacySnippetAndPreservesUserHook() throws Exception {
        File repo = createTempDir("prepushchecker-repair-legacy");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        Path mainHook = hooksDir.resolve("pre-push");
        String legacySnippet = "\n# " + GitHookInstaller.HOOK_MARKER + "\n"
            + "SCRIPT_DIR=\"$(CDPATH= cd -- \"$(dirname -- \"$0\")\" && pwd)\"\n"
            + "\"$SCRIPT_DIR/" + GitHookInstaller.MANAGED_HOOK_NAME + "\" \"$@\" || exit $?\n";
        Files.writeString(mainHook,
            "#!/usr/bin/env sh\necho legacy-user-hook\n" + legacySnippet + "echo tail\n",
            StandardCharsets.UTF_8);

        GitHookInstaller.HookRepairResult result = GitHookInstaller.repair(repo.getAbsolutePath());
        try {
            assertTrue(result.statusText(), result.isSuccess());
            String repaired = Files.readString(mainHook, StandardCharsets.UTF_8);
            assertTrue(repaired.contains("echo legacy-user-hook"));
            assertTrue(repaired.contains("echo tail"));
            assertTrue(repaired.contains(GitHookInstaller.HOOK_BLOCK_BEGIN));
            assertTrue(repaired.contains(GitHookInstaller.HOOK_BLOCK_END));
            assertEquals(1, GitHookInstaller.countMarkerOccurrences(repaired));
            assertFalse(repaired.contains("\n# " + GitHookInstaller.HOOK_MARKER + "\n"));
        } finally {
            GitHookInstaller.uninstall(repo.getAbsolutePath());
        }
    }

    public void testRepairHonorsCoreHooksPathAndRemovesLegacyManagedHooks() throws Exception {
        File repo = createTempDir("prepushchecker-core-hooks-path");
        runGit(repo, "init");
        runGit(repo, "config", "core.hooksPath", ".githooks");

        Path repoPath = repo.toPath();
        Path configuredHooksDir = repoPath.resolve(".githooks");
        Path legacyHooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(configuredHooksDir);
        Files.createDirectories(legacyHooksDir);
        Files.writeString(legacyHooksDir.resolve("pre-push"), GitHookInstaller.buildWrapperHookScript(),
            StandardCharsets.UTF_8);
        Files.writeString(legacyHooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME), "old\n",
            StandardCharsets.UTF_8);

        GitHookInstaller.HookRepairResult result = GitHookInstaller.repair(repo.getAbsolutePath());
        try {
            assertTrue(result.statusText(), result.isSuccess());
            assertEquals(configuredHooksDir.toRealPath(),
                GitHookInstaller.resolveHooksDirectory(repo.getAbsolutePath()).toRealPath());
            assertTrue(Files.exists(configuredHooksDir.resolve("pre-push")));
            assertTrue(Files.exists(configuredHooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
            assertFalse(Files.exists(legacyHooksDir.resolve("pre-push")));
            assertFalse(Files.exists(legacyHooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
        } finally {
            GitHookInstaller.uninstall(repo.getAbsolutePath());
        }
    }

    public void testUninstallRemovesWrapperHookCacheAndExcludeBlock() throws Exception {
        File repo = createTempDir("prepushchecker-uninstall-wrapper");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Path infoDir = repoPath.resolve(".git").resolve("info");
        Files.createDirectories(hooksDir);
        Files.createDirectories(infoDir);

        Path managedHook = hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        Path mainHook = hooksDir.resolve("pre-push");
        Files.writeString(managedHook, "#!/usr/bin/env sh\n", StandardCharsets.UTF_8);
        Files.writeString(mainHook, GitHookInstaller.buildWrapperHookScript(), StandardCharsets.UTF_8);

        Path cacheFile = repoPath.resolve(".idea").resolve("pre-push-checker").resolve("last-run.log");
        Files.createDirectories(cacheFile.getParent());
        Files.writeString(cacheFile, "error", StandardCharsets.UTF_8);

        Path excludeFile = infoDir.resolve("exclude");
        Files.writeString(excludeFile,
            "*.iml\n# BEGIN " + GitHookInstaller.HOOK_MARKER + "\n/.idea/pre-push-checker/\n# END "
                + GitHookInstaller.HOOK_MARKER + "\n.DS_Store\n",
            StandardCharsets.UTF_8);

        GitHookInstaller.uninstall(repo.getAbsolutePath());

        assertFalse(Files.exists(managedHook));
        assertFalse(Files.exists(mainHook));
        assertFalse(Files.exists(repoPath.resolve(".idea").resolve("pre-push-checker")));

        String exclude = Files.readString(excludeFile, StandardCharsets.UTF_8);
        assertFalse(exclude.contains("# BEGIN " + GitHookInstaller.HOOK_MARKER));
        assertFalse(exclude.contains("# END " + GitHookInstaller.HOOK_MARKER));
        assertTrue(exclude.contains("*.iml"));
        assertTrue(exclude.contains(".DS_Store"));
    }

    public void testUninstallStripsDelegatingSnippetButKeepsUserHookLogic() throws Exception {
        File repo = createTempDir("prepushchecker-uninstall-chained");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        Path mainHook = hooksDir.resolve("pre-push");
        String originalUserLogic = "#!/usr/bin/env sh\necho \"user-hook\"\n";
        String chained = originalUserLogic + GitHookInstaller.buildDelegatingSnippet() + "echo \"tail\"\n";
        Files.writeString(mainHook, chained, StandardCharsets.UTF_8);
        Files.writeString(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME), "#!/usr/bin/env sh\n",
            StandardCharsets.UTF_8);

        GitHookInstaller.uninstall(repo.getAbsolutePath());

        assertFalse(Files.exists(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
        assertTrue(Files.exists(mainHook));
        String updated = Files.readString(mainHook, StandardCharsets.UTF_8);
        assertTrue(updated.contains("echo \"user-hook\""));
        assertTrue(updated.contains("echo \"tail\""));
        assertFalse(updated.contains(GitHookInstaller.HOOK_MARKER));
        assertFalse(updated.contains(GitHookInstaller.MANAGED_HOOK_NAME));
    }

    public void testUninstallRemovesModifiedOwnedBlockAndKeepsForeignHookLogic() throws Exception {
        File repo = createTempDir("prepushchecker-uninstall-modified-block");
        Path repoPath = repo.toPath();
        Path hooksDir = repoPath.resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        Path mainHook = hooksDir.resolve("pre-push");
        String sharedHook = "#!/usr/bin/env sh\n"
            + "echo foreign-before\n"
            + GitHookInstaller.HOOK_BLOCK_BEGIN + "\n"
            + "echo edited-owned-content\n"
            + GitHookInstaller.HOOK_BLOCK_END + "\n"
            + "echo foreign-after\n";
        Files.writeString(mainHook, sharedHook, StandardCharsets.UTF_8);
        Files.writeString(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME), "edited\n",
            StandardCharsets.UTF_8);

        GitHookInstaller.uninstall(repo.getAbsolutePath());

        assertTrue(Files.exists(mainHook));
        String updated = Files.readString(mainHook, StandardCharsets.UTF_8);
        assertTrue(updated.contains("echo foreign-before"));
        assertTrue(updated.contains("echo foreign-after"));
        assertFalse(updated.contains("edited-owned-content"));
        assertFalse(updated.contains(GitHookInstaller.HOOK_MARKER));
        assertFalse(Files.exists(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
    }

    public void testInstallOpenProjectsRepairsAlreadyOpenProject() throws Exception {
        File projectDir = new File(getProject().getBasePath());
        Path hooksDir = projectDir.toPath().resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        try {
            new PluginLifecycleListener().installHooksForOpenProjects();

            assertTrue(Files.exists(hooksDir.resolve("pre-push")));
            assertTrue(Files.exists(hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
            String mainHook = Files.readString(hooksDir.resolve("pre-push"), StandardCharsets.UTF_8);
            assertTrue(mainHook.contains(GitHookInstaller.HOOK_BLOCK_BEGIN));
            assertTrue(mainHook.contains(GitHookInstaller.HOOK_BLOCK_END));
        } finally {
            GitHookInstaller.uninstall(projectDir.getAbsolutePath());
        }
    }

    public void testRepairLeavesHealthyHooksUntouched() throws Exception {
        File repo = createTempDir("prepushchecker-repair-healthy");
        Path hooksDir = repo.toPath().resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);

        try {
            assertTrue(GitHookInstaller.repair(repo.getAbsolutePath()).isSuccess());
            Path mainHook = hooksDir.resolve("pre-push");
            Path managedHook = hooksDir.resolve(GitHookInstaller.MANAGED_HOOK_NAME);
            FileTime past = FileTime.fromMillis(System.currentTimeMillis() - 60_000);
            Files.setLastModifiedTime(mainHook, past);
            Files.setLastModifiedTime(managedHook, past);

            GitHookInstaller.HookRepairResult second = GitHookInstaller.repair(repo.getAbsolutePath());

            assertTrue(second.statusText(), second.isSuccess());
            assertTrue(second.before().isHealthy());
            assertEquals(past, Files.getLastModifiedTime(mainHook));
            assertEquals(past, Files.getLastModifiedTime(managedHook));
        } finally {
            GitHookInstaller.uninstall(repo.getAbsolutePath());
        }
    }

    public void testConcurrentRepairsInstallExactlyOneSnippet() throws Exception {
        File repo = createTempDir("prepushchecker-repair-concurrent");
        Path hooksDir = repo.toPath().resolve(".git").resolve("hooks");
        Files.createDirectories(hooksDir);
        Path mainHook = hooksDir.resolve("pre-push");
        Files.writeString(mainHook, "#!/usr/bin/env sh\necho \"user-hook\"\n", StandardCharsets.UTF_8);

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<GitHookInstaller.HookRepairResult>> futures = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                futures.add(pool.submit(() -> GitHookInstaller.repair(repo.getAbsolutePath())));
            }
            for (Future<GitHookInstaller.HookRepairResult> future : futures) {
                GitHookInstaller.HookRepairResult result = future.get(30, TimeUnit.SECONDS);
                assertTrue(result.statusText(), result.isSuccess());
            }

            String content = Files.readString(mainHook, StandardCharsets.UTF_8);
            assertTrue(content.contains("echo \"user-hook\""));
            assertEquals(1, GitHookInstaller.countMarkerOccurrences(content));
            assertTrue(GitHookInstaller.inspect(repo.getAbsolutePath()).isHealthy());
        } finally {
            pool.shutdownNow();
            GitHookInstaller.uninstall(repo.getAbsolutePath());
        }
    }

    public void testWorktreeFallbackUsesCommonGitDirHooks() throws Exception {
        // Not a real repository, so git queries fail and the .git-file fallback is exercised.
        File root = createTempDir("prepushchecker-worktree-fallback");
        Path commonGitDir = root.toPath().resolve("main-git");
        Path worktreeGitDir = commonGitDir.resolve("worktrees").resolve("wt");
        Files.createDirectories(worktreeGitDir);
        Files.writeString(worktreeGitDir.resolve("commondir"), "../..\n", StandardCharsets.UTF_8);
        Path worktree = root.toPath().resolve("wt");
        Files.createDirectories(worktree);
        Files.writeString(worktree.resolve(".git"), "gitdir: " + worktreeGitDir + "\n", StandardCharsets.UTF_8);

        assertEquals(commonGitDir.resolve("hooks").normalize(),
            GitHookInstaller.resolveHooksDirectory(worktree.toString()));
    }

    public void testInstallForProjectNotifiesWhenHookCannotBeWritten() throws Exception {
        File projectDir = new File(getProject().getBasePath());
        Path gitDir = projectDir.toPath().resolve(".git");
        Path hooksDir = gitDir.resolve("hooks");
        Files.createDirectories(hooksDir);
        Files.setPosixFilePermissions(hooksDir, PosixFilePermissions.fromString("r-xr-xr-x"));

        try {
            List<GitHookInstaller.HookRepairResult> results =
                GitHookInstaller.installForProject(getProject(), true);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertFalse(results.isEmpty());
            assertFalse(results.get(0).isSuccess());
            assertTrue(HookNotifier.hasActiveNotification(getProject()));

            Files.setPosixFilePermissions(hooksDir, PosixFilePermissions.fromString("rwxr-xr-x"));
            results = GitHookInstaller.installForProject(getProject(), true);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertTrue(results.get(0).statusText(), results.get(0).isSuccess());
            assertTrue(Files.exists(hooksDir.resolve("pre-push")));
            assertFalse(HookNotifier.hasActiveNotification(getProject()));
        } finally {
            Files.setPosixFilePermissions(hooksDir, PosixFilePermissions.fromString("rwxr-xr-x"));
            HookNotifier.clear(getProject());
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            GitHookInstaller.uninstall(projectDir.getAbsolutePath());
            FileUtil.delete(gitDir.toFile());
        }
    }

    public void testStartupLeavesMissingHookForUserChoice() throws Exception {
        var properties = com.intellij.ide.util.PropertiesComponent.getInstance(getProject());
        properties.unsetValue("prepushchecker.hookSetup");
        Path root = Path.of(getProject().getBasePath());
        Path hooks = Files.createDirectories(root.resolve(".git/hooks"));
        Path main = hooks.resolve("pre-push");
        Files.writeString(main, "#!/bin/sh\necho custom\n");
        try {
            GitHookInstaller.runStartup(getProject());
            assertFalse(Files.exists(hooks.resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
            assertEquals("#!/bin/sh\necho custom\n", Files.readString(main));
        } finally {
            GitHookInstaller.uninstall(root.toString());
            FileUtil.delete(root.resolve(".git").toFile());
        }
    }

    public void testSetupDecisionSurvivesReopeningAndCoversFutureRoots() throws Exception {
        var properties = com.intellij.ide.util.PropertiesComponent.getInstance(getProject());
        properties.unsetValue("prepushchecker.hookSetup");
        File repo = createTempDir("hook-choice");
        runGit(repo, "init", "-q");
        runGit(repo, "config", "core.hooksPath", ".githooks");
        Path hook = repo.toPath().resolve(".githooks").resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        try {
            HookSetup setup = HookSetup.get(getProject());
            assertTrue(setup.claimPrompt());
            assertFalse(new HookSetup(getProject()).claimPrompt());
            Files.createDirectories(hook.getParent());
            Path existing = hook.resolveSibling("pre-push");
            Files.write(existing, new byte[]{(byte) 0xff});
            assertNull(GitHookInstaller.checkRoot(getProject(), repo.getPath(), true));
            assertFalse(Files.exists(hook));
            assertEquals(-1, Files.readAllBytes(existing)[0]);
            Files.writeString(existing, "#!/bin/sh\necho custom\n");
            assertNull(GitHookInstaller.checkRoot(getProject(), repo.getPath(), true));
            assertFalse(Files.exists(hook));
            setup.enable();
            assertTrue(new HookSetup(getProject()).enabled());
            assertTrue(GitHookInstaller.checkRoot(getProject(), repo.getPath(), true).isSuccess());
            assertTrue(Files.isExecutable(hook));
            assertTrue(Files.isSameFile(hook,
                GitHookInstaller.inspect(repo.getPath()).hooksDirectory().resolve(GitHookInstaller.MANAGED_HOOK_NAME)));
        } finally {
            properties.unsetValue("prepushchecker.hookSetup");
            GitHookInstaller.uninstall(repo.getPath());
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        }
    }

    public void testInstallForProjectSkipsNonGitProjectSilently() {
        // Other tests in this class may leave a .git directory in the shared light project.
        FileUtil.delete(new File(getProject().getBasePath(), ".git"));
        List<GitHookInstaller.HookRepairResult> results =
            GitHookInstaller.installForProject(getProject(), true);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue(results.isEmpty());
        assertFalse(HookNotifier.hasActiveNotification(getProject()));
    }

    public void testManagedHookBlocksMixedGeneratedAndRealErrors() throws Exception {
        File repo = createTempDir("prepushchecker-mixed-errors");
        runGit(repo, "init");
        runGit(repo, "config", "user.email", "test@example.com");
        runGit(repo, "config", "user.name", "Test User");

        Path repoPath = repo.toPath();
        Path readme = repoPath.resolve("README.md");
        Files.writeString(readme, "seed\n", StandardCharsets.UTF_8);
        runGit(repo, "add", "README.md");
        runGit(repo, "commit", "-m", "seed");

        Path source = repoPath.resolve("src").resolve("main").resolve("java").resolve("Touched.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class Touched {}\n", StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "init");
        String headSha = runGitOutput(repo, "rev-parse", "HEAD").trim();

        Path hook = repoPath.resolve(".git").resolve("hooks").resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        Files.writeString(hook, GitHookInstaller.buildManagedHookScript(), StandardCharsets.UTF_8);
        assertTrue(hook.toFile().setExecutable(true, false));

        Path fakeBuild = Files.createTempFile("prepushchecker-fake-build-", ".sh");
        fakeBuild.toFile().deleteOnExit();
        Files.writeString(fakeBuild,
            "#!/usr/bin/env sh\n"
                + "echo \"[ERROR] " + repoPath + "/src/main/java/Unrelated.java:[10,2] cannot find symbol\"\n"
                + "echo \"[ERROR]   symbol:   class ApprovalProcessRuleBuilder\"\n"
                + "echo \"[ERROR] " + repoPath + "/src/main/java/Unrelated.java:[12,2] package com.example.missing does not exist\"\n"
                + "exit 1\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeBuild.toFile().setExecutable(true, false));

        ProcessBuilder pb = new ProcessBuilder(hook.toString())
            .directory(repo)
            .redirectErrorStream(true);
        Path fakeHome = repoPath.resolve("fake-home");
        Files.createDirectories(fakeHome.resolve(".prepush-checker"));
        Files.writeString(fakeHome.resolve(".prepush-checker").resolve("installed"),
            "1\n", StandardCharsets.UTF_8);
        pb.environment().put("HOME", fakeHome.toString());
        pb.environment().put("PRE_PUSH_CHECKER_COMMAND", fakeBuild.toAbsolutePath().toString());
        Process run = pb.start();
        String stdin = "refs/heads/main " + headSha + " refs/heads/main "
            + "0000000000000000000000000000000000000000\n";
        run.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
        run.getOutputStream().close();
        assertTrue(run.waitFor(20, TimeUnit.SECONDS));

        String output = new String(run.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue("Hook should block mixed generated + real error logs. Exit=" + run.exitValue()
                + "\nOutput:\n" + output,
            run.exitValue() != 0);
        assertTrue(output.contains("Compilation failed"));
    }

    public void testHookSelfRemovesWhenPluginDirGoneEvenIfIdeRunning() throws Exception {
        File repo = createTempDir("prepushchecker-uninstalled-restart");
        runGit(repo, "init");
        Path repoPath = repo.toPath();
        Files.writeString(repoPath.resolve("Example.java"), "class Example {}\n");
        runGit(repo, "add", "Example.java");
        runGit(repo, "-c", "user.name=Tester", "-c", "user.email=test@example.com", "commit", "-m", "source");
        File remote = createTempDir("prepushchecker-uninstalled-remote");
        runGit(remote, "init", "--bare");
        runGit(repo, "config", "core.hooksPath", "custom hooks");
        Path hooks = Files.createDirectories(repoPath.resolve("custom hooks"));
        Path hook = hooks.resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        Files.writeString(hook, GitHookInstaller.buildManagedHookScript(), StandardCharsets.UTF_8);
        assertTrue(hook.toFile().setExecutable(true, false));
        Path wrapper = hooks.resolve("pre-push");
        Files.writeString(wrapper, GitHookInstaller.buildWrapperHookScript(), StandardCharsets.UTF_8);
        assertTrue(wrapper.toFile().setExecutable(true));
        Path exclude = repoPath.resolve(".git/info/exclude");
        Files.writeString(exclude, "*.mine\n" + GitHookInstaller.HOOK_BLOCK_BEGIN
            + "\n/.idea/pre-push-checker/\n" + GitHookInstaller.HOOK_BLOCK_END + "\n*.other\n");
        Path backup = exclude.resolveSibling("exclude.bak");
        Files.writeString(backup, "my backup\n");
        Path cache = Files.createDirectories(repoPath.resolve(".idea/pre-push-checker"));
        Files.writeString(cache.resolve("settings"), "reviewMandatory=true\n");

        Path fakeHome = repoPath.resolve("fake-home");
        Files.createDirectories(fakeHome.resolve(".prepush-checker"));
        // Marker survives (restart-required uninstall) but the plugin dir (line 3) is gone.
        Path marker = fakeHome.resolve(".prepush-checker/installed");
        Files.writeString(marker, "1\n/cfg\n" + repoPath.resolve("no-such-plugin-dir") + "\n");
        Path repos = marker.resolveSibling("repos.txt");
        Files.writeString(repos, repoPath + "\n/other/repository\n");
        Path fakeBin = repoPath.resolve("fake-bin");
        Files.createDirectories(fakeBin);
        Path fakePgrep = fakeBin.resolve("pgrep");
        Files.writeString(fakePgrep, "#!/usr/bin/env sh\nexit 0\n", StandardCharsets.UTF_8);
        assertTrue(fakePgrep.toFile().setExecutable(true, false));

        ProcessBuilder pb = new ProcessBuilder("git", "push", remote.getAbsolutePath(), "HEAD:refs/heads/main")
            .directory(repo).redirectErrorStream(true);
        pb.environment().put("HOME", fakeHome.toString());
        pb.environment().put("PATH", fakeBin + File.pathSeparator + System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        Process run = pb.start();
        run.getOutputStream().close();
        assertTrue(run.waitFor(20, TimeUnit.SECONDS));
        assertEquals(new String(run.getInputStream().readAllBytes(), StandardCharsets.UTF_8), 0, run.exitValue());
        assertEquals(runGitOutput(repo, "rev-parse", "HEAD"), runGitOutput(remote, "rev-parse", "refs/heads/main"));
        assertFalse("managed hook must be removed", Files.exists(hook));
        assertFalse("wrapper must be removed", Files.exists(wrapper));
        assertFalse(Files.exists(cache));
        assertFalse(Files.exists(marker));
        assertEquals("/other/repository\n", Files.readString(repos));
        assertEquals("*.mine\n*.other\n", Files.readString(exclude));
        assertEquals("my backup\n", Files.readString(backup));
    }

    public void testConcurrentFallbackHooksShareOneBuildResult() throws Exception {
        File repo = createTempDir("prepushchecker-concurrent-fallback");
        runGit(repo, "init");
        runGit(repo, "config", "user.email", "test@example.com");
        runGit(repo, "config", "user.name", "Test User");
        Path repoPath = repo.toPath();
        Path source = repoPath.resolve("src/main/java/App.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class App {}\n", StandardCharsets.UTF_8);
        Files.writeString(repoPath.resolve(".gitignore"), ".idea/\nbuild-count\n",
            StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "init");
        Files.writeString(source, "class App { int value; }\n", StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "change");

        Path hook = repoPath.resolve(".git/hooks").resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        Files.writeString(hook, GitHookInstaller.buildManagedHookScript(), StandardCharsets.UTF_8);
        assertTrue(hook.toFile().setExecutable(true, false));

        Path fakeHome = repoPath.resolve("fake-home");
        Path fakeBin = repoPath.resolve("fake-bin");
        Files.createDirectories(fakeHome.resolve(".prepush-checker"));
        Files.createDirectories(fakeBin);
        Files.writeString(fakeHome.resolve(".prepush-checker/installed"), "1\n", StandardCharsets.UTF_8);
        Path fakePgrep = fakeBin.resolve("pgrep");
        Files.writeString(fakePgrep, "#!/usr/bin/env sh\nexit 1\n", StandardCharsets.UTF_8);
        assertTrue(fakePgrep.toFile().setExecutable(true, false));

        Path count = repoPath.resolve("build-count");
        Path fakeBuild = repoPath.resolve("fake-build.sh");
        Files.writeString(fakeBuild,
            "#!/usr/bin/env sh\nprintf 'build\\n' >> \"" + count + "\"\nsleep 2\nexit 0\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeBuild.toFile().setExecutable(true, false));
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "add test harness");
        String headSha = runGitOutput(repo, "rev-parse", "HEAD").trim();

        String input = "refs/heads/main " + headSha + " refs/heads/main "
            + "0000000000000000000000000000000000000000\n";
        ProcessBuilder firstBuilder = new ProcessBuilder(hook.toString())
            .directory(repo).redirectErrorStream(true);
        ProcessBuilder secondBuilder = new ProcessBuilder(hook.toString())
            .directory(repo).redirectErrorStream(true);
        for (ProcessBuilder builder : List.of(firstBuilder, secondBuilder)) {
            builder.environment().put("HOME", fakeHome.toString());
            builder.environment().put("PRE_PUSH_CHECKER_COMMAND", fakeBuild.toString());
            builder.environment().put("PATH",
                fakeBin + File.pathSeparator + System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        }

        Process first = firstBuilder.start();
        Process second = secondBuilder.start();
        first.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
        first.getOutputStream().close();
        second.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
        second.getOutputStream().close();

        assertTrue(first.waitFor(20, TimeUnit.SECONDS));
        assertTrue(second.waitFor(20, TimeUnit.SECONDS));
        String firstOutput = new String(first.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String secondOutput = new String(second.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(firstOutput, 0, first.exitValue());
        assertEquals(secondOutput, 0, second.exitValue());
        assertTrue("Fallback command did not run.\nFirst:\n" + firstOutput
            + "\nSecond:\n" + secondOutput, Files.exists(count));
        assertEquals("First:\n" + firstOutput + "\nSecond:\n" + secondOutput,
            List.of("build"), Files.readAllLines(count, StandardCharsets.UTF_8));
    }

    public void testFailedFallbackResultIsNotReusedByLaterInvocation() throws Exception {
        File repo = createFallbackRepository("prepushchecker-failure-retry", false);
        Path repoPath = repo.toPath();
        Path count = repoPath.resolve("build-count");
        Path fakeBuild = repoPath.resolve("fake-build.sh");
        Files.writeString(fakeBuild,
            "#!/usr/bin/env sh\nprintf 'build\\n' >> \"" + count + "\"\n"
                + "echo '[ERROR] real compilation failure'\nexit 1\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeBuild.toFile().setExecutable(true, false));
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "add failure harness");

        HookFixture fixture = installHookFixture(repo);
        Path legacyResult = repoPath.resolve(
            ".idea/pre-push-checker/last-fallback-result");
        Files.createDirectories(legacyResult.getParent());
        Files.writeString(legacyResult, fixture.headSha() + "|main|1\n",
            StandardCharsets.UTF_8);
        HookRun first = runHook(fixture, Map.of("PRE_PUSH_CHECKER_COMMAND", fakeBuild.toString()));
        HookRun second = runHook(fixture, Map.of("PRE_PUSH_CHECKER_COMMAND", fakeBuild.toString()));

        assertTrue(first.output(), first.exitCode() != 0);
        assertTrue(second.output(), second.exitCode() != 0);
        assertFalse(Files.exists(legacyResult));
        assertEquals(List.of("build", "build"),
            Files.readAllLines(count, StandardCharsets.UTF_8));
    }

    public void testSuccessfulFallbackResultIsNotReusedByLaterInvocation() throws Exception {
        File repo = createFallbackRepository("prepushchecker-success-cache", false);
        Path repoPath = repo.toPath();
        Path count = repoPath.resolve("build-count");
        Path fakeBuild = repoPath.resolve("fake-build.sh");
        Files.writeString(fakeBuild,
            "#!/usr/bin/env sh\nprintf 'build\\n' >> \"" + count + "\"\nexit 0\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeBuild.toFile().setExecutable(true, false));
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "add success harness");

        HookFixture fixture = installHookFixture(repo);
        Map<String, String> environment = Map.of(
            "PRE_PUSH_CHECKER_COMMAND", fakeBuild.toString());
        HookRun first = runHook(fixture, environment);
        HookRun second = runHook(fixture, environment);

        assertEquals(first.output(), 0, first.exitCode());
        assertEquals(second.output(), 0, second.exitCode());
        assertEquals(List.of("build", "build"),
            Files.readAllLines(count, StandardCharsets.UTF_8));
        assertFalse(Files.exists(repoPath.resolve(
            ".idea/pre-push-checker/last-fallback-success-v2")));
    }

    public void testFallbackBuildRunsInDetachedWorktreeWithoutOldOutputs() throws Exception {
        File repo = createFallbackRepository("prepushchecker-isolated-worktree", false);
        Path repoPath = repo.toPath();
        Path staleOutput = repoPath.resolve("target/classes/Stale.class");
        Files.createDirectories(staleOutput.getParent());
        Files.writeString(staleOutput, "stale", StandardCharsets.UTF_8);
        Path observed = repoPath.resolve("observed-worktree");
        Path fakeBuild = repoPath.resolve("fake-build.sh");
        Files.writeString(fakeBuild,
            "#!/usr/bin/env sh\n"
                + "[ \"$PWD\" != \"$PRE_PUSH_CHECKER_ORIGINAL_ROOT\" ] || exit 7\n"
                + "[ ! -e target/classes/Stale.class ] || exit 8\n"
                + "printf '%s|%s|%s\\n' \"$PWD\" \"$PRE_PUSH_CHECKER_ORIGINAL_ROOT\" "
                + "\"$PRE_PUSH_CHECKER_SNAPSHOT_ROOT\" > \"" + observed + "\"\n"
                + "exit 0\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeBuild.toFile().setExecutable(true, false));
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "add isolation harness");

        HookFixture fixture = installHookFixture(repo);
        HookRun run = runHook(fixture, Map.of(
            "PRE_PUSH_CHECKER_COMMAND", fakeBuild.toString()));

        assertEquals(run.output(), 0, run.exitCode());
        String[] values = Files.readString(observed, StandardCharsets.UTF_8)
            .trim().split("\\|", -1);
        assertEquals(3, values.length);
        assertFalse(values[0].equals(repo.getAbsolutePath()));
        assertEquals(repo.getCanonicalPath(), new File(values[1]).getCanonicalPath());
        assertEquals(normalizeMacPath(values[0]), normalizeMacPath(values[2]));
        assertTrue(Files.exists(staleOutput));
    }

    public void testFallbackAllowsOnlyFullyAttributedIgnoredCompilerFailures() throws Exception {
        File repo = createFallbackRepository("prepush-ignored-source", true);
        HookFixture fixture = installHookFixture(repo);
        Path settings = repo.toPath().resolve(".idea/pre-push-checker/settings");
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, "ignoredFile=src/with space/App.java\n");
        Path mvn = fixture.fakeBin().resolve("mvn");
        Files.writeString(mvn, """
            #!/bin/sh
            echo build >> "$PRE_PUSH_CHECKER_ORIGINAL_ROOT/build-count"
            printf '%s\\n' "[ERROR] $PWD/src/with space/App.java:[2,4] cannot access Legacy"
            printf '%s\\n' "$EXTRA_OUTPUT"
            exit 1
            """);
        assertTrue(mvn.toFile().setExecutable(true));
        HookRun allowed = runHook(fixture, Map.of("EXTRA_OUTPUT", ""));
        assertEquals(allowed.output(), 0, allowed.exitCode());
        assertEquals(1, Files.readAllLines(repo.toPath().resolve("build-count")).size());
        for (String extra : List.of(
                "[ERROR] other/App.java:[2,4] cannot find symbol",
                "[ERROR] Failed to resolve dependency",
                "error: invalid flag: -broken",
                "unexpected build failure")) {
            HookRun blocked = runHook(fixture, Map.of("EXTRA_OUTPUT", extra));
            assertTrue(extra + blocked.output(), blocked.exitCode() != 0);
        }
        Files.writeString(settings, "");
        assertTrue(runHook(fixture, Map.of("EXTRA_OUTPUT", "")).exitCode() != 0);
    }

    public void testGradleFallbackRecognizesKotlinUriAndRequiresAnError() throws Exception {
        File repo = createFallbackRepository("prepush-ignored-kotlin", false);
        Path wrapper = repo.toPath().resolve("gradlew");
        Files.writeString(wrapper, """
            #!/bin/sh
            echo "$SEVERITY: file://$PWD/src/with%20space/App.kt:4:2 Unresolved reference"
            echo "w: file://$PWD/other/File.kt:1:1 Deprecated API"
            echo "1 warning"
            echo "FAILURE: Build failed with an exception."
            echo "* What went wrong:"
            echo "Execution failed for task ':compileKotlin'."
            echo "> Compilation error. See log for more details"
            echo "BUILD FAILED in 1s"
            exit 1
            """);
        assertTrue(wrapper.toFile().setExecutable(true));
        runGit(repo, "add", "gradlew");
        runGit(repo, "commit", "-m", "install build fixture");
        HookFixture fixture = installHookFixture(repo);
        Path settings = repo.toPath().resolve(".idea/pre-push-checker/settings");
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, "ignoredFile=src/with space/App.kt\n");
        HookRun error = runHook(fixture, Map.of("SEVERITY", "e"));
        assertEquals(error.output(), 0, error.exitCode());
        HookRun warning = runHook(fixture, Map.of("SEVERITY", "w"));
        assertTrue(warning.output(), warning.exitCode() != 0);
    }

    public void testMavenFallbackRetriesParallelClasspathFailureSequentially() throws Exception {
        File repo = createFallbackRepository("prepushchecker-maven-recovery", true);
        Path repoPath = repo.toPath();
        Path invocations = repoPath.resolve("maven-invocations");
        HookFixture fixture = installHookFixture(repo);
        Path fakeMaven = fixture.fakeBin().resolve("mvn");
        Files.writeString(fakeMaven,
            "#!/usr/bin/env sh\n"
                + "printf '%s\\n' \"$*\" >> \"" + invocations + "\"\n"
                + "case \" $* \" in\n"
                + "  *' -T1C '*)\n"
                + "    echo \"[ERROR] $PWD/src/main/java/App.java:[1,1] "
                + "class file for javax.persistence.Table not found\"\n"
                + "    exit 1 ;;\n"
                + "  *) exit 0 ;;\n"
                + "esac\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeMaven.toFile().setExecutable(true, false));

        HookRun run = runHook(fixture, Map.of());

        assertEquals(run.output(), 0, run.exitCode());
        List<String> calls = Files.readAllLines(invocations, StandardCharsets.UTF_8);
        assertEquals(calls.toString(), 2, calls.size());
        assertTrue(calls.get(0), calls.get(0).contains("-T1C"));
        assertFalse(calls.get(1), calls.get(1).contains("-T1C"));
        assertTrue(calls.get(1), calls.get(1).contains("clean compile"));
    }

    public void testMavenFallbackDoesNotRetryOrdinaryCompileFailure() throws Exception {
        File repo = createFallbackRepository("prepushchecker-maven-real-error", true);
        Path repoPath = repo.toPath();
        Path invocations = repoPath.resolve("maven-invocations");
        HookFixture fixture = installHookFixture(repo);
        Path fakeMaven = fixture.fakeBin().resolve("mvn");
        Files.writeString(fakeMaven,
            "#!/usr/bin/env sh\n"
                + "printf '%s\\n' \"$*\" >> \"" + invocations + "\"\n"
                + "echo \"[ERROR] $PWD/src/main/java/App.java:[1,1] ';' expected\"\n"
                + "exit 1\n",
            StandardCharsets.UTF_8);
        assertTrue(fakeMaven.toFile().setExecutable(true, false));

        HookRun run = runHook(fixture, Map.of());

        assertTrue(run.output(), run.exitCode() != 0);
        assertEquals(1, Files.readAllLines(invocations, StandardCharsets.UTF_8).size());
    }

    /** bgrep may only confirm that a file is in review scope; whatever else it does, grep decides. */
    public void testReviewScopeCheckWithAndWithoutBgrep() throws Exception {
        for (int bgrepExit : new int[]{-1, 0, 1, 2}) { // -1: not installed
            for (boolean inScope : new boolean[]{true, false}) {
                if (!inScope && bgrepExit != 1) continue; // one run that reaches the build is enough
                File repo = createFallbackRepository("prepushchecker-review-scope", false);
                HookFixture fixture = installHookFixture(repo);
                Path state = Files.createDirectories(repo.toPath().resolve(".idea/pre-push-checker"));
                Files.writeString(state.resolve("settings"), "reviewEnabled=true\nreviewMandatory=true\n"
                    + "reviewScopeRegex=" + (inScope ? "^((.*/)?[^/]*\\.java)$" : "^(docs/.*)$") + "\n", StandardCharsets.UTF_8);
                Files.writeString(repo.toPath().resolve(".prepush-review.md"), "Review.\n", StandardCharsets.UTF_8);
                if (bgrepExit >= 0) {
                    Path bgrep = fixture.fakeBin().resolve("bgrep");
                    Files.writeString(bgrep, "#!/usr/bin/env sh\nexit " + bgrepExit + "\n", StandardCharsets.UTF_8);
                    assertTrue(bgrep.toFile().setExecutable(true, false));
                }
                HookRun run = runHook(fixture, Map.of("PRE_PUSH_CHECKER_COMMAND", "true"));
                assertEquals("bgrep exit " + bgrepExit + ", in scope " + inScope + "\n" + run.output(),
                    inScope, run.output().contains("AI review is mandatory"));
            }
        }
    }

    private static File createFallbackRepository(String prefix, boolean includePom)
        throws Exception {
        File repo = createTempDir(prefix);
        runGit(repo, "init");
        runGit(repo, "config", "user.email", "test@example.com");
        runGit(repo, "config", "user.name", "Test User");
        Path repoPath = repo.toPath();
        Path source = repoPath.resolve("src/main/java/App.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class App {}\n", StandardCharsets.UTF_8);
        if (includePom) {
            Files.writeString(repoPath.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                    + "<groupId>test</groupId><artifactId>app</artifactId>"
                    + "<version>1</version></project>\n",
                StandardCharsets.UTF_8);
        }
        Files.writeString(repoPath.resolve(".gitignore"),
            ".idea/\nbuild-count\nmaven-invocations\nobserved-worktree\ntarget/\n",
            StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "init");
        Files.writeString(source, "class App { int value; }\n", StandardCharsets.UTF_8);
        runGit(repo, "add", ".");
        runGit(repo, "commit", "-m", "change");
        return repo;
    }

    private static HookFixture installHookFixture(File repo) throws Exception {
        Path repoPath = repo.toPath();
        Path hook = repoPath.resolve(".git/hooks").resolve(GitHookInstaller.MANAGED_HOOK_NAME);
        Files.writeString(hook, GitHookInstaller.buildManagedHookScript(), StandardCharsets.UTF_8);
        assertTrue(hook.toFile().setExecutable(true, false));

        Path fakeHome = repoPath.resolve("fake-home");
        Path fakeBin = repoPath.resolve("fake-bin");
        Files.createDirectories(fakeHome.resolve(".prepush-checker"));
        Files.createDirectories(fakeBin);
        Files.writeString(fakeHome.resolve(".prepush-checker/installed"), "1\n",
            StandardCharsets.UTF_8);
        Path fakePgrep = fakeBin.resolve("pgrep");
        Files.writeString(fakePgrep, "#!/usr/bin/env sh\nexit 1\n", StandardCharsets.UTF_8);
        assertTrue(fakePgrep.toFile().setExecutable(true, false));
        return new HookFixture(
            repo,
            hook,
            fakeHome,
            fakeBin,
            runGitOutput(repo, "rev-parse", "HEAD").trim());
    }

    private static HookRun runHook(
        HookFixture fixture,
        Map<String, String> extraEnvironment
    ) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(fixture.hook().toString())
            .directory(fixture.repo())
            .redirectErrorStream(true);
        builder.environment().put("HOME", fixture.fakeHome().toString());
        builder.environment().put("PATH",
            fixture.fakeBin() + File.pathSeparator + "/usr/bin:/bin");
        builder.environment().putAll(extraEnvironment);

        Process process = builder.start();
        String input = "refs/heads/main " + fixture.headSha() + " refs/heads/main "
            + "0000000000000000000000000000000000000000\n";
        process.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        return new HookRun(
            process.exitValue(),
            new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    private record HookFixture(
        File repo,
        Path hook,
        Path fakeHome,
        Path fakeBin,
        String headSha
    ) {
    }

    private record HookRun(int exitCode, String output) {
    }

    private static String normalizeMacPath(String path) {
        String normalized = path.replace("//", "/");
        return normalized.startsWith("/private/var/")
            ? normalized.substring("/private".length())
            : normalized;
    }

    private static File createTempDir(String prefix) {
        File tempDir = new File(System.getProperty("java.io.tmpdir"), prefix + "-" + System.nanoTime());
        if (!tempDir.mkdirs()) {
            fail("Failed to create temp dir: " + tempDir);
        }
        tempDir.deleteOnExit();
        return tempDir;
    }

    private static void runGit(File repo, String... args) throws Exception {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command)
            .directory(repo)
            .redirectErrorStream(true)
            .start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("Timed out running git " + String.join(" ", args));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.exitValue() != 0) {
            fail("git " + String.join(" ", args) + " failed: " + output);
        }
    }

    private static String runGitOutput(File repo, String... args) throws Exception {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command)
            .directory(repo)
            .redirectErrorStream(true)
            .start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("Timed out running git " + String.join(" ", args));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.exitValue() != 0) {
            fail("git " + String.join(" ", args) + " failed: " + output);
        }
        return output;
    }
}
