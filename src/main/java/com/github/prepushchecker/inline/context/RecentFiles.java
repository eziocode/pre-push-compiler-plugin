package com.github.prepushchecker.inline.context;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The files the user looked at last in this project, most recent first. Fed by
 * {@link Listener} (declared in plugin.xml, so history starts with the project, not with the first
 * suggestion); open tabs fill in when history is short.
 */
@Service(Service.Level.PROJECT)
public final class RecentFiles {

    static final int CAPACITY = 30;

    private final Project project;
    private final LinkedHashSet<VirtualFile> files = new LinkedHashSet<>();

    public RecentFiles(@NotNull Project project) {
        this.project = project;
    }

    public static @NotNull RecentFiles getInstance(@NotNull Project project) {
        return project.getService(RecentFiles.class);
    }

    public synchronized void touch(@NotNull VirtualFile file) {
        files.remove(file);
        files.add(file);
        if (files.size() > CAPACITY) {
            VirtualFile oldest = files.iterator().next();
            files.remove(oldest);
        }
    }

    /**
     * Most recent first, then open tabs not yet in the history; invalid files skipped.
     * Any thread (FileEditorManager.getOpenFiles is thread-safe).
     */
    public @NotNull List<VirtualFile> mostRecentFirst() {
        List<VirtualFile> out;
        synchronized (this) {
            out = new ArrayList<>(files);
        }
        java.util.Collections.reverse(out);
        LinkedHashSet<VirtualFile> all = new LinkedHashSet<>(out);
        if (!project.isDisposed()) {
            for (VirtualFile open : FileEditorManager.getInstance(project).getOpenFiles()) all.add(open);
        }
        List<VirtualFile> valid = new ArrayList<>();
        for (VirtualFile f : all) if (f.isValid() && !f.isDirectory()) valid.add(f);
        return valid;
    }

    /** Records every editor tab the user switches to. */
    public static final class Listener implements FileEditorManagerListener {
        private final Project project;

        public Listener(@NotNull Project project) {
            this.project = project;
        }

        @Override
        public void selectionChanged(@NotNull FileEditorManagerEvent event) {
            VirtualFile file = event.getNewFile();
            if (file != null && !project.isDisposed()) getInstance(project).touch(file);
        }
    }
}
