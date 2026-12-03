package com.github.prepushchecker.inline.context;

import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;

/** Compact, body-free outlines of Java classes for the prompt. Read action required. */
public final class JavaSignatures {

    private JavaSignatures() {}

    /** Header, fields (private ones too) and non-private methods declared in {@code cls}. */
    public static @NotNull String of(@NotNull PsiClass cls) {
        StringBuilder sb = new StringBuilder(header(cls)).append(" {\n");
        for (PsiField f : cls.getFields()) {
            if (!f.isPhysical()) continue; // implicit (e.g. record component) fields duplicate the header
            sb.append("  ").append(field(f)).append(";\n");
        }
        for (PsiMethod m : cls.getMethods()) {
            if (!m.isPhysical() || m.hasModifierProperty(PsiModifier.PRIVATE)) continue;
            sb.append("  ").append(method(m)).append(";\n");
        }
        return sb.append("}").toString();
    }

    /**
     * Header plus the public/protected methods {@code cls} offers, inherited ones included (those of
     * {@code java.lang.Object} left out), at most {@code max}: what can follow {@code receiver.}.
     */
    public static @NotNull String withInherited(@NotNull PsiClass cls, int max) {
        StringBuilder sb = new StringBuilder(header(cls)).append(" {\n");
        Set<String> seen = new LinkedHashSet<>();
        int n = 0;
        for (PsiField f : cls.getAllFields()) {
            if (n >= max) break;
            if (f.hasModifierProperty(PsiModifier.PRIVATE) || !seen.add("f:" + f.getName())) continue;
            sb.append("  ").append(field(f)).append(";\n");
            n++;
        }
        for (PsiMethod m : cls.getAllMethods()) {
            if (n >= max) break;
            PsiClass owner = m.getContainingClass();
            if (owner != null && "java.lang.Object".equals(owner.getQualifiedName())) continue;
            if (m.isConstructor() || m.hasModifierProperty(PsiModifier.PRIVATE)) continue;
            String sig = method(m);
            if (!seen.add(sig)) continue;
            sb.append("  ").append(sig).append(";\n");
            n++;
        }
        return sb.append("}").toString();
    }

    static @NotNull String field(@NotNull PsiField f) {
        String mods = f.getModifierList() == null ? "" : collapse(f.getModifierList().getText());
        return (mods.isEmpty() ? "" : mods + " ") + f.getType().getPresentableText() + " " + f.getName();
    }

    public static @NotNull String method(@NotNull PsiMethod m) {
        StringBuilder line = new StringBuilder();
        String mods = collapse(m.getModifierList().getText());
        if (!mods.isEmpty()) line.append(mods).append(' ');
        if (m.getReturnType() != null) line.append(m.getReturnType().getPresentableText()).append(' ');
        line.append(m.getName()).append(collapse(m.getParameterList().getText()));
        String throwsList = collapse(m.getThrowsList().getText());
        if (!throwsList.isEmpty()) line.append(' ').append(throwsList);
        return line.toString();
    }

    public static @NotNull String header(@NotNull PsiClass cls) {
        StringBuilder sb = new StringBuilder();
        if (cls.getModifierList() != null && !cls.getModifierList().getText().isEmpty()) {
            sb.append(collapse(cls.getModifierList().getText())).append(' ');
        }
        sb.append(cls.isInterface() ? (cls.isAnnotationType() ? "@interface " : "interface ")
            : cls.isEnum() ? "enum " : cls.isRecord() ? "record " : "class ");
        sb.append(cls.getName());
        if (cls.getTypeParameterList() != null) sb.append(collapse(cls.getTypeParameterList().getText()));
        if (cls.getRecordHeader() != null) sb.append(collapse(cls.getRecordHeader().getText()));
        if (cls.getExtendsList() != null && cls.getExtendsList().getTextLength() > 0) {
            sb.append(' ').append(collapse(cls.getExtendsList().getText()));
        }
        if (cls.getImplementsList() != null && cls.getImplementsList().getTextLength() > 0) {
            sb.append(' ').append(collapse(cls.getImplementsList().getText()));
        }
        return sb.toString();
    }

    static @NotNull String collapse(@Nullable String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }
}
