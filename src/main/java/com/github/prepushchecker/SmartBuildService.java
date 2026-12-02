package com.github.prepushchecker;

import com.intellij.compiler.server.BuildManagerListener;
import com.intellij.ide.PowerSaveMode;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.compiler.CompilationStatusListener;
import com.intellij.openapi.compiler.CompileContext;
import com.intellij.openapi.compiler.CompileScope;
import com.intellij.openapi.compiler.CompilerManager;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.compiler.CompilerMessageCategory;
import com.intellij.openapi.compiler.CompilerTopics;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootEvent;
import com.intellij.openapi.roots.ModuleRootListener;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.AWTEvent;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps a compile verdict ready for the next push without compiling on a timer.
 *
 * <p>Source edits only bump a counter. Work happens when the user has been idle long
 * enough (or paused briefly after a long editing stretch): the working-tree
 * {@link BuildFingerprint} is looked up in {@link SmartBuildSnapshotStore} first, and only
 * a miss starts an incremental {@code make}. Every project-wide IDE build — the user's own,
 * automake, push checks — is recorded too, so the plugin never repeats work the IDE already did.
 * Nothing runs while debugging, indexing, in power-save mode, or during another build.
 */
@Service(Service.Level.PROJECT)
public final class SmartBuildService implements Disposable {
    private static final Logger LOG = Logger.getInstance(SmartBuildService.class);

    private static final long REPO_CHANGE_DEBOUNCE_MS = 1_500L;
    private static final long POST_BUILD_RECHECK_MS = 2_000L;
    /** A lookup whose generation moved while git ran is retried after this delay. */
    private static final long RACED_LOOKUP_RETRY_MS = 300L;
    /** Re-check interval while the project model is settling (indexing, Gradle/Maven sync). */
    private static final long MODEL_SETTLE_RECHECK_MS = 3_000L;
    /** An import that never reports its end stops deferring lookups after this long. */
    private static final long MAX_IMPORT_WAIT_MS = TimeUnit.MINUTES.toMillis(10);
    private static final long BUILD_START_FINGERPRINT_TIMEOUT_S = 60L;
    static final int DEFAULT_SNAPSHOT_MAX_AGE_HOURS = 168;
    private static final Set<String> BUSY_GIT_STATES = Set.of(
        "MERGING", "REBASING", "GRAFTING", "REVERTING");

    enum Phase { DISABLED, IDLE, UP_TO_DATE, STALE, WAITING, BUILDING }

    record Status(@NotNull Phase phase, @NotNull String branch, @NotNull String detail) {
    }

    /** Fingerprint and edit counter at the moment a build started. */
    private record BuildStart(@NotNull CompletableFuture<BuildFingerprint.Result> fingerprint,
                              long documentEdits) {
    }

    private final Project project;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean evaluating = new AtomicBoolean();
    private final AtomicBoolean building = new AtomicBoolean();
    private final AtomicLong generation = new AtomicLong(1);
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Object scheduleLock = new Object();

    private volatile long verifiedGeneration;
    private volatile long staleSince;
    private volatile long lastActivityAt = System.currentTimeMillis();
    private volatile long lastSmartBuildAt;
    /** Captured at {@link BuildManagerListener#buildStarted}; consumed by {@link #onBuildFinished}. */
    private volatile @Nullable BuildStart buildStart;
    /** Bumped only by editor document changes in compile-relevant files (not by repository noise). */
    private final AtomicLong documentEdits = new AtomicLong();
    private final AtomicInteger importsRunning = new AtomicInteger();
    private volatile long importStartedAt;
    private final AtomicBoolean waitingForSmart = new AtomicBoolean();
    /** Test hook: number of lookups requested (repository changes, model changes, raced hits). */
    final AtomicInteger lookupRequests = new AtomicInteger();
    private volatile boolean clearErrorsOnMiss;
    private volatile boolean pruneRequested;
    private volatile boolean lookupRequested;
    private volatile boolean disposed;
    private volatile Status status = new Status(Phase.IDLE, "", "");

    /** Fingerprint cache: avoids re-running git while nothing has changed. */
    private volatile long fingerprintGeneration = -1L;
    private volatile @Nullable BuildFingerprint.Result fingerprint;

    private @Nullable ScheduledFuture<?> scheduled;
    private long scheduledAt = Long.MAX_VALUE;
    private @Nullable AWTEventListener activityListener;

    public SmartBuildService(@NotNull Project project) {
        this.project = project;
    }

    static @NotNull SmartBuildService getInstance(@NotNull Project project) {
        return project.getService(SmartBuildService.class);
    }

    public static void runStartup(@NotNull Project project) {
        SmartBuildService service = project.getService(SmartBuildService.class);
        if (service != null) service.start();
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    void start() {
        if (!started.compareAndSet(false, true) || project.isDisposed()) return;

        var bus = project.getMessageBus().connect(this);
        bus.subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                for (VFileEvent event : events) {
                    // VFS events are application-wide: ignore other open projects' files.
                    if (isCompileRelevant(event.getPath()) && isInThisProject(event.getPath())) {
                        sourcesChanged();
                        return;
                    }
                }
            }
        });
        bus.subscribe(CompilerTopics.COMPILATION_STATUS, new CompilationStatusListener() {
            @Override
            public void compilationFinished(boolean aborted, int errors, int warnings,
                                            @NotNull CompileContext context) {
                onBuildFinished(aborted, errors, context, false);
            }

            @Override
            public void automakeCompilationFinished(int errors, int warnings,
                                                    @NotNull CompileContext context) {
                onBuildFinished(false, errors, context, true);
            }
        });
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
            @Override
            public void processStopped(@NotNull XDebugProcess debugProcess) {
                if (needsCheck()) schedule(idleMillis());
            }
        });
        ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(
            BuildManagerListener.TOPIC,
            new BuildManagerListener() {
                @Override
                public void buildStarted(@NotNull Project buildProject, @NotNull UUID sessionId,
                                         boolean isAutomake) {
                    if (buildProject == project) onBuildStarted();
                }
            });
        // The fingerprint includes the project model (configurationSalt). A Gradle/Maven sync or
        // SDK change after checkout settles it later: look up again then, without building.
        bus.subscribe(ModuleRootListener.TOPIC, new ModuleRootListener() {
            @Override
            public void rootsChanged(@NotNull ModuleRootEvent event) {
                modelChanged();
            }
        });
        bus.subscribe(ProjectDataImportListener.TOPIC, new ProjectDataImportListener() {
            @Override
            public void onImportStarted(@Nullable String projectPath) {
                importStarted();
            }

            @Override
            public void onImportFinished(@Nullable String projectPath) {
                importEnded();
            }

            @Override
            public void onImportFailed(@Nullable String projectPath, @NotNull Throwable t) {
                importEnded();
            }
        });

        EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(@NotNull DocumentEvent event) {
                VirtualFile file = FileDocumentManager.getInstance().getFile(event.getDocument());
                if (file != null && isCompileRelevant(file.getPath())
                        && isInThisProject(file.getPath())) {
                    documentEdits.incrementAndGet();
                    sourcesChanged();
                }
            }
        }, this);

        // Only stores a timestamp: the cheapest possible "is the user busy" signal.
        AWTEventListener listener = event -> lastActivityAt = System.currentTimeMillis();
        activityListener = listener;
        Toolkit.getDefaultToolkit().addAWTEventListener(listener,
            AWTEvent.KEY_EVENT_MASK | AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_WHEEL_EVENT_MASK);

        ProjectLevelVcsManager.getInstance(project).runAfterInitialization(() -> {
            pruneRequested = true;
            lookupRequested = true;
            schedule(REPO_CHANGE_DEBOUNCE_MS);
        });
        publish(new Status(isEnabled() ? Phase.IDLE : Phase.DISABLED, "", ""));
    }

    @Override
    public void dispose() {
        disposed = true;
        AWTEventListener listener = activityListener;
        if (listener != null) Toolkit.getDefaultToolkit().removeAWTEventListener(listener);
        synchronized (scheduleLock) {
            if (scheduled != null) scheduled.cancel(false);
            scheduled = null;
        }
        listeners.clear();
    }

    // ── Signals ──────────────────────────────────────────────────────────────

    /** Cheap: called on every keystroke in a source file and on VFS events. */
    private void sourcesChanged() {
        generation.incrementAndGet();
        if (staleSince == 0L) staleSince = System.currentTimeMillis();
        if (status.phase() == Phase.UP_TO_DATE) {
            publish(new Status(Phase.STALE, status.branch(), "sources changed"));
        }
        if (isEnabled()) schedule(idleMillis());
    }

    /** Called from {@link RepositoryStateMonitor} on any Git repository change. */
    void repositoryChanged() {
        if (!started.get()) start();
        projectRoots = null; // repositories may have been added or removed
        generation.incrementAndGet();
        // Fetches, index refreshes and the strict guard's temporary worktrees also land here.
        // Only a new HEAD or branch makes the errors on screen describe other code.
        String headState = currentHeadState();
        if (!headState.equals(lastHeadState)) {
            lastHeadState = headState;
            clearErrorsOnMiss = true;
        }
        pruneRequested = true;
        requestLookup(REPO_CHANGE_DEBOUNCE_MS);
    }

    /** Module roots or dependencies changed: the last fingerprint may hash a half-updated model. */
    void modelChanged() {
        if (!started.get()) return;
        generation.incrementAndGet();
        requestLookup(REPO_CHANGE_DEBOUNCE_MS);
    }

    void importStarted() {
        importsRunning.incrementAndGet();
        importStartedAt = System.currentTimeMillis();
    }

    void importEnded() {
        importsRunning.updateAndGet(running -> Math.max(0, running - 1));
        modelChanged();
    }

    /** A snapshot lookup (git + store, never a build) on the next evaluation. */
    private void requestLookup(long delayMs) {
        lookupRequests.incrementAndGet();
        lookupRequested = true;
        schedule(delayMs);
    }

    /**
     * Why a lookup must wait for the project model, or {@code null} when it may run now.
     * The fingerprint hashes module and dependency names; mid-sync they are half-updated.
     */
    static @Nullable String lookupBlocker(boolean dumb, int importsRunning, long importStartedAt, long now) {
        if (dumb) return "waiting for indexing";
        if (importsRunning > 0 && now - importStartedAt < MAX_IMPORT_WAIT_MS) return "waiting for project sync";
        return null;
    }

    /** Setting toggled in the tool window. */
    void settingChanged() {
        if (isEnabled()) {
            if (needsCheck()) schedule(idleMillis());
            publish(new Status(needsCheck() ? Phase.STALE : Phase.UP_TO_DATE, status.branch(), ""));
        } else {
            synchronized (scheduleLock) {
                if (scheduled != null) scheduled.cancel(false);
                scheduled = null;
                scheduledAt = Long.MAX_VALUE;
            }
            publish(new Status(Phase.DISABLED, status.branch(), ""));
        }
    }

    // ── Scheduling ───────────────────────────────────────────────────────────

    /** Arms one timer. An earlier pending timer wins; it re-plans when it fires. */
    private void schedule(long delayMs) {
        if (disposed || project.isDisposed()) return;
        long at = System.currentTimeMillis() + Math.max(0L, delayMs);
        synchronized (scheduleLock) {
            if (scheduled != null && !scheduled.isDone() && scheduledAt <= at) return;
            if (scheduled != null) scheduled.cancel(false);
            scheduledAt = at;
            scheduled = AppExecutorUtil.getAppScheduledExecutorService().schedule(
                () -> ApplicationManager.getApplication().executeOnPooledThread(this::evaluate),
                Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
        }
    }

    private void evaluate() {
        if (disposed || project.isDisposed()) return;
        if (!evaluating.compareAndSet(false, true)) {
            schedule(POST_BUILD_RECHECK_MS);
            return;
        }
        try {
            evaluateLocked();
        } catch (Throwable failure) {
            LOG.warn("Smart build evaluation failed", failure);
        } finally {
            evaluating.set(false);
        }
    }

    private void evaluateLocked() {
        if (pruneRequested) {
            pruneRequested = false;
            pruneDeletedBranches();
        }
        if (building.get()) return; // the build's completion re-evaluates
        long gen = generation.get();
        if (gen == verifiedGeneration) {
            publish(new Status(isEnabled() ? Phase.UP_TO_DATE : Phase.DISABLED, status.branch(), ""));
            return;
        }

        boolean enabled = isEnabled();
        long now = System.currentTimeMillis();
        boolean lookupNow = lookupRequested;
        lookupRequested = false;
        // While the user is still busy, don't even run git: re-plan from the policy alone.
        // Repository changes (branch switch, commit) always look up, to restore verdicts at once.
        if (enabled && !lookupNow && planLater(now, status.branch())) return;

        // When the fingerprint for this generation already missed, skip git entirely.
        if (fingerprintGeneration != gen) {
            String blocker = lookupBlocker(DumbService.isDumb(project), importsRunning.get(),
                importStartedAt, now);
            if (blocker != null) {
                deferLookup(blocker);
                return;
            }
            BuildFingerprint.Result fp = BuildFingerprint.compute(project);
            SmartBuildSnapshotStore.Entry hit = fp == null
                ? null : SmartBuildSnapshotStore.getInstance(project).find(fp.fingerprint(), now);
            LookupOutcome outcome = classifyLookup(hit != null, gen, generation.get());
            logLookup("lookup", fp, hit, outcome);
            if (outcome == LookupOutcome.RACED_HIT) {
                // Content was refreshed while git ran (typically right after checkout). Keep the
                // restored errors on screen and look again at once instead of going stale.
                CompilationErrorService.getInstance(project).setErrors(hit.errorList());
                requestLookup(RACED_LOOKUP_RETRY_MS);
                return;
            }
            fingerprint = fp;
            fingerprintGeneration = gen;
            if (outcome == LookupOutcome.HIT) {
                markVerified(gen, fp, hit.errorList(), true);
                return;
            }
            if (clearErrorsOnMiss) {
                clearErrorsOnMiss = false;
                CompilationErrorService.getInstance(project).clearErrors();
            }
        }
        String branch = fingerprint == null ? status.branch() : fingerprint.branchLabel();

        if (!enabled) {
            publish(new Status(Phase.DISABLED, branch, ""));
            return;
        }

        if (!planLater(now, branch)) {
            startBuild(branch, SmartBuildPolicy.decide(inputs(now, true)).reason());
        }
    }

    enum LookupOutcome { HIT, RACED_HIT, MISS }

    static @NotNull LookupOutcome classifyLookup(boolean found, long generationAtStart, long generationNow) {
        if (!found) return LookupOutcome.MISS;
        return generationAtStart == generationNow ? LookupOutcome.HIT : LookupOutcome.RACED_HIT;
    }

    private void deferLookup(@NotNull String reason) {
        lookupRequested = true; // keep it: the deferred lookup must still run, even while busy
        publish(new Status(isEnabled() ? Phase.WAITING : Phase.DISABLED, status.branch(), reason));
        if (DumbService.isDumb(project) && waitingForSmart.compareAndSet(false, true)) {
            DumbService.getInstance(project).runWhenSmart(() -> {
                waitingForSmart.set(false);
                requestLookup(0L);
            });
        }
        schedule(MODEL_SETTLE_RECHECK_MS);
    }

    private void logLookup(@NotNull String kind, @Nullable BuildFingerprint.Result fp,
                           @Nullable SmartBuildSnapshotStore.Entry hit, @NotNull LookupOutcome outcome) {
        if (fp == null) {
            LOG.info("Smart build snapshot " + kind + ": no fingerprint (no git root, conflict or git failure)");
            return;
        }
        LOG.info("Smart build snapshot " + kind + " " + outcome + " on " + fp.branchLabel() + ": "
            + fp.describe() + (hit == null ? "" : " (" + hit.source + ", "
            + (System.currentTimeMillis() - hit.finishedAt) / 1000 + "s old, "
            + hit.errorCount + " errors)"));
    }

    /** {@code true} when no build may start now (status published, timer re-armed). */
    private boolean planLater(long now, @NotNull String branch) {
        SmartBuildPolicy.Verdict verdict = SmartBuildPolicy.decide(inputs(now, true));
        switch (verdict.decision()) {
            case RUN -> {
                return false;
            }
            case WAIT, BLOCKED -> {
                publish(new Status(Phase.WAITING, branch, verdict.reason()));
                schedule(Math.max(1_000L, verdict.retryAt() - now));
            }
            case DISABLED -> publish(new Status(Phase.DISABLED, branch, ""));
            case NOT_NEEDED -> publish(new Status(Phase.UP_TO_DATE, branch, ""));
        }
        return true;
    }

    private @NotNull SmartBuildPolicy.Inputs inputs(long now, boolean stale) {
        return new SmartBuildPolicy.Inputs(
            isEnabled(),
            stale,
            DumbService.isDumb(project),
            PowerSaveMode.isEnabled(),
            XDebuggerManager.getInstance(project).getDebugSessions().length > 0,
            CompilerManager.getInstance(project).isCompilationActive(),
            PrePushValidationCoordinator.getInstance(project).hasPendingWork(),
            isGitBusy(),
            now,
            lastActivityAt,
            staleSince,
            lastSmartBuildAt,
            idleMillis(),
            TimeUnit.SECONDS.toMillis(Registry.intValue("prepushchecker.smartBuild.shortIdleSeconds", 20)),
            TimeUnit.MINUTES.toMillis(Registry.intValue("prepushchecker.smartBuild.maxStaleMinutes", 15)),
            TimeUnit.MINUTES.toMillis(Registry.intValue("prepushchecker.smartBuild.minIntervalMinutes", 5)));
    }

    // ── Building ─────────────────────────────────────────────────────────────

    private void startBuild(@NotNull String branch, @NotNull String reason) {
        if (!building.compareAndSet(false, true)) return;
        lastSmartBuildAt = System.currentTimeMillis();
        publish(new Status(Phase.BUILDING, branch, reason));
        LOG.info("Smart build starting (" + reason + ") on " + branch);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) {
                building.set(false);
                return;
            }
            new Task.Backgroundable(project, "Smart build: compiling changes", true) {
                @Override
                public void run(@NotNull ProgressIndicator indicator) {
                    indicator.setText("Compiling changed sources in the background");
                    CompilerManager compiler = CompilerManager.getInstance(project);
                    IdeCompilationRunner.runOnce(project, indicator, notification ->
                        compiler.make(compiler.createProjectCompileScope(project), notification));
                }

                @Override
                public void onFinished() {
                    building.set(false);
                    // The COMPILATION_STATUS listener records the verdict; re-plan afterwards.
                    schedule(POST_BUILD_RECHECK_MS);
                }
            }.queue();
        }, ModalityState.nonModal());
    }

    /** Fingerprints the tree as the build starts (on the pool: git and read actions, never the EDT). */
    private void onBuildStarted() {
        long edits = documentEdits.get();
        CompletableFuture<BuildFingerprint.Result> fp = new CompletableFuture<>();
        buildStart = new BuildStart(fp, edits);
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                fp.complete(project.isDisposed() ? null : BuildFingerprint.compute(project));
            } catch (Throwable failure) {
                fp.complete(null);
                LOG.debug("Could not fingerprint the tree at build start", failure);
            }
        });
    }

    /**
     * A finished build's verdict belongs to the tree it compiled when the content at the start
     * and at the end is identical and no editor edit happened in between (an edit reverted
     * mid-build could have been compiled). Repository noise (fetch, index refresh) does not count.
     */
    static boolean shouldRecord(@Nullable String startFingerprint, @Nullable String finishFingerprint,
                                long editsAtStart, long editsAtFinish) {
        return startFingerprint != null && startFingerprint.equals(finishFingerprint)
            && editsAtStart == editsAtFinish;
    }

    private void onBuildFinished(boolean aborted, int errorCount, @Nullable CompileContext context,
                                 boolean automake) {
        BuildStart start = buildStart;
        buildStart = null;
        if (aborted || context == null || start == null || project.isDisposed()) return;
        // Completion can arrive on the EDT. Capture callback data here and inspect modules on the pool.
        boolean rebuild = context.isRebuild();
        CompileScope scope = rebuild ? null : context.getCompileScope();
        CompilerMessage[] messages = errorCount > 0
            ? context.getMessages(CompilerMessageCategory.ERROR) : CompilerMessage.EMPTY_ARRAY;
        SmartBuildSnapshotStore.Source source = building.get()
            ? SmartBuildSnapshotStore.Source.SMART
            : automake ? SmartBuildSnapshotStore.Source.AUTOMAKE : SmartBuildSnapshotStore.Source.IDE_BUILD;

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (project.isDisposed()) return;
            if (!rebuild && !isProjectWide(scope)) return;
            List<String> errors = errorCount > 0
                ? CompilationSupport.formatCompilerMessages(project, messages, errorCount)
                : Collections.emptyList();
            BuildFingerprint.Result before = awaitStartFingerprint(start);
            long gen = generation.get();
            BuildFingerprint.Result fp = BuildFingerprint.compute(project);
            if (!shouldRecord(before == null ? null : before.fingerprint(),
                    fp == null ? null : fp.fingerprint(), start.documentEdits(), documentEdits.get())) {
                // Sources edited while the build ran: the verdict belongs to no exact state.
                LOG.info("Smart build verdict not recorded: tree changed during the build (start "
                    + (before == null ? "none" : before.describe()) + ", end "
                    + (fp == null ? "none" : fp.describe()) + ")");
                return;
            }
            SmartBuildSnapshotStore.getInstance(project).record(
                fp.branchKey(), fp.fingerprint(), errors, source, System.currentTimeMillis());
            LOG.info("Smart build snapshot recorded on " + fp.branchLabel() + " (" + source + ", "
                + errors.size() + " errors): " + fp.describe());
            if (generation.get() == gen) {
                fingerprint = fp;
                fingerprintGeneration = gen;
                markVerified(gen, fp, errors, false);
            } else {
                // Repository noise moved the counter; the lookup finds the snapshot just recorded.
                requestLookup(POST_BUILD_RECHECK_MS);
            }
        });
    }

    private static @Nullable BuildFingerprint.Result awaitStartFingerprint(@NotNull BuildStart start) {
        try {
            return start.fingerprint().get(BUILD_START_FINGERPRINT_TIMEOUT_S, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isProjectWide(@Nullable CompileScope scope) {
        if (scope == null) return false;
        return ReadActions.compute(() -> {
            int all = ModuleManager.getInstance(project).getModules().length;
            return all > 0 && scope.getAffectedModules().length >= all;
        });
    }

    private void markVerified(long gen, @NotNull BuildFingerprint.Result fp,
                              @NotNull List<String> errors, boolean restore) {
        verifiedGeneration = gen;
        staleSince = 0L;
        clearErrorsOnMiss = false;
        if (restore) CompilationErrorService.getInstance(project).setErrors(errors);
        long blocking = DiagnosticPathMatcher.filterIgnored(project, errors).size();
        publish(new Status(isEnabled() ? Phase.UP_TO_DATE : Phase.DISABLED, fp.branchLabel(),
            blocking == 0 ? "" : blocking + (blocking == 1 ? " error" : " errors")));
    }

    // ── Push integration ─────────────────────────────────────────────────────

    /**
     * Verdict for a push when the exact working-tree content was already compiled cleanly:
     * an empty list (push may proceed without compiling) or {@code null} (compile).
     * Error verdicts are never reused, so a stale failure can never block a push.
     */
    @Nullable List<String> cachedCleanVerdict() {
        BuildFingerprint.Result fp = BuildFingerprint.compute(project);
        if (fp == null) return null;
        if (!fp.clean() && PrePushCheckerSettings.isStrictSnapshotGuardEnabled(project)) return null;
        long now = System.currentTimeMillis();
        SmartBuildSnapshotStore.Entry entry =
            SmartBuildSnapshotStore.getInstance(project).find(fp.fingerprint(), now);
        logLookup("push lookup", fp, entry, entry == null ? LookupOutcome.MISS : LookupOutcome.HIT);
        if (entry == null) return null;
        long maxAge = TimeUnit.HOURS.toMillis(Registry.intValue(
            "prepushchecker.smartBuild.snapshotMaxAgeHours", DEFAULT_SNAPSHOT_MAX_AGE_HOURS));
        if (now - entry.finishedAt > maxAge) return null;
        if (!entry.isClean()) {
            if (!entry.completeDiagnostics || entry.errorCount != entry.errorList().size()) return null;
            if (!DiagnosticPathMatcher.filterIgnored(project, entry.errorList()).isEmpty()) return null;
        }
        LOG.info("Pre-push check reused a clean build snapshot for " + fp.branchLabel()
            + " (" + entry.source + ", " + (now - entry.finishedAt) / 1000 + "s old)");
        CompilationErrorService.getInstance(project).setErrors(entry.errorList());
        return Collections.emptyList();
    }

    // ── Branch retention ─────────────────────────────────────────────────────

    /** Drops snapshots of local branches that no longer exist; keeps everything else. */
    void pruneDeletedBranches() {
        Map<String, Set<String>> branchesByRoot = new HashMap<>();
        for (GitRepository repository : GitRepositoryManager.getInstance(project).getRepositories()) {
            Set<String> names = new HashSet<>();
            repository.getBranches().getLocalBranches().forEach(branch -> names.add(branch.getName()));
            String current = repository.getCurrentBranchName();
            if (current != null) names.add(current);
            branchesByRoot.put(repository.getRoot().getPath(), names);
        }
        int removed = SmartBuildSnapshotStore.getInstance(project).pruneDeletedBranches(ref -> {
            Set<String> names = branchesByRoot.get(ref.root());
            return names == null || names.contains(ref.branch());
        });
        if (removed > 0) LOG.info("Dropped " + removed + " build snapshot(s) of deleted branches");
    }

    // ── Status ───────────────────────────────────────────────────────────────

    @NotNull Status getStatus() {
        return status;
    }

    void addListener(@NotNull Runnable listener) {
        listeners.add(listener);
    }

    void removeListener(@NotNull Runnable listener) {
        listeners.remove(listener);
    }

    private void publish(@NotNull Status next) {
        if (next.equals(status)) return;
        status = next;
        ApplicationManager.getApplication().invokeLater(() -> {
            for (Runnable listener : listeners) {
                try {
                    listener.run();
                } catch (Exception e) {
                    LOG.warn("Smart build status listener threw", e);
                }
            }
        }, ModalityState.any());
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private boolean needsCheck() {
        return generation.get() != verifiedGeneration;
    }

    private boolean isEnabled() {
        return !project.isDisposed() && PrePushCheckerSettings.isSmartBuildEnabled(project);
    }

    private static long idleMillis() {
        return TimeUnit.SECONDS.toMillis(Registry.intValue("prepushchecker.smartBuild.idleSeconds", 90));
    }

    private boolean isGitBusy() {
        for (GitRepository repository : GitRepositoryManager.getInstance(project).getRepositories()) {
            if (BUSY_GIT_STATES.contains(repository.getState().name())) return true;
        }
        return false;
    }

    private volatile List<String> projectRoots;
    private volatile String lastHeadState = "";

    private @NotNull String currentHeadState() {
        StringBuilder state = new StringBuilder();
        for (GitRepository repository : GitRepositoryManager.getInstance(project).getRepositories()) {
            state.append(repository.getRoot().getPath()).append('=')
                .append(repository.getCurrentBranchName()).append('@')
                .append(repository.getCurrentRevision()).append(';');
        }
        return state.toString();
    }

    /** String prefix test against the project base path and git roots (cached). */
    private boolean isInThisProject(@Nullable String path) {
        if (path == null) return false;
        List<String> roots = projectRoots;
        if (roots == null) {
            List<String> computed = new java.util.ArrayList<>();
            String base = project.getBasePath();
            if (base != null && !base.isBlank()) computed.add(base.replace('\\', '/'));
            for (GitRepository repository : GitRepositoryManager.getInstance(project).getRepositories()) {
                computed.add(repository.getRoot().getPath().replace('\\', '/'));
            }
            roots = List.copyOf(computed);
            projectRoots = roots;
        }
        if (roots.isEmpty()) return true;
        String p = path.replace('\\', '/');
        for (String root : roots) {
            if (p.equals(root) || p.startsWith(root.endsWith("/") ? root : root + "/")) return true;
        }
        return false;
    }

    /** String-only filter: no VFS or index access, safe on any thread and for huge event batches. */
    static boolean isCompileRelevant(@Nullable String path) {
        if (path == null || path.isEmpty()) return false;
        String p = path.replace('\\', '/');
        if (p.contains("/.git/") || p.contains("/.idea/") || p.contains("/node_modules/")
                || p.contains("/target/") || p.contains("/build/") || p.contains("/out/")
                || p.contains("/.gradle/")) {
            return false;
        }
        return PushValidationPaths.isRelevantPath(p);
    }
}
