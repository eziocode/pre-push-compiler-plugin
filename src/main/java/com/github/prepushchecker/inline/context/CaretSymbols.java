package com.github.prepushchecker.inline.context;

import com.github.prepushchecker.commitgen.SensitivePaths;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves what the code around the caret refers to and outlines it: only the references in the
 * caret's scope (its method, capped to a window around the caret), not the whole file. Java targets
 * become class outlines; targets in any other language (Kotlin, …) become the first lines of their
 * declaration. Also the type before {@code receiver.} at the caret (with inherited members, library
 * types included) and the supertypes of the enclosing class. Read action required.
 */
public final class CaretSymbols {

    static final int BEFORE_CHARS = 1_500;
    static final int AFTER_CHARS = 300;
    static final int METHOD_BEFORE_CAP = 3_000;
    static final int MAX_RESOLVES = 120;
    static final int DECLARATION_LINES = 12;
    static final int RECEIVER_MEMBERS = 40;

    /**
     * @param candidates  ranked outlines
     * @param unresolved  capitalised names in scope that resolve to nothing (likely not yet imported)
     * @param memoKey     key for {@link ContextMemo}: scope start plus the identifiers in scope
     */
    public record Result(@NotNull List<ContextBudget.Candidate> candidates, @NotNull List<String> unresolved) {}

    /** The caret's scope: its enclosing method (capped around the caret), else a window. */
    public record Scope(int start, int end, int anchor) {}

    private CaretSymbols() {}

    public static @NotNull Scope scope(@NotNull PsiFile psi, int offset) {
        int length = psi.getTextLength();
        int start = Math.max(0, offset - BEFORE_CHARS);
        int end = Math.min(length, offset + AFTER_CHARS);
        int anchor = -1;
        PsiElement at = psi.findElementAt(Math.max(0, Math.min(offset, length) - 1));
        PsiMethod method = at == null ? null : PsiTreeUtil.getParentOfType(at, PsiMethod.class, false);
        if (method != null) {
            TextRange r = method.getTextRange();
            anchor = r.getStartOffset();
            start = Math.max(r.getStartOffset(), offset - METHOD_BEFORE_CAP);
            end = Math.min(r.getEndOffset(), Math.max(end, offset));
        }
        return new Scope(start, end, anchor);
    }

    public static @NotNull Result collect(@NotNull Project project, @NotNull PsiFile psi, int offset,
                                          @NotNull Scope scope) {
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        Map<PsiElement, Integer> distance = new HashMap<>();
        Set<String> unresolved = new LinkedHashSet<>();
        Set<PsiElement> visited = new HashSet<>();
        int resolves = 0;
        try {
            PsiElement leaf = psi.findElementAt(scope.start());
            while (leaf != null && leaf.getTextRange().getStartOffset() < scope.end() && resolves < MAX_RESOLVES) {
                ProgressManager.checkCanceled();
                PsiElement owner = leaf.getParent();
                if (owner != null && visited.add(owner)) {
                    for (PsiReference ref : owner.getReferences()) {
                        if (resolves++ >= MAX_RESOLVES) break;
                        PsiElement target = ref.resolve();
                        if (target == null) {
                            String name = ref.getCanonicalText();
                            if (!name.isEmpty() && Character.isUpperCase(name.charAt(0)) && name.indexOf('.') < 0) {
                                unresolved.add(name);
                            }
                            continue;
                        }
                        PsiElement shown = shownFor(target);
                        if (shown == null || !inProjectSource(index, shown, psi)) continue;
                        int d = Math.abs(leaf.getTextRange().getStartOffset() - offset);
                        distance.merge(shown, d, Math::min);
                    }
                }
                leaf = PsiTreeUtil.nextLeaf(leaf);
            }
        } catch (IndexNotReadyException e) {
            // dumb mode started: keep what resolved so far
        }

        List<ContextBudget.Candidate> out = new ArrayList<>();
        if (psi instanceof PsiJavaFile) {
            try {
                receiver(psi, offset, out);
                enclosingSupertypes(index, psi, offset, out);
            } catch (IndexNotReadyException ignored) {
                // dumb mode: skip type-based parts
            }
        }
        List<Map.Entry<PsiElement, Integer>> ordered = new ArrayList<>(distance.entrySet());
        ordered.sort(Map.Entry.comparingByValue());
        for (Map.Entry<PsiElement, Integer> e : ordered) {
            ProgressManager.checkCanceled();
            try {
                ContextBudget.Candidate c = outline(e.getKey(), ContextBudget.CARET_SYMBOLS);
                if (c != null) out.add(c);
            } catch (IndexNotReadyException ex) {
                break;
            }
        }
        return new Result(out, List.copyOf(unresolved));
    }

    /** What to show for a resolved target: its Java class, or the target itself for other languages. */
    private static @Nullable PsiElement shownFor(@NotNull PsiElement target) {
        if (target instanceof PsiTypeParameter) return null;
        if (target instanceof PsiClass cls) return cls.getQualifiedName() == null ? null : cls;
        if (target instanceof PsiMember member) {
            PsiClass cls = member.getContainingClass();
            return cls == null || cls.getQualifiedName() == null ? null : cls;
        }
        return target instanceof PsiNamedElement ? target : null;
    }

    private static boolean inProjectSource(@NotNull ProjectFileIndex index, @NotNull PsiElement element,
                                           @NotNull PsiFile current) {
        PsiFile file = element.getContainingFile();
        if (file == null || file.equals(current) || file.getOriginalFile().equals(current)) return false;
        VirtualFile vf = file.getVirtualFile();
        return vf != null && index.isInSourceContent(vf) && !SensitivePaths.isExcluded(vf.getPath());
    }

    private static @Nullable ContextBudget.Candidate outline(@NotNull PsiElement shown, int priority) {
        if (shown instanceof PsiClass cls) {
            return new ContextBudget.Candidate(cls.getQualifiedName(), JavaSignatures.of(cls), priority);
        }
        PsiFile file = shown.getContainingFile();
        if (file == null || file.getVirtualFile() == null) return null;
        String text = shown.getText();
        if (text == null || text.isBlank()) return null;
        String[] lines = text.split("\n", DECLARATION_LINES + 1);
        String cut = lines.length > DECLARATION_LINES
            ? String.join("\n", java.util.Arrays.copyOf(lines, DECLARATION_LINES)) + "\n  …"
            : text;
        int line = file.getViewProvider().getDocument() == null ? 0
            : file.getViewProvider().getDocument().getLineNumber(shown.getTextRange().getStartOffset()) + 1;
        String name = shown instanceof PsiNamedElement n && n.getName() != null ? n.getName() : "declaration";
        return new ContextBudget.Candidate(file.getName() + ":" + line + " " + name, cut, priority);
    }

    /** {@code expr.|} or {@code expr.na|}: the qualifier's type with its inherited members. */
    private static void receiver(@NotNull PsiFile psi, int offset, @NotNull List<ContextBudget.Candidate> out) {
        if (offset <= 0) return;
        PsiElement at = psi.findElementAt(offset - 1);
        PsiReferenceExpression ref = at == null ? null : PsiTreeUtil.getParentOfType(at, PsiReferenceExpression.class, false);
        if (ref == null) return;
        PsiExpression qualifier = ref.getQualifierExpression();
        if (qualifier == null || qualifier.getTextRange().getEndOffset() > offset) return;
        PsiType type = qualifier.getType();
        if (!(type instanceof PsiClassType classType)) return;
        PsiClass cls = classType.resolve();
        if (cls == null || cls instanceof PsiTypeParameter || cls.getQualifiedName() == null) return;
        String qn = cls.getQualifiedName();
        if (qn.startsWith("java.") || qn.startsWith("javax.") || qn.startsWith("kotlin.")) return; // the model knows these
        out.add(new ContextBudget.Candidate(qn, JavaSignatures.withInherited(cls, RECEIVER_MEMBERS), ContextBudget.RECEIVER));
    }

    /** Project supertypes of the class around the caret: what {@code super.}, overrides and fields come from. */
    private static void enclosingSupertypes(@NotNull ProjectFileIndex index, @NotNull PsiFile psi, int offset,
                                            @NotNull List<ContextBudget.Candidate> out) {
        PsiElement at = psi.findElementAt(Math.max(0, offset - 1));
        PsiClass enclosing = at == null ? null : PsiTreeUtil.getParentOfType(at, PsiClass.class, false);
        if (enclosing == null) return;
        for (PsiClass sup : enclosing.getSupers()) {
            if (sup.getQualifiedName() == null || !inProjectSource(index, sup, psi)) continue;
            out.add(new ContextBudget.Candidate(sup.getQualifiedName(), JavaSignatures.of(sup), ContextBudget.ENCLOSING_TYPES));
        }
    }
}
