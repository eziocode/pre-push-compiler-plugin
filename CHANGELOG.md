# Changelog

All notable changes to **Pre-Push Compilation Checker** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [3.7.0] - 2026-12-29

### Added

- **Settings > Tools > Pre-Push Checker > Notifications**: how many seconds success messages, information, warnings and errors stay on screen, or "Keep until dismissed" for each, with **Reset to defaults**. Changes apply to the next notification, without a restart.

### Changed

- AI review sends the rest of each changed file along with its diff, up to about 20,000 characters per file and only in the room the diffs leave. A rule about code elsewhere in the file (a list, a field, an import) can now be checked instead of guessed. **Note:** unchanged code of a reviewed file now also goes to your AI provider; files outside the review scope and files that usually hold secrets are still never sent.
- Every AI provider gets the same review input, commit input and instructions, built in one place.
- Commit messages have a summary line, a blank line and a body that says what changed and why and covers every checked file, also for a one-file change. If the body is missing, the AI is asked once more; if it is still missing you get an error instead of a one-line message. Your own rules file or extra instructions win: with them a message without a body is accepted after the second try, and "subject line only" or "no body" turns the check off.
- For a commit that completes a merge, the AI is told which merge it is and which files had conflicts.
- Up to 40,000 characters of diff go into a commit message request (was 16,000).
- The git hook uses `bgrep`, when installed, to check whether pushed files are in review scope, and falls back to `grep`.
- Notifications hide sooner: success and confirmations after 3 seconds, information after 5, warnings after 8. Before, they stayed 10 seconds counted from the next mouse move or key press, so with no input they did not go away at all. The time pauses while the IDE is in the background or the pointer is over the message.
- Errors, and every notification with a button (Show Findings, Review Now, Install Hooks, Open settings), stay until dismissed. They have their own group in the IDE's notification settings, "Pre-Push Compilation Checker: needs attention", so a short message no longer replaces them on screen. "No popup" set for the plugin's existing group applies to both.
- A failed AI commit message and a failed Git hook repair are shown as errors instead of warnings.
- Hidden notifications stay in the Notifications tool window with working buttons.

### Fixed

- Finding the files to review took very long with many changed files, above all in a merge: git was started several times for every file. Files are now asked for in batches. In a test repository with a 300-file merge, finding the files of the merge in progress went from about 10 s to under 1 s, and the check on push from 23 s to about 2 s. The push check selects the same files as before.
- "Review only my own commits; skip changes brought in by merges" had no effect until the merge was committed: a review of local changes during a merge sent every file the other branch brought in. It now sends the same as after the commit: your own unpushed lines and your conflict resolutions. The result says how many files were skipped.
- Codex wrote one-line commit messages: its answer format told it to leave the body empty.
- Commit messages missed changes, with every provider: when one checked file was staged, checked files that were not staged were left out, as was the unstaged part of a partly staged file; a file with a merge conflict was reduced to its name; a renamed file looked new; and the first new, not yet added file was merged into the file before it.
- Codex was told to follow the rules in the user message while they are sent as developer instructions, and its review answer was not held to a format.
- Ollama silently dropped the start of a long prompt (the rules and first files) because no context size was set.
- An answer cut off at the model's output limit is reported instead of being used, and the output limit of API reviews is doubled to 8,192 tokens. OpenAI and Copilot models that need `max_completion_tokens` work.
- Gemini answers in several parts were cut to the first part. The `llm` CLI gets the prompt on standard input, so a large one no longer exceeds the command line limit; for other CLIs that take the prompt as an argument the plugin stays below that limit.
- Line numbers in the review of a pushed new file were off when the file starts with blank lines.
- When generating a commit message fails, the unfinished text is removed from the commit field.

## [3.6.0] - 2026-12-03

### Changed

- Inline suggestions know much more about your project, without sending more of it. For each suggestion the plugin asks the IDE's own index what the code at the cursor needs and sends only that, within the context budget:
  - outlines of the types and methods used in the method you are editing (not the whole file), in Java and in other languages the IDE understands, such as Kotlin;
  - after `something.`, every method that type offers, inherited ones and library types included;
  - project classes matching a class name you are typing, even when not imported yet;
  - the part of a recently opened file that looks most like the code you are writing, so suggestions follow your project's own patterns;
  - the lines you edited last in other places;
  - the file's imports when the cursor is far below them.
- While you type inside one method, that context is reused instead of being worked out again, and it is sent at the start of the prompt so providers can cache it. With the Anthropic API the context is marked for prompt caching.
- Multi-line suggestions from Claude and Codex CLI appear line by line as they are written, instead of all at once at the end.
- Suggestions come sooner after `.`, `(`, `{`, `,`, `=` and a new line; the full wait applies mid-word.
- Suggestions keep the indentation of the line you are on, and a cached suggestion is no longer shown in a different spot with the same text before the cursor.
- Codex CLI with no model set uses Codex's small, fast model for suggestions and commit messages, as Claude CLI uses haiku. Reviews and fixes keep Codex's default model.
- Codex CLI gets the rules as developer instructions instead of inside the diff text, writes commit messages to a subject/body schema, skips reasoning summaries, and answers as soon as its final message is complete. Commentary Codex writes before its answer is no longer pasted into the message.
- With Claude or Codex CLI for commit messages, the CLI is started in the background while the commit panel is open, so Generate does not wait for its start.
- Commit messages are checked against the subject length, prefix and Conventional Commits settings. A missing prefix is added; for anything else the AI is asked once to fix the listed problems, and the better of the two messages is kept.
- A large diff is shortened per file instead of cut at the end, so every changed file is still listed and shown in part.

### Fixed

- Pressing Tab while the completion popup and an inline suggestion were both showing ran the popup's Replace, which deleted the code after the cursor (`b.|gamma()` lost `gamma()`). Tab now accepts the inline suggestion and closes the popup; Enter still picks the popup item.
- A suggestion that repeated code already after the cursor on the same line (`s.|length();` suggested `trim().length();`) left that code twice after accepting. The repeated end is now left out.
- Codex CLI ignored the reasoning effort setting when it was picked as "Other local CLI".
- If a Codex login cannot use the picked fast model, the request is repeated with Codex's default model, which is then used from that point on.

## [3.5.0] - 2026-12-03

### Added

- Feature tour for first-time users: a short step-by-step walkthrough of push checks, the Compilation Checker tool window, AI review, AI commit messages and inline suggestions. Skip or Done hides it for good for that user (all projects and machines). It comes back only when a release adds a new feature, and then shows only the new steps. Reopen it any time from **Help > Pre-Push Checker Feature Tour**.

### Changed

- AI push review ignores merged-in code line by line. After `git merge main` (or merging any other branch, pushed or not), only lines your own commits wrote and your conflict resolutions are sent to the AI, even inside a file both sides changed. This works for any number of commits (it used to give up above 150), and the merge question before an on-push review is gone. If git cannot tell the lines apart, the file is not reviewed and a notification says so. The setting is now called **Review only my own commits; skip changes brought in by merges** and is still on by default.
- AI review defaults to **On push** and **Block pushes** whenever these were never chosen, not only when the box is ticked in settings. This includes projects where review was turned on automatically. Choosing On demand or unticking Block is now always kept. Projects that had review on with the old defaults get a one-time notice with a link to Code Review settings.

### Fixed

- `Side effect not allowed: INVOKE_LATER` error in `idea.log` when an intention preview (for example the Import class quick-fix) ran while inline suggestions were on.

## [3.4.1] - 2026-12-02

### Changed

- Claude CLI answers from a process started before you need it, and the answer is used as soon as it is complete instead of after Claude's post-answer step. A one-line inline suggestion now takes about 0.6 s instead of 4-7 s. Commit messages, review and fix use the same path.
- Codex CLI runs as one long-lived `codex app-server` instead of a new `codex exec` per request. It uses a short base prompt, no MCP servers or plugins, and the tool features turned off. A warm suggestion takes about 2.5-3 s instead of 7-9 s; the rest is Codex's own service time. Setting extra args for Codex keeps the old `codex exec` path.
- New Codex option, on by default: **Use Codex Fast tier for suggestions and commit messages**. It answers faster but uses more of your ChatGPT plan's Codex usage.
- Inline suggestions with Claude or Codex CLI start that CLI in the background while you type. They run at low reasoning effort and time out after 20 s instead of 60 s.
- HTTP providers keep their connection open between requests. Saved API keys are read from the keychain at most every 5 minutes.
- Pushes reuse a clean build snapshot up to 7 days old, up from 24 hours.

### Fixed

- Switching back to an unchanged branch could rebuild instead of reusing that branch's snapshot:
  - A finished build was not saved when a fetch or index refresh happened while it ran.
  - The lookup could run during a Gradle/Maven sync or indexing and miss.
  - Changing a non-source file (log, notes) changed the fingerprint.
  - A snapshot found during a file refresh right after checkout was thrown away.
- The plugin now waits for the project model to settle and looks up the snapshot again.
- Every lookup is logged in `idea.log`, with the reason for each miss.
- Not covered: IntelliJ's own incremental compile output is not kept per branch, so the IDE may still recompile after a checkout.

## [3.3.0] - 2026-11-20

### Added

- Settings → AI Provider: **Detect Local CLIs** finds the AI command-line tools installed on this machine (Claude, Codex, GitHub Copilot, `llm`, Gemini, Cursor, opencode, aider, qwen, amp, goose, crush). Only installed tools are offered. **Add custom CLI…** registers any other binary with its own argument template; several custom CLIs can be kept.
- Claude commit messages stream into the commit message box as they are written. Requests for an unchanged diff are answered from a cache.
- Optional pre-generation of the commit message for staged changes, once you have generated one before.
- Code Review tab: tick findings or whole files and click **Resolve Checked with AI** to fix them in one go. Findings in a file are fixed in turn, up to two files at once, and every file's diff is shown before anything is applied.
- AI fixes for the first findings of a review are prepared in the background (at most 3, one AI call at a time, dropped when the file is edited or the finding resolved), so Resolve with AI opens at once. Can be turned off under Code Review → AI Fixes.
- In on-push review mode, committed files are reviewed in the background right after an IDE commit, so the push usually finds the review done.

### Changed

- AI CLI calls skip your MCP servers, tools and plugins where the installed CLI supports it, Claude uses a short system prompt, commit messages use a fast model unless you set one, and the CLI path is looked up once and cached.
- "Review changes with AI" is off by default. Ticking it turns on review on push and blocking pushes until files are reviewed; you can untick either before Apply.
- "Share anonymous usage counts" is on by default for users who have not answered; a one-time notice says so and how to turn it off. An explicit "No" is kept.
- AI review sends large pushes to the AI two batches at a time instead of one after another.
- A file changed since its last approved version is reviewed only for what changed since then, and the AI is told which findings were already fixed so it does not raise them again.
- An AI fix now takes at most two AI calls: all problems with the first answer (unusable, no change, copied context, deleted lines, syntax errors) are sent back in one retry.

### Fixed

- Inline suggestion shortcut labels show the shortcut you actually have (Option+\ on macOS), not a fixed Alt+\.
- Smart Build now checks affected modules on a background thread, fixing an exception after regular builds and auto-make.
- Pushing again after resolving findings with AI no longer re-runs the review on the already-fixed code when the file was edited after the fix, or reformatted / import-optimized on commit.
- AI fixes anchor on the quoted original lines, so a miscounted line number cannot replace the wrong code; an empty answer no longer deletes the range; code inserted before a closing brace and re-indented blocks keep the right indentation; other findings in the file follow the new line numbers after a fix.

## [3.2.5] - 2026-11-19

### Fixed

- Fixed a loop where pushing after **Resolve** or **Resolve with AI** reopened the same findings. Code Review now remembers which findings you resolved for each file version. Edits to other files preserve approval, and new changes to the reviewed file trigger review again.
- If the commit being pushed still contains the earlier version and the approved fix is on disk, a mandatory review now asks you to commit the fix.

## [3.2.4] - 2026-11-19

### Added

- **Git hook setup** asks once per IntelliJ project when a Git root needs the plugin hook. **Install Hooks** covers current and future roots in that project. **Settings → Tools → Pre-Push Checker → Git Hooks** shows each root’s full managed script path and installation status.

### Fixed

- When review findings block a push, IntelliJ opens **Code Review** in the affected project and selects the first blocking finding.
- Clean files and files with all findings resolved disappear from Code Review. Pushed or reverted files clear once Git confirms they have no pending changes. Previously approved content stays approved.
- **Resolve with AI** formats changed lines using the file’s code style and shows the result in the preview. If a suggestion repeats surrounding code, the plugin asks for a corrected edit before offering **Apply Fix**.
- Compilation checks recognize failures confined to selected ignored files in both IntelliJ and terminal fallback builds. Errors in other files, including files with the same name in another module, still block the push.

## [3.2.3] - 2026-11-18

### Fixed
- Choosing **Uninstall** now cleans tracked repositories even when IntelliJ requires a restart. Pending hook repairs and settings writes can no longer recreate the files after cleanup.
- Declared the bundled Version Control plugin dependency for IntelliJ IDEA 2026.3 so repository monitoring and commit actions can resolve the VCS APIs.
- If the installation is removed outside IntelliJ, the next push cleans the updated hook and repository cache. A missing helper no longer blocks a push, and repository-owned hooks and exclude backups are preserved.

## [3.2.2] - 2026-11-18

### Fixed
- The Code Review detail pane no longer stays on a finding after it is resolved: selection moves
  to the next open finding, or the pane hides. The panel also refreshes when a run ends having
  recorded nothing.
- Commit messages from AI CLIs no longer keep `Co-Authored-By:`, `Signed-off-by:`, "Generated with …"
  or robot-emoji footers, and the prompt now forbids them.

### Added
- Reasoning effort setting for the Claude and Codex CLIs (AI Provider page), default Low, used for
  commit messages so they come back faster. A hint recommends faster models and warns about slow
  ones (Opus, Codex Astra).
- Test link on the Inline Suggestions page, reporting reply and response time.
- Codex model list includes gpt-6.2-sol and gpt-6.2-astra; Claude list leads with haiku.

## [3.2.1] - 2026-11-18

Fixes from the review of 3.2.0.

### Fixed
- The plugin-disabled check reads only the IntelliJ profile that installed the hook, so another
  IDE installation can no longer bypass checks.
- A clean AI review no longer skips the final snapshot check when the checkout changed while the
  compile and the review ran in parallel.
- Stop on the compilation row now ends the wait for the AI review at once.
- Identical pushes share one running AI review (one confirmation prompt, one AI call).
- A first push that contains a merge keeps the files of its root commit in review.

## [3.2.0] - 2026-11-18

Faster, clearer pre-push checks, and the skip settings now work.

### Added
- The compilation check and the AI review run in parallel, each with its own row in IntelliJ's
  Processes ("Pre-push: compilation check", "Pre-push: AI review") and live stage text.
- On-push review asks first when the push has more files than a limit (default 10, Settings →
  Code Review) or contains a merge that could not be separated from your own changes: Review Now,
  Skip AI Review (with a warning notification) or Abort Push. An unanswered question follows a
  setting (default abort, timeout 60 s).

### Fixed
- "Skip the check when IntelliJ is closed" now also skips a mandatory AI review.
- A terminal push no longer enforces the checks while the plugin is disabled in IntelliJ.
- Merged-in code is no longer sent to review when the merged branch is unknown to every remote
  (local `main` ahead of origin, a pulled URL, a pruned branch).

### Changed
- Build-tool fallback tries offline first (Gradle `--offline --configure-on-demand`, Maven `-o`)
  and retries online only when dependencies cannot be resolved.

## [3.1.0] - 2026-11-17

AI code review spends less time and fewer tokens on pushes, and pushes from outside IntelliJ
show their progress in the IDE.

### Added

- **Ignore changes brought in by merges** (Settings → Code Review, on by default). After
  `git merge main`, the push review sends only your own commits and conflict resolutions to the
  AI: files the merge brought in unchanged are skipped, and for files both sides touched the diff
  is taken against the merged-in remote commit, so main's hunks are not reviewed again.
- **Progress for pushes started outside IntelliJ.** A `git push` from a terminal or another tool
  now shows a "Pre-push check" task in the status bar with the compile / AI review step, and it
  can be stopped there. Stopping blocks that push with a clear message.
- **Switch page icon** in the Compilation Checker tool window header: one click between the
  Compilation and Code Review pages, in both the tab and the narrow dropdown layout.

### Changed

- **Stale review results clear themselves.** After a push (gated or `--no-verify`), commit,
  revert or reset, results for files with nothing left unpushed or uncommitted are removed from
  the Code Review tab.
- **No AI call for content already reviewed.** "Review Local Changes" keeps earlier results for
  files that have not changed since (Clear Reviews forces a new review), and whitespace-only edits
  in code files (Java, Kotlin, JS/TS, C-family, Go, Rust, …; not YAML or Python) are not sent.

## [3.0.0] - 2026-11-17

Everything since 2.11.0 in one release. It also brings the 2.10.1 fixes (below), which were
released separately and were not in the 2.11.0 build.

### Added

- **Inline suggestions status bar icon.** Spins while a suggestion is generated, greys out when
  off, and shows an error badge when paused or failing. Click it to switch suggestions on or off,
  resume, suggest now, turn them off for the current file type, see the last error, or open the
  Inline Suggestions and AI Provider settings.

### Changed

- **Faster CLI suggestions.** Claude Code completions run without tools, MCP servers or session
  saving, and use `haiku` when no model is set (about 9 s to 5.5 s per suggestion in testing).
  Codex completions run with `--ephemeral` and ask for low reasoning effort. The Copilot `gh`
  token is cached for 10 minutes. A running request whose answer can no longer be used (text
  before it changed, caret moved before it) is cancelled so the next suggestion starts at once.

### Fixed

- **Inline suggestions now appear.** Typing no longer cancels the running request (a CLI
  provider such as Codex needs several seconds), an answer that arrives after you kept typing is
  shown from the caret when your typing matches its start, suggestions also work while the
  completion popup is open, and the first failure is reported in a balloon instead of only the log.
- **Codex inline: no more "Codex CLI returned an empty response".** An empty answer means the
  model has nothing to insert there; it now shows no suggestion instead of an error, and no longer
  counts toward pausing suggestions. An empty `--output-last-message` file falls back to stdout.
  Suggest Now (Alt+\) says "No suggestion here" in that case.
- **Inline Suggestions settings keep a model per provider.** Switching provider no longer carries
  one provider's model over to another or loses it. The page now has the AI Provider layout:
  API / local CLI / JetBrains AI, CLI path and version, and a model list with Refresh.
- **AI Provider settings no longer throw away the CLI you just picked.** In 2026.3 the Settings
  dialog resets unmodified pages when it gets focus back, and the "Choose CLI…" dialog and the
  modal "Detecting…" / "Fetching models…" progress made that happen on every switch: the page
  jumped back to the saved CLI and cleared the typed model. The CLI is now a combo on the page
  (installed CLIs detected in the background, not-installed ones marked), "Browse…" picks any
  other executable, and Refresh models runs in the background on both the AI Provider and
  Inline Suggestions pages. Switching between "Other CLI" binaries no longer carries the previous
  binary's model or arguments over.
- **CLI model lists show only usable models.** Codex models come from the account's own catalogue
  without hidden, unsupported or deprecated entries; retired ids are gone from the built-in lists;
  Copilot drops models that are disabled for the account.
- **Code review no longer passes a file on the first run and flags it on the next.** Review Local
  Changes saves documents before choosing files; an unreadable or partial AI answer, a finding
  with an ambiguous file name, an echoed prompt example, or a git failure never marks files clean;
  content that changes while it is reviewed is reported. The prompt asks for every rule to be
  checked against every change, and API providers review at temperature 0.
- **Code Review: "Review changes from the commit panel" link and Resolve no longer crash.**
  Both saved documents straight from a link click, which has no write-intent lock in 2026.3
  ("Access is allowed from write thread only"), so the review never started and findings never
  resolved. Saving now runs from a write-safe EDT event first.
- **Resolve with AI keeps the file's whitespace.** Lines the AI only re-typed keep their exact
  original text (tabs/spaces), new lines that lost the block's indentation get it back (tabs in
  tab-indented files), trailing spaces and stray blank lines at the ends of the replacement are
  dropped, so the diff shows only the real change.
- **Resolve with AI no longer offers fixes that break the build as easily.** The prompt now
  requires balanced braces, existing symbols only and unchanged indentation, and the AI can list
  imports the fix needs (added after the file's imports). A proposal that adds parse errors is
  sent back once with the errors; if it still does not parse, the diff dialog warns before
  applying.
- **Resolve with AI retries instead of giving up on "The AI fix does not change the file".**
  An answer that cannot be parsed or leaves the file unchanged is sent back up to twice, with
  what was wrong, before the warning shows. The deleted-lines and syntax retries no longer swap
  a real fix for one that changes nothing.

---

## [2.11.0] - 2026-11-16

### Added

- **Inline AI suggestions**: ghost text at the caret, Tab to accept, Esc to dismiss or cancel.
  Independent provider and model; automatic typing-pause suggestions on OpenAI, Anthropic,
  Gemini and Ollama; shortcut-only (Alt+\) on other providers. Optional project class signatures
  and open-file context, line and context budgets, disabled extensions and extra instructions.
  Off by default. Enable in Settings → Tools → Pre-Push Checker → Inline Suggestions.

## [2.10.1] - 2026-11-16

### Fixed

- **Same code review result on every AI provider.** The default steps/description rule only
  flagged steps changed without a description change, so a description entry added with no matching
  step passed on Codex while Claude and Copilot flagged it with a made-up reason ("a step was
  added"). The rule is now two-way (steps and description must match), and the review prompt tells
  every provider to describe what the diff actually changed and to suggest each way to fix it.
  Existing `.prepush-review.md` files keep their own wording; update rule 1 to get this behaviour.
- **No silent "Review passed" from an answer the plugin cannot read.** Findings with other key
  names (`path`, `description`, `fix`, …) are now read, a finding with no file in a single-file
  review belongs to that file, and an answer whose findings all lack a usable file or message is
  reported as an error instead of marking the files clean.
- **Hidden "Code Review" / "Compilation" tab in a narrow tool window.** When the Compilation
  Checker window was too narrow for both tabs, the platform silently hid one. The tabs now turn
  into a dropdown ("Compilation Checker: Code Review ▾") when they do not fit, and back into tabs
  when the window is widened.
- **"Write-unsafe context!" on push and commit message generation.** Documents were saved, the
  build was started and the generated commit message was set from `ModalityState.any()`, which is
  write-unsafe (asserted in IntelliJ IDEA 2026.3). They now run under the EDT's current modality:
  write-safe, and still not blocked by an open dialog.
- **Review gate and git edge cases:**
  - A commit and its revert in the same push no longer ask for a review (new branches now use the
    net change from where the branch left the remote, like existing branches already did).
  - Content already on the remote is not gated: `git revert` of pushed code, or merging
    `origin/main` into a branch.
  - Reverting a file to a version that was already approved keeps it approved (last 10 approved
    versions per file are remembered).
  - Deleting a remote branch no longer runs the check on the current branch's outgoing files.
  - `git push origin other-branch` reviews the pushed commit, not the checked-out one.
  - When the remote moved on and was not fetched, the pushed files come from the commits no remote
    has, instead of a failed diff.

## [2.10.0] - 2026-11-16

### Added

- **AI code review before push.** A rule file at the repository root (`.prepush-review.md`,
  path configurable) holds the team's review rules in plain text, plus front matter:
  `mandatory:`, `paths:` and `exclude:` (Ant globs). **Review Changes with AI**, next to the
  commit message button, reviews exactly the checked files, unversioned ones included, with the AI
  provider set for commit messages. Files outside `paths` are never sent to the AI.
- **Code Review tab** in the Compilation Checker tool window: findings per file with
  **Go to code**, **Resolve** and **Resolve with AI**. The AI fix is shown as a diff and applied as
  one undoable edit only when accepted; the AI CLI itself never writes files.
- **Review gate on push.** Each file's reviewed content is remembered (git blob id), so a push
  never re-reviews unchanged content. With review mandatory (rule file `mandatory: true`, or the
  IDE setting when the file does not say), a push is blocked for files that were not reviewed or
  still have open findings; other pushed files are not affected. **On push** mode reviews
  unreviewed files during the push instead. A terminal push with IntelliJ closed and a mandatory
  review is blocked with a message saying to review from IntelliJ.

### Changed

- **Settings** moved out of the tool window to **Settings → Tools → Pre-Push Checker**, with
  pages **AI Provider**, **Commit Message** and **Code Review**. The tool window keeps results,
  the bypass switch, a Layers menu (Edit Layers…, Run Layer Check, Generate from build.xml…) and a
  Settings button.
- **AI Provider page:** choose API key, local CLI or JetBrains AI. For a CLI, one **Choose CLI…**
  button lists the installed CLIs with path, version and sign-in state (or browse for any
  executable); path, arguments, fallback key and Codex sign-in are under **Advanced**. Test
  connection shows its result on the page. Built with the platform UI DSL: compact fields, no
  oversized controls.
- Push Stats counts pushes blocked by the AI review.

### Fixed

- **Codex as "Other local CLI".** The generic CLI provider ran `codex` with the sahaa template
  (`--chat …`: "unexpected argument '--chat'") or bare, which starts codex's terminal UI ("stdin is
  not a terminal"). A binary with its own provider (codex, claude, llm, gh) is now always run the
  way that provider runs it (`codex exec … -`), and saved settings are migrated to that provider.
  The "Other CLI" template defaults to the chosen binary's preset; a CLI that still asks for a
  terminal gets a message saying to set an arguments template.
- The llm CLI reports "not found" instead of failing to start.
- Commit message generation includes checked unversioned (new) files; the button is enabled when
  only new files exist.
- **Review mandate ignored.** "Block pushes until … every finding is resolved" let pushes through
  when the rule file said `mandatory: false`, which "Create rule file" wrote by default. The rule
  file can now only make the gate stricter: `mandatory: true` turns it on for everyone, otherwise
  each developer's own setting decides, in the IDE and in the terminal hook. The template leaves
  the line commented out.
- **Resolve with AI** crashed with "Read access is allowed from inside read-action only": the
  document was read on the UI thread. File lookup, document read and git calls now run in the
  background.
- **Resolve with AI dropped code.** A fix could replace a block and leave out lines it should have
  kept (e.g. the `List<String> desc = …` declaration and the `addRowToReport(...)` call). Fixes that
  delete existing lines are sent back to the AI once with the missing lines; if lines are still
  removed, the diff dialog warns. The fix prompt now asks the AI to follow the surrounding pattern
  (another `desc.add(...)`, or a new entry inside an existing `List.of(...)`).
- Plugin Verifier (IntelliJ IDEA 2026.2/2026.3): removed deprecated `SimpleListCellRenderer.create`
  and `FileEditorManager.openFile(VirtualFile, boolean)`, and internal `PluginManagerCore.getPlugin`.

## [2.9.0] - 2026-11-16

### Fixed

- **AI commit messages from custom CLIs.** The "Other local CLI" provider pasted the CLI's whole
  output into the commit message: tool calls, tool signatures, thinking blocks, JSON event lines,
  status lines. Output from every provider is now cleaned before it is shown; output that is only
  noise is reported as an error instead of being pasted. Test Connection uses the same path.
- **A compile error no longer triggers a full project rebuild on push.** Errors with a file and
  line are returned straight away. The one-time clean rebuild now runs only when the compiler
  failed without saying where (JPS or compiler crash), and only when half the time budget is left.
- **An abandoned check no longer blocks the next push.** When the hook gives up waiting, the
  running validation is cancelled instead of finishing in the background.
- **An open dialog no longer stalls a push.** Saving documents and starting the build no longer
  wait for modal dialogs to close; file refresh and compile-scope building moved off the UI thread.
- **Strict A/B guard** shares one time budget with the follow-up compile (snapshot build capped at
  3 minutes) and no longer blocks a push on symbolic matches alone: a changed signature is not a
  "new" declaration, and matches are confirmed by the snapshot build when it can run.
- **Timeouts and "repository changed" results** are shown as such, not as "N compilation
  error(s) detected" built from raw log lines.
- **No stale "Push blocked" notification on IDE start** for a push that happened more than 10
  minutes ago or was already shown.
- **Errors stay on screen after fetches.** Background git activity (fetch, index refresh) no
  longer clears the error list; only a new HEAD or branch does.
- **Smart build ignores other projects' edits.** Typing in another open project no longer marks
  this one stale and schedules a build.
- **Layer "Run Now"** replaces earlier layer results, so a clean run clears old violations, and
  keeps compile errors.
- "Compilation failed with an unknown compiler error" is shown as a failed compile, not as
  "check could not complete". **Run Compilation Check** cannot be started twice at once.
- When the IDE answered but could not run the check, the hook log says why instead of
  "IntelliJ not running".
- Report Issue opens this project's issue tracker.

### Changed

- Repository changes are coalesced (2 s) before the port file, settings file and hook are
  refreshed; the hook repair (several git processes) runs at most once a minute per repository.
  Port and settings files are only rewritten when their content changes.
- The commit-SHA watcher polls git every 250 ms instead of 100 ms.
- The cross-layer check reuses its `git ls-tree` listing while HEAD is unchanged; the jar package
  cache evicts least-recently-used jars instead of clearing itself at 4000 entries.
- Removed **Allow stash fallback**: the strict guard never stashes or touches the working tree.
  When no clean worktree can be created, the guard is skipped.

### Added

- **Shared usage statistics (opt-in).** On the first checked push the plugin asks once whether to
  add this IDE's Push Stats counts to a public total: checks passed, pushes blocked, compile errors
  caught, timeouts, plugin and IDE version, and a random install ID. No code, file names, paths,
  messages or project names. Nothing is sent until you agree. The totals across all users are shown
  on the project's GitHub page. Toggle it under *Usage Statistics* in the tool window settings.
  Push Stats themselves still stay on the machine.

---

## [2.8.0] - 2026-10-28

### Added

- **Push Stats** (tool window → *Push Stats…*): counts the pushes the plugin checked on this machine —
  allowed, blocked (compile errors, layer violations, forbidden jars, symbolic A/B), fixed after a block,
  answered from the clean-verdict cache, and checked without the IDE — per project and over all projects,
  with a list of recent pushes, *Copy as Text* and *Reset*. Only a push attempt the plugin validated is
  counted; manual builds, smart background builds and bypassed pushes are not. An identical blocked push
  retried within 10 minutes counts once, and a hook log written while the IDE was closed is counted once
  even across restarts. Each counted verdict also writes one `[push-stats]` line to `idea.log`. Stored in
  `prePushStats.xml`, not synced, and nothing leaves the machine.

---

## [2.7.1] - 2026-10-26

### Added

- **Layers dialog** (tool window → Layers → *Edit Layers…*): builds the layer model the cross-layer
  check enforces from IntelliJ's modules (source roots) and library jars, without touching the IDE's
  own module hierarchy. Assign items to ordered layers, reorder, rename; load from IntelliJ modules,
  from `build.xml`, or from the existing `.prepush-layers`. The resulting file is previewed live and
  written through the editor. OK is disabled until the rules are valid.
- **Jar classpath enforcement.** `lib <pattern>` lines list the jars on a layer's classpath (inherited
  by later layers). A file importing a class that exists only in a jar of a *later* layer is blocked.
  Jars are indexed by package, cached per jar (path, size, mtime). Only jars matched by a `lib` line
  take part; other jars are ignored. Jar patterns are repo-relative; jars outside the repository are
  not offered.
- **Compare jars with build.xml…**: lists jars IntelliJ has that Ant's `<classpath>` entries lack, and
  the reverse. The importer now also reads `<classpath>`, `classpath=`/`classpathref=`, `<path>`,
  `<pathelement>` and `<fileset>` into `lib` lines (first layer to list a jar owns it).

- **Jar selection per layer.** New `scan <pattern>` lines list where jars are found, including jars
  inside `.zip` files (shown as `zip!/entry`). New per-layer `forbid <pattern>` lines block jars for
  one layer. A file importing a class that only forbidden jars hold fails with *Forbidden jar*; a class
  also in an allowed jar passes. Everything is allowed until forbidden, so new jars need no edit.
- **Layers dialog, no typing needed.** Scan locations come pre-filled from IntelliJ's jar folders and
  detected zips/jar folders (*Detect…*, *Add folder or zip…*). Each layer lists every jar as a
  checkbox, checked by default; uncheck to forbid, right-click → *Uncheck all versions*. Include and
  exclude folders use folder pickers; *Edit pattern…* (entry right-click) remains for hand edits.
- **Quick fixes** on jar diagnostics in the Compilation Checker: *Check <jar> for '<layer>'* removes
  the forbid, *Allow <jar> in '<layer>'* adds a later-layer jar as `lib`, *Open Layers…*.

### Fixed

- Reopening the Layers dialog over an existing `.prepush-layers` kept no `root` lines, so it showed
  "No source root yet" until the layers were rebuilt.

### Changed

- The pre-push hook now also runs when a push changes a `.jar`, and a jar change triggers a full
  layer scan (a removed or swapped jar can break files that were not touched).

---

## [2.6.0] - 2026-10-23

### Added

- **Cross-layer import check.** Blocks pushes where a file in an earlier-compiled Ant layer imports
  in-repo source that only a later `<javac>` target compiles (for example a `crmcore` file importing
  a CRM-layer constants class). IntelliJ compiles the whole source tree as one module, so these
  compile locally and break only the layered build. Layers are read from `.prepush-layers` at the
  repository root (`root`, then `layer` blocks with Ant-style `include`/`exclude` patterns, in
  compile order). Imports of jar packages are ignored. On by default; does nothing without the file.
- The check reads the pushed HEAD (not the working tree), scans only changed files, and scans every
  layered file when the rules file changes or a Java file is deleted or moved. It runs before the
  compile and before reused clean build snapshots.
- **Generate from build.xml…** in the tool window: one layer per `<javac>` target in `depends`
  order, with property expansion, `includes`/`excludes`, nested patterns and `patternset refid`.
  Anything unresolved (`<import>`, unknown `${props}`) becomes a `# TODO` line. Preview before write.
- **Run Now** scans every layered file at HEAD.

### Changed

- The pre-push hook no longer skips pushes that only change `build.xml` or `.prepush-layers`.

### Known limitations

- The layer check needs the IDE; it does not run in the Gradle/Maven fallback when the IDE is closed.
- Fully-qualified class references without an `import` are not detected.

---

## [2.5.0] - 2026-10-20

### Added

- **Local AI CLI providers, auto-detected like `gh`.** The Claude and Codex commit-message
  providers now run the installed CLI (`claude -p`, `codex exec`) with the prompt on stdin and
  use the CLI's own login. Binaries are found via the shell PATH and common install
  directories (Homebrew, npm/nvm, bun, volta, pnpm, `~/.local/bin`, `~/.claude/local`).
- **Other local CLI** provider with presets for sahaa, Gemini CLI, Cursor Agent, Copilot CLI
  and opencode, and an editable args template (`{model}`, `{model?...}`, `{prompt}`).
- **Detect Installed CLIs...** in settings: scans all known CLIs and shows path, version and
  sign-in state; "Use Selected" fills the path and switches provider.
- Per-CLI path field with Auto-detect (browse when not found), model dropdown with a
  refresh button that fetches the CLI's models, and extra-args fields.
- Separate model setting for GitHub Copilot (`gh`).

### Changed

- Claude CLI and Codex CLI providers no longer call the Anthropic/OpenAI HTTP APIs; saved API
  keys are passed to the CLI as `ANTHROPIC_API_KEY` / `OPENAI_API_KEY`.
- Codex sign-in, sign-out and status honour the configured codex path.

### Fixed

- `codex login status` failures were shown as signed in.
- gh Auto-detect no longer runs subprocesses on the UI thread.

---

## [2.4.0] - 2026-10-16

### Added

- **Smart background build** (enabled by default; "Smart background build" in the tool
  window's Validation settings). Changed sources are compiled incrementally once the IDE
  has been idle for 90 s, or after a 20 s pause once sources have been unverified for
  15 min of continuous editing. At most one smart build every 5 min, never on a timer.
  Skipped while debugging, indexing, in power save mode, during another build, a push
  check, or a merge/rebase. Timings are tunable via `prepushchecker.smartBuild.*`
  registry keys.
- **Per-branch build snapshots** stored in the workspace file. Verdicts are keyed by a
  content fingerprint of the working tree (index blob ids plus working-tree and unsaved
  edits, module/SDK/dependency names), not by commit, so committing keeps the verdict.
  Every project-wide IDE build (the user's own, automake, push checks, smart builds) is
  recorded. Snapshots are dropped only when their branch is deleted (last 3 per branch,
  5 detached HEADs, 64 total).
- Switching branches restores that branch's last errors instantly instead of clearing
  the list; unknown states still clear it.
- Pushes whose exact sources already compiled cleanly within 24 h skip the compile.
  Error snapshots are never reused, so a stale failure can never block a push.
- Footer shows the smart build state (up to date, waiting for idle, running).

### Fixed

- The bypass warning no longer covers the whole tool window stripe icon; it is now a
  small corner badge (regression from 2.3.x `LayeredIcon` change).
- Added dark theme and New UI (20×20) variants of the tool window icon.
- "Report Issue" uses the GitHub icon instead of a warning glyph that looked like a
  second bypass warning; "Show Settings" uses the standard settings gear.

## [2.3.3] - 2026-10-09

### Fixed

- The generated pre-push hook no longer prints `printf: write error: Broken pipe` on
  pushes with large change lists. The source/build-change detection now greps the
  temporary changed-files list instead of piping into `grep -q`, which exited early.
- Tool window layout: settings rows (help icon, SHA format and trigger radio buttons)
  no longer wrap onto the next row and overlap it in narrow tool windows, and row
  heights follow the live preferred size.
- The toolbar and bypass bar are no longer stretched or squashed vertically, and long
  bypass and status text is clipped instead of overlapping the switch or timestamp.

## [2.3.2] - 2026-10-08

### Fixed

- The pre-push hook is now installed reliably on first plugin install. Previously the
  install ran before IntelliJ had registered the project's Git repositories, so nested
  and multi-root repositories were skipped and the failure was only logged.
- Hook installation now waits for VCS initialisation and listens for repository
  registration before doing any other startup work.
- Concurrent repairs of the same repository (project startup, dynamic plugin load and
  repository change events) are serialised, and hook files are written atomically, so
  a push can no longer see a half-written or duplicated hook.
- Git queries use the Git executable configured in IntelliJ instead of whatever `git`
  is on the IDE's PATH, so `core.hooksPath` is honoured when the IDE is started from
  the macOS Dock.
- Linked worktrees without a working `git` binary now get the hook in the main
  repository's hooks directory, where git actually reads it.
- "Recheck / Repair Git Hooks" now repairs every Git root of the project, not just the
  project base directory.

### Added

- A **Pre-push hook not installed** notification with an **Install Pre-Push Hook**
  button appears when the hook could not be installed for a project.

### Performance

- Healthy hooks are no longer rewritten on every repository change.

## [2.3.1] - 2026-10-04

### Fixed

- Subprocess timeouts now cover writing stdin as well as waiting for completion,
  preventing large input from hanging when a child does not read it.
- Cancellation, timeout, and I/O failures terminate the subprocess and its descendants
  and release process streams, preventing abandoned commands and I/O workers.
- Preserve original subprocess I/O exceptions instead of wrapping them in an opaque
  asynchronous completion error.
- JSON response parsing preserves numeric types and rejects malformed numbers and
  unescaped control characters instead of treating them as generated text.
- Updated the README version badge and latest-release reference.

### Performance

- Commands without stdin close the pipe directly, avoiding an extra input worker.
- JSON control-character escaping uses direct hexadecimal appends instead of allocating
  a formatter for every character.

### Tests

- Added JSON numeric-type, malformed-input, and control-character round-trip coverage.
- Added regression coverage for blocked stdin, stdin delivery and EOF, and cancellation
  cleanup of parent and child processes.

---

## [2.3.0]

### Security

- **Authenticated IDE compiler server.** The loopback server now requires a random per-session
  token, stored on line 2 of the owner-only `.idea/pre-push-checker/server.port` file and sent by
  the managed hook (`TOKEN=` header). Other local processes can no longer trigger compiles.
  Hooks are refreshed on project open; older hooks get `ERR unauthorized` and fall back to the
  build tool.
- Request lines (8 KB) and header counts are capped, and client connections use a bounded
  thread pool (8) instead of an unbounded cached pool.
- Requested paths outside the project and its git roots are ignored.
- Captured subprocess output is capped at 8 MB per stream.
- Gemini API key is sent via the `x-goog-api-key` header instead of the URL query string.

### Performance

- Subprocess output is streamed into a capped buffer instead of `readAllBytes`, and the server no
  longer creates an unbounded number of threads under load.

---

## [2.2.0]

### Changed

- **Bypass is now an on/off switch** instead of a one-shot "Force Next Push" toolbar button. A
  **Bypass push check** switch at the top of the tool window skips the compilation check for
  every push while on. It turns itself off after 1 hour (with a notification) and is always off
  when the IDE starts — the switch state lives only in memory, and any leftover token from a
  previous session is cleared on project open. The tool window icon shows a warning badge while
  the bypass is on.
- **Redesigned tool window.** Settings and results now sit in a resizable, remembered split, and
  the settings section can be hidden with a new gear toolbar button. Settings are grouped into
  Validation, Commit SHA, and Ignored Files sections, with shorter labels and `?` help icons in
  place of truncated tooltips.
- **Ignored Compilation Files** now uses a standard add/remove/search list instead of hand-rolled
  rows. Each row shows the file name with its parent folder dimmed; hover for the full path.
- Compilation results show the file name in bold, and failures of the check itself (for example
  a timeout) get a warning icon and are no longer counted as compile errors.
- The results footer now shows a status icon and the time the list last changed.

### Added

- New **Clear Results** toolbar action.

---

## [2.1.2]

### Fixed

- Ignored Compilation Files panel now expands dynamically with the tool window width — the list
  and Remove buttons were clipped when the panel was narrower than expected.
- Remove button is now always visible alongside each ignored file entry.
- Reduced vertical spacing between ignored file rows so the list is compact and readable.

---

## [2.1.0]

### Added

- Added local, project-level **Ignored Compilation Files** controls with file selection,
  per-file enable checkboxes, removal, and an **Ignore File** action on navigable diagnostics.
- Exact enabled paths are synchronized into the Git-excluded hook runtime settings so terminal
  and GUI Git-client fallback builds use the same verdict rules as IntelliJ.

### Changed

- Compiler diagnostics now share one normalized path matcher across IDE, Maven, Gradle, Kotlin,
  detached snapshot, macOS `/private`, multi-root, sidebar, and external-log paths.
- Ignored-only IDE failures count as clean and skip recovery rebuild. Mixed failures retain only
  blocking errors. Unknown, pathless, build/plugin, timeout, abort, and infrastructure failures block.
- Upgraded IntelliJ Platform Gradle Plugin from 2.16.0 to 2.18.1 and Kotlin Gradle Plugin from
  1.9.25 to 2.2.21, removing Gradle 9's deprecated `StartParameter` access. Replaced the
  tool-window error badge with a clean theme-safe code/checkmark icon.

### Security

- Ignoring files weakens local push validation. Rules remain local and exact-path-only; required
  remote CI and branch protection remain the authoritative gate.

## [2.0.5]

### Fixed

- Removed the modal IntelliJ `prePushHandler` path. IntelliJ, terminal, and GUI Git clients now
  use one managed Git hook, preventing duplicate compilation and editor-obscuring wait dialogs.
- Removed completed IDE and fallback verdict caches. Only identical requests waiting for the same
  active validation share work; every later push invokes the incremental compiler again.
- Any failed IntelliJ incremental compile now receives exactly one clean project rebuild. Only the
  rebuild result is published, preventing stale JPS diagnostics from blocking a valid push.
- Hook requests include repository root, expected HEAD, pushed-ref fingerprint, and changed paths.
  Branch, HEAD, or file drift during compilation aborts with a retry result instead of stale errors.
- Successful checks and repository changes clear old Compilation Checker errors.
- Dynamic plugin loading starts hook repair, compiler server, log listener, and repository monitor
  for every open Git root.

### Changed

- Successful IntelliJ validation is silent. Confirmed errors use a notification linked to the
  Compilation Checker tool window; plugin dialogs never reset or alter commits.
- Removed the custom rebase-precheck UI. Native Git/IntelliJ push rejection owns rebase handling.

---

## [2.0.4]

### Fixed

- **Failed compilation results no longer become stale cache entries.** IntelliJ and generated-hook
  failures are shared only with callers waiting for the same active validation. A later push always
  gets a fresh check, while exact clean results may be reused for 60 seconds.
- **Bounded JPS stale-cache recovery.** IDE validation now runs the incremental scope once and
  performs at most one clean project rebuild only for conservative classpath/output diagnostics such
  as missing annotation class files, unknown enum constants, or widespread package failures.
- **External fallback no longer inherits old build output.** Terminal and GUI Git-client fallback
  checks run in a temporary detached `HEAD` worktree instead of stashing and compiling inside the
  user's working tree.
- **Stuck IDE compiler callbacks cannot block all future checks.** The shared validation worker has
  a hard 300-second compilation deadline and invalidates cached freshness on timeout or abort.

### Performance

- Maven keeps the parallel `-T1C` fast path and retries once sequentially with `clean` only when the
  first output matches a likely stale classpath or reactor race.
- Removed the unsafe `maven.compiler.useIncrementalCompilation=false` override and the stacked
  generated-symbol/output/IDE rescue attempts.

### Tests

- Added regression coverage for stale Spring/JPA diagnostics, exact build counts, failed-result
  retries, clean-result expiry, concurrent fallback sharing, detached-worktree isolation, adaptive
  Maven retry, legacy cache migration, and compiler callback timeouts.

---

## [2.0.3]

### Fixed

- **False compilation errors after incremental recovery.** Failed incremental IDE checks now run
  one forced project compile before blocking a push. This restores automatic stale JPS
  classpath/output recovery for IntelliJ, terminal, and GUI Git-client pushes while preserving
  single-flight validation. Only the forced compile's final result is reported and cached.

---

## [2.0.2]

### Fixed

- **Duplicate builds from concurrent pushes.** IntelliJ, terminal, and GUI Git-client pushes now
  share one snapshot-aware validation. Matching pushes wait for the active build and receive the
  same result instead of launching another compiler run.
- **Retry-only IntelliJ push flow.** An IntelliJ push that starts validation now waits for it and
  continues or aborts the original push attempt automatically; users no longer need to retry after
  a background-build notification.
- **Concurrent build-tool fallback.** When the IDE compiler is unavailable, generated hooks use a
  process-safe repository lock and atomically published result so concurrent Maven or Gradle
  fallback checks run only once.

### Changed

- Requests for a different snapshot wait for the current validation, reuse it only when its scope
  and freshness cover the new push, and otherwise start exactly one subsequent validation.
- Validation waits are bounded to 300 seconds and surface timeout, cancellation, and infrastructure
  failures without approving the push or starting a competing build.

### Tests

- Added concurrency coverage for shared results, different snapshots, canceled waiters, timeouts,
  and concurrent generated-hook fallback execution.

---

## [2.0.1]

### Fixed

- **Immediate hook installation after install/reinstall.** Dynamic plugin loading now repairs Git
  hooks for projects already open in the IDE. Fresh installs and reinstalls no longer require a
  project reopen or manual **Repair Hooks** action.
- **Ownership-safe uninstall and disable cleanup.** The shared `pre-push` hook now stores plugin
  logic inside an explicit `BEGIN`/`END` block. Cleanup removes only that owned block and the
  dedicated `pre-push-prepushchecker` hook, preserving logic written by users or other tools.
- **Legacy hook migration.** Repair and cleanup recognize older unversioned snippets, normalize
  duplicates to one canonical block, and preserve unrelated hook content.
- **Safe orphan self-cleanup.** Generated managed hooks use the same block-aware cleanup rules when
  they detect that the plugin is no longer installed.

### Tests

- Added regression coverage for dynamic installation into open projects, legacy migration,
  modified shared hooks, uninstall cleanup, generated shell syntax, and executable self-cleanup.

---

## [2.0.0]

### Fixed

- **IntelliJ 2026.2 read-access assertion during project startup.** Kotlin
  `ProjectActivity` callbacks now dispatch blocking hook installation, log loading, and local
  server startup work to `Dispatchers.IO`. Reading the project SDK for the external-hook settings
  file now runs inside an explicit IntelliJ read action, preventing background coroutine workers
  from touching project model state without read access.

### Changed

- **Lighter stale-error recovery.** Failed scoped checks now retry once with IntelliJ's
  incremental **Build Project** (`CompilerManager.make`) operation instead of a forced
  full-project recompile (`CompilerManager.compile`). The retry runs the same incremental
  pass that the IDE's own *Build Project* action uses, so it is faster and avoids
  unnecessary recompilation of unchanged modules. Only the retry's final result can block
  the push; the initial scoped-check errors are not surfaced on their own.
- Updated the recovery guard method from `shouldForceProjectRecompile` to
  `shouldRetryWithProjectBuild` and renamed the tracking flag in both
  `PrePushCompilationHandler` and `PrePushLocalServer` to reflect the lighter strategy.
- Updated IDE feature description in `plugin.xml` to describe the incremental Build
  Project retry instead of the former forced recompile.

---

## [1.9.9]

### Fixed

- **Unexpected builds after edits.** Removed background IntelliJ compiler warmups triggered by
  source saves, Git repository changes, and project startup. Compilation now runs only when the
  user explicitly builds or when the plugin validates a push, preventing duplicate build runs and
  transient JPS missing-package/classpath diagnostics during editing.
- **Heavy stale-error recovery.** Failed scoped checks now retry once using IntelliJ's incremental
  **Build Project** operation instead of forcing compilation of the full project scope. Final
  errors still block IDE, terminal, and GUI Git-client pushes; clean retries clear false errors.

### Changed

- Removed the obsolete warmup registry setting and IntelliJ service/listener registrations.

### Performance

- External push requests now enter one fair per-project compile gate. Concurrent clients wait for
  active validation, then reuse its fresh cache result instead of starting competing JPS builds.
- Git subprocess stdout and stderr now drain concurrently on dedicated daemon I/O threads. This
  prevents large command output from stalling checks and avoids occupying the JVM common pool.
- Duplicate source paths from multi-commit pushes are normalized and resolved only once.

### Tests

- Added concurrent subprocess-output regression coverage; clean Gradle test suite passes.

## [1.9.8]

### Fixed

- **Stale JPS classpath/output errors blocking pushes.** A failed incremental IDE compile now
  triggers one project-wide recovery build before the plugin reports errors. This clears stale
  missing-package, missing-symbol, and dependency-classpath diagnostics when the project itself
  recompiles cleanly. The recovery applies to IDE, terminal, and GUI Git-client push paths.

### Tests

- Added recovery-policy coverage for failed, clean, aborted, and already-retried compilations.

## [1.9.7]

### Fixed

- **SHA copied before rebase completed.** After Commit now watches `HEAD` for up to 10 seconds
  and recopies every new stable revision, ensuring final rebased/amended SHA reaches clipboard.
- **Stale SHA watcher overwriting newer commit.** A newer successful commit cancels the previous
  watcher and invalidates its pending clipboard updates.
- **False push blocks from stale IntelliJ problem cache.** Pre-push validation now recompiles
  files flagged by IntelliJ's problem cache and blocks only when the current compiler reports
  errors. Stale missing-package warnings are ignored after a clean compile.

### Tests

- Added regression coverage for transient, rebased, final, invalid, and duplicate SHA reads.
- Full Gradle test suite passes with stale problem-cache validation enabled.

## [1.9.5]

### Fixed

- **Wrong commit SHA during multi-step Git updates.** After Commit could copy the first
  transient `HEAD` revision while Git/IntelliJ advanced the repository through two or more
  post-commit updates. The handler now polls `HEAD` in the background and copies only after
  three consecutive identical SHA reads, with a bounded timeout and project-base fallback.

### Tests

- Full Gradle test suite and plugin packaging completed for the 1.9.5 release.

## [1.9.4]

### Fixed

- **Wrong commit SHA after branch switches or delayed IDE processing.** The After Commit
  clipboard flow read `HEAD` from a pooled task, so a branch switch before that task ran
  could copy the new branch tip instead of the commit that had just succeeded. The handler
  now refreshes IntelliJ's exact Git repository and captures its post-commit revision before
  returning to the event loop; subprocess lookup remains only as a fallback.

### Changed

- **AI generation progress icon.** The commit-message generator now shows a stop icon and
  disables duplicate clicks while generation is in progress, restoring the generator icon
  when the request finishes or fails.

### Tests

- Full Gradle test suite passes.

## [1.9.3]

### Fixed

- **Nested-repo clipboard SHA regression (parent repo shadowed the nested repo).**
  The 1.9.2 root-lookup refactor appended *every* panel fallback root after the committed
  files, so in a nested-repository layout the enclosing parent repository could still be
  probed for `HEAD` and win over the nested repository that actually owns the commit —
  reintroducing the wrong-SHA symptom the release set out to fix. Two regression tests
  added alongside that refactor also encoded contradictory expectations and were failing
  against the shipped code, so the build was red.
  Fix: `preferredRepositoryLookupLocations` now reduces the fallback roots through
  `selectCommitRoots` (which keeps only the deepest/most-nested root that owns each
  committed file), and `selectCommitRoots` falls back to the *single deepest* root — never
  the full root set — when no committed file can be anchored. This guarantees a nested
  repository is never shadowed by its parent when the SHA is read.

### Changed

- **Code cleanup in `CommitShaClipboardCheckinHandler`.** Deepest-first root ordering is
  now factored into a single shared `sortRootsDeepestFirst` helper (previously duplicated),
  and the lookup-ordering documentation was consolidated into one accurate Javadoc block.

### Tests

- Reconciled the two `preferredRepositoryLookupLocations` regression tests in
  `CommitShaClipboardCheckinHandlerTest` with the sound deepest-owning-repository
  behaviour; the full suite is green again.

---

## [1.9.2]

### Fixed

- **Wrong commit SHA copied in nested-repo layouts.**
  The clipboard path could resolve a parent repository instead of the exact repository
  that owns the committed or pushed files, so the copied SHA could come from the wrong
  Git root.
  Fix: After Push now prefers the pushed tip directly from the push payload, and both
  clipboard paths keep their repository lookup scoped to the exact repository root before
  falling back to a raw path.

### Tests

- Added regression coverage for nested repository root selection in
  `CommitShaClipboardCheckinHandlerTest`.

---

## [1.9.1]

### Fixed

- **Branch-wise prefix convention not followed (regression).**
  The AI commit message generator resolved the current branch by shelling out to `git` against `project.getBasePath()` *first*, only consulting IntelliJ's Git integration as a fallback. In multi-root projects — or whenever the project base path is not the repository root that owns the staged changes — this returned the wrong or a stale branch, so the rules-file branch gate selected the wrong prefix (while GitHub Copilot, which reads the IDE's live branch, worked correctly with the same `.md`).
  Fix: branch resolution now consults IntelliJ's **`GitRepositoryManager` → `GitRepository.getCurrentBranch()`** (the IDE's live, authoritative repository model that watches `.git/HEAD`) as the primary source for every repo root, falling back to a `git` subprocess only when the model is not populated (detached HEAD, non-git4idea/test contexts). The branch that owns the collected diff is threaded straight through into both the system prompt (prefix/`{branch}` substitution and the git-facts block) and the user prompt (`Current branch: <name>`), so the prefix reflects the actually checked-out branch. No branch names or prefixes are hardcoded — the rules file still drives every decision, repository-agnostically.

- **Incorrect commit SHA copied to clipboard.**
  The clipboard read `HEAD` from the raw `commit.getRoot()` / panel-root path, which can point at a submodule directory or an unrelated root in multi-root layouts, so the copied id was not the commit git actually created.
  Fix: every committed/pushed root is now mapped to its enclosing repository via IntelliJ's Git integration (**`getRepositoryForRootQuick` / `getRepositoryForFileQuick`**) before the authoritative `git rev-parse HEAD` is run against that repository's canonical root. This applies to both the *After Commit* and *After Push* triggers. The copied SHA is therefore always the real Git commit id, across any repository. Base-path and VCS-log lookups are retained only as ordered fallbacks.

### Tests

- Added regression coverage asserting the resolved active branch is threaded into the prompt (`CommitMessagePromptBuilderTest`) and that repository-root selection for the clipboard SHA is prefix-safe in multi-root layouts (`CommitShaClipboardCheckinHandlerTest`).

---

## [1.8.9]

### Fixed

- **`ISSUEFIX:` not applied on the default branch (branch-gate mis-classification).**
  1.8.8 resolved the default branch only from git (`git symbolic-ref refs/remotes/origin/HEAD`). When `origin/HEAD` is unset locally, or the team's default branch name does not match what `origin/HEAD` points to, the gate wrongly classified the real default branch as *non-default* and therefore suppressed `ISSUEFIX:` on it (while still applying it elsewhere).
  Fix: added an explicit **Default branch (rules gate)** setting under *Settings → AI Commit Message Generator*. When set it is authoritative for the branch gate, so `ISSUEFIX:`/`DOCS:` are treated as allowed on that branch and forbidden on every other branch — exactly as the rules file specifies. Git auto-detection (now also consulting `init.defaultBranch`) is used only when the field is blank, and when nothing can be resolved the plugin no longer asserts a wrong verdict — it instructs the model to run Step 0 itself.
  Branch-name comparison is now case-insensitive and tolerant of `refs/heads/` / `origin/` prefixes, and the verdict block spells out the allowed/forbidden prefixes explicitly.

### [1.8.8]

### Fixed

- **Branch-specific commit rules applied inconsistently.**
  The branch gate in a team rules file (e.g. `.github/git-commit-instructions.md`) relied entirely on the AI running `git branch --show-current` and guessing whether the current branch was the repository default. As a result the prefix (`ISSUEFIX:` vs `METHOD_ENTRY:`/`TESTCASE:`) applied on some branches but not others.
  Fix: the plugin now resolves the current branch **and** the repository default branch (`git symbolic-ref --short refs/remotes/origin/HEAD`, falling back to `git rev-parse --abbrev-ref origin/HEAD`) in code, then injects a concrete *default / non-default* verdict into the system prompt so the branch gate is deterministic instead of guessed by the model.

- **`.github/git-commit-instructions.md` not auto-detected.**
  Added it to the default rules-file candidate list (previously only `.github/commit-instructions.md` and `COMMIT_RULES.md` were auto-detected), so teams using this filename get their rules applied without setting a custom path.

- **YAML front-matter leaked into the AI prompt.**
  A leading `--- apply: always ---` block is now stripped from the rules file before it is sent to the model. `---` horizontal rules elsewhere in the body are preserved.

- **Wrong commit SHA copied to clipboard (After Push trigger).**
  The pushed tip was chosen by the highest committer *timestamp*, which is not the branch head after a rebase, amend, or cherry-pick (commit dates are not monotonic with DAG order), so a non-tip commit could be copied.
  Fix: the tip is now selected **topologically** — the commit in the push set that is not a parent of any other commit — with the timestamp heuristic retained only as a fallback when no unique tip can be determined.

- **Stale or wrong SHA copied to clipboard (After Commit trigger).**
  The primary source was git4idea's `repo.update()` + `getCurrentRevision()`, whose refresh is asynchronous and could return the pre-commit (parent) revision.
  Fix: the primary source is now a synchronous `git rev-parse HEAD` subprocess run after the commit object is written (which always returns the newly created commit). The git4idea model and `project.getBasePath()` lookups are retained as ordered fallbacks.

---

## [1.8.7]

### Fixed

- **Wrong SHA copied to clipboard after push (After Push trigger).**
  The previous implementation called `git rev-parse HEAD` from `commit.getRoot().getPath()`. When a push includes submodule-update commits their root resolves to the submodule directory, so `HEAD` there is the submodule's tip — not the commit the user actually pushed.
  Fix: reads the SHA directly from `VcsFullCommitDetails.getId()` (the commit with the highest timestamp across all push details), with no subprocess and no dependency on root-path resolution. The old git-subprocess loop and `project.getBasePath()` fallback are retained in order.

- **Stale or wrong SHA copied to clipboard after commit (After Commit trigger).**
  The previous implementation iterated `panel.getRoots()` with a bare `git rev-parse HEAD` subprocess, which could return a pre-commit cached value on some systems or pick the wrong repository root in multi-root projects.
  Fix: uses `GitRepositoryManager → repo.update() → getCurrentRevision()` as the primary path (forces a fresh read of `.git/HEAD` through git4idea's own model). The subprocess-per-root loop and `project.getBasePath()` are retained as ordered fallbacks.

---

## [1.8.5]

### Fixed

- **Auto-copy SHA not working on macOS (After Commit).**
  `CheckinProjectPanel.getRoots()` was called from a background thread inside `executeOnPooledThread`. On macOS, AWT's stricter threading model caused `getRoots()` to return an empty/invalid result so the HEAD SHA was never resolved and nothing reached the clipboard.
  Fix: roots are now captured on the EDT (where `checkinSuccessful()` is invoked) before dispatching to the pooled thread.

- **Auto-copy SHA not working on macOS (After Push) — edge-case fallback.**
  When `PushInfo.getCommits()` returned commits without a resolvable `VirtualFile` root (force-push or empty-push edge cases), the SHA lookup fell through with a null result and no copy occurred.
  Fix: added a fallback to `project.getBasePath()` so the HEAD SHA is still resolved even when commits carry no root.

- **Settings panel: Format / Copy-on sub-row misaligned.**
  The "Format: … Copy on: …" row below the "Copy commit SHA to clipboard automatically" checkbox was shifting right in the tool window. In a `BoxLayout Y_AXIS` container, the row's default `CENTER_ALIGNMENT` conflicted with the `LEFT_ALIGNMENT` of the checkboxes above it.
  Fix: `shaSubPanel.setAlignmentX(Component.LEFT_ALIGNMENT)`.

---

## [1.8.4]

### Added

- **Configurable clipboard SHA settings.** The Compilation Checker settings panel now exposes three options for the auto-copy feature introduced in 1.8.3:
  - **Enable / disable** — "Copy commit SHA to clipboard automatically" checkbox (default: on). Unchecking it disables the feature entirely while preserving your format and trigger preferences.
  - **SHA format** — `Full SHA (40 chars)` / `Short SHA (7 chars)` radio buttons. Short SHA uses the standard 7-character abbreviation.
  - **Copy trigger** — `After Push` / `After Commit` radio buttons. "After Push" is the previous default — the SHA is copied once the push is allowed. "After Commit" copies immediately after a successful IDE commit (before the push step), implemented via a `CheckinHandlerFactory`.

---

## [1.8.3]

### Added

- **Commit SHA auto-copied to clipboard after push.**
  Every time the pre-push check passes and the push is allowed, the full 40-character
  HEAD commit SHA is automatically written to the system clipboard. A balloon notification
  *"Commit SHA Copied"* confirms the action in the IDE — the SHA is immediately ready to
  paste into a PR description, ticket, Slack message, or anywhere else.
  Covers all push-allowed paths: clean compile pass, IDE-problems overridden with
  "Push Anyway", errors resolved, and no-source-change pushes.

---

## [1.8.2]

### Fixed

- **Branch-specific prefix not applied in AI commit message generator.**
  The `{branch}` placeholder in the *Prefix / ticket template* setting was never resolved —
  the raw token `{branch}` was sent verbatim to the AI, which either echoed it or silently
  dropped the instruction. The generator now reads the current branch name via
  `GitRepositoryManager` (with a `git rev-parse --abbrev-ref HEAD` subprocess fallback) and
  substitutes the placeholder before building the prompt.
  Degrades gracefully to an empty string on detached HEAD.

- **AI ignores branch gate in Decision Tree rule files — wrong prefix selected.**
  When a rules file (`.github/commit-instructions.md` / `COMMIT_RULES.md`) contains a
  Decision Tree with a branch gate (e.g. "default branch → `ISSUEFIX:`, feature branch →
  `TESTCASE:`"), the AI was producing the wrong prefix (`TESTCASE:`, `REFACTOR:`) even on
  the default branch. Root causes fixed:
  - The rules file is now placed **at the top** of the system prompt so it is evaluated
    before any other instruction, and a `=== … OVERRIDE all generic guidance ===` header
    makes its precedence explicit.
  - The generic Conventional Commits type list (`feat, fix, refactor, test, …`) is now
    **suppressed** when a rules file is present — it was the primary cause of the wrong
    prefix because the AI pattern-matched diff content to those generic types before
    applying the branch gate.
  - A `CRITICAL ENFORCEMENT` directive is injected immediately after the rules file content,
    naming the current branch and mandating step-by-step execution of the Decision Tree.
  - Staged file paths are extracted from the diff and listed as `Staged files:` in the user
    prompt so the AI can evaluate file-type steps (doc vs. non-doc) without parsing the
    full diff body.

- **AI unaware of current branch when applying rule-file prefix rules.**
  The system prompt previously contained no branch context, so branch-specific instructions
  could not be honoured. The user prompt now includes `Current branch: <name>` and the
  system prompt includes the branch in the enforcement directive.

### Changed

- **`.github/commit-instructions.md`** — added *Branch-specific prefix* and
  *Decision Tree support* sections documenting the `{branch}` placeholder, prompt
  structure, and enforcement behaviour.

---

## [1.8.1]

### Added

- **ChatGPT browser OAuth device sign-in flow.** The Codex provider in Settings now supports a full OAuth 2.0 device-authorization flow: a browser tab opens for code approval, the plugin polls for the token in the background, and the result is stored securely in IntelliJ PasswordSafe. The Codex settings card shows live sign-in status with **Sign In**, **Sign Out**, and **Refresh** actions.
- **CLI auth status in Settings.** The settings card for CLI-based providers (GitHub Copilot, llm, Claude CLI) now shows a live auth/availability status label so you can confirm a provider is ready without leaving the IDE.

### Fixed

- **Multi-repo diff collection.** The AI commit message generator now uses `GitRepositoryManager` to gather diffs from all Git roots in the project, with a per-root fallback chain (staged → unstaged → HEAD diff). Fixes blank prompts in mono-repos with sub-modules and multi-root workspaces.
- **EDT blocking in Codex auth refresh.** Auth-file reads (`~/.codex/auth.json`) and status checks are now performed on a background thread; the settings label updates on the EDT, eliminating UI freezes when the Codex card is opened.
- **Browse listener wiring for rules-file picker.** The file chooser browse listener was not wired correctly in certain IDE versions, preventing the rules-file path from being populated. Fixed by using the updated `addBrowseFolderListener` overload.
- **Commit control cast in Git Commit dialog.** Resolving the commit message control now uses `e.getData(...)` directly with `COMMIT_WORKFLOW_UI` instead of casting, fixing a `ClassCastException` on some IntelliJ builds.
- **OAuth browser launch on all platforms.** `Desktop.getDesktop().browse(...)` is now wrapped with per-OS fallbacks (`xdg-open`, `open`, `start`) so the sign-in browser tab opens correctly on Linux and older macOS JDK configurations.

### Changed

- **`CommitWorkflowUi` API for commit message injection.** The "Insert AI message" action now resolves the commit panel via `COMMIT_WORKFLOW_UI` and calls `commitMessageUi` — matching the stable public API and avoiding internal casts that broke on recent platform builds.
- **AI plugin availability checks via `PluginManagerCore`.** JetBrains AI plugin detection now verifies that the plugin's class loader is present (via `PluginManagerCore`) instead of calling the deprecated `isEnabled()` method, fixing false "AI Assistant not available" warnings on current IDE versions.
- **Removed OAuth token-refresh retry.** The Codex OAuth flow no longer retries a stale token on HTTP 401; it fails fast and prompts re-authentication instead, preventing silent infinite-retry loops.

---

## [1.8.0]

### Added

#### AI Commit Message Generator
A full AI-powered commit message generator, accessible from two places:
- ⚡ **Compilation Checker tool window** toolbar button
- ⚡ **Git Commit dialog** action (`Vcs.MessageActionGroup` — same row as the Copilot button)

The button is **disabled/greyed out** when there are no staged or local changes (matches Copilot's visual behaviour).

#### Nine AI providers

| Provider | Auth | Notes |
|----------|------|-------|
| **JetBrains AI** | IDE sign-in | Requires AI Assistant plugin (`com.intellij.ml.llm`), optional soft dep |
| **OpenAI** | API key → PasswordSafe | Calls `gpt-4o` or any configured model |
| **Anthropic** | API key → PasswordSafe | Calls Claude 3.5 Sonnet |
| **Google Gemini** | API key → PasswordSafe | Calls Gemini 1.5 Flash |
| **Ollama** | None | Local server, configurable base URL (default `localhost:11434`) |
| **Codex (ChatGPT Account)** | ChatGPT OAuth via Codex app | Reads `~/.codex/auth.json` written by the Codex desktop app — **no API key needed** |
| **GitHub Copilot** | `gh auth login` | Calls Copilot Chat API via `gh auth token` |
| **Claude CLI** | `ANTHROPIC_API_KEY` / PasswordSafe | Reads env var or stored key, calls Anthropic API |
| **llm CLI** | Per-provider key (`llm keys set`) | Simon Willison's tool — 60+ model providers via plugins |

#### Custom commit message rules
- **Conventional Commits** format enforcement (`feat:`, `fix:`, `chore:`, …)
- **Max subject line length** (default 72 characters)
- **Prefix / ticket template** (e.g. `[JIRA-{branch}]`)
- **Language / tone** (e.g. "English, concise")
- **Auto-detect scope** from changed file paths
- **Extra free-form instructions** appended to every prompt

#### Project-level rules file (team sharing)
Place `.github/commit-instructions.md` (or `COMMIT_RULES.md`) in the project root and commit it. The plugin appends it verbatim to the AI system prompt — every developer picks up the same rules with no IDE settings change. A starter template is included at `.github/commit-instructions.md`.

- **Browse button** in Settings — IntelliJ file chooser rooted at the open project, filtered to `.md` / `.txt`
- Selected paths are **auto-converted to project-relative** so the setting is portable across machines
- **Live status label** shows whether the file was found (`✓`) or is missing (`⚠`)

#### Settings page
**Settings → Tools → Pre-Push Checker — AI Commit Message Generator**
- Per-provider auth configuration with per-provider hints
- **Auto-detect buttons** for CLI providers (probes shell PATH, Homebrew, npm-global, asdf, pip, Cargo)
- Codex card shows live ChatGPT sign-in status and **"Open Codex App"** button
- GH Copilot card shows live `gh auth` status
- **Test Connection** button for all providers
- Model override per provider
- All commit message rule options

### Security
- **Shell injection guard reinstated** in `CliPathResolver.whichViaShell()` — only bare executable names matching `[A-Za-z0-9._+-]+` are passed into `sh -c` scripts, blocking injection via user-controlled Settings values (e.g. a compromised `commitMessageGenerator.xml`). Guard applied at both the method entry (chokepoint) and the call-site.

### Fixed
- **CLI auto-detection** — all CLI providers now resolve their executable by sourcing the user's rc files (`.zshenv`, `.zshrc`, `.bashrc`, etc.) and probing common install locations. Fixes "tool not found" errors when IntelliJ is launched as a GUI app with a stripped PATH.
- **`node: No such file or directory` (exit 127)** — resolved by injecting the shell-augmented PATH into every `ProcessBuilder` subprocess environment.
- **Codex CLI `stdin is not a terminal`** — the Codex CLI is a TUI agent that requires a real TTY. Fixed by switching to direct HTTP API calls using the ChatGPT OAuth token from `~/.codex/auth.json`, eliminating the subprocess entirely.
- **Codex CLI `unexpected argument` errors** — various `codex` CLI versions reject positional arguments and flags differently. The HTTP approach removes all CLI argument parsing issues.
- **Infinite "Contacting AI provider…"** — the Python PTY subprocess never exited. Fixed by removing the subprocess and using the direct HTTP approach.

---

## [1.7.2]

### Fixed
- **Consistent `.kts` classification.** Kotlin script files are now recognized as compilable sources by both the in-IDE push handler and the external loopback server, eliminating an inconsistency where a pushed `.kts` source file was visible to the loopback path but invisible to the in-IDE path. Build scripts such as `build.gradle.kts` / `settings.gradle.kts` remain classified as build files.
- **Stricter loopback `CHECK` protocol.** The per-project pre-push server now requires an exact `CHECK` request line instead of any line starting with `CHECK`, rejecting malformed clients with `ERR unknown-request`.
- **Leaked subprocess on snapshot-build cancellation.** When a strict A/B snapshot validation is cancelled (or fails with any unexpected throwable while waiting on git / Gradle / Maven), the spawned process is now force-destroyed before the exception propagates, so a cancelled check no longer leaves a multi-minute Gradle/Maven build running in the background.
- **Race in port-file publication.** The loopback server's `.idea/pre-push-checker/server.port` is now written via a temp file and atomic rename, so concurrent hook reads cannot observe a zero-byte / partial file and silently fall back to the build-tool path.
- **`ExternalPushErrorLoader.LAST_PARSED` no longer leaks across project open/close cycles.** The static dedup fingerprint map now drops its entry when the project is disposed, so repeated open/close cycles cannot accumulate unbounded entries.

---

## [1.7.1]

### Changed
- **Dedicated repair-hook icon.** The Compilation Checker tool window now uses a plugin-specific repair icon for the Recheck / Repair Git Hooks action instead of the generic refresh icon.

### Fixed
- **Stale build-output fallback false positives.** When the external Maven/Gradle fallback reports `bad class file` errors caused by missing class files under `target/classes`, `target/test-classes`, or `build/classes`, the hook now refreshes generated class output and retries once before blocking. The hook log now reflects the refreshed compile result instead of stale cache output.

---

## [1.7.0]

### Added
- **Hook repair action.** The Compilation Checker tool window can now repair and normalize managed Git hooks from the IDE, restoring missing or stale hook wiring without a manual reinstall.

### Changed
- **Improved `core.hooksPath` handling.** Hook installation, repair, exclude cleanup, and current-state inspection now resolve custom hook directories and shared git directories more reliably, including canonical path comparisons for symlinked hook locations.

---

## [1.6.0]

### Added
- **Clean-commit ledger.** `CompilationErrorService` now tracks HEAD SHAs that have been verified clean by a successful compile. After a rebase, merge, or pull that fast-forwards onto an already-verified upstream commit, the pre-push handler reuses the cached clean verdict instead of recompiling. Backed by the new `GitOperations` utility, which inspects local git state (HEAD SHA, merge/rebase-in-progress, upstream tracking) without shelling out for every check.
- **Optional pre-compile rebase advisory (`prepushchecker.rebasePrecheck.enabled`, off by default).** When enabled, `PrePushCompilationHandler` fetches each push root before scheduling the compile and prompts the user to rebase first if the remote is ahead. Ensures the build runs against the integrated tree so locally-clean-but-remotely-stale pushes do not surprise the CI. Off by default because every push would otherwise pay a network round-trip.
- **Repo-change-driven warmup compile.** `CompilationWarmupService` now subscribes to `GIT_REPO_CHANGE`, so branch switches, fetches, pulls, and rebases trigger a debounced background project compile (30s cooldown to absorb bursts of state-change events from a single git operation). The compiler cache is hot for the integrated tree by the time the user pushes, turning most post-VCS-operation pushes into no-ops.

---

## [1.5.3]

### Fixed
- **Generated getter/setter/builder false positives on first push.** Terminal, force-push, and GUI git client fallback compilation now retries once with full compile scope (`classes testClasses` / `test-compile`) when the narrow compile reports only generated-style missing-symbol errors (`get*`, `set*`, `is*`, `*Builder`). If the full retry still contains only those generated-symbol errors, the hook treats the output as a non-blocking false positive instead of requiring a second push.
- **Force Push retry bypass.** The plugin's force-push action now writes the one-shot bypass token before running `git push --force-with-lease`, preventing the managed hook from blocking the force-push retry.

---

## [1.5.1]

### Fixed
- **External push false-block race (Sublime Merge / terminal).** The managed hook now waits longer for IntelliJ's local compile service to come online before falling back to Maven/Gradle, which fixes first-attempt push failures that were passing on an immediate second push.
- **Generated getter/setter fallback noise.** When build-tool fallback reports generated-symbol style `cannot find symbol` failures (`get*`/`set*`/`is*`) and IntelliJ is running, the hook now retries IntelliJ incremental compile once before aborting the push.
- **Uninstall leftovers in previously-open repos.** The plugin now tracks managed repositories globally and proactively cleans their managed hook/cache/exclude entries on uninstall, not only for projects currently open in the IDE.

### Changed
- Added explicit fallback reason logging when IntelliJ incremental compile cannot be reached, making Sublime/terminal hook failures directly diagnosable from `.idea/pre-push-checker/last-run.log`.

---

## [1.4.8]

### Fixed
- **Reduced false push-blocks in external fallback compilation.** When IntelliJ socket compilation is unavailable and the managed hook falls back to Maven/Gradle, failures that look like generated-symbol noise (for example Lombok-style `get*`/`set*`/`is*` or `*Builder` `cannot find symbol`) are no longer treated as blocking if they do not reference files included in the outgoing push.

### Changed
- Refactored managed hook fallback checks into explicit script helpers (`compile_failure_touches_pushed_files`, `looks_like_generated_symbol_false_positive`) and tracked build-file changes separately so strict blocking behavior is preserved for build-graph edits.

---

## [1.4.6]

### Changed
- **Prefer IDE compilation more reliably when IntelliJ is running in background.** If the first socket attempt fails, the managed pre-push hook now detects a running IntelliJ process and retries IDE compile checks briefly before falling back to Gradle/Maven.

### Performance
- **Fallback compile result reuse for unchanged HEAD.** When fallback mode is used (IDE unavailable), the hook now reuses the last successful fallback result for the same `HEAD` and compile mode (`main`/`test`/`all`), avoiding redundant rebuilds on repeat pushes with no new commits.

---

## [1.4.5]

### Fixed
- **External IntelliJ fast-path false positives.** Terminal, Sublime Merge, and other external git clients no longer block pushes from stale IntelliJ editor problem-cache entries. The loopback server now reuses only cached successful compile verdicts; cached failures are rechecked with `CompilerManager.make` before the hook reports an error. This prevents stale generated-symbol failures for Lombok-style getters, setters, and builders from persisting until the user manually runs the IntelliJ compilation check.

---

## [1.4.4]

### Fixed
- **Lombok ghost errors in the Maven fallback.** When the IDE socket is unreachable and the hook (or the in-IDE strict snapshot guard) falls back to `mvn` / `./mvnw`, Maven's incremental compiler could re-compile a consumer against a stale `target/classes` copy of an `@Getter` / `@Setter` class — emitting false `cannot find symbol` errors (e.g. `setCloseIcon`, `setFromSheetView`, `isFromSheetView`) immediately after a merge that introduced new Lombok-generated members. Both Maven invocation sites now pass `-Dmaven.compiler.useIncrementalCompilation=false` so annotation processing always sees fresh sources. The IDE fast path (`PrePushLocalServer` → `CompilerManager.make`) was unaffected and is still used whenever IntelliJ is running.

---

## [1.4.3]

### Fixed
- Managed hook now includes full PATH reconstruction (`bootstrap_build_tool_path`) for GUI git clients (Sublime Merge, SourceTree, GitHub Desktop) that launch hooks with a stripped environment. Sources the user's shell rc files (`.zshrc`, `.bash_profile`, etc.) and appends known install locations (`/opt/homebrew/bin`, SDKMAN, jenv, asdf) so `mvn`/`gradle` resolve correctly without a Maven or Gradle wrapper present.

---

## [1.4.2]

### Changed
- No functional changes. Version bump for distribution.

---

## [1.4.1]

### Fixed
- Removed deprecated IntelliJ `PerformInBackgroundOption` usage from the background pre-push check and auto-retry push tasks while preserving the same always-background behavior through `Task.Backgroundable`'s default constructor. Plugin Verifier for IntelliJ IDEA 2026.1.1 now reports the plugin as compatible without deprecated API warnings.

---

## [1.4.0]

### Added
- **Symbolic A/B detection (`SymbolicAbCheck`).** Before the snapshot compile, the strict guard parses `git diff HEAD` of unpushed local files for newly added method/class/field declarations and scans the HEAD content of pushed files for word-boundary references. A match blocks the push immediately with a per-symbol message (`[ImportNewAction1.java] references 'test', defined only in unpushed local change to ImportUtil.java`). Catches the canonical A/B case in milliseconds without invoking a build, so it works even when the HEAD snapshot has unrelated compile noise (missing generated sources, multi-module install gaps).
- **macOS `/private` path normalization** in `normalizeSnapshotOutput`. javac/Maven canonicalize `/var/folders/...` to `/private/var/folders/...`; the snapshot worktree-path replacement now strips both forms so `filterSnapshotErrors` actually retains errors in pushed files.
- **Auto-retry push on success.** When the background pre-push compilation passes, the plugin automatically runs `git push` per repository root (sequential, 120s timeout per repo, isolated `Task.Backgroundable`). Stdin is redirected from `/dev/null` and `GIT_TERMINAL_PROMPT=0` / empty `*_ASKPASS` env vars are set so a missing credential surfaces immediately as an error instead of hanging on a TTY prompt. Per-push elapsed-ms is logged to `idea.log`.
- **Failure-choice dialog.** When the background compile finds errors, a modal dialog presents four options: **Reset Commit** (soft-reset the pushed commits, keep changes in the working tree, reuses the existing abort-commit runnable), **Push Anyway** (run the auto-push path despite errors), **Leave Commit** (no-op, keep commit and skip push), **Cancel**.
- **HEAD-snapshot stash in the managed pre-push hook fallback.** When the IDE socket is unreachable and the hook falls back to running Gradle/Maven directly, it now `git stash push --include-untracked`'s the working tree first so the build sees only HEAD content. A trap on `EXIT INT TERM HUP` guarantees the stash is popped even on user interrupt or build crash. Closes the A/B coverage gap when the IDE is closed and pushes happen via terminal / Sublime Merge / GitHub Desktop.

### Changed
- `scheduleBackgroundPrePushCheck` now takes the original `List<PushInfo>` so success/failure handlers can re-issue the push or run the soft-reset action.
- `notifyBackgroundCompilationFinished` replaced by `handleBackgroundCompletion`; success and failure each take their own UX path (auto-push vs. choice dialog) instead of a single notification.

### Fixed
- Strict A/B snapshot validation no longer slips through silently when the HEAD compile fails but no parsed errors fall under the pushed paths. The new symbolic check usually catches these cases first; the snapshot path remains the secondary safety net.

---

## [1.3.1]

### Added
- **Active strict A/B dependency guard.** The side-panel toggle now has behavior: when enabled, IDE pushes and external pushes routed through the running IDE are blocked if relevant local source/build changes could make the live working tree differ from the pushed snapshot.

---

## [1.3.0]

### Added
- **External pushes can now reuse IntelliJ's incremental compiler.** The managed hook contacts a local loopback server when the IDE is open, so terminal and GUI-client pushes can validate with JPS before falling back to Gradle or Maven.
- **Debounced warmup compiles** run after source saves, keeping compiler caches hot so pre-push checks can usually reuse a fresh verdict.
- **Dependent-module compile scopes** include modules that depend on changed modules, catching caller-side breakage without forcing a full project build on ordinary pushes.

### Changed
- External push handling now bounds concurrent client workers and caps requested path lists, falling back to project-scope compilation when a request is too large to keep memory usage predictable.
- Plugin-owned hook/log/cache paths are added to the repo-local `.git/info/exclude` and cleaned up when the plugin is disabled or uninstalled.

### Performance
- Compiler error lists are compacted to a bounded number of entries, and very long entries are truncated before being retained or shown in the tool window.
- External hook log parsing deduplicates and compacts parsed errors, and skips reparsing identical log snapshots.

---

## [1.2.0]

### Added
- **Errors from external pushes now surface inside IntelliJ.** The managed hook writes its full output to `.idea/pre-push-checker/last-run.log`. A new startup activity (`ExternalPushErrorLoader`) loads that log on project open and watches it for updates. When the hook reports a non-zero exit, matching `path:line:col: error: message` lines are parsed into the Compilation Checker tool window (same navigation / tooltip / icons as in-IDE pushes), and a notification fires with an **Open Compilation Checker** action.
- `Pre-Push Compilation Checker` notification group.

### Changed
- **Hook installation now resolves the hooks directory via `git rev-parse --git-path hooks`,** so pushes are guarded in:
  - worktrees (where `.git` is a file pointing to the real gitdir),
  - submodules,
  - repos that set `core.hooksPath` (Husky et al.).
  Falls back to parsing `.git` as either a directory or a `gitdir:` pointer when git itself is unavailable.
- External hook now compiles **both main and test** sources (`./gradlew classes testClasses` / `mvn test-compile`) so test-only breakage is caught.
- Managed wrapper is re-written on every project open, so hook upgrades ship automatically without a manual reinstall.
- Hook script no longer uses the Gradle `--daemon` flag (it's implicit and interferes with `--console=plain` in some setups) and now logs via `tee` to the shared log file.

### Fixed
- External pushes from Sublime Merge / SourceTree / GitHub Desktop now reliably trigger the pre-push compile check on repos with non-standard `.git` layouts.

---

## [1.1.0]

### Added
- **Report Issue** toolbar action in the Compilation Checker tool window — opens the plugin's GitHub Issues page with a pre-populated, concise title.
- Tooltips on the error list showing the full raw entry so the deep project path stays discoverable on hover.

### Changed
- Cleaner error-list rendering: entries show as `FileName:line:col  —  message` instead of the raw `[deep/path (line, col)] message`. Navigation still targets the real file.
- Replaced the **Clear** toolbar action with **Report Issue**.
- `PrePushCompilationHandler.runCompilation` now uses the progress indicator's modality instead of `ModalityState.any()`.

### Fixed
- Navigation on `[path (line, col)] message` entries — double-click / Enter now opens the file on IntelliJ builds that use the parenthesised format. Paths containing spaces are also parsed correctly.
- `Write-unsafe context` runtime exception when compile was dispatched to the EDT with `ModalityState.any()`.
- Null-safe `formatCompilerMessages` on both the `messages` array and `message.getMessage()`.

### Performance
- Per-extension icon cache in the list renderer.
- `PushValidationPaths.isCompilableSource` / `isRelevantPath` avoid stream allocation and double path normalisation.
- `formatCompilerMessages` reuses a single `StringBuilder` and pre-sizes the result list.
- `CompilationErrorService.setErrors` short-circuits when the new list equals the previous snapshot.

### Robustness
- `CompilationErrorService.fireListeners` isolates listener exceptions so one broken listener can't abort the fan-out.

---

## [1.0.1]

### Fixed
- EDT violation when triggering a compilation check from the tool window **Run Check** button.

---

## [1.0.0] — Initial Release

### Added
- Pre-push handler for the IntelliJ Git Push dialog (`prePushHandler` extension point).
- Smart module-level compile scope with automatic full-build fallback when build files or deletions are involved.
- IDE problem check using `WolfTheProblemSolver` — skips compilation when IntelliJ already reports errors in the pushed files.
- Compilation error dialog with file-type icons, editor navigation, and a Refresh action.
- Compilation Checker tool window (right side panel).
- Git hook installer for terminal / external-client push support. Supports Gradle (wrapper or system) and Maven (wrapper or system), plus the `PRE_PUSH_CHECKER_COMMAND` environment variable for custom check commands.
- `CompilationErrorService` — project-level service that shares error state between the pre-push handler and the tool window.
