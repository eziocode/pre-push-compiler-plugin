package com.github.prepushchecker;

import com.intellij.openapi.application.ReadAction;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.Callable;

/** Read-action helper that avoids {@code ReadAction.compute}, deprecated in recent platforms. */
public final class ReadActions {
    private ReadActions() {}

    /** Runs {@code computation} in a read action, retrying if a write action interrupts it. Background threads only. */
    public static <T> T compute(@NotNull Callable<T> computation) {
        return ReadAction.nonBlocking(computation).executeSynchronously();
    }

    /**
     * As {@link #compute}, run once every document of {@code project} is committed, so PSI offsets
     * match document offsets (e.g. reading PSI at the caret while the user types). Background threads only.
     */
    public static <T> T computeCommitted(@NotNull com.intellij.openapi.project.Project project,
                                         @NotNull Callable<T> computation) {
        return ReadAction.nonBlocking(computation).withDocumentsCommitted(project).executeSynchronously();
    }
}
