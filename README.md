# Pre-Push Compilation Checker

> An IntelliJ IDEA plugin that blocks git pushes when compilation errors exist — before they reach your remote.

![Platform](https://img.shields.io/badge/platform-IntelliJ%202023.3%2B-orange)
![Version](https://img.shields.io/badge/version-2.9.0-blue)
![Java](https://img.shields.io/badge/java-17%2B-green)
[![Issues caught](https://img.shields.io/endpoint?url=https%3A%2F%2Feziocode.github.io%2Fpre-push-compiler-plugin%2Fbadge-issues.json)](https://eziocode.github.io/pre-push-compiler-plugin/)
[![Compiles OK](https://img.shields.io/endpoint?url=https%3A%2F%2Feziocode.github.io%2Fpre-push-compiler-plugin%2Fbadge-compiles.json)](https://eziocode.github.io/pre-push-compiler-plugin/)
[![Users](https://img.shields.io/endpoint?url=https%3A%2F%2Feziocode.github.io%2Fpre-push-compiler-plugin%2Fbadge-users.json)](https://eziocode.github.io/pre-push-compiler-plugin/)

---

## Overview

Pre-Push Compilation Checker intercepts every `git push` and ensures your code compiles cleanly before it leaves your machine. It works with both the IntelliJ push dialog and terminal `git push` commands, giving you a fast feedback loop without waiting for CI to tell you your push was broken.

---

## Features

- **Inline AI suggestions** — optional ghost text with Tab to accept and Esc to dismiss. Own provider/model, project context, automatic suggestions or Alt+\ for every provider (CLI responses may take longer). Off by default; enable in Settings → Tools → Pre-Push Checker → Inline Suggestions.

- **One push guard everywhere** — IntelliJ, terminal, Sublime Merge, and other Git clients use the same managed `pre-push` hook
- **Smart compile scope** — compiles modules containing changed files plus dependent modules; automatically falls back to a full project build when build files (`build.gradle`, `pom.xml`, etc.) or file deletions are involved
- **False-error recovery** — every failed incremental IntelliJ check gets one clean project rebuild; only the rebuild result can block a push
- **Smart background build** *(on by default, can be turned off)* — once the IDE has been idle for a while (or after a short pause in a long editing session), changed sources are compiled incrementally in the background. Never runs on a timer, while debugging, indexing, in power save mode, or during another build
- **Per-branch build snapshots** — verdicts are keyed by working-tree content and kept per branch until the branch is deleted. Switching back to a branch restores its errors without a build, commits keep the verdict, and a push of already cleanly compiled sources skips the compile (clean verdicts only, max. 24 h old)
- **In-flight sharing** — concurrent identical pushes share one compiler run
- **Symbolic A/B detection** — parses `git diff HEAD` of unpushed local files for newly added method/class/field declarations and scans HEAD content of pushed files for word-boundary references; blocks the push instantly when the pushed commit references a symbol defined only in an unpushed local edit (no compile required)
- **Cross-layer import check** — for layered Ant builds: blocks a push when a file imports in-repo source that only a later `<javac>` target compiles (the IDE's single-module compile never sees this). Layers live in `.prepush-layers` at the repository root; build them with **Edit Layers…** (from IntelliJ's modules and jars, or `build.xml`) or **Generate from build.xml…**. `lib` lines also flag imports of jar classes that only a later layer's classpath has. **Jar selection:** `scan` lines list where jars are found (IntelliJ's jar folders, plus zips such as `TP_COMPONENTS.zip` that *Detect…* finds; jars inside a zip count). In the dialog each layer shows every jar as a checkbox, all checked by default. Uncheck a jar to forbid it for that layer (`forbid` line; right-click → *Uncheck all versions*), and a push importing a class available only from unchecked jars is blocked. Right-click such an error in the tool window to check the jar again. Include/exclude folders are picked, not typed. Fully-qualified references without an `import` are not detected. Needs the IDE running
- **Non-modal IntelliJ flow** — normal validation stays inside IntelliJ's native background Git task and never obscures the editor
- **Failure-only UI** — confirmed errors block the push and produce one notification with an action to open navigable errors
- **Isolated HEAD snapshot in the external hook** — when the IDE socket is unreachable, the hook builds a temporary detached worktree so old `target/`, `build/`, or local-only files cannot contaminate the pushed snapshot
- **Terminal push guard** — installs a managed `pre-push` Git hook, honors `core.hooksPath`, reuses the running IDE compiler when available, then falls back to Gradle or adaptive Maven compilation against an isolated HEAD snapshot
- **Compilation Checker tool window** — right-side panel that shows errors from the last check, with file-type icons and editor navigation
- **Exact-file ignore controls** — keep compiling selected files while excluding only their attributed diagnostics from local push verdicts
- **Git hook repair action** — rechecks and repairs the terminal hook from the tool window if another tool overwrites or edits it
- **Navigable error list** — double-click or press Enter on any error entry to jump to the source file in the editor
- **Auto-copy commit SHA to clipboard** — when validation allows a push, or after an IDE commit, the HEAD commit SHA is copied in full or short form; push-time copying is silent
- **Push Stats** — local counters of pushes checked, allowed and blocked (by cause), per project and overall, in the tool window; manual and background builds are not counted, and nothing leaves your machine
- **Gradle & Maven support** — detects Gradle wrapper, system Gradle, Maven wrapper, and system Maven automatically
- **AI code review** — reviews changes against your team's rule file before push; optional mandate blocks unreviewed files (see below)

---

## AI Commit Message Generator

Generate a ready-to-use git commit message from your staged changes with a single click, powered by any of six AI providers.

### Providers

| Provider | Auth | Notes |
|----------|------|-------|
| **JetBrains AI** | IDE sign-in | Requires the AI Assistant plugin (`com.intellij.ml.llm`) |
| **OpenAI** | API key | Calls `gpt-4o` (or any configured model) |
| **Anthropic** | API key | Calls Claude 3.5 Sonnet |
| **Google Gemini** | API key | Calls Gemini 1.5 Flash |
| **Ollama** | None | Local model — `ollama serve` must be running |
| **Codex CLI** | `codex login` | Runs `codex exec --sandbox read-only` with the prompt on stdin |
| **Claude Code CLI** | `claude` login | Runs `claude -p --output-format text` with the prompt on stdin |
| **GitHub Copilot** | `gh auth login` | Uses the `gh` token against the Copilot API |
| **llm CLI** | `llm keys set …` | Runs Simon Willison's `llm` |
| **Other local CLI** | CLI's own login | sahaa, Gemini CLI, Cursor Agent, Copilot CLI, opencode — editable args template (`{model}`, `{model?…}`, `{prompt}`) |

Local CLIs are auto-detected from their binary (shell PATH, Homebrew, npm/nvm/bun/volta, `~/.local/bin`, `~/.claude/local`).
In **Settings → Tools → Pre-Push Checker → AI Provider**, choose **Local CLI** and click **Choose CLI…**: it lists every installed CLI with path, version and sign-in state, or lets you browse to any executable. **Refresh models** fills the model list from the CLI; path, arguments, fallback key and Codex sign-in are under **Advanced**. A CLI that has its own provider (codex, claude, llm, gh) always runs the way that provider runs it, even when picked as "Other local CLI".

### Usage

1. Open **Settings → Tools → Pre-Push Checker → AI Provider** to choose a provider and enter your API key (stored securely in PasswordSafe). Commit message rules are on the **Commit Message** page.
2. In the **Compilation Checker** tool window, click the ⚡ **Generate Commit Message with AI** button.
   *Or* open the Git Commit dialog and choose **Generate Commit Message with AI** from the commit message area action menu.
3. The generated message is injected into the commit message field (commit dialog) or shown in a copy dialog (tool window).

### Custom Rules

| Rule | Default |
|------|---------|
| Conventional Commits format | ✓ enabled |
| Max subject line length | 72 characters |
| Prefix / ticket template | *(empty)* |
| Language / tone | English, concise |
| Auto-detect scope from file paths | ✓ enabled |
| Extra instructions | *(empty)* |

All rules are configurable per project in **Settings → Tools → Pre-Push Checker → Commit Message**.

### Project-level rules file (shared with your team)

Place a markdown file at **`.github/commit-instructions.md`** (or `COMMIT_RULES.md` in the project root) and commit it to VCS. The plugin reads it at generation time and appends it to the AI system prompt — every developer on the team picks up the same rules automatically, with no IDE settings change required.

```
<project-root>/
├── .github/
│   └── commit-instructions.md   ← auto-detected (highest priority)
└── COMMIT_RULES.md              ← auto-detected fallback
```

You can also specify a custom path in **Settings → Tools → Pre-Push Checker → Commit Message → Rules file**.

A starter template is included at `.github/commit-instructions.md` in this repository.

### Message format

Every provider is asked for a summary line, a blank line and a body that says what changed and why and covers every checked file. If the body is missing, the provider is asked once more; if it is still missing you get an error, never made-up text. Your own rules win: with a rules file or extra instructions a message without a body is accepted after the second try, and wording such as "subject line only" or "no body" turns the check off.

---

## AI Code Review

Reviews changes against rules your team writes, before they are pushed. Built for cases a compiler
cannot catch, such as a test case whose steps changed while its report description did not.

1. Create the rule file: **Settings → Tools → Pre-Push Checker → Code Review → Create rule file**,
   or write `.prepush-review.md` at the repository root and commit it:

   ```markdown
   ---
   mandatory: true                    # block pushes until reviewed and resolved
   paths: ["**/testcases/**/*.java"]  # only these files are reviewed
   exclude: ["**/generated/**"]
   ---
   When steps are added to or removed from an existing test case, the report description
   (the list passed to addRowToReport, or description.add(...)) must describe them.
   ```

2. In the commit panel, check the files and click **Review Changes with AI** (next to the commit
   message button). Unversioned files are included. Only files the rule file covers are sent to the
   AI provider chosen on the **AI Provider** page: the diff, and for a changed file also the rest of
   its content as context (up to about 20,000 characters), so a rule about code elsewhere in the file
   can be checked. Every provider gets the same input.
3. Findings appear in the **Code Review** tab of the Compilation Checker tool window. Per finding:
   **Go to code**, **Resolve** (you fixed it or it does not apply), or **Resolve with AI** (the fix
   is shown as a diff and applied only when you accept; it can be undone).

**Pushes.** The plugin remembers which content was reviewed (by git blob id), so unchanged content is
never reviewed twice. When review is mandatory, a push is blocked only for the covered files that
were not reviewed or still have open findings; the block message names them, and **Review Now** in
the notification reviews exactly those files. **Code Review → When to review → On push** reviews
unreviewed files during the push instead. Mandatory comes from the rule file's `mandatory:` line
(for everyone) or, when the file does not say, from the IDE setting. A terminal push with IntelliJ
closed and a mandatory review is blocked with a message to review from IntelliJ.

---

## Requirements

| Item | Minimum |
|------|---------|
| IntelliJ IDEA | 2023.3 (build 233) |
| Java | 17 |
| Project type | Java / Kotlin (JVM) |

---

## Installation

### From JetBrains Marketplace *(recommended)*

1. Open **Settings → Plugins → Marketplace**
2. Search for **Pre-Push Compilation Checker**, or open the [plugin page](https://plugins.jetbrains.com/plugin/31297-pre-push-compilation-checker/) directly
3. Click **Install** and restart IntelliJ IDEA

### From Disk

1. Download the latest `.zip` from [Releases](https://plugins.jetbrains.com/plugin/31297-pre-push-compilation-checker/versions)
2. Open **Settings → Plugins → ⚙ → Install Plugin from Disk…**
3. Select the downloaded `.zip` and restart

---

## How It Works

### IDE Push (Git Dialog)

1. You click **Push** or **Commit and Push**. IntelliJ starts its normal background Git task.
2. Git invokes the same managed `pre-push` hook used by terminal and GUI clients.
3. The hook sends repository root, HEAD, pushed-ref fingerprint, and changed paths to the IDE compiler service.
4. IntelliJ incrementally compiles affected modules plus dependents, or the project for build-file changes.
5. Any incremental failure triggers one clean project rebuild. Only confirmed rebuild errors block the push.
6. Success continues the original native push silently. Failure shows one notification and stores navigable errors in the Compilation Checker tool window.
7. Branch or file changes during validation abort with a retry message; commits and working-tree state are never modified.

### Terminal / External Git Push (Sublime Merge, SourceTree, GitHub Desktop, …)

When a project first needs a pre-push hook, choose **Install Hooks** or **Skip**. Installing covers all current and future Git roots in that IntelliJ project. Skipping or dismissing the prompt keeps setup manual. Each open project has its own choice. **Settings → Tools → Pre-Push Checker → Git Hooks** shows the full managed script path for each root, including custom `core.hooksPath` directories.

When you push from a terminal or an external git client:

1. The hook filters out non-code pushes (tags, empty pushes, deletion-only pushes).
2. It honors the `PRE_PUSH_CHECKER_COMMAND` environment variable if set, letting you plug in any custom check command.
3. If IntelliJ is open, the hook asks the plugin's local loopback server to run the IDE's incremental compiler. Only callers waiting for the same active snapshot share work; completed verdicts are never reused.
4. If IntelliJ is unavailable or busy, the hook creates a temporary detached worktree at `HEAD` and runs `./gradlew classes testClasses` (or the Maven equivalent) there. Maven keeps the parallel `-T1C` fast path and retries once sequentially with `clean` only for likely classpath/reactor races. The worktree is removed on completion or interrupt.
5. The full compiler output is written to `.idea/pre-push-checker/last-run.log`. When IntelliJ is open:
   - It **parses the log**, extracts the error locations, and shows them in the **Compilation Checker** tool window so you can double-click to jump to the offending line.
   - It raises a **balloon notification** with an *Open Compilation Checker* action so the errors are front-and-centre even if you were working in a different tool window.

If another plugin or a manual edit overwrites the hook, the plugin rechecks it on startup and the tool window can repair it on demand. Repair recreates the managed hook, restores one canonical plugin snippet, removes duplicate or partial plugin snippets, and preserves unrelated custom hook logic.

> The hook is written idempotently — plugin-owned lines live inside an explicit `BEGIN`/`END` block, custom `pre-push` logic outside that block is preserved, and stale plugin-managed hooks are cleaned from legacy `.git/hooks` when `core.hooksPath` is active.

### Disable / Uninstall Cleanup

When you choose **Uninstall** in IntelliJ, the plugin cleans the repositories it has tracked, including closed projects, even if IntelliJ schedules removal for the next restart. Disabling the plugin also triggers cleanup when IntelliJ unloads it.

- The managed `pre-push-prepushchecker` hook and plugin-managed wrapper/snippet
- `.idea/pre-push-checker/` cache and hook settings files
- The plugin's delimited block in `.git/info/exclude`
- Stale plugin-managed hooks in legacy `.git/hooks` when the repo uses `core.hooksPath`

User-authored hook logic and the repository's `core.hooksPath` setting are preserved.

If the plugin files are removed outside IntelliJ, an updated hook detects the missing installation on the next push and cleans that repository before compilation or review runs.

**Already blocked after removing an older version?** Install version 3.2.3 or later, open the affected repository once, then choose **Uninstall** in IntelliJ. This upgrades the old hook and removes the plugin's entries while keeping any other pre-push checks.

For immediate recovery without reinstalling, run `git rev-parse --git-path hooks/pre-push` from the affected repository. In that file, remove the block from `# BEGIN pre-push-compilation-checker-plugin` through its matching `# END` marker. Older versions used `# pre-push-compilation-checker-plugin` followed by the `SCRIPT_DIR` assignment and the call to `pre-push-prepushchecker`. Remove those three lines if present. If the hook contained only the plugin wrapper, delete it. Then delete `pre-push-prepushchecker` from the same directory and retry the push normally.

---

## Tool Window

Open **View → Tool Windows → Compilation Checker** (or click the side panel icon) to:

- View errors from the last pre-push check or manual run, rendered as `FileName:line:col — message` with the full path available on hover
- See AI review findings in the **Code Review** tab
- **Layers** menu — Edit Layers…, Run Layer Check, Generate from build.xml…
- **Settings…** button — opens **Settings → Tools → Pre-Push Checker**: strict A/B dependency guard, smart build, skip-when-closed, cross-layer check, clipboard SHA (format and trigger), **Ignored Files** (checked entries still compile, but their errors do not block pushes; right-click an error → **Ignore File** adds one) and usage statistics
- See file-type icons for quick visual identification
- **Run Check** button (hammer icon) — triggers a full project compile on demand
- **Recheck / Repair Git Hooks** button (refresh icon) — verifies the terminal hook path and repairs missing, edited, or duplicated plugin-managed hook content
- **Report Issue** button (warning icon) — opens the plugin's GitHub Issues page with a pre-populated title so you can file a bug in two clicks
- Double-click or press **Enter** on any entry — jumps to the file and line in the editor

> **Warning:** Ignored files weaken local push validation. Pathless, build-script, plugin,
> timeout, aborted, and infrastructure failures still block. Keep required CI and branch protection enabled.

---

## Building from Source

```bash
# Build distributable zip
./gradlew buildPlugin          # → build/distributions/*.zip

# Launch a sandbox IDE with the plugin loaded
./gradlew runIde

# Verify plugin structure against JetBrains guidelines
./gradlew verifyPlugin
```

---

## Usage statistics

The plugin can add this IDE's anonymous Push Stats counts to a public total, so the project page
can show how many compile errors the checker catches across all users. It asks once, on the first checked push; nothing is sent until
you agree. Change it under *Usage Statistics* in Settings → Tools → Pre-Push Checker.

Sent: checks passed, pushes blocked, compile errors caught, timeouts, plugin version, IDE build and
a random install ID. Never sent: code, file names, paths, error messages, user or machine names.

---

## License

MIT © [eziocode](https://github.com/eziocode)

---

## Changelog

See [CHANGELOG.md](CHANGELOG.md) for the full release history. Latest release: **2.9.0**.
