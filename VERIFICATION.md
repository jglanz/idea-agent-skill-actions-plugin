# Agent Skill Actions verification

IntelliJ IDEA and WebStorm are the primary runtime targets. The plugin requires integrated Air and a trusted project to send a request.

## 0.1.1

- All **35 tests** passed on both IntelliJ IDEA and WebStorm 2026.3.2. They include eight platform tests. New coverage checks agent installation, the rolling history cutoff, the settings control, dialog width, long path editing, simulated trackpad input and scrollbar policies.
- JetBrains Plugin Verifier reported compatibility on IDEA 263.9005.84 and WebStorm 263.9005.87. It reported 31 experimental and 125 internal API references per IDE. All internal references passed the Air adapter check.
- In an isolated IDEA sandbox with a 2304-pixel usable width, the centered dialog measured 766 pixels with a 471-character path and 460 pixels with short inputs. A long session title left the width unchanged. All three invocations showed zero horizontal scrollbars. A simulated horizontal wheel event scrolled the field by 25 pixels. Physical trackpad input remains untested.
- Air offered both configured local test agents. Two requests reached the same selected session. The second agent received none. Cancelling the third invocation sent no request.
- A clean build produced the same ZIP as the sandbox test. The SHA-256 for `agent-skill-actions-0.1.1.zip` was `d0ceeb97bb37725afaa129ea480230588960338571239344aba802f551939d09`.

## 0.1.0 archive

### What ran

- Built with Gradle 9.9.4, JDK 25.0.2, Kotlin 2.5.0 and IntelliJ Platform Gradle Plugin 2.20.1 on macOS 26.6.2 arm64. The compile target was IntelliJ IDEA 2026.3.2 with its bundled Air plugin.
- All **27 tests** passed against both IntelliJ IDEA and WebStorm, including three IntelliJ Platform tests. The tests cover file watcher updates, action identity, settings, argument inference, input validation, session lookup and delivery failures.
- Built a second time from a fresh source directory with the Gradle build cache disabled. Both ZIPs were byte-for-byte identical. The configuration cache also worked. Gradle reported a deprecated Ant call during bytecode instrumentation.
- The ZIP contains one plugin JAR. Its descriptor declares `org.threeform.idea.plugins.skillActions`, the platform and Air. The archive excludes test code, credentials, project fixtures, Air binaries and the Kotlin runtime.
- The tested macOS build of `agent-skill-actions-0.1.0.zip` has SHA-256 `835ee4bab1c93fa2ab8a4c5f5713ffda1dbca9f82cc92dcbfc01c6e7502ede0e`. Other environments can produce different build metadata.
- Verified `since-build="263.8311.220"` and no fixed upper bound. All 47 published 2026.3 builds in the [JetBrains release data](https://data.services.jetbrains.com/products/releases?code=IIU,WS,PS,PCP,CL,RD,RR,GO,RM,DG&latest=false&type=release) checked on December 24, 2026 fell on the intended side of the 2026.3.2 cutoff.

### Live Air test

The same packaged ZIP was unpacked into isolated IntelliJ IDEA and WebStorm sandboxes. A separate test plugin invoked registered actions with editor and Project view contexts and operated the real form. Air managed two local ACP test agents. The selected agent recorded test requests and returned a completion response.

1. The first skill lived under `.claude/skills/`. The focused file was `src/WindowTypes.ts`. The dialog offered `src` for the directory and an empty field for the new name. Both were editable.
2. Both configured agents appeared in the picker. Choosing a new session for one agent and pressing Run delivered the edited value and original path.
3. A second skill under `.agents/skills/` opened with the same session selected. Other sessions shared its title. Air delivered the second request to the same agent session ID.
4. A second Run click during submission sent nothing extra. Cancelling another invocation sent nothing.
5. The project was reopened in each product, alternating IDEA and WebStorm twice. Each restored its own session. All four runs produced one new session and two requests each. The other agent received zero prompts.

The test exercised real Air routing, the IDE action registry, shortcut resolution and the Swing dialog. The agents ran locally without a model account. Physical keyboard input and the Quick Lists settings UI still need a manual check.

### Compatibility

The table lists the IDE build and corresponding bundled Air build. The two live tests used Air `263.9005.84-mac-arm64` and `263.9005.87-mac-arm64`. Remaining rows describe binary checks with JetBrains Plugin Verifier 1.411. A passing binary check does not establish runtime behavior.

| Product | Version | Build | Platform | Evidence |
| --- | --- | --- | --- | --- |
| IntelliJ IDEA | 2026.3.2 | 263.9005.84 | macOS arm64 | Live Air and verifier |
| WebStorm | 2026.3.2 | 263.9005.87 | macOS arm64 | Live Air and verifier |
| PyCharm | 2026.3.2 | 263.9005.85 | macOS arm64 | Verifier |
| Rider | 2026.3.2 | 263.9005.99 | macOS arm64 | Verifier |
| CLion | 2026.3.2.1 | 263.9005.122 | macOS arm64 | Verifier |
| RustRover | 2026.3.3 | 263.9005.96 | macOS arm64 | Verifier |
| RustRover | 2026.3.2 | 263.8311.220 | Linux x86_64 | Verifier and request construction |
| RubyMine | 2026.3.2.1 | 263.9005.129 | Linux x86_64 | Verifier |
| RubyMine | 2026.3.2 | 263.9005.80 | Linux x86_64 | Earlier verification run |
| CLion | 2026.3.2 | 263.9005.81 | Linux x86_64 | Earlier verification run |
| GoLand | 2026.3.2 | 263.9005.82 | Linux x86_64 | Verifier |
| PhpStorm | 2026.3.2 | 263.9005.83 | Linux x86_64 | Verifier |
| DataGrip | 2026.3.2 | 263.9005.88 | Linux x86_64 | Verifier |

The final ZIP passed on 11 builds across all ten products. The two earlier runs on CLion and RubyMine 2026.3.2 used working builds before the final session refresh and storage changes. The manual GitHub Actions workflow repeats the minimum-version checks for all ten products.

### API review

The integration uses the available Air services per operation. The router accepts a public implementation first when one exists. No complete public session API was available in the tested builds. Verifier reported 113 internal references and 31 experimental references on IDEA and WebStorm. The build rejects internal references outside the Air adapter and reports the individual references under `build/reports/pluginVerifier/`.

| Operation | Reviewed dependency and failure behavior |
| --- | --- |
| Agent choices | `AgentCatalogResolvedState`, `ResolvedAgentCatalog`, agent descriptors and launch routes determine availability. A missing launch route disables that choice. |
| Project and session identity | `SessionWorkspaceId`, `LocalSessionIdentity` and `LocalSessionId` bind an agent session to its workspace. Titles are display labels. |
| Catalog | `AgentPromptThreadCatalogApi` supplies snapshots and refreshes. A successful empty catalog is authoritative. The selected agent is refreshed before dispatch. |
| New session | `AgentNewSessionLauncher`, `AgentNewSessionMessageStart` and `AgentEntryPoint` launch with the reviewed prompt. Only a confirmed identity is remembered. |
| Existing session | `AgentPromptBackendLaunchService` receives one `AgentPromptExistingSessionRequest`. RustRover's earliest build expects the catalog's thread ID. A separate check against those binaries verified the ID, project, workspace, message and rejection when that ID is absent. Newer builds take the local identity directly. |
| Discovery fallback | `AgentThreadViewVirtualFile` provides identities for open editors when catalog APIs are missing. A draft or unidentifiable view cannot receive a request. |
| Optional inference | Air's experimental `AiFeature` and `AirLlmAccessService` provide a proxy. The feature registration and schema codecs were checked. Provider authentication and model output remain unverified. |
| Picker | The experimental IntelliJ list-cell renderer displays the destination label and a shortened session ID. Both live tests exercised it. |

## Repeat the smoke test

1. Use a disposable project and install the ZIP following the [README](README.md). Configure two agents in Air.
2. Create two skills with the example in the README. Give them distinct names and place them in separate skill roots.
3. Assign a shortcut to the first skill and add the second to a Quick List. Invoke both with an editor and a Project view selection.
4. Start a new session, change the second form's inferred directory and submit. Check that the same session received each prompt once and the other agent received neither.
5. Reopen the project, verify the preselection, then remove the selected session before submitting. Keep the edited fields and choose another destination. Cancel and confirm that no new request arrived.
6. Open a skill on a long path. Check that the dialog stays centered, fits within two thirds of the display and has no horizontal scrollbar. Scroll the path using both the keyboard and a trackpad. Check that vertical scrolling still works with many fields.
7. Check that installable and disabled agents have no new-session entry. With history set to one day, confirm an older session is hidden. Increase the window in settings, refresh and verify the session appears.

## Coverage limits

Live Claude, Codex and Junie accounts, TypeScript output and barrel changes, authenticated AI inference, remote development, Windows and separately updated Air plugins remain unverified. GitHub-hosted CI, Marketplace review, signing and publishing were outside this local run. Internal Air changes can require a new adapter even when the IDE version satisfies the descriptor.
