# Agent Skill Actions

Run a `SKILL.md` from a JetBrains IDE with integrated Air. Bind a skill to a shortcut, put it in a Quick List or choose **Agent Skills** in the Project view or editor. Every invocation opens the same editable form.

Requires a JetBrains IDE **2026.3.2 or newer** with Air enabled. Standalone Air is outside the supported workflow.

## Install

1. Open **Settings → Plugins → ⚙ → Install Plugin from Disk**.
2. Select the ZIP produced by `buildPlugin`. Leave it zipped.
3. Restart if prompted. Open a trusted project and configure at least one coding agent in Air.

## Run a skill

1. Right-click a file or directory in the Project view and choose **Agent Skills**. You can also use **Find Action** with the skill name.
2. Check the inferred values, fill in any missing arguments and choose an Air destination.
3. Choose **Run**. The picker remembers the last confirmed session for this project in the current IDE and selects it again while it remains available in the list.

The picker offers new sessions only for agents installed and enabled in this IDE. It shows existing sessions active within the last 24 hours by default. To change the window, open **Settings → Tools → Agent Skill Actions → Air sessions → Session history (days)**. Shortening the window only hides older entries.

The form opens centered and sizes itself to the content. Use the arrow keys or swipe horizontally on a trackpad to read a long path inside its field. Multiline inputs wrap. The form has no horizontal scrollbar.

To assign a keyboard shortcut, open **Settings → Keymap**, search for the skill while its project is open and choose **Add Keyboard Shortcut**. To build a menu of favorite skills, use **Settings → Appearance & Behavior → Quick Lists** and add the actions by name.

For example, a skill can describe its inputs like this.

```markdown
---
name: new-ts-file
description: Create a TypeScript file and update its barrel.
argument-hint: "<directory> <name>"
---

Create the requested module in the given directory. Update the existing index.ts.
```

When `src/gateway/WindowTypes.ts` has focus, the form suggests `src/gateway` for the directory and leaves the new name blank. You can override both. The agent receives the path to the original skill and the arguments in order. A Codex session can use a file under `.claude/skills`. The plugin leaves the original skill and its resources in place.

## Discovery and settings

- Project roots and nested packages are scanned for `skills/<name>/SKILL.md` under `.agents`, `.claude`, `.codex`, `.junie`, `.github`, `.cursor`, `.gemini`, `.opencode`, `.windsurf`, `.roo` and `.pi`.
- Under **Settings → Tools → Agent Skill Actions**, opt into personal directories, IDE-wide Air skills or extra directories. Each additional directory can contain a single skill or a collection. Personal and IDE-wide discovery start off.
- File watchers update the action list after external edits. The IDE also reconciles missed filesystem events. Malformed definitions are skipped and reported in the IDE log. Set `user-invocable: false` or `enabled: false` in frontmatter to hide a skill.
- A shortcut follows the skill's logical path through content and title changes. Moving the definition changes its action ID. Distinct skills with the same name show their locations.
- The parser prefers declared `arguments`, then `argument-hint`, named input lists, placeholders and recognizable input headings. Unstructured skills get an editable instructions box. Inference never evaluates shell commands.

## Air and privacy

The plugin uses Air's configured agents and session identities. It checks the target and skill again on submission. If delivery is uncertain, check Air before sending again. The plugin does not automatically retry a send.

By default, field generation is local. Optional AI inference for ambiguous skills uses Air's configured OpenAI-compatible or Anthropic proxy. Enter a model ID available through that route. In a trusted project this can send the selected skill's **entire text** and fixed extraction instructions when the form opens, before you choose Run. The plugin sends no editor selection, arguments or working conversation in this inference request. It keeps validated schemas in memory for the current project and stores no provider keys. Missing access, invalid model output and timeouts leave local input available.

Choosing **Run** sends the reviewed values and skill path to the selected agent, which can read the skill and act under its Air permissions. Ensure that its workspace can read the same file. The project stores the last confirmed agent and session identifiers. The plugin adds no analytics.

### Compatibility

Current Air versions require **internal APIs** for session discovery and delivery. Air updates can break these interfaces. If catalog access is missing, the plugin attempts to identify open conversation editors. This covers fewer sessions than Air's catalog. Titles are display labels and a session without a verified identity cannot receive a request.

This is a free, MIT-licensed plugin for installation from disk. Marketplace publication is a future goal. See [JetBrains API compatibility guidance](https://plugins.jetbrains.com/docs/intellij/verifying-plugin-compatibility.html).

## Build and test

Use JDK 25. The repository includes the Gradle wrapper and shared run configurations.

```sh
./gradlew test buildPlugin
./gradlew verifyPlugin
./gradlew runIde
```

The ZIP is in `build/distributions/`. The default build resolves IntelliJ IDEA 2026.3.2. To use an installed IDE, supply `-PlocalIde="/path/to/IDE"` on each invocation. On macOS, point to the `.app` bundle. To verify other installed products, set `-PverifyIdes` to a list of installation paths separated by the OS path separator.

CI verifies IntelliJ IDEA and WebStorm on pushes and pull requests. A manual workflow run extends the matrix to all ten target products. Plugin Verifier reports are retained. Internal references are checked separately and limited to the Air adapter. CI produces build artifacts without tagging or publishing.

See [verification notes](VERIFICATION.md) for tested builds, limitations and a manual smoke test.
