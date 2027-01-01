# Working Instructions

These rules apply to the entire repository.

## AGENTS.md Approval

- Factual updates (paths, commands, machines, tools) may go in through a PR without asking first.
- New rules or prohibitions, and changing or removing existing ones, need la's explicit okay before the change. That also holds for the "Rules" parts of `docs/developer-guide.md`.

## Chapters to Read First

The rules for these areas stand in `docs/developer-guide.md` and bind like this file. Read the chapter before you change anything there:

- New feature, module, setting or category: chapters 0 to 2, then the checklist in chapter 9
- HUD elements: chapter 3
- Commands: chapter 4. Everything is a subcommand of `/xclipsen`, never a new top-level command.
- ClickGUI, screens, colors, sounds, icons and animations: chapter 6
- Bots and automation (walking, mining, fighting): `docs/bot-safety.md` and `docs/travel.md`

## Pull Requests

- PRs, worktrees and the merge gate follow the global rules (`agent-rules/AGENTS.md`). The checks that fit here: `./gradlew jar -PskipUpload` and the tests of the changed code and what uses it (`./gradlew test --tests …`).
- The GitHub CI (`Build Mod`) runs only on `main`, after the merge. All unit tests run every night on `main` on `netcup` (`nachtlauf`) and before a build goes to `dev` or `stable` (`nachtlauf xclipsen-mod` there). Promoting a build to `dev` or `stable` still needs la's word (see "Loader and Release Channels").
- Test instance: none; builds reach the game through the `privat` channel.

## Project and Validation

- Never add or send dangerous packets that could result in anyone being banned from Minecraft servers.
- The project is a client-only Fabric mod. Do not add server entrypoints or server-side requirements unless explicitly requested.
- Use only the Gradle Wrapper (`./gradlew`). The project requires JDK 25.
- Validate changes with `./gradlew jar -PskipUpload`; `./gradlew build -PskipUpload` additionally runs all unit tests.
- **Checks never upload.** Without `-PskipUpload`, every successful `jar` or `build` signs the core JAR and uploads it into the `privat` release channel (task `uploadPrivateBuild`), and the backend keeps only the newest 10 builds there. Upload only when la should try something in the game: one `./gradlew jar` at the end, then tell la which version it is and what to try. No need to ask before that upload (la, 2026-12-28). `./gradlew test` never uploads; with `CI` set, without the release secrets or offline, the task skips the upload with a note.
- **What goes into `privat`** (la, 2027-01-01): every upload replaces the whole build, so whatever its commit lacks is gone in la's game. Merge first, then upload from the current `origin/main`. Only when la should try something before the merge, upload from its branch: bring `origin/main` into it first, and tell la what is only on this branch and that the next build without it takes it away again. `uploadPrivateBuild` fetches `origin/main` and aborts when the commit does not contain it; don't work around that.
- Maintain target and dependency versions centrally in `gradle.properties` and do not duplicate them unnecessarily in the source code.
- Unit tests live in `src/test` (pure logic, run by `./gradlew test` and `build`); headless client screenshots of screens run through `scripts/client-screenshots.sh` (`docs/testing.md`). Add tests for new parsing, rules, and state logic, and screenshot targets for new or changed screens. Neither replaces an in-game test: do not present a successful build or screenshot as one; mixins, rendering, Hypixel detection, and runtime behavior must be checked manually as needed.
- How new features, settings, HUD elements, commands, and screens plug into the mod is described in `docs/developer-guide.md`. Keep it current when you change one of those integration points.

## Reference Mods

- Local source checkouts of SkyHanni, NoammAddons, and Skyblocker are available on `lab` under `/home/la/workspace/mods` for implementation reference. They do not exist on the servers; read them over `ssh lab` while it is on.
- Treat these repositories as read-only unless the user explicitly requests changes there. Adapt relevant concepts to this project's architecture and compliance rules instead of copying implementations blindly.

## Backend

- Backend work happens in the backend clone on `netcup` at `/root/workspace/xclipsen-mod-backend` (repo `Xclipsen/xclipsen-mod-backend`). The checkout at `/root/workspace/xclipsen-mod-backend` on `ionos` is only the live deploy path.
- Production backend access and the safe Docker Compose update procedure are documented in the backend repository's `AGENTS.md`; follow those rules before any production inspection or deployment.
- Make changes to the backend, backend endpoints, or its server-side behavior exclusively in the backend clone on `netcup`; do not recreate them in this mod repository.
- Always check changes to API paths, JSON fields, minigame events, sessions, or revision semantics on both sides of the contract and implement required backend adjustments in the backend repository.
- Keep the mod feature backend and IRC/bot backend strictly separate. `ircServerBaseUrl` and `backendAuthToken` apply only to the IRC/bot bridge; never send the bearer token to the mod feature backend.
- Do not commit or log tokens or other secrets, or include them in chat and error messages.
- Validate and limit network inputs, remove control characters, URL-encode query parameters, and handle HTTP/JSON errors defensively.
- Never perform blocking network calls on the Minecraft client thread. Run them on the feature's own executor; new executors use a named daemon thread with a bounded queue (see `docs/developer-guide.md`). Return UI, chat, and Minecraft access to the client thread via `Minecraft.getInstance().execute { ... }`.
- Appropriately terminate or reset executors, schedulers, and network sessions on client stop, disconnect, and world change.

## Code Style

- Prefer implementing new features in Kotlin under `de.xclipsen.ircbridge`. Use Java only for existing Java areas or technically necessary Minecraft package helpers.
- Preserve the local style of the edited file and do not perform mass formatting.
- Keep changes small and limited to the task. Introduce reusable abstractions only where multiple concrete callers exist or where a shared UI API is required below.
- Use SLF4J with appropriate log levels for diagnostics; do not introduce new `println` or `System.out` calls.
- Keep features frame-time efficient: do not perform full-world or repeated entity detection, expensive parsing, sorting, item copying, or other avoidable allocations in per-frame render callbacks. Cache detection results on bounded tick intervals, invalidate them through the feature lifecycle, use interpolated render positions, and prefer incremental or event-driven updates for large world scans. Features must preserve their behavior without causing disproportionate FPS loss or periodic frame-time spikes.

## Features and Configuration

- Before implementing any new feature, explicitly ask the user and establish on which islands the feature should work.
- Before creating a new module, check whether the feature can be integrated as an option of an existing related module. Reuse shared detection, trackers, and runtime state; do not create parallel modules with overlapping responsibilities. Create a separate module only when its purpose is clearly distinct.
- Fully integrate new features into the existing lifecycle: account for initialization, tick/render callbacks, and reset on disconnect or world change.
- Manage persistent feature states through `BridgeConfig`. For new fields, update the default value, `BridgeConfig.copy()`, normalization, working-copy transfer, ClickGUI integration, and persistence together.
- Protect existing configuration paths and migrations. The main configuration remains at `config/Xclipsen/config.json` unless an explicit migration is requested.

## Shared and Account-Scoped Configuration

- Persist all settings once in `config/Xclipsen/config.json`, shared by every Minecraft account: installation settings, gameplay and feature settings, HUD layout, ESP rules, waypoints, keybind profiles, colors, and sounds.
- Persist only progress that belongs to one specific Minecraft account per profile UUID under `config/Xclipsen/players/<uuid>.json`, such as Visitor logbook progress, spoken-to NPCs, Slayer RNG meter progress, the last Hypixel status, and the linked Discord name. Never key this data by username or let it leak between accounts.
- Treat new persisted fields as shared settings by default. A field may be account-scoped only when it records progress or state of one specific account; add it to the account field list in `BridgeConfigManager` when introduced.
- Store mod-feature backend credentials separately from general configuration and scope them by normalized backend origin and Minecraft profile UUID.
- Load the active account before initializing dependent features. When the active account changes, save and reset the old account's runtime state and account data before loading the new account's data.
- Do not fall back to usernames when a profile UUID is unavailable.
- Migrate older configuration formats atomically and keep the previous files under `config/Xclipsen/backups/`. Keep backup copies free of the IRC bearer token where the source JSON is readable.

## Loader and Release Channels

- Users install only the loader (`loader/`, pure Java, mod id `xclipsen_mod`, JAR `xclipsen-mod-X.Y.Z.jar`, version `loader_mod_version`). On every start it fetches the core mod (the root project, mod id `xclipsen_mod_core`) of its channel from the mod backend, verifies the Ed25519 signature and adds it to Fabric's mod list before Mixin starts. Design and facts: `docs/loader-plan.md`; backend side: `docs/releases.md` in the backend repository.
- State (2026-12-28): the GitHub `latest` release is still the old all-in-one mod `v1.4.5`; the loader exists only as the pre-release `v2.0.0-pre.1`.
- Channels: `privat` (builds la should try, only for allowlisted accounts) → `dev` (opt-in) → `stable` (default). Builds are promoted on the backend admin page `https://api.xclipsen.de/admin/releases`; promoting never rebuilds, the same signed JAR moves on.
- New work always goes into `privat` first. Agents upload there on their own, without asking, but only a build la should try (see "Project and Validation"). A build moves on to `dev` only when la explicitly says so for that build, and from `dev` to `stable` likewise; never promote on your own.
- `./gradlew jar` builds the core as `X.Y.Z-dev.<UTC date>.<UTC time>` of the next release `X.Y.Z` (`mod_version`); `./gradlew jar -Prelease` builds `X.Y.Z` itself. Only release versions can reach `stable`.
- The signing key and the upload token live only in `~/.config/xclipsen-release/` (chmod 600) on lab, ionos and netcup. Never commit, log or print them; the loader contains only the public key.
- The loader runs before the game's logging and Gson exist: keep it free of Minecraft, Kotlin and Gson dependencies, and never let it crash the game (fall back to the cached core or start without it).
- The core's ModUpdateChecker updates only the loader JAR (GitHub `latest`); keep its file name, mod id and Windows script behavior compatible with the 1.2.0+ updaters that install the loader.

## Releases

- Every player-visible change adds one short line under `## Unreleased` in `RELEASE_NOTES.md` (format and limits at the top of the file), next to its `CHANGELOG.md` entry. The mod posts that section in chat once per connection on joining SkyBlock and on `/xclipsen changelog`.
- A core release: set `mod_version` in `gradle.properties`, the version in `README.md`, the top entry in `CHANGELOG.md` and the `## X.Y.Z` section in `RELEASE_NOTES.md` (renamed from `## Unreleased`, with a new empty `## Unreleased` above it) in sync, build with `./gradlew jar -Prelease` (uploads into `privat`), promote to `dev` and then `stable` on the admin page (each step only on la's word), and tag the commit `core-vX.Y.Z`. Core versions get no GitHub release asset.
- A loader release: raise `loader_mod_version`, and publish `loader/build/libs/xclipsen-mod-X.Y.Z.jar` as the GitHub `latest` release with tag `vX.Y.Z`. Only publish it while `stable` has a core build, because the loader starts with nothing else.
- Preserve the artifact naming schemes `xclipsen-mod-X.Y.Z.jar` (loader) and `xclipsen-mod-core-*.jar` (core) and keep release JARs clearly distinguishable from `-sources.jar`.
- Keep changes to the loader, the auto-updater, download logic, file names, deletion patterns, or Windows installation scripts small and explicitly test them manually.
