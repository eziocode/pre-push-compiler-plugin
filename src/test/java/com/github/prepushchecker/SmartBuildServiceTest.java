package com.github.prepushchecker;

import com.intellij.compiler.impl.ProjectCompileScope;
import com.intellij.compiler.server.BuildManagerListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.compiler.CompileScope;
import com.intellij.openapi.compiler.CompilerTopics;
import com.intellij.openapi.compiler.DummyCompileContext;
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class SmartBuildServiceTest extends BasePlatformTestCase {
    public void testAutomakeOnEdtReadsAffectedModulesInBackground() throws Exception {
        assertBackgroundScopeRead(true);
    }

    public void testCompilationFinishedOnEdtReadsAffectedModulesInBackground() throws Exception {
        assertBackgroundScopeRead(false);
    }

    private void assertBackgroundScopeRead(boolean automake) throws Exception {
        var app = ApplicationManager.getApplication();
        assertTrue(app.isDispatchThread());
        SmartBuildService.getInstance(getProject()).start();

        var backgroundRead = new CompletableFuture<Boolean>();
        CompileScope scope = new ProjectCompileScope(getProject()) {
            @Override
            public Module[] getAffectedModules() {
                backgroundRead.complete(!app.isDispatchThread() && app.isReadAccessAllowed());
                return Module.EMPTY_ARRAY;
            }
        };
        var context = new DummyCompileContext(getProject()) {
            @Override
            public CompileScope getCompileScope() {
                return scope;
            }
        };
        app.getMessageBus().syncPublisher(BuildManagerListener.TOPIC)
            .buildStarted(getProject(), UUID.randomUUID(), automake);
        var publisher = getProject().getMessageBus().syncPublisher(CompilerTopics.COMPILATION_STATUS);
        if (automake) {
            publisher.automakeCompilationFinished(0, 0, context);
        } else {
            publisher.compilationFinished(false, 0, 0, context);
        }

        assertTrue("Expected affected modules to be read under a background read lock",
            PlatformTestUtil.waitForFuture(backgroundRead, 10_000));
    }

    public void testVerdictRecordedWhenOnlyRepositoryNoiseHappened() {
        // Same content at start and end, no editor edits: record, whatever the generation did.
        assertTrue(SmartBuildService.shouldRecord("abc", "abc", 3, 3));
        // Content changed (edit kept, or checkout during the build).
        assertFalse(SmartBuildService.shouldRecord("abc", "def", 3, 3));
        // Edited and reverted mid-build: the build may have compiled the intermediate text.
        assertFalse(SmartBuildService.shouldRecord("abc", "abc", 3, 4));
        // No fingerprint at either end.
        assertFalse(SmartBuildService.shouldRecord(null, null, 0, 0));
        assertFalse(SmartBuildService.shouldRecord("abc", null, 0, 0));
    }

    public void testLookupDeferredWhileDumbOrSyncing() {
        long now = 1_000_000L;
        assertNotNull(SmartBuildService.lookupBlocker(true, 0, 0L, now));
        assertNotNull(SmartBuildService.lookupBlocker(false, 1, now - 5_000L, now));
        assertNull(SmartBuildService.lookupBlocker(false, 0, 0L, now));
        // An import that never reported its end stops blocking eventually.
        assertNull(SmartBuildService.lookupBlocker(false, 1, now - 11 * 60_000L, now));
    }

    public void testImportEndAndRootsChangeRequestLookup() throws Exception {
        SmartBuildService service = SmartBuildService.getInstance(getProject());
        service.start();

        int before = service.lookupRequests.get();
        var importPublisher = getProject().getMessageBus().syncPublisher(ProjectDataImportListener.TOPIC);
        importPublisher.onImportStarted(getProject().getBasePath());
        assertEquals("starting an import does not look up", before, service.lookupRequests.get());
        importPublisher.onImportFinished(getProject().getBasePath());
        assertTrue("import end must request a lookup", service.lookupRequests.get() > before);

        int beforeRoots = service.lookupRequests.get();
        VirtualFile dir = myFixture.getTempDirFixture().findOrCreateDir("extraSrc");
        PsiTestUtil.addSourceRoot(getModule(), dir);
        try {
            assertTrue("rootsChanged must request a lookup", service.lookupRequests.get() > beforeRoots);
        } finally {
            PsiTestUtil.removeSourceRoot(getModule(), dir);
        }
    }

    public void testRacedHitIsRetriedNotDropped() {
        assertEquals(SmartBuildService.LookupOutcome.HIT, SmartBuildService.classifyLookup(true, 5, 5));
        assertEquals(SmartBuildService.LookupOutcome.RACED_HIT, SmartBuildService.classifyLookup(true, 5, 6));
        assertEquals(SmartBuildService.LookupOutcome.MISS, SmartBuildService.classifyLookup(false, 5, 6));
    }

    public void testSnapshotRetentionIsOneWeek() {
        assertEquals(168, SmartBuildService.DEFAULT_SNAPSHOT_MAX_AGE_HOURS);
        assertEquals(168, com.intellij.openapi.util.registry.Registry.intValue(
            "prepushchecker.smartBuild.snapshotMaxAgeHours", -1));
    }
}
