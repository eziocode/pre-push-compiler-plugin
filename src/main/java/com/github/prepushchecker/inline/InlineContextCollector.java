package com.github.prepushchecker.inline;

import com.github.prepushchecker.ReadActions;
import com.github.prepushchecker.commitgen.SensitivePaths;
import com.github.prepushchecker.inline.context.CaretSymbols;
import com.github.prepushchecker.inline.context.ContextBudget;
import com.github.prepushchecker.inline.context.ContextMemo;
import com.github.prepushchecker.inline.context.LocalScope;
import com.github.prepushchecker.inline.context.NameLookup;
import com.github.prepushchecker.inline.context.RecentEdits;
import com.github.prepushchecker.inline.context.RecentFiles;
import com.github.prepushchecker.inline.context.SimilarSnippets;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Gathers what one inline suggestion needs, without sending the whole project: the current file
 * around the caret (line-aligned, plus its import header), outlines of what the code at the caret
 * refers to (resolved through PSI in the caret's scope only, memoized while the scope's identifiers
 * stay the same), project classes matching a name being typed (class-name index), the windows of
 * recently used files most similar to the caret's code, and recently edited regions. Everything
 * related shares {@code contextChars}, most useful first.
 */
public final class InlineContextCollector {
    static final int PREFIX_CHARS = 4000;
    static final int SUFFIX_CHARS = 1000;
    static final int SIMILAR_FILES = 12;
    static final int SIMILAR_HITS = 2;
    static final int EDIT_REGIONS = 3;
    static final int EDIT_CONTEXT_LINES = 1;
    static final int EDIT_MAX_LINES = 12;

    private static final ContextMemo<CaretSymbols.Result> MEMO = new ContextMemo<>();

    private InlineContextCollector() {}

    /** Background thread only. Returns {@code null} for sensitive files or an out-of-range offset. */
    public static @Nullable InlineContext collect(@NotNull Project project, @NotNull VirtualFile file,
                                                  @NotNull Document document, int offset,
                                                  @NotNull InlineSuggestSettings.State s) {
        return collect(project, file, document, offset, s, null);
    }

    /** As above, with the regions the user edited recently ({@code null}: none). */
    public static @Nullable InlineContext collect(@NotNull Project project, @NotNull VirtualFile file,
                                                  @NotNull Document document, int offset,
                                                  @NotNull InlineSuggestSettings.State s,
                                                  @Nullable RecentEdits recentEdits) {
        return ReadActions.computeCommitted(project,
            () -> collectInReadAction(project, file, document, offset, s, recentEdits));
    }

    /** Forgets memoized symbol context (settings changed, tests). */
    static void clearMemo() {
        MEMO.clear();
    }

    private static @Nullable InlineContext collectInReadAction(Project project, VirtualFile file, Document document,
                                                               int offset, InlineSuggestSettings.State s,
                                                               @Nullable RecentEdits recentEdits) {
        int length = document.getTextLength();
        if (offset < 0 || offset > length) return null;
        if (SensitivePaths.isExcluded(file.getPath())) return null;

        CharSequence text = document.getImmutableCharSequence();
        String prefix = LocalScope.prefix(text, offset, PREFIX_CHARS);
        String suffix = LocalScope.suffix(text, offset, SUFFIX_CHARS);
        int prefixStart = offset - prefix.length();
        String header = LocalScope.header(text, prefixStart);
        String indent = LocalScope.indentUnit(prefix.length() > 2000 ? prefix.substring(prefix.length() - 2000) : prefix);

        PsiFile psi = PsiManager.getInstance(project).findFile(file);
        String language = psi != null ? psi.getLanguage().getID() : file.getFileType().getName();
        String path = relativePath(project, file);

        List<InlineContext.Snippet> related = List.of();
        List<InlineContext.Snippet> edits = List.of();
        if (s.useProjectContext && s.contextChars > 0) {
            int editBudget = Math.min(1_500, s.contextChars / 5);
            int fromLine = document.getLineNumber(prefixStart);
            int toLine = document.getLineNumber(Math.min(length, offset + suffix.length()));
            edits = recentEdits == null ? List.of()
                : editSnippets(project, file, fromLine, toLine, recentEdits.snapshot(), editBudget);
            int used = edits.stream().mapToInt(e -> e.text().length()).sum();

            List<ContextBudget.Candidate> candidates = new ArrayList<>();
            if (psi != null && !DumbService.isDumb(project)) {
                CaretSymbols.Scope scope = CaretSymbols.scope(psi, offset);
                String key = ContextMemo.key(file.getPath(), scope.anchor(), identifiersHash(text, scope, offset));
                CaretSymbols.Result symbols = MEMO.get(key);
                if (symbols == null) {
                    symbols = CaretSymbols.collect(project, psi, offset, scope);
                    MEMO.put(key, symbols);
                }
                candidates.addAll(symbols.candidates());
                candidates.addAll(NameLookup.collect(project, NameLookup.typedClassName(prefix), symbols.unresolved()));
            }
            candidates.addAll(similar(project, file, prefix));
            related = ContextBudget.allocate(candidates, s.contextChars - used);
        }
        return new InlineContext(path, language, prefix, suffix, related, header, edits, indent);
    }

    /** Hash of the identifiers in the caret's scope, leaving out the one being typed at the caret. */
    static int identifiersHash(@NotNull CharSequence text, @NotNull CaretSymbols.Scope scope, int offset) {
        int tokenStart = offset;
        while (tokenStart > scope.start() && Character.isJavaIdentifierPart(text.charAt(tokenStart - 1))) tokenStart--;
        Set<String> ids = new TreeSet<>(SimilarSnippets.tokens(text.subSequence(scope.start(), Math.max(scope.start(), tokenStart))));
        int end = Math.max(offset, scope.end());
        ids.addAll(SimilarSnippets.tokens(text.subSequence(offset, Math.min(text.length(), end))));
        return ids.hashCode();
    }

    /** Best-matching windows of recently used files of the same language family. */
    private static @NotNull List<ContextBudget.Candidate> similar(Project project, VirtualFile current, String prefix) {
        Set<String> query = SimilarSnippets.query(prefix);
        if (query.isEmpty()) return List.of();
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        FileDocumentManager docs = FileDocumentManager.getInstance();
        List<SimilarSnippets.Hit> hits = new ArrayList<>();
        java.util.Map<String, VirtualFile> byPath = new java.util.HashMap<>();
        int scanned = 0;
        for (VirtualFile vf : RecentFiles.getInstance(project).mostRecentFirst()) {
            ProgressManager.checkCanceled();
            if (scanned >= SIMILAR_FILES) break;
            if (vf.equals(current) || vf.getFileType().isBinary() || !index.isInContent(vf)) continue;
            if (!sameFamily(current.getExtension(), vf.getExtension()) || SensitivePaths.isExcluded(vf.getPath())) continue;
            Document doc = docs.getDocument(vf);
            if (doc == null) continue;
            scanned++;
            byPath.put(vf.getPath(), vf);
            SimilarSnippets.Hit hit = SimilarSnippets.best(vf.getPath(), doc.getModificationStamp(),
                doc.getImmutableCharSequence(), query);
            if (hit != null) hits.add(hit);
        }
        List<ContextBudget.Candidate> out = new ArrayList<>();
        for (SimilarSnippets.Hit h : SimilarSnippets.top(hits, SIMILAR_HITS)) {
            VirtualFile vf = byPath.get(h.path());
            String rel = vf == null ? h.path() : relativePath(project, vf);
            out.add(new ContextBudget.Candidate(rel + ":" + (h.startLine() + 1) + "-" + (h.endLine() + 1),
                h.text(), ContextBudget.SIMILAR));
        }
        return out;
    }

    /** Recently edited regions away from the caret's window, newest first, as they read now. */
    private static @NotNull List<InlineContext.Snippet> editSnippets(Project project, VirtualFile current,
                                                                     int windowFrom, int windowTo,
                                                                     List<RecentEdits.Region> regions, int budget) {
        List<InlineContext.Snippet> out = new ArrayList<>();
        int remaining = budget;
        FileDocumentManager docs = FileDocumentManager.getInstance();
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        for (RecentEdits.Region r : regions) {
            if (out.size() >= EDIT_REGIONS || remaining <= 0) break;
            boolean here = r.path().equals(current.getUrl());
            if (here && r.startLine() <= windowTo && r.endLine() >= windowFrom) continue; // already in the prefix/suffix
            VirtualFile vf = here ? current : com.intellij.openapi.vfs.VirtualFileManager.getInstance().findFileByUrl(r.path());
            if (vf == null || !vf.isValid() || !index.isInContent(vf) || SensitivePaths.isExcluded(vf.getPath())) continue;
            Document doc = docs.getDocument(vf);
            if (doc == null || doc.getLineCount() == 0) continue;
            int from = Math.max(0, r.startLine() - EDIT_CONTEXT_LINES);
            int to = Math.min(doc.getLineCount() - 1, Math.min(r.endLine() + EDIT_CONTEXT_LINES, from + EDIT_MAX_LINES - 1));
            if (from > to) continue;
            String body = doc.getImmutableCharSequence()
                .subSequence(doc.getLineStartOffset(from), doc.getLineEndOffset(to)).toString();
            if (body.isBlank() || body.length() > remaining) continue;
            out.add(new InlineContext.Snippet(relativePath(project, vf) + ":" + (from + 1) + "-" + (to + 1), body));
            remaining -= body.length();
        }
        return out;
    }

    private static final List<Set<String>> FAMILIES = List.of(
        Set.of("java", "kt", "kts", "groovy", "scala"),
        Set.of("js", "jsx", "ts", "tsx", "mjs", "cjs", "vue", "svelte"),
        Set.of("c", "h", "cc", "cpp", "cxx", "hpp", "hh", "m", "mm"),
        Set.of("py", "pyi"));

    /** Same extension, or both in one language family (Java/Kotlin, JS/TS, C/C++, Python). */
    static boolean sameFamily(@Nullable String a, @Nullable String b) {
        if (a == null || b == null) return false;
        String x = a.toLowerCase(Locale.ROOT);
        String y = b.toLowerCase(Locale.ROOT);
        if (x.equals(y)) return true;
        for (Set<String> f : FAMILIES) if (f.contains(x) && f.contains(y)) return true;
        return false;
    }

    static String relativePath(Project project, VirtualFile file) {
        String base = project.getBasePath();
        String path = file.getPath();
        if (base != null && path.startsWith(base + "/")) return path.substring(base.length() + 1);
        return file.getName();
    }
}
