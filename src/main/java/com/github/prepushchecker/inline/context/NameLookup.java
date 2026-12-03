package com.github.prepushchecker.inline.context;

import com.github.prepushchecker.commitgen.SensitivePaths;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiShortNamesCache;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whole-project lookup through the IDE's own class-name index, at zero token cost: the class name
 * being typed at the caret ({@code new OrderSer|}) and names in scope that do not resolve yet
 * (not imported) are matched against project classes, whose outlines then go into the prompt.
 * Read action required; skipped in dumb mode by the caller.
 */
public final class NameLookup {

    static final int MAX_CLASSES = 4;
    static final int MAX_MEMBERS = 15;
    static final int MIN_PREFIX = 3;
    static final long NAMES_TTL_MS = 60_000;
    private static final Pattern TYPED_CLASS = Pattern.compile("([A-Z][A-Za-z0-9_]*)$");

    private record Names(String[] names, long at) {}

    private static final Map<Project, Names> NAMES = new WeakHashMap<>();

    private NameLookup() {}

    /** The capitalised identifier right before the caret, or "" (pure). */
    public static @NotNull String typedClassName(@NotNull String prefix) {
        Matcher m = TYPED_CLASS.matcher(prefix);
        if (!m.find()) return "";
        String name = m.group(1);
        int start = m.start(1);
        if (start > 0 && Character.isJavaIdentifierPart(prefix.charAt(start - 1))) return ""; // fooBar, not a type
        return name.length() >= MIN_PREFIX ? name : "";
    }

    public static @NotNull List<ContextBudget.Candidate> collect(@NotNull Project project, @NotNull String typed,
                                                                 @NotNull Collection<String> unresolved) {
        List<ContextBudget.Candidate> out = new ArrayList<>();
        if (typed.isEmpty() && unresolved.isEmpty()) return out;
        try {
            PsiShortNamesCache cache = PsiShortNamesCache.getInstance(project);
            GlobalSearchScope scope = GlobalSearchScope.projectScope(project);
            Set<String> names = new LinkedHashSet<>(unresolved);
            if (!typed.isEmpty()) {
                for (String n : allNames(project, cache)) {
                    if (names.size() >= MAX_CLASSES + unresolved.size()) break;
                    if (n.startsWith(typed) && !n.equals(typed)) names.add(n);
                }
                names.add(typed);
            }
            int added = 0;
            for (String name : names) {
                ProgressManager.checkCanceled();
                if (added >= MAX_CLASSES) break;
                for (PsiClass cls : cache.getClassesByName(name, scope)) {
                    VirtualFile vf = cls.getContainingFile() == null ? null : cls.getContainingFile().getVirtualFile();
                    if (cls.getQualifiedName() == null || vf == null || SensitivePaths.isExcluded(vf.getPath())) continue;
                    out.add(new ContextBudget.Candidate(cls.getQualifiedName(), brief(cls), ContextBudget.NAME_LOOKUP));
                    added++;
                    break;
                }
            }
        } catch (IndexNotReadyException e) {
            // dumb mode began: nothing from the index this time
        }
        return out;
    }

    /** Header plus the first public members: enough to write {@code new X(…)} or call it. */
    static @NotNull String brief(@NotNull PsiClass cls) {
        StringBuilder sb = new StringBuilder(JavaSignatures.header(cls)).append(" {\n");
        int n = 0;
        for (PsiMethod m : cls.getMethods()) {
            if (n >= MAX_MEMBERS) {
                sb.append("  …\n");
                break;
            }
            if (!m.isPhysical() || !m.hasModifierProperty(PsiModifier.PUBLIC)) continue;
            sb.append("  ").append(JavaSignatures.method(m)).append(";\n");
            n++;
        }
        return sb.append("}").toString();
    }

    /** All class short names, refreshed at most once a minute per project. */
    private static String @NotNull [] allNames(@NotNull Project project, @NotNull PsiShortNamesCache cache) {
        long now = System.currentTimeMillis();
        synchronized (NAMES) {
            Names cached = NAMES.get(project);
            if (cached != null && now - cached.at() < NAMES_TTL_MS) return cached.names();
        }
        String[] names = cache.getAllClassNames();
        synchronized (NAMES) {
            NAMES.put(project, new Names(names, now));
        }
        return names;
    }
}
