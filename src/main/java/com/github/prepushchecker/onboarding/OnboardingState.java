package com.github.prepushchecker.onboarding;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Which onboarding revision this user has seen. Application level and roamable, so the tour is
 * shown once per user, not per project or machine, and again only when new steps are added.
 */
@State(name = "PrePushOnboarding", storages = @Storage("prePushOnboarding.xml"))
public final class OnboardingState implements PersistentStateComponent<OnboardingState.Data> {

    public static final class Data {
        /** Highest {@link OnboardingSteps.Step#sinceRevision()} the user finished or skipped. */
        public int seenRevision;
    }

    private Data data = new Data();
    /** A tour is on screen: a second project opening at the same time must not show another. */
    private final AtomicBoolean showing = new AtomicBoolean();

    public static @NotNull OnboardingState getInstance() {
        return ApplicationManager.getApplication().getService(OnboardingState.class);
    }

    @Override
    public @NotNull Data getState() {
        return data;
    }

    @Override
    public void loadState(@NotNull Data state) {
        data = state;
    }

    public int seenRevision() {
        return data.seenRevision;
    }

    /**
     * The steps this user has not seen, claimed for one tour; empty when there are none or a tour
     * is already showing. The claim ends with {@link #markSeen()}.
     */
    public @NotNull List<OnboardingSteps.Step> claimPending() {
        List<OnboardingSteps.Step> pending = OnboardingSteps.pending(data.seenRevision);
        if (pending.isEmpty() || !showing.compareAndSet(false, true)) return List.of();
        return pending;
    }

    /** The claimed tour was never shown (its project closed first): another project may show it. */
    public void release() {
        showing.set(false);
    }

    /** Finished, skipped or closed: do not show these steps again. */
    public void markSeen() {
        data.seenRevision = Math.max(data.seenRevision, OnboardingSteps.CURRENT_REVISION);
        showing.set(false);
    }
}
