package com.github.prepushchecker.commitgen;

import org.jetbrains.annotations.NotNull;

/**
 * Contract that every AI back-end must implement.
 * Each provider receives a fully-assembled system prompt and a user prompt
 * (the git diff) and returns the raw generated commit message text.
 */
public interface CommitMessageProvider {

    enum Id {
        INTELLIJ_AI("JetBrains AI (Connected AI Apps)"),
        OPENAI("OpenAI (GPT-4o)"),
        ANTHROPIC("Anthropic (Claude)"),
        GEMINI("Google Gemini"),
        OLLAMA("Ollama (Local)"),
        CODEX_CLI("Codex CLI (codex exec — uses codex login)"),
        GH_COPILOT("GitHub Copilot (gh auth)"),
        LLM_CLI("llm CLI (multi-provider)"),
        CLAUDE_CLI("Claude Code CLI (claude -p — uses claude login)"),
        CUSTOM_CLI("Other local CLI (gemini, cursor-agent, custom, …)");

        private final String displayName;

        Id(String displayName) { this.displayName = displayName; }

        public String displayName() { return displayName; }

        @Override
        public String toString() { return displayName; }
    }

    /**
     * Generates a commit message.
     *
     * @param systemPrompt the rules/instruction preamble
     * @param userPrompt   the git diff content
     * @return trimmed commit message text
     * @throws Exception on network, auth, subprocess, or API error
     */
    @NotNull
    default String generate(@NotNull String systemPrompt, @NotNull String userPrompt) throws Exception {
        return generate(AiRequest.commitMessage(systemPrompt, userPrompt));
    }

    /**
     * Sends one request. For {@link AiRequest#structured()} requests the raw answer is returned
     * (CLI noise included); the caller extracts the JSON with
     * {@link AiOutputSanitizer#cleanStructured}.
     */
    @NotNull
    String generate(@NotNull AiRequest request) throws Exception;

    @NotNull
    Id id();

    /**
     * Longest prompt (instructions and input together) this provider can be given. Only a CLI that takes
     * the prompt as a command line argument has a limit below what the plugin ever sends.
     */
    default int maxPromptChars() {
        return Integer.MAX_VALUE;
    }
}
