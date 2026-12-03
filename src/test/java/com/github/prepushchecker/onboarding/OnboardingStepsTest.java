package com.github.prepushchecker.onboarding;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class OnboardingStepsTest extends BasePlatformTestCase {

    private int saved;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        saved = OnboardingState.getInstance().getState().seenRevision;
        OnboardingState.getInstance().getState().seenRevision = 0;
        OnboardingState.getInstance().release();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            OnboardingState.getInstance().getState().seenRevision = saved;
            OnboardingState.getInstance().release();
        } finally {
            super.tearDown();
        }
    }

    public void testNewUserSeesEveryStep() {
        assertEquals(OnboardingSteps.all(), OnboardingSteps.pending(0));
        assertFalse(OnboardingSteps.all().isEmpty());
    }

    public void testSeenUserSeesNothing() {
        assertEquals(List.of(), OnboardingSteps.pending(OnboardingSteps.CURRENT_REVISION));
    }

    public void testCurrentRevisionMatchesSteps() {
        int max = OnboardingSteps.all().stream().mapToInt(OnboardingSteps.Step::sinceRevision).max().orElse(0);
        assertEquals(max, OnboardingSteps.CURRENT_REVISION);
    }

    public void testOnlyStepsNewerThanSeenAreShown() {
        for (OnboardingSteps.Step s : OnboardingSteps.pending(OnboardingSteps.CURRENT_REVISION - 1)) {
            assertEquals(OnboardingSteps.CURRENT_REVISION, s.sinceRevision());
        }
    }

    public void testStepIdsAreUnique() {
        Set<String> ids = new HashSet<>();
        for (OnboardingSteps.Step s : OnboardingSteps.all()) assertTrue(s.id(), ids.add(s.id()));
    }

    public void testClaimIsSingleShotAndSeenPersists() {
        OnboardingState state = OnboardingState.getInstance();
        assertFalse(state.claimPending().isEmpty());
        assertTrue("a second project must not open a second tour", state.claimPending().isEmpty());
        state.markSeen();
        assertEquals(OnboardingSteps.CURRENT_REVISION, state.seenRevision());
        assertTrue("seen: nothing left to show", state.claimPending().isEmpty());
    }

    public void testReleasedClaimCanBeClaimedAgain() {
        OnboardingState state = OnboardingState.getInstance();
        assertFalse(state.claimPending().isEmpty());
        state.release();
        assertFalse(state.claimPending().isEmpty());
        assertEquals(0, state.seenRevision());
    }
}
