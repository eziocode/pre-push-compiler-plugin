package com.github.prepushchecker.commitgen;

import junit.framework.TestCase;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class CommitMessageValidatorTest extends TestCase {

    private static final CommitMessageValidator.Rules CONVENTIONAL_72 = new CommitMessageValidator.Rules(72, "", true);

    public void testCompliantMessageHasNoViolations() {
        assertEquals(List.of(), CommitMessageValidator.violations("feat(inline): add caret context\n\nBody.", CONVENTIONAL_72));
        assertEquals(List.of(), CommitMessageValidator.violations("fix!: drop old flag", CONVENTIONAL_72));
    }

    public void testLongSubjectAndWrongShape() {
        String subject = "Added a really long subject line that keeps going well past the configured limit of chars";
        List<String> v = CommitMessageValidator.violations(subject, CONVENTIONAL_72);
        assertEquals(2, v.size());
        assertTrue(v.get(0), v.get(0).contains("at most 72"));
        assertTrue(v.get(1), v.get(1).contains("Conventional Commits"));
    }

    public void testRulesFileTurnsConventionalCheckOff() {
        assertEquals(List.of(), CommitMessageValidator.violations("Added thing", new CommitMessageValidator.Rules(72, "", false)));
    }

    public void testPrefixIsFixedLocallyThenChecked() {
        CommitMessageValidator.Rules rules = new CommitMessageValidator.Rules(72, "[PROJ-12]", true);
        String fixed = CommitMessageValidator.autoFix("feat: add x", rules);
        assertEquals("[PROJ-12] feat: add x", fixed);
        assertEquals(List.of(), CommitMessageValidator.violations(fixed, rules));
        assertEquals(fixed, CommitMessageValidator.autoFix(fixed, rules)); // idempotent
        assertEquals("PROJ-1: feat: y", CommitMessageValidator.autoFix("feat: y", new CommitMessageValidator.Rules(0, "PROJ-1: ", false)));
    }

    public void testFencesAndTrailers() {
        List<String> v = CommitMessageValidator.violations("```\nfix: a\n```\n\nCo-Authored-By: x", CommitMessageValidator.Rules.NONE);
        assertTrue(v.toString(), v.stream().anyMatch(s -> s.contains("code fences")));
        assertTrue(v.toString(), v.stream().anyMatch(s -> s.contains("trailers")));
    }

    public void testRepairPromptListsBreaks() {
        String p = CommitMessageValidator.repairPrompt("DIFF", "bad subject", List.of("rule A", "rule B"));
        assertTrue(p.startsWith("DIFF"));
        assertTrue(p.contains("bad subject"));
        assertTrue(p.contains("- rule A\n- rule B"));
    }

    // ── generateValid: one repair call, never an error for a rule miss ─────────

    private static final class Scripted implements CommitMessageProvider {
        final List<String> answers;
        final List<AiRequest> seen = new ArrayList<>();

        Scripted(String... answers) {
            this.answers = new ArrayList<>(List.of(answers));
        }

        @Override
        public @NotNull String generate(@NotNull AiRequest request) {
            seen.add(request);
            return answers.remove(0);
        }

        @Override
        public @NotNull Id id() {
            return Id.OPENAI;
        }
    }

    private static CommitMessagePromptBuilder.Prompt prompt() {
        return new CommitMessagePromptBuilder.Prompt("SYS", "DIFF", CONVENTIONAL_72);
    }

    public void testValidFirstAnswerMakesOneCall() throws Exception {
        Scripted p = new Scripted("fix: a");
        assertEquals("fix: a", CommitMessageGeneratorService.generateValid(p, prompt(), null));
        assertEquals(1, p.seen.size());
    }

    public void testRuleBreakGetsOneRepairCall() throws Exception {
        Scripted p = new Scripted("Fixed the thing", "fix: the thing");
        assertEquals("fix: the thing", CommitMessageGeneratorService.generateValid(p, prompt(), null));
        assertEquals(2, p.seen.size());
        assertTrue(p.seen.get(1).user().contains("Fixed the thing"));
        assertTrue(p.seen.get(1).user().contains("Conventional Commits"));
    }

    public void testWorseRepairKeepsFirstAnswer() throws Exception {
        String longSubject = "Fixed " + "x".repeat(80);
        Scripted p = new Scripted("Fixed it", longSubject);
        assertEquals("Fixed it", CommitMessageGeneratorService.generateValid(p, prompt(), null));
    }
}
