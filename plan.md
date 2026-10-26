# AGENTS.md Compliance Plan

This file is the active implementation plan for applying the repository rules in `AGENTS.md`.
Keep the status markers and validation notes current while work is in progress.

Status markers: `[ ]` pending, `[-]` in progress, `[x]` completed, `[!]` blocked.

## Decisions

- Apply contract changes across this mod, `/home/la/workspace/xclipsen-mod-backend`, and `/home/la/workspace/Xclipsen Bot`.
- Keep the existing `/xclipsen`, `/irc`, and `/i` command roots; move other local command roots under `/xclipsen`.
- Convert existing runtime HUD elements to plain text.
- Remove dead Experimentation configuration fields instead of implementing them.
- Use code possession, after Discord/Hypixel verification, to issue mod credentials; do not use Mojang session proof.
- Enforce the authenticated backend contract immediately without legacy unauthenticated routes.
- Share all settings across Minecraft accounts in `config/Xclipsen/config.json` (user decision 2026-10-21, superseding per-UUID gameplay configuration).
- Keep only account-bound progress per Minecraft profile UUID: Visitor logbook progress, spoken-to NPCs, Slayer RNG meter progress, the last Hypixel status, and the linked Discord name.

## Phase 1: Player-Scoped Configuration

- [x] Split persistence between `config/Xclipsen/config.json` and `config/Xclipsen/players/<uuid>.json` while retaining one combined runtime config.
- [x] Keep only backend/dev URLs, dev mode, IRC URL/token, IRC polling/formatting, and updater settings in shared config.
- [x] Store all module, feature, tracker, account-derived, IRC enable/relay, sound, color, Silent Disconnect, and HUD state in the player config.
- [x] Back up and atomically migrate the existing flat config to the first active UUID.
- [x] Initialize later profiles with defaults and never fall back to username-scoped or shared gameplay state.
- [x] Reload and reset applicable runtime services if the active profile changes.
- [x] Scope future mod-feature credentials by backend origin and profile UUID in a separate credential store.
- [x] Validate with `./gradlew jar` and record manual profile-switch testing as outstanding where it cannot be automated.

## Phase 2: Project And Build Compliance

- [x] Centralize plugin, loader, and dependency versions in `gradle.properties` and resource expansion.
- [x] Change normal README validation to `./gradlew jar` and clearly warn about destructive deployment tasks.
- [x] Make CI select the exact release JAR deterministically.
- [x] Correct noisy production logging levels and remove obsolete diagnostics.

## Phase 3: Backend Authentication And Contracts

- [x] Add bot-issued, hashed, expiring, single-use mod link codes bound to a Hypixel-verified Minecraft profile.
- [x] Add hashed, revocable, profile-bound mod credentials without reusing the IRC bearer token.
- [x] Store mod credentials separately on the client by normalized backend origin and profile UUID.
- [x] Authenticate Hideonleaf, mob-model, and minigame registration APIs and derive identity from the credential.
- [x] Move minigame session credentials out of query strings.
- [x] Replace client-clock conflict ordering with server-issued revisions and idempotent Hideonleaf mutations.
- [x] Persist and return all mob-model fields, including armor and held-item visibility.
- [x] Add a validated, bounded, cached Auction House pricing endpoint and consume it from the mod.
- [x] Harden backend input limits, control-character removal, rate limits, atomic persistence, and startup token checks.
- [x] Add backend and bot contract tests.

## Phase 4: Threading, Lifecycle, And Network Safety

- [x] Move all blocking link/status/connection-test HTTP work off the Minecraft client thread.
- [x] Add connection/world generation invalidation for asynchronous callbacks.
- [x] Reset applicable feature state on disconnect and world replacement without broadening current island gates.
- [x] Terminate all executors, schedulers, sessions, and pending work on client stop.
- [x] Dispatch Party Finder packet state to the Minecraft client thread.
- [x] Make minigame polling and shutdown resilient to malformed events and pending disconnects.
- [x] Harden image previews against SSRF, unsafe redirects, oversized bodies/images, and texture leaks.
- [x] Restrict remote IRC bearer-token traffic to HTTPS while allowing local development HTTP.

## Phase 5: Commands And Diagnostics

- [x] Keep `/irc` and `/i` as existing Brigadier roots and remove their manual fallback dispatch.
- [x] Move game, linking, Cata, Shulker Glow, and Shard Tracker commands under `/xclipsen`.
- [x] Add semantic and length validation for usernames, codes, IDs, and messages.
- [x] Require explicit confirmation for destructive tracker resets.
- [x] Gate all dev actions with `devModeEnabled`.
- [x] Add `/xclipsen dev <feature> status` diagnostics for every status/detection feature.

## Phase 6: Shared UI, Colors, Sounds, And ClickGUI

- [x] Add shared semantic UI tokens and migrate duplicated neutral, text, spacing, and size values.
- [x] Add one shared client color API and remove local parsers and duplicate color conversion logic.
- [x] Centralize module descriptors and settings availability.
- [x] Add keyboard focus plus normal, hover, active, selected, and disabled control states.
- [x] Clamp and scroll settings panels and nested popups on small screens.
- [x] Remove status/scope/type/description cards from right-click settings.
- [x] Remove right-click actions from modules without configurable options.
- [x] Add missing Wormhole sound controls and the Shard Tracker toggle.
- [x] Remove dead Experimentation fields while continuing to tolerate them in legacy JSON.

## Phase 7: HUD And Local Screens

- [x] Convert all runtime movable HUD rendering to plain text while retaining editor-only selection indicators.
- [x] Clamp persisted HUD positions after window or GUI-scale changes.
- [x] Give all minigame sub-screens explicit parents and consistent Back, Close, and Escape behavior.
- [x] Confirm local chest/sign screens do not send server container actions.

## Phase 8: Updater And Release Safety

- [x] Require canonical artifact names, safe paths, successful responses, size bounds, valid JAR structure, and checksums before installation.
- [x] Preserve the active JAR until a replacement has been fully validated.
- [ ] Manually test updater rejection and installation paths before release.

## Final Validation

- [x] Run mod validation with `./gradlew jar`; do not claim this is an in-game test.
- [x] Run backend syntax checks and automated tests.
- [x] Run bot syntax checks and targeted contract tests.
- [ ] Manually test two Minecraft profiles in one launcher instance, command migration, linking, lifecycle transitions, small-window ClickGUI behavior, keyboard navigation, plain-text HUDs, minigames, and updater behavior.
- [ ] Update README and release files together only when an actual release is requested.

## Item Update Fix Integration

- [x] Adapt Hot Shirtless Men's bow/drill continuity behavior for Minecraft 26.1.2 without copying its brittle component-string comparison.
- [x] Gate the feature to all Hypixel SkyBlock islands, require a stable Hypixel item UUID, and send no additional packets.
- [x] Integrate the player-scoped module toggle, ClickGUI descriptor, mixins, and developer status command.
- [x] Validate with `./gradlew jar`; bow use, drill mining, island gating, and inventory updates remain manual in-game checks.

## Pickobulus Helper Integration

- [x] Adapt Skyblocker's client-side Pickobulus block prediction to the Xclipsen render and lifecycle architecture.
- [x] Restrict prediction to Gold Mine, Deep Caverns, Dwarven Mines, Crystal Hollows, and Glacite Mineshafts.
- [x] Integrate the player-scoped MISC toggle, searchable ClickGUI descriptor, reset lifecycle, and developer status command.
- [x] Validate with `./gradlew jar`; target prediction, cooldown gating, block classification, and rendering remain manual in-game checks.

## Duplico ESP Integration

- [x] Detect Duplico display stacks exclusively in the Safari area without sending packets.
- [x] Render an X-ray box and tracer until the display disappears or transforms.
- [x] Integrate the player-scoped GALATEA module toggle and `/xclipsen dev duplico status` diagnostic.
- [x] Validate with `./gradlew jar`; live entity naming, transformation removal, island gating, and rendering remain manual in-game checks.

## Hideyho And Safari ESP Modes

- [x] Detect Hideyho remote-player entities through their own or nearby armor-stand names exclusively in Safari.
- [x] Keep independent Duplico and Hideyho module toggles with one player-scoped global `Box + Tracer` or `Glow` mode.
- [x] Reuse one shared Safari box/tracer renderer and the existing entity-glow mixin without sending packets.
- [x] Integrate the GALATEA ClickGUI settings and `/xclipsen dev hideyho status` diagnostic.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live naming, both modes, and both independent toggles remain manual checks.
- [x] Place Floor Drop ESP, Duplico ESP, and Hideyho ESP together in a dedicated SAFARI ClickGUI category.

## Inventory Preview Frame Refresh

- [x] Extract fresh inventory and armor state during every HUD frame without retaining stacks or copying all displayed items per frame.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live inventory updates remain a manual in-game check.

## Rendering Performance Audit And Optimization

- [x] Remove avoidable per-frame Inventory Preview allocations while preserving live slot rendering.
- [x] Cache Safari, Floor Drop, and Pest detection on bounded client ticks and keep glow checks constant-time.
- [x] Render moving ESP targets from interpolated entity positions and derive tracer starts from the active camera.
- [x] Replace full periodic Purple Terracotta rescans with a bounded incremental chunk cache.
- [x] Reduce global color-picker render-state count without changing its controls or canonical color behavior.
- [x] Repair the disconnected IRC image-preview render hook and keep texture lifecycle bounded.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; FPS, frametime, F5 tracers, moving ESP alignment, color picker, image preview, and live inventory behavior remain manual in-game checks.

## Rule-Based Custom ESP

- [x] Add player-scoped, normalized custom ESP rule models with bounded entity, display, item, and block targets.
- [x] Add one lifecycle-aware entity/block scanner with first-match priority, bounded caches, rendering, sounds, and developer diagnostics.
- [x] Add `/xclipsen esp`, the MISC ClickGUI entry, and a responsive rule editor using shared UI/color/sound controls.
- [x] Add optional per-rule Goblin Raid Slayer and Glacite Walker Slayer commission conditions detected from incomplete Hypixel tab-list entries.
- [x] Report and select the Goblin commission by its actual Hypixel name, `Goblin Raid Slayer`, without changing the persisted enum value.
- [x] Add a Goblin Raid event condition detected from Hypixel's mining-event tab widget or sidebar state.
- [x] Harden Goblin Raid activation with direct read-only bossbar detection and expose the active detection sources in ESP diagnostics.
- [x] Add a `Hypixel Mob` target with a canonical Goblin group that recognizes disguised base players and all known Goblin variant labels.
- [x] Harden name-label association with passenger ownership, validated entity-ID stacks, strict hitbox alignment, spawn-age tie-breaking, and living-mob-only candidates.
- [x] Resolve missing or unusable Mod API island data from the tab-list area so island-scoped ESP rules remain active and follow area transitions.
- [x] Detect the current Dwarven Mines zone from Hypixel's read-only sidebar location line and expose it in location, ESP, and scan diagnostics.
- [x] Add a shared Custom ESP condition popup with multi-select Dwarven zones, generic active commissions, Goblin Raid event gating, and normal hover feedback for island and condition cells.
- [x] Exclude generic invisible Creepers such as The Mist Ghosts from the Goblin Hypixel-mob group while retaining named Goblin variants.
- [x] Keep `Goblin Slayer`, `Goblin Raid Slayer`, and the `Goblin Raid` event as three distinct Custom ESP conditions.
- [x] Replace manual per-zone Custom ESP selections with one `Zone specific commission` option derived from the selected commission name.
- [x] Remove preset mining/collector commissions from the selector and migrate old zone-named selections into `Zone specific commission`.
- [x] Add a distinct Raffle event condition and clarify the existing registry-ID-filtered dropped-item target in the Custom ESP editor.
- [x] Normalize straight and typographic apostrophes when matching zone-specific commissions such as `Rampart's Quarry Titanium`.
- [x] Derive the Titanium zone directly by stripping the live commission suffix and expose condition-eligible rule counts in ESP diagnostics.
- [x] Reduce Custom ESP frame cost by avoiding line-batch sorting, collapsing co-located display matches, reusing parsed render colors, and selecting nearest block results without sorting the full cache.
- [x] Bound remaining Custom ESP work with movement/cache-driven block selection, cached label association, and global per-frame box, tracer, and label budgets.
- [x] Update Custom ESP block caches incrementally from client chunk block-state changes while retaining the bounded periodic scan as a fallback.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live matching, label association, rendering, sounds, island gating, profiles, and performance remain manual in-game checks.

## AI-Readable World Analyzer

- [x] Add `/xclipsen dev scan [radius]` and `scan status` with developer gating and a bounded incremental world scan.
- [x] Capture structured entity, display, block, block-entity, player inventory, open-container, item component, and lore diagnostics in timestamped JSON reports.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live report contents, cancellation, command feedback, and scan performance remain manual in-game checks.

## AI-Readable GUI Scanner

- [x] Add a default-disabled, dev-only SYSTEM module that exposes a manual `Scan GUI` text button on open SkyBlock container screens.
- [x] Reuse the bounded world-analyzer inventory and item encoding to write timestamped GUI-only JSON reports without scanning blocks or entities.
- [x] Add `/xclipsen dev guiscanner status`, validate with `./gradlew jar`, and deploy automatically to `26.1.2 Normal für clippy`; live button placement and report contents remain manual in-game checks.

## Shizo Pack Compatibility

- [x] Suppress Shizo's duplicate `hypixel_skyblock` repository source only while standalone PackDisabler is installed.
- [x] Add a player-scoped, default-enabled SYSTEM module without an empty settings panel.
- [x] Reload resources when the compatibility toggle changes and expose `/xclipsen dev shizopack status` diagnostics.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live Shizo/PackDisabler interaction remains a manual in-game check.

## Island-Bound Waypoints

This draft implementation is retained as history and superseded by the Skyblocker 6.9.1 parity section below; its direct import/add/list/remove commands and label/group override schema were deliberately removed by the later user decision.

- [x] Add player-scoped waypoint groups for every recognized Hypixel SkyBlock island, using the current island when imported data has no valid island.
- [x] Add bounded clipboard import under `/xclipsen waypoints import` with Skyblocker and Skytils compatibility.
- [x] Render only enabled waypoints for the current island with cached indexing, distance/frustum checks, and fixed per-frame budgets.
- [x] Integrate the MISC ClickGUI toggle, lifecycle refresh, and `/xclipsen dev waypoints status` diagnostics.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live clipboard, island transitions, rendering, and performance remain manual checks.
- [x] Add island-aware `/xclipsen waypoints add`, `addat`, `list`, and `remove` commands for lightweight in-game waypoint management.
- [x] Add a Skyblocker-style waypoint screen with island selection and independently toggleable groups, reachable from the command and ClickGUI.
- [x] Expand the waypoint screen with compact Skyblocker-style group rows plus individual waypoint toggles, creation, editing, and deletion.
- [x] Make waypoint names optional during creation and add an independent per-waypoint world-label visibility toggle.
- [x] Persist waypoint editor changes immediately and add optional group settings that override child marker, label, and color values.

## Skyblocker 6.9.1 Waypoint Parity

- [x] Replace the draft waypoint schema with player-scoped Skyblocker-compatible groups, ordered routes, five render types, opacity, and current-format clipboard export.
- [x] Add bounded Skyblocker, legacy ordered, Skytils V1, and Snoopy/Coleweight clipboard import with selected-island fallback and natural name sorting.
- [x] Match persistent, ordered, beacon, outline, label, cursor-line, chat-coordinate, and temporary-waypoint behavior while correcting the agreed upstream edge cases.
- [x] Replace the draft screens with staged Done/Cancel management, every recognized island, group/waypoint editing and reordering, Import/Export, and shared color-picker options.
- [x] Replace draft management commands with `/xclipsen waypoints ordered`, `individual`, `shareposition`, and `sharecoords`, retaining `/xclipsen dev waypoints status`.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; rendering, chat prompts, controls, island switching, and ordered-route behavior remain manual in-game checks.

## Profile-Guided Render And Sync Optimization

- [x] Acquire and finish each waypoint line layer only when a visible marker actually writes to that layer.
- [x] Replace periodic full `BridgeConfig` copies in MobModel uploads with a seven-field immutable sync snapshot.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; comparative render-thread sampling remains a manual follow-up.

## Skyblocker-Style Waypoint Import Screen

- [x] Add a dedicated waypoint Share screen with selected-island override and natural name sorting, matching Skyblocker's screen separation.
- [x] Keep clipboard decoding and encoding on the bounded waypoint executor; remove the superseded direct import command as part of the agreed command-parity cleanup.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live clipboard interaction remains a manual in-game check.

## Activity Profiles And Safe Loadout Keybinds

- [x] Allow multiple command bindings on the same key, preserve them during normalization, and execute them in list order at 200 ms intervals on client ticks with lifecycle cancellation and no overlapping sequences. Loadout keys remain unique as requested. JAR validation and Prism deployment passed; live input/timing checks remain manual.
- [x] Add bounded, player-UUID-scoped activity profiles with an optional active profile, simple command keybinds, and twelve fixed page-one Loadouts-menu keybind positions.
- [x] Restrict all actions to Hypixel SkyBlock and make loadout activation perform at most one normal client-side left click in the visible, strictly validated Loadouts container.
- [x] Add the `/xclipsen profiles` management UI, MISC ClickGUI module/settings, active-profile HUD element, and `/xclipsen dev profiles status` diagnostics.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; key capture, vanilla/mod conflicts, live Hypixel menu validation, renamed-loadout confirmation, and auto-close remain manual in-game checks.

## Squeaky Mousemat Auto Lock

- [x] Add an optional, default-off unlock on hotbar-slot changes with player-scoped persistence, ClickGUI integration, and diagnostics; the user confirmed own-Garden-only scope. JAR validation and Prism deployment passed; live hotbar/lock and UI checks remain manual.
- [x] Confirm own-Garden-only scope, chat-snap activation, strict airborne unlock, teleport resets, feedback, defaults, and ClickGUI placement with the user.
- [x] Add player-scoped Mousemat configuration and a FARMING ClickGUI category containing Mousemat and Pest ESP.
- [x] Add cached camera-lock state, exact server-message handling, lifecycle resets, mouse-turn interception, and `/xclipsen dev mousemat status`.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; live snap detection, guest exclusion, airborne/teleport resets, and camera behavior remain manual in-game checks.
- [x] Replace the unreliable raw `onGround` gate with a tick-cached block-support probe that tolerates water and transient snap state without retaining the lock through a real jump.

## Custom ESP Pest Consolidation

- [x] Add a Garden-only `Pests` Hypixel-mob group that recognizes the known pest names and the nametag-independent invisible Silverfish/Bat base signature confirmed by the Earthworm, Mite, Locust, Fly, and Rat scans.
- [x] Remove the standalone Pest ESP module, runtime hooks, diagnostics, UI, and active config fields while migrating an enabled legacy Pest ESP configuration into an equivalent Custom ESP rule.
- [x] Require pest names to occur at real text boundaries so NPC names such as `Lift Operator` cannot match `Rat`, while retaining decorated labels such as `Earthworm 600❤` and the nametag-independent base signature.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; long-distance server tracking, every pest variant, migration, rendering, and labels remain manual in-game checks.

## Visitor Helper And Logbook

- [x] Add a separate client-only Visitor Helper with player-UUID-scoped logbook progress and settings; reuse LocationTracker and shared ESP rendering.
- [x] Read opened Visitor's Logbook pages conservatively, check unlocked entries, and distinguish unread entries from confirmed missing visitors.
- [x] Guide to missing visitors on every supported NPC island with independently configurable ESP and tracers, including known unloaded NPC positions; variable Crystal Hollows NPCs require loaded detection.
- [x] Reset detection on config/profile/world/disconnect changes and provide `/xclipsen dev visitors status`.
- [x] Immediately hide clicked Visitor NPCs from ESP/tracers, persist spoken NPCs per player UUID, and keep confirmed unlocked Logbook entries hidden; reconcile an explicitly unmet talk requirement on rescan.
- [x] Validate with `./gradlew jar`, automatically deploy with `./gradlew copyPrismMods`, and record outstanding live checks.

## Custom ESP Simplification And Editor Redesign

- [x] Reduce the selectable Custom ESP targets to Hypixel Mob, Name, Mob, Player, Dropped Item, Block, and Display; migrate legacy `ENTITY_TYPE` rules into Mob with an entity-type filter and legacy block/item display rules into Display.
- [x] Add one-click rule templates (Blank, Goblins, Pests, Titanium, Players) and reuse the Pests template for the legacy Pest ESP migration.
- [x] Resolve rule registry IDs once per config change instead of formatting registry keys for every scanned entity.
- [x] Keep tracers to off-screen targets and allow tracers and labels for Glow rules; fill remains box-only.
- [x] Add shared focusable `XclipsenChipButton`, `XclipsenToggleButton`, and `XclipsenSlider` widgets plus `XclipsenControlRenderer`, and route the ClickGUI switch and slider drawing through the same renderer.
- [x] Replace the long Custom ESP form with a sectioned editor: icon rule list with inline switches, target chips with item icons, live validation, registry and sound suggestions, island/condition/template sheets, sliders, the shared color picker, Ctrl+S, and an unsaved-changes guard.
- [x] Validate with `./gradlew jar` and deploy automatically to `26.1.2 Normal für clippy`; the editor layout at small GUI scales, keyboard navigation, legacy-rule migration, Glow tracers/labels, and off-screen tracers remain manual in-game checks.

## Project Audit Fixes

- [x] Ignore integrated-server `LevelChunk.setBlockState` calls so singleplayer block updates cannot mutate client-thread ESP caches.
- [x] Use the island selected in the waypoint Share screen when its location override is enabled.
- [x] Preserve ordered waypoint route progress across config saves and accept ordered routes with partially enabled waypoints in commands and suggestions.
- [x] Skip null waypoint groups and waypoints from hand-edited JSON instead of failing the whole config load.
- [x] Mark the optional Shizo resource-pack hook `require = 0` so a changed Shizo build cannot crash startup.
- [x] Let the visitor logbook save recreate a missing player file instead of failing on every retry.
- [x] Apply config changes, profile switches, and `/irc reload` through one shared feature notification list.
- [x] Remember the last hue in the shared and ClickGUI color pickers so grey or black colors no longer snap the hue back to red.
- [x] Scan newly tracked Purple Terracotta chunks first, keep the pending queue on chunk crossings, and rescan chunks on client block changes.
- [x] Cache Shulker tracer detection on a bounded tick interval and the waypoint route-line color per config change; hoist the profile whitespace regex.
- [x] Remove unused ClickGUI color constants and the unused waypoint editor widget list.
- [x] Limit Floor Drop ESP detection and rendering to Galatea, Torrhus Canyon, and the Safari (user decision 2026-10-21).
- [x] Move Mousemat to MISC and remove the FARMING ClickGUI category that only contained it (user decision 2026-10-21).
- [x] Keep the image hover preview unchanged (user decision 2026-10-21).
- [x] Offer chat waypoints only for other players' chat lines; ignore system, NPC, outgoing DM, and own messages such as `shareposition`, and accept bare number coordinates only when they form the whole message (user decision 2026-10-21).
- [x] Keep typed values in the waypoint edit, group, and options screens and in the profile name, manage, and edit screens on window resize or when returning from a confirm dialog, and keep an unapplied profile rename when moving profiles (user decision 2026-10-21).

## Shared Settings Across Accounts

- [x] Store every setting in `config/Xclipsen/config.json` (schema 2) and keep only account-bound progress in `config/Xclipsen/players/<uuid>.json`.
- [x] Migrate flat and per-account (schema 1) configs from the account active during the update, falling back to the most recently saved account file, and keep all previous files under `config/Xclipsen/backups/pre-shared-config/`.
- [x] Keep a daily settings backup for seven days and copy unreadable config files to `config/Xclipsen/backups/unreadable-<timestamp>/` before defaults can overwrite them; strip the IRC bearer token from readable backup copies.
- [x] Update AGENTS.md, README, and ClickGUI/profile texts for shared settings (AGENTS.md change approved by the user on 2026-10-21).
- [x] Seed the local `26.1.2 Normal für clippy` shared settings from the previous main account `lasbdncvoiabweci` as chosen by the user. The automatic wait-for-exit job matched its own command line and never fired, so the 1.1.0 migration first used DrPP's settings; after Minecraft closed, the old settings were merged by hand, keeping today's new `Farming` profile (active) and its HUD position, renaming the old one to `Farming (old)`, with a backup in `backups/before-old-settings-restore-20261021-212210`.

## Unified Black And Grey Menus

- [x] Switch the shared UI tokens to a black/grey palette with a light grey accent and add `XclipsenScreenChrome` (window, panes, rows, footer, status, scrollbar) plus message-labelled `XclipsenChipButton`s (user request 2026-10-21).
- [x] Move the Custom ESP editor, all waypoint screens, the ClickGUI settings popup and panels, the HUD editor, and the picker popups to the shared chrome; no vanilla `Button` remains. Waypoint, Profiles, and ClickGUI conversions were done by parallel subagents in isolated worktrees and merged.
- [x] Replace the four Profiles screens with one `ProfilesScreen`: profile list with New/Copy/two-press Delete/reorder, inline name and Active toggle, command rows with click-to-bind key buttons and inline commands, twelve loadout rows, two-press discard guard, and Ctrl+S.
- [x] Allow duplicate commands and duplicate keys in Profiles (user request 2026-10-21); normalization keeps one binding per loadout slot and the lowest loadout slot wins at runtime. Duplicates only show muted hints.
- [ ] Minigame chest menus keep their vanilla look by design; revisit only if requested.

## Pest Timer

- [x] Add the default-disabled MISC module `Pest Timer` for the own Garden only (user decision 2026-10-21): it pings `Warn Before` (1-30 s, default 5) seconds before pests can spawn, using a custom cooldown started at each observed pest spawn message, or the tab list Pests widget cooldown.
- [x] Model the custom cooldown on the Hypixel wiki rules (base 300 s, additive percentage reductions, Moth shard up to -5 s): 130-300 s without and 70-240 s with the `Finnegan Perk` toggle, which shifts the slider by Pest Eradicator's fixed -20% of the base (60 s) when toggled; saved values below 130 s turn the perk on during normalization (user request 2026-10-21).
- [x] Optional `Repeat Until Loadouts` repeats the sound every second until any Loadouts menu page opens; it also stops on a new pest spawn, leaving the own Garden, disabling, or a world change. The first version was sound only (user decision 2026-10-21).
- [x] Add the movable plain-text `Pest Timer` HUD element (SkyHanni-style yellow labels and aqua values: last spawn, pest cooldown or Ready/Max Pests/Unknown, average spawn time from up to 20 gaps of at most 10 minutes) with a `Show HUD` toggle, as later requested by the user on 2026-10-21.
- [x] Integrate config defaults, copy, normalization, working copy, ClickGUI section with sliders, toggles and the shared sound picker, lifecycle hooks, and `/xclipsen dev pesttimer status`.

## Shizo-Style Loadout Auto Close

- [x] `Auto Close Loadout Menu` now closes the Loadouts menu right after the loadout click, like Shizo's Loadout Keybinds `Auto Close`, instead of waiting up to three seconds for the `You equipped <name>!` confirmation; the click packet is queued before the normal close, the safe page-one menu checks stay unchanged, and the confirmation is only recorded for `/xclipsen dev profiles status` (user request 2026-10-21). Shizo's inventory-walk option was not adopted (movement with an open container risks bans).
- [x] Add the default-on `Prevent Reopen` sub-option and match Shizo's SwapCloseGuard exactly (user request 2026-10-21, behavior read from Shizo 0.6.0's bytecode): auto close calls `player.closeContainer()` and arms the guard for 8 client ticks counted at tick start; while armed, an incoming `ClientboundOpenScreenPacket` titled `Your Equipment and Stats` or matching `(x/y) Armor Sets|Equipment Sets|Loadouts` is dropped in `Connection.channelRead0`, `ServerboundContainerClosePacket` with its container id is sent immediately so the server agrees the menu is closed, and any open screen is cleared on the next tick; the guard stays armed for the full window and clears on world change.
- [x] Queue loadout keys safely (user request 2026-10-21): for 3 s after a Profiles keybind sends `/loadouts`, a loadout key pressed before the menu is ready is consumed instead of reaching the hotbar and held (latest press wins); once the page-one menu passes every existing safety check with its content loaded, the click happens two ticks later through the same validated path, otherwise the key is dropped with feedback.

## Simultaneous Keybind Commands

- [x] Send all commands bound to one Profiles key in the same tick and in list order instead of 200 ms apart, and never block a new press with "A Profiles command sequence is still running." (user request 2026-10-21). A local mirror of the server's spam counter (20 per command, decays 1 per tick, kick above 200) skips a press that would push it above 140, with a throttled hint, so key mashing cannot cause a spam kick.

## Resume Held Farming Keys After Loadout Swaps

- [x] After Profiles auto-closes the Loadouts menu, reset the client's `missTime`, which vanilla sets to 10000 every tick a screen is open; a farming key held through the swap (the user's SkyHanni garden keybind on Space) now keeps breaking crops instead of waiting for a release and re-press. Client-side input gating only; no packets (user request 2026-10-21).

## Pest Timer Fixes

- [x] Strip Hypixel's embedded section-sign color codes before matching pest spawn messages and tab list lines; the real message `§6§lYUCK! §25 §2 Pest §7have spawned in §aPlot §7- §b7§7!` never matched before, so the HUD kept showing "No pest spawned since joining." (user report 2026-10-21).
- [x] Keep one fixed 70-300 s scale for the cooldown slider so toggling Finnegan visibly moves the knob by 60 s; the mode still clamps the value to 130-300 s or 70-240 s (user report 2026-10-21).

## Sound Volume Above 1.0

- [x] Minecraft clamps every sound instance to full volume, so configured volumes between 1.0 and 2.0 had no effect for any module. `SoundCatalog.playMaster` now plays one instance at up to 1.0 and layers a second copy with the same variant for the rest; every configurable sound and the shared sound-picker preview use it (user report 2026-10-21).

## Mousemat Hotbar Grace Period

- [x] Ignore hotbar slot changes for the first three seconds after a Mousemat snap lock when `Unlock on Hotbar Change` is enabled, so switching back to the farming tool keeps the lock; later slot changes unlock as before (user request 2026-10-21; own-Garden scope unchanged). The ClickGUI description mentions the delay.

## Mousemat Relock After Warping

- [x] `Warping...` no longer unlocks Mousemat; it opens a 15-second relock window. Once the warp has landed (server position packet or level change), the scoreboard is read, the player is in the own Garden (guest Gardens excluded) and has ground support, the lock is kept or re-engaged with chat feedback. Regular unlock checks pause only between landing and that point, so chunk loading at the spawn does not count as airborne; afterwards leaving the ground, Plot or Barn teleports, leaving the Garden and the hotbar option unlock as before. Warps to other islands, disabling Auto Lock, disconnects and the timeout clear the window; `/xclipsen dev mousemat status` shows it (user request 2026-10-24).
- [x] Fix a missed relock: the netty thread read the teleport packet that follows `Warping...` before the client thread had handled the message, so the pending-warp check on the network thread dropped it (user log 2026-10-24 20:33:03). Position packets now always queue a client-thread task, and `Warping...` is handled synchronously on the client thread, so the queued teleport task runs after the pending warp is set.

## Auto Set Spawn

- [x] New default-off MISC module `Auto Set Spawn` without settings panel (own Garden only, guest Gardens excluded; user request 2026-10-24). Leaving commands (`warp <target other than garden>`, `hub`, `is`, `lobby`, `l`, `visit <name>`, `play <mode>`) are held in `ALLOW_COMMAND`, `/setspawn` is sent, and the held command follows after `Your spawn location has been set!` or `You cannot set your spawn here!` (at least 4 ticks later, at most after a 2-second timeout). `[Important] This server will restart soon:` or a visible `Server closing: m:ss` sidebar line sets the spawn once, and the countdown refreshes it once more at 10 seconds or less. Held commands and restart state reset on world change, disconnect and client stop; `/xclipsen dev setspawn status` shows the state. Message strings come from the local Hypixel logs; leaving through GUI warps, portals or the game menu is not intercepted.

## Pest Timer Title And Spawn Alerts

- [x] Added `Title Alerts` and `Spawn Alert` toggles (both default on) to the Pest Timer settings (own Garden scope unchanged; user request 2026-10-24). The warning now also shows a vanilla `PEST SWAP` title whose subtitle counts the seconds down and switches to `Pests can spawn now!`; it is refreshed once per second only while the shown second changes, stops when the Loadouts menu opens, pests spawn, the Garden is left or the option is disabled, and keeps refreshing at 0 only while `Repeat Until Loadouts` repeats. A live `YUCK!` spawn message plays the configured pest sound and shows a `PESTS!` title with the parsed count and plot; offline spawn summaries stay silent. The spawn alert intentionally reuses the module's single configurable sound because the shared sound picker supports one sound per section.

## Profile Island Auto-Swap

- [x] Profiles can list islands under `Auto-activate on islands` (all selectable SkyBlock islands; the user picks them per profile, user request 2026-10-25). Arriving on a listed island makes that profile active and saves the shared config; the first profile in the list wins when several claim the same island, the editor shows a hint for that, and copies do not take over the original's islands. The swap re-arms on every world change, waits while the Profiles or ClickGUI editor is open so their working copies cannot undo it, and leaves the active profile unchanged on unassigned islands. Double-clicking a profile in the list activates it. `/xclipsen dev profiles status` shows the island, matching profile and last swap state.

## Custom ESP Categories, Drag And Drop And Search

- [x] Custom ESP rules can belong to a category (user request 2026-10-25; screen-only change, no island gating needed). Categories are shared settings in `BridgeConfig.espCategories` (name, enabled, collapsed) with default, `copy()`, normalization (cleaned unique names, at most 16, missing categories recreated from rules, rules stored in list order so the higher rule still wins as shown), ClickGUI working-copy transfer and the rule field `EspRule.category`. A switched-off category pauses its rules without changing their own switches; `CustomEspFeature` skips them and `/xclipsen dev esp status` lists the category counts. The rule list has a search field (Ctrl+F, Esc clears), collapsible category headers with a switch, drag and drop for rules (between rows or onto a header) and for category headers, edge auto-scroll while dragging, and the arrow buttons cross category borders. Selecting a header opens a category editor (rename, on/off, all rules on/off; Delete keeps the rules). The island picker has a focused search field: typing filters the chips, a single match is shown as picked and is added by Enter, Esc or Done.

## Autosave For Custom ESP And Profiles

- [x] The Custom ESP and Profiles screens no longer have Save/Cancel or a discard prompt (user request 2026-10-26). Closing them through Done, Escape, or any other path (`removed()`, e.g. a disconnect or another screen opening) saves the working copy when it changed; Ctrl+S saves without closing. Incomplete input does not block the save: enabled ESP rules with a validation error and block rules above the active limit are switched off, Profiles normalization fixes names and drops invalid command rows, and a yellow chat line (or the status line for Ctrl+S) names what was skipped. A failed write keeps the screen open with an error.

## Profile Return After Island Swaps

- [x] The island auto-swap remembers the profile that was active before its first swap (user request 2026-10-26: Slayer in the Hub, Farming in the Garden, back to Slayer in the End, also after several assigned islands in a row). Shared config fields `activityProfileReturnId` and `activityProfileAutoId` (default, `copy()`, normalization in `ProfilesFeature.normalizeConfig`; ClickGUI saves carry them through its full working-copy copy and swaps stay deferred while editors are open) survive world changes and restarts. An island no profile claims restores the remembered profile (or no profile if none was active) with a chat note; arriving on the remembered profile's own island ends the detour; picking a profile by hand during a detour ends it, and deleting either profile clears it. `/xclipsen dev profiles status` shows `returnTo`.

## Mining Spread Recorder And Preview

- [x] New MISC module `Mining Spread` (user request 2026-10-26; islands agreed: Gold Mine, Deep Caverns, Dwarven Mines incl. Glacite Tunnels, Glacite Mineshafts, Crystal Hollows via the shared `PickobulusHelperFeature.resolveMiningIsland()`). Hypixel does not document which neighbours a spread breaks, so the module observes the existing `LevelChunkMixin` block-update hook: a block the player held the attack key on for at least two ticks that turns into air or bedrock is a break, and other blocks within four blocks that turn into air or bedrock from one tick before to three ticks after it are its spread, each assigned to the closest break (ties mark the break ambiguous; blocks next to a break still collecting spread are not counted as new breaks). Each break is appended as a JSON line (anchor, mined block, spread offsets with old/new block and tick delay, island/area/zone, player position, yaw/pitch, feet offset, tool name and the 5x5x5 neighbourhood before the break) under `config/Xclipsen/mining-spread/` on a single background writer with a bounded queue, and feeds a per-offset hit-rate model split by same/other block type, saved to `model.json` every 30 s and on world change. Settings: Record Spreads, Show Last Spread (anchor and spread outlines for three seconds) and Likely Blocks Preview (after 20 clean breaks, neighbours of the crosshair block with at least 5 % learned chance are outlined yellow to red, skipping the block under the feet unless looking down). `/xclipsen miningspread stats` prints the analysis, `/xclipsen miningspread reset confirm` clears the model, `/xclipsen dev miningspread status` diagnoses. No packets are sent.

## Mining Spread Findings And Ability Use Detection

- [x] First recordings (26 Mithril breaks at 259 Mining Spread from the Stats menu) showed: spread arrives in the same tick as the mined block, only takes blocks of the mined ore family (any Mithril block, never the surrounding stone, carpets or glass), picks among the 26 surrounding blocks without a clear face/edge/corner preference, and reaches a second ring only when too few neighbours are left; 2 or 3 extra blocks per break match 2 guaranteed plus 59 %. The preview now uses ore families (Mithril blocks, Titanium; other blocks stand alone), divides the expected extra blocks (measured per family after 10 breaks, otherwise the Stats-menu value read passively from any open container's "Mining Spread N" lore line) over the eligible ring and spills the rest outward. The model file moved to schema 2 because version 1 split by exact block; older models are discarded, JSONL logs stay.
- [x] Pickaxe Cooldown reacts to the chat line "You used your <ability> Pickaxe Ability!" (legacy colour codes stripped): the ability counts as used for up to five seconds until the tab list reports its cooldown, the ready alert is cleared, the Pickobulus helper outlines disappear immediately, and Mining Spread pauses for two seconds so the ability's own breaks are not recorded.

## Mining Spread Exposure Rule And Visible Preview

- [x] 695 recorded Mithril breaks showed a strict eligibility rule: a spread only takes same-family blocks that touch air or bedrock on a side other than the mined block (0 of 329 enclosed same-family neighbours and 0 of 126 neighbours exposed only through the mined block were taken). On a held-out half, splitting the expected extra blocks evenly over the eligible neighbours was well calibrated (for example 0.35 predicted vs 0.34 observed); weights by offset, height or block type did not improve the log-likelihood, so the preview uses the even split. The expected count is the larger of the Stats-menu value and the per-family measured average. The preview was invisible before because its depth-tested lines sat inside the surrounding blocks; it now draws X-ray lines plus a fill whose opacity scales from 6 % to 70 % with the chance. The model (schema 3) counts per-offset hits for eligible and enclosed neighbours and a rule-match counter shown by `/xclipsen miningspread stats`; schema 2 models keep their break counts.

## Pickobulus Learning And Performance Pass

- [x] Pickobulus Helper learning (user request 2026-10-26, same mining islands as the helper): on "You used your Pickobulus Pickaxe Ability!" the last prediction (target block at most 10 ticks old, eye position and look vector) is compared with every block within six blocks that turns into air or bedrock from two ticks before to 60 ticks after the use. Each use is appended to `config/Xclipsen/pickobulus/pickobulus-<date>.jsonl` with the 11×11×11 surroundings before the explosion, whether the player kept mining during the window, the predicted and the broken offsets. `PickobulusLearning` keeps hit rates by predicted/exposed, by offset along each axis and by block, and after five uses the helper shows every block in a radius of four whose learned chance is at least 30 %, graded blue to white; `/xclipsen pickobulus stats` reports precision/recall of the old rule and the observed reach, `/xclipsen pickobulus reset confirm` clears the model. The shared `MiningDataWriter` does all file I/O on one background thread with a bounded queue.
- [x] Performance pass from a spark profile (Xclipsen ≈ 3.3 % of the render thread, 7th of 184 mods): the Pickobulus outline (≈ 1.1 %) is now merged into silhouette edges on tick and drawn from a cached float array; Custom ESP hoists its regexes, cleans entity names once per scan, pre-normalises rule filters and keeps glow targets in a primitive map checked first in the glow mixin; Item Update Fix compares component patches without copying stacks and caches the parsed uuid; the Pickaxe Cooldown HUD caches its texts and size; Purple Terracotta caches its island check and colour; Mob Model rebuilds its sync signature only when its inputs change.

## Mining Spread Rule Refinement And Titanium

- [x] Cross-validated analysis of 1,085 Mithril breaks (20×5 folds grouped by position; new rule better in 100/100 folds, log-loss 0.199 → 0.154): a neighbour is eligible only if it is the mined ore family, a face touches air (bedrock-only exposure 0/314 taken), |dy| ≤ 1 (0 of ~550 |dy| = 2 candidates), and it is not below the player's exact feet height when the mined block is at or above it (0 of ~400); within the nearest Chebyshev ring the choice is uniform (O/E within ±6 % for face/edge/corner, block type, direction, distance), the remainder spills to rings 2 and 3. The old feet/pitch special case is replaced by this floor rule. Titanium spreads only into Titanium (32/32) and reaches ring 3 more often, so the preview searches three rings, and rare families fall back to the pooled measured average when neither their own average nor the Stats-menu value exists. The Stats-menu regex now allows the stat icon before "Mining Spread". The recorder stores a 7×7×7 neighbourhood (schema 4 model; older break counts are kept, offsets and rule counters relearned), and Mining Spread now writes through the shared `MiningDataWriter`.

## Mining Spread Next Block Advisor

- [x] Option `Next Block Advisor` in the Mining Spread module (default off, same mining islands; user request 2026-10-26). Every five ticks it snapshots a 21³ cube around the player, takes every block of a recommended ore family (Mithril, Titanium and families with at least ten measured breaks except stone) that has an air face and lies within the player's block interaction range, and scores it as 1 + min(expected extra blocks, eligible spread targets) using the shared rule helpers of `MiningSpreadFeature`. The eight best are re-scored one break ahead: the block and every ring the spread takes with at least even odds become bedrock, and 0.6 × the best follow-up yield is added. The best candidate that a raycast from the eye actually reaches is drawn green with "Next · N" and its follow-up teal with "Then", through walls. Config field `miningSpreadAdvisorEnabled` with default, copy, normalization, working-copy transfer and a ClickGUI toggle.

## Validation Log

- 2026-10-26: Added the Mining Spread Next Block Advisor. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Recommendation quality, reach/visibility checks and labels remain manual in-game checks.
- 2026-10-26: Mining Spread rule refinement and Titanium preview. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Preview behaviour on Mithril and Titanium, the floor rule and the Stats-menu read remain manual in-game checks.
- 2026-10-26: Pickobulus learning and performance pass. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Pickobulus recording and the learned preview, the merged outline, Custom ESP name rules and glow, Item Update Fix during bow use and mining, and the HUD text remain manual in-game checks.
- 2026-10-26: Mining Spread exposure rule, X-ray preview and chance-scaled fill. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. The visible preview and its fill strength remain manual in-game checks.
- 2026-10-26: Mining Spread family-based preview and ability use detection. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Preview outlines, the Stats-menu read and the instant Pickobulus overlay removal remain manual in-game checks.
- 2026-10-26: Added the Mining Spread recorder and preview module. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Break and spread detection on Hypixel (which blocks turn into air or bedrock, tick delays, fast mining), the log contents, the stats output and the preview rendering remain manual in-game checks.
- 2026-10-26: Profiles return to the previous profile after island swaps. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Hub/Garden/End round trips, manual picks during a detour and restarts mid-detour remain manual in-game checks.
- 2026-10-26: Custom ESP and Profiles save automatically on close. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Closing via Esc/Done, the chat notes for skipped parts, and saving on disconnect remain manual in-game checks.
- 2026-10-25: Added Custom ESP categories, drag and drop, rule search and island typing. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Dragging, auto-scroll, the category editor, category switches at runtime and the island search remain manual in-game checks.
- 2026-10-25: Added the Profiles island auto-swap and double-click activation. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Swapping on warps, the chat notice, the island chip layout in small windows and double-click activation remain manual in-game checks.
- 2026-10-24: Added Pest Timer title countdown and spawn alerts. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Title visibility while farming, the stop on opening Loadouts, and the spawn title text remain manual in-game checks.
- 2026-10-24: Fixed the Mousemat warp relock race. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`; repeated warps back into the Garden remain a manual in-game check.
- 2026-10-24: Added Auto Set Spawn. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Command holding, the reply/timeout release, restart chat and sidebar countdown handling, and the guest-Garden exclusion remain manual in-game checks.
- 2026-10-24: Mousemat relocks after `Warping...` into the own Garden. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. Same-server and cross-server warps, the guest-Garden exclusion, chunk loading at the spawn and unlocking by jumping afterwards remain manual in-game checks.
- 2026-10-21: Unified all menus on the black/grey shared chrome, merged the Profiles screens into one click-to-bind editor with duplicate keys and commands allowed, added the own-Garden Pest Timer module, and delayed Mousemat's hotbar unlock by three seconds. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`. All screens, key capture, pest detection (spawn messages and tab widget), the Loadouts stop condition, and the Mousemat delay remain manual in-game checks.
- 2026-10-21: Settings are now shared across Minecraft accounts (config schema 2) with account-bound progress per UUID, migration backups under `backups/pre-shared-config`, seven daily backups, and unreadable-file backups; the mod version is now `1.1.0` with a matching README and CHANGELOG entry. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.1.0.jar` to `26.1.2 Normal für clippy`, replacing `1.0.1`. Migration, account switching, backups, and the restored settings remain manual in-game checks.
- 2026-10-21: Applied the audit decisions: Floor Drop ESP is gated to Galatea, Torrhus Canyon, and the Safari, Mousemat moved to MISC with the FARMING category removed, chat waypoint prompts only react to other players' chat lines with whole-message bare coordinates, and the waypoint/profile sub-screens re-lay out instead of rebuilding on resize or dialog return. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; island gating, chat prompts, and resize behavior remain manual in-game checks.
- 2026-10-21: Simplified Custom ESP to seven target types with legacy migration, templates, Glow tracers/labels, off-screen tracers, and a new sectioned editor built from shared focusable chip, toggle, and slider widgets. Fixed the integrated-server block-update thread race, the waypoint Share island override, lost ordered-route progress on config saves, ordered-route command filtering, null waypoint JSON entries, the visitor logbook save without a player file, the optional Shizo hook crash risk, color-picker hue loss, drifted config-change notifications, Purple Terracotta queue restarts, and per-frame Shulker scans. `./gradlew jar` passed with Temurin JDK 25 and the JAR was deployed with `./gradlew copyPrismMods`; all UI, rendering, migration, and runtime behavior remain manual in-game checks.

- 2026-10-12: Visitor Helper now observes ordinary client-side main-hand left/right entity clicks through Fabric callbacks that always return PASS. Recognized NPC bodies, nearby matching armor-stand name labels, and known-position NPCs drop out of the cached ESP/tracer targets immediately; nearest-tracer selection updates in the same callback without rescanning the world. Spoken NPC names are canonically normalized, deduplicated and saved per player UUID in `visitorSpokenTo`, independently of confirmed Logbook unlock status, with defaults/copy/normalization/working-copy transfer and atomic background persistence maintained together. Known unlocked Logbook visitors remain excluded; an explicitly unmet `Talk to` requirement clears a premature spoken mark when that entry is read again, while other unmet requirements do not claim or reverse a conversation. Tests against the actual compiled Kotlin classes passed all 84 real scan entries (39 unlocked, 37 unmet talks, 8 other unmet requirements), conversation edge cases, spoken-name normalization, deep config-copy isolation, JSON round trips, legacy defaults and shared-field exclusion. `git diff --check`, `./gradlew jar` with Temurin JDK 25 and automatic `./gradlew copyPrismMods` passed; the deployed Clippy Normal JAR passed ZIP validation and matched the built SHA-256. Actual NPC clicks, label clicks, immediate marker removal/nearest handoff, island/restart persistence and two-profile behavior remain manual checks after restarting Minecraft.

- 2026-10-12: Added the default-disabled MISC Visitor Helper with player-UUID-scoped settings/progress, automatic opened-page Logbook synchronization, unlocked/missing/unknown slot marks, independent ESP/tracer toggles, nearest-only tracers, optional unread targets, and `/xclipsen visitors` plus `/xclipsen dev visitors status`. Bundled 140 NPCs from pinned MIT-licensed SkyHanni-REPO data; loaded NPCs use names, skins/types and interpolated boxes, fixed known positions also guide outside tracking range, and variable Crystal Hollows positions require live detection. Detection/name/skin parsing is cached on bounded ticks; background atomic saves patch only the player's tracker field, and runtime caches reset across config/profile/world/disconnect/stop transitions. The compiled Kotlin parser passed all 84 visitors from the user's three real Logbook scans (39 unlocked, 45 locked), eleven additional edge cases and title validation. The actual catalog initialized successfully and passed alias, formatted-name, unknown-key and null-value checks. `git diff --check`, `./gradlew jar` with Temurin JDK 25, and `./gradlew copyPrismMods` passed; the target JAR passed ZIP/content validation and matched the built SHA-256. Live checkmarks, NPC identity/coordinates, ESP/tracer alignment, nearest targeting, small-window settings, profile isolation, persistence after restart, and island changes remain manual checks after restarting Minecraft and opening all five Logbook pages.

- 2026-10-12: The running `26.1.2 Normal für clippy` instance contained an older `1.0.1` JAR without `GuiScannerFeature`, `CustomEspFeature`, or `MousematFeature`; later local builds reused the release version. `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` installed the current source build. The deployed JAR now includes the GUI Scanner, passes ZIP validation, and matches the built SHA-256. The user subsequently confirmed live scanning by creating complete reports for Logbook pages 1, 2, and 4 after restarting and enabling Development Mode plus the SYSTEM GUI Scanner module.

- 2026-09-14: Command bindings in activity Profiles now allow shared keys in both the editor and config normalization; one press sends commands in list order, with at least 200 ms between sends on client ticks and no catch-up bursts or overlapping sequences. Pending commands reset on config, profile, world, disconnect, and client-stop transitions, and each send checks the module, SkyBlock, account, active profile, and session gates. Loadout-key uniqueness remains unchanged. Mousemat gained the default-off, player-scoped `Unlock on Hotbar Change` toggle, retaining own-Garden-only scope and resetting the tracked slot on unlock/lifecycle changes. `git diff --check` and `./gradlew jar` passed with Temurin JDK 25; `./gradlew copyPrismMods` deployed a SHA-256-identical `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. Live duplicate-key save/reload, command timing/cancellation, Mousemat slot changes (option on/off), and ClickGUI interaction remain manual checks after restarting Minecraft.

- 2026-08-23: Fixed the live Garden false positive where `Lift Operator` was labeled as `Rat`: the pest-free scan `scan-20260823-103151-400.json` contains no Silverfish or Bat, and confirmed that the match came from the unbounded case-insensitive `rat` substring inside `Operator`. Hypixel mob names now require non-alphanumeric text boundaries, so decorated labels such as ` Rat 600❤` still match while `Operator`, `Butterfly`, and similar longer words do not. `git diff --check`, `./gradlew compileKotlin --rerun-tasks`, and `./gradlew jar` passed with Temurin JDK 25; `./gradlew copyPrismMods` deployed the corrected `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. Restarting Minecraft and rechecking the Lift Operator plus real pests remain manual in-game checks.
- 2026-08-23: Consolidated the standalone Pest ESP into the Garden-only Custom ESP `Pests` Hypixel-mob group. The three supplied scans confirmed the shared loaded-entity signature: Earthworm, Mite, Locust, Rat, and the other Silverfish-backed pests use an invisible Silverfish, while Fly uses an invisible Bat; their name labels and model heads are separate ArmorStands and are therefore optional for detection. Custom ESP now uses the base signature without requiring a visible nametag, falls back to the `Pests` label, and renders a pest-sized box. Removed the standalone module, runtime hooks, diagnostics, UI, and active config fields; enabled legacy settings migrate once into an equivalent 256-block Custom ESP rule while preserving color and tracer state. `git diff --check`, `./gradlew compileKotlin --rerun-tasks`, and `./gradlew jar` passed with Temurin JDK 25; `./gradlew copyPrismMods` deployed a SHA-256-identical `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`, and the JAR contains no PestEsp class. A Minecraft restart plus live migration, render, labeling, server tracking distance, and remaining pest variants are manual in-game checks.
- 2026-08-23: Fixed Mousemat Auto Lock releasing immediately both in water and on dry Garden farms because the raw Minecraft `onGround` flag can transiently turn false around a server-side mousemat snap. Ground state now uses the vanilla flag when reliable and otherwise checks for a collision support surface within SkyHanni's two-pixel tolerance below a horizontally inset player hitbox; unlike SkyHanni's normal-movement guard, this support probe deliberately remains available in water. The result is cached once per client tick, while the per-frame mouse mixin only reads the cached lock flag. Mousemat diagnostics now expose raw `onGround`, resolved `groundSupported`, and `inWater`. `git diff --check` and `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live water/dry snaps and jump unlocking remain manual checks.
- 2026-08-22: Added the player-scoped Mousemat module under a new FARMING ClickGUI category placed immediately left of SAFARI, and moved Pest ESP into the same category without changing its behavior. Mousemat Auto Lock is default-on behind a default-off master toggle, activates only from the exact `Snapped to squeaky mousemat!` game message in the active profile's own Garden, zeros both camera-turn arguments without changing saved sensitivity, and permanently unlocks on strict airborne state, Garden teleports/warps, island/config changes, or lifecycle resets. Added chat feedback, guest-title exclusion, and `/xclipsen dev mousemat status`. `git diff --check` and `./gradlew jar` passed with Temurin JDK 25; `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`, and the built/deployed SHA-256 hashes matched. Live Hypixel snap detection, own-versus-guest Garden gating, airborne/teleport behavior, ClickGUI layout, and coexistence with other camera-lock features remain manual in-game checks.
- 2026-08-22: Further live debugging kept the requested `You equipped <name>!` confirmation-based Profiles auto-close instead of changing to Shizo's immediate close. The pre-click Loadouts validation remains strict, while the pending confirmation no longer fails on transient post-click cursor/slot ownership state; close-time recognition is limited to the current page-one six-row Loadouts ChestMenu in the same account/session. Added handling for Fabric game messages canceled by another mod and bounded diagnostics for the last observed confirmation/source, so `/xclipsen dev profiles status` distinguishes a missing pending action from a confirmation mismatch or screen transition. No packet suppression, hidden click, automated navigation, or prevent-reopen behavior was added. `git diff --check` and `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. The user then confirmed the live Hypixel path with `autoCloseState=closed` and `lastConfirmation=game:You equipped Loadout 12!`.

- 2026-08-22: Fixed Profiles auto-close after live Hypixel confirmation messages such as `You equipped Loadout 12!`. The saved UUID-scoped configuration and client log confirmed that the option was enabled and the server acknowledgement arrived; the remaining failure point was the original-screen identity guard, which could reject Hypixel's legitimate server-side Loadouts-menu refresh. Pending confirmation now follows only a newly created screen/menu that independently passes the complete page-one Loadouts validation (title, six-row ChestMenu, current player menu, 90-slot ownership layout, empty carried stack, unchanged session/account, and three-second deadline). It still clears on every unrelated screen and never clicks or closes a non-Loadouts GUI. Developer status now exposes the bounded auto-close state without commands or config contents. `git diff --check` and `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed the corrected `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; confirmation close after a client restart remains the manual in-game check.

- 2026-08-22: Added player-UUID-scoped activity Profiles with bounded names, ordering, duplication/deletion, immediate activation, up to 32 simple server-command bindings, and twelve fixed physical keybind positions for page one of Hypixel's Loadouts menu. The default-disabled MISC module gates every action to Hypixel SkyBlock; command keys run only with no screen open, and Loadout keys require the visible current six-row ChestMenu, exact page-one title, 90-slot ownership layout, empty carried stack, scanned slot coordinates, and exact `Left-click to equip!` lore before issuing one normal vanilla left click. Optional auto-close waits up to three seconds for the exact normalized `You equipped <captured renamed loadout>!` system message and rechecks screen/menu/container/session/account identity before normal close. Added English overview/management/edit screens, duplicate-key and vanilla/mod conflict handling, right-click ClickGUI settings for auto-close/HUD plus profile management, a plain movable active-profile HUD, `/xclipsen profiles`, `/xclipsen dev profiles status`, and full lifecycle cleanup. `git diff --check`, `./gradlew compileKotlin`, and `./gradlew jar` passed with Temurin JDK 25; `./gradlew copyPrismMods` deployed a byte-identical `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. Live key capture, command consumption, page-one menu recognition, renamed confirmation, auto-close, HUD placement, and small-window interaction remain manual in-game checks after restarting Minecraft.

- 2026-08-22: Added the player-scoped, default-disabled, dev-only `GUI Scanner` SYSTEM module for all Hypixel SkyBlock islands. Enabled container screens receive one native, focusable `Scan GUI` text button; each manual click snapshots the current container and player inventory through the existing bounded item/component encoder, then atomically writes a distinct `config/Xclipsen/gui-scans/gui-scan-<timestamp>.json` without scanning world blocks or entities. Added lifecycle cancellation, duplicate-write protection, English completion/error feedback, and `/xclipsen dev guiscanner status`. `git diff --check` and `./gradlew compileKotlin` passed; `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. Live text-button placement, click consumption, SkyBlock/dev gating, repeated exports, and report contents remain manual in-game checks after restarting Minecraft.

- 2026-08-22: Fixed the waypoint chat-coordinate parser crash for coordinate formats without an `area` capture group. Each regex now declares its optional area group explicitly, so plain messages such as `650 90 325` create a label-free prompt instead of throwing during chat-packet handling and causing Minecraft's misleading `Network Protocol Error` disconnect. `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; receiving a matching coordinate message remains a manual in-game check after restarting Minecraft.

- 2026-08-21: Replaced the previous/next island cycling controls in both waypoint management screens with one shared semantic dropdown. The selected island stays visible in the trigger, the popup highlights the current entry, remains screen-bounded, displays eight rows at most, and supports mouse selection, wheel scrolling, arrow/Home/End/Page navigation, Enter, and Escape. Island changes retain the existing group filtering, selection reset, import/export scope, and staged persistence behavior. `git diff --check` passed, `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; dropdown layout and input remain a manual in-game check after restarting Minecraft.

- 2026-08-21: Replaced the draft waypoint system with a clean Xclipsen-native port of the general waypoint behavior in Skyblocker 6.9.1 at upstream commit `3e00d3316af9784046c0e6255ebbdb426f883847`, while retaining Minecraft 26.1.2 and player-UUID-scoped atomic persistence. Added ordered routes, all five render types, native animated beacon beams, wall-aware labels, staged management/share/options screens, bounded current/legacy Skyblocker + Skytils + Snoopy imports, Skyblocker V1 export, chat prompts, temporary waypoints, position sharing, and multi-group command selection. Corrected one/two-point route rendering, disabled-point traversal, duplicate/ambiguous ordered group handling, UNKNOWN behavior, through-wall text, bounded corrupt input, and permanent removal of the incompatible draft schema. A standalone compatibility check passed five authoritative upstream fixtures and Xclipsen-to-Skyblocker roundtrips; `git diff --check` passed, `./gradlew jar` passed with JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. Live rendering, screen interaction, click-to-create chat prompts, island transitions, and ordered proximity advancement remain manual in-game checks.

- 2026-08-09: Applied the render-thread profile recommendations without changing waypoint limits or visuals. Waypoint rendering now acquires each normal/X-ray `VertexConsumer` lazily after distance and frustum acceptance, reuses it for the frame, and calls `endBatch` only for layers that received visible geometry; a frame with no accepted marker performs neither line-layer batch close. MobModel periodic and immediate uploads now capture an immutable seven-field sync snapshot instead of deep-copying the full player `BridgeConfig`, so waypoint groups, Custom ESP rules, HUD state, and all unrelated gameplay settings are no longer duplicated on the client thread. `git diff --check` passed, `./gradlew jar` passed with Temurin JDK 25, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; a comparable 4-ms render-thread profile after restart remains the manual measurement needed to quantify the gain.

- 2026-08-09: Fixed waypoint label visibility not taking effect after `Apply`. Inspection of the active player JSON showed the edited waypoint still had no persisted `labelVisible` value because the child editor previously changed only the unsaved parent screen; waypoint and group editor `Apply` now persist the complete working waypoint configuration immediately and rebuild the render index before returning. Added `Group Settings` for the selected group with an explicit `Override children` gate plus marker visibility, name visibility, canonical shared-picker color, and through-wall controls. When enabled, marker, label, and color override values are resolved once while rebuilding the cached island/chunk index; individual values remain stored underneath and resume when the override is disabled. Group master toggles no longer destroy individual child states, overridden rows are visibly marked, and individual visibility clicks are blocked while an override is active. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; immediate label disappearance and all override combinations remain manual in-game checks after restarting Minecraft.

- 2026-08-09: Waypoint names are now optional in both creation paths. `/xclipsen waypoints add` and `/xclipsen waypoints addat <x> <y> <z>` create a marker without a world label, while supplying the existing optional trailing name keeps the label visible. The waypoint editor accepts an empty name, stores the safe internal fallback `Waypoint`, and disables its independent `Show name` option; the same option can be changed separately from marker visibility for every waypoint. Hidden labels are excluded before entering the fixed 32-label render buffer and add no text-render work. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; command dispatch and live label toggling remain manual in-game checks after restarting Minecraft.

- 2026-08-08: Replaced the misleading full-width vanilla group buttons with compact, scrollable Skyblocker-style group and child-waypoint rows using shared Xclipsen surfaces, hover/selection states, color swatches, and small visibility boxes. Group state is now derived as `OFF`, `PART`, or `ON` from the master and child flags; toggling a group enables or disables every child, while each waypoint remains independently toggleable. Added selection, double-click/Edit, confirmed deletion, and New waypoint creation at the player position. The focused editor changes name, bounded coordinates, canonical `#RRGGBB` color through the shared global picker, and individual visibility. Inspection of the active player config confirmed the reported missing rendering was caused by all 28 imported child waypoints being disabled despite both group masters being enabled; the corrected screen exposes this accurately and lets one group click enable them. The cached renderer remains unchanged and ignores disabled groups/waypoints before frame rendering. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; the new compact layout, editing flow, and restored marker visibility remain manual in-game checks after restarting Minecraft.

- 2026-08-08: Added a responsive Skyblocker-style waypoint management screen with current/saved-island navigation, scrollable native group controls, independent persisted group enable states, a module toggle, and save/cancel behavior. `/xclipsen waypoints` opens the screen, `/xclipsen waypoints status` retains command diagnostics, and right-clicking Waypoints in the MISC ClickGUI opens the same screen. Disabled groups are omitted from the cached render index, so they add no per-frame marker work. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; screen layout, keyboard focus, scrolling, island switching, and group persistence remain manual in-game checks after restarting Minecraft.

- 2026-08-08: Added lightweight in-game waypoint management through `/xclipsen waypoints add <name>`, `addat <x> <y> <z> <name>`, `list`, and `remove <name>`. Personal waypoints use the currently recognized island, validate names and coordinates, persist per profile, and refresh the cached renderer immediately; duplicate-name removal selects the nearest matching waypoint. Extended the tab-area fallback with the known Galatea subareas from the local SkyHanni location reference, including Moonglade Marsh and South Reaches, fixing waypoint commands when the Mod API mode is missing or unknown there. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live area detection and commands after restarting Minecraft remain manual checks.

- 2026-08-08: Added player-scoped, island-bound waypoint groups and bounded asynchronous clipboard import for current Skyblocker, legacy Skyblocker ordered, Skytils V1/base64, and compatible JSON data. Missing or unknown import islands bind to the currently recognized Hypixel SkyBlock island. Rendering uses a cached island/chunk index, scans only the active island within 256 blocks, prioritizes nearby chunks for large sets, and caps each frame at 128 boxes and 32 labels without world/entity scans. The MISC toggle and `/xclipsen dev waypoints status` are integrated. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live clipboard access, imported colors/names, island changes, through-wall behavior, and FPS remain manual checks.

- 2026-08-08: Following the local NoammAddons `LevelChunk.setBlockState` and Skyblocker server-verified block-update patterns, Custom ESP now observes client chunk block-state changes and incrementally updates only already tracked chunks when either the old or new block belongs to an active block rule. Per-chunk candidates are keyed by packed block position for constant-time removal/replacement; relevant updates invalidate nearest-result selection for the next tick, while unrelated updates return after block-type checks. The existing bounded five-second chunk refresh remains as recovery for initially unloaded/untracked chunks. Diagnostics expose `blockUpdates`. `./gradlew jar` passed with Temurin JDK 25, the client mixin was packaged, and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live mining, server rollback, regeneration, and chunk-load behavior after restarting Minecraft remain manual checks.

- 2026-08-08: Remaining Custom ESP work is now bounded: nearest block results are recalculated only after relevant player movement or changed chunk-cache contents and at most once per five ticks during incremental rescans; cached candidate totals replace repeated full-cache counting. Expensive Armor-Stand/Text-Display label association is reused for one second while ordinary entity target scans remain at five ticks. Per-frame BOX rendering is capped at 512 visible targets, 128 tracers, and 64 world labels, with the render-list backing allocation capped identically; diagnostics report current usage against those budgets. Normal 5–50-result rules are unaffected. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live FPS, frametime, short-lived label acquisition, and extreme-budget behavior after restarting Minecraft remain manual checks.

- 2026-08-08: Custom ESP rendering no longer requests translucent upload sorting for almost-opaque X-ray line batches, uses larger reusable line/fill buffers, frustum-tests targets once, opens the fill batch only when needed, caches parsed rule colors and block boxes, and collapses matching display entities at exactly the same position into one rendered target. Block-result refreshes now retain only each rule's nearest bounded results through a priority queue instead of allocating and sorting the complete cache of up to 16,000 candidates. ESP diagnostics expose the number of collapsed displays. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live FPS/frametime with 50 tracers and visual line blending after restarting Minecraft remain manual checks.

- 2026-08-08: Zone-specific polished-diorite matching now derives the expected zone directly from each live `... Titanium` commission by removing the suffix and comparing the remaining normalized text with the current sidebar zone. ESP diagnostics additionally report condition-eligible total and block-rule counts, separating rule gating from chunk scanning. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live block-cache population and rendering after restarting Minecraft remain manual checks.

- 2026-08-08: A live `Rampart's Quarry Titanium` diagnostic showed the correct active commission and current zone but `cachedChunks=0`, isolating the failure to condition matching before block scanning. Zone-specific commission matching now canonicalizes Hypixel's typographic apostrophe (`Rampart’s`) and the straight-apostrophe form (`Rampart's`) on both sides before prefix and equality checks. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live cache population and polished-diorite rendering after restart remain manual checks.

- 2026-08-08: Custom ESP conditions now include a separate persisted `Raffle event` option. Raffle detection refreshes with the bounded condition scan and accepts only explicit `Mining Event: Raffle` tab lines, `Event: Raffle` sidebar lines, or Raffle bossbars; diagnostics expose the active sources independently from Goblin Raid. The existing dropped-item target is now labeled `Specific Dropped Item`, uses an item-specific placeholder and registry suggestions, and matches the configured item registry ID rather than every `minecraft:item` entity. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live Raffle transitions and the exact Raffle-ticket registry identity after restart remain manual checks.

- 2026-08-08: The Custom ESP condition selector no longer lists `Mithril Everywhere`, `2x Mithril Powder Collector`, or any explicit `Upper Mines`/`Royal Mines`/`Lava Springs`/`Cliffside Veins`/`Rampart's Quarry` Mithril and Titanium commissions. Existing selected zone-named commissions migrate to the single `Zone specific commission` flag and are removed from persisted selection lists. That flag checks active tab commissions directly; for a `minecraft:polished_diorite` rule it specifically requires an active `... Titanium` commission whose leading zone equals the current sidebar zone. Mob commissions and the Goblin Raid event remain separate options. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live migration and Titanium cross-zone behavior after restart remain manual checks.

- 2026-08-08: The Custom ESP condition popup no longer exposes the 25 individual Dwarven zone selections. A single persisted `Zone specific commission` option now derives the required zone from the selected active commission's leading location name, so `Cliffside Veins Titanium`, `Royal Mines Titanium`, and analogous commissions only activate in their matching sidebar zone. If a selected active commission has no recognized Dwarven zone prefix, the zone-specific condition intentionally does not match. Commission and Goblin Raid event selections remain independent. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; popup interaction and live cross-zone transitions after restart remain manual checks.

- 2026-08-08: Custom ESP now models `Goblin Slayer`, `Goblin Raid Slayer`, and the `Goblin Raid` mining event separately. The generic tab parser recognizes both commission names; the legacy `GOBLIN_SLAYER` value migrates to the actual `Goblin Slayer` commission; and a selected `Goblin Raid Slayer` commission additionally requires an independently detected active raid, while normal `Goblin Slayer` does not. Multiple selected commissions retain OR semantics with the raid prerequisite applied only to the raid-specific entry. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; all three live activation combinations after restart remain manual checks.

- 2026-08-08: The Goblin Hypixel-mob group no longer contains the generic `Creeper` substring, which caused The Mist's invisible Ghost Creepers to match the Goblin Slayer rule. Specific Goblin variants including `Creeperlobber` and `Creepertamer` remain recognized. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live Ghost exclusion and Goblin Raid variant matching after a full client restart remain manual checks.

- 2026-08-08: Added the default-enabled, player-scoped `Shizo Pack Compatibility` SYSTEM module. Its optional pseudo-mixin suppresses Shizo's duplicate `hypixel_skyblock` repository source only when both Shizo and standalone PackDisabler are loaded, resource packs reload after runtime toggle changes, and `/xclipsen dev shizopack status` reports the compatibility state. `./gradlew jar` passed with Temurin JDK 25, the packaged Mixin JSON parsed successfully, and `./gradlew copyPrismMods` deployed a byte-identical `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; startup injection, absence of Shizo's pack download, and texture fallback behavior remain manual checks after restarting Minecraft.

- 2026-08-08: Custom ESP conditions now open a shared, scrollable selector instead of cycling a single enum. Rules can select any combination of all 25 Dwarven Mines zones, arbitrary active incomplete commissions parsed generically from Hypixel's tab widget, and the Goblin Raid event; selections within zones or commissions use OR, while populated groups combine with AND. Legacy Goblin Raid Slayer, Glacite Walker Slayer, and Goblin Raid conditions migrate into the new player-scoped fields. Island and condition cells now use the standard hover surface, selected entries remain visible, and popup contents are scissored and scrollable for small windows. The `Cliffside Veins` plus `Cliffside Veins Titanium` combination therefore gates a polished-diorite rule to exactly that zone and commission. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live tab parsing, popup interaction, migration persistence, and combined rule activation after restart remain manual checks.

- 2026-08-08: Dwarven Mines zone detection now follows the local SkyHanni/Skyblocker approach by reading Hypixel's read-only sidebar location-marker line instead of estimating zones from coordinates. `LocationTracker.currentZone` refreshes once per second only on `DWARVEN_MINES`, resets through the existing lifecycle, recognizes standard and private-use location glyphs, and is exposed through location, Custom ESP, and world-scan diagnostics. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live `Upper Mines`/`Goblin Burrows` transitions after restart remain a manual check.

- 2026-08-08: Custom ESP previously labeled the detected `Goblin Raid Slayer: 0%` tab-list commission as `Goblin Slayer` because the persisted condition enum used that older generic display name. The compatible enum value remains unchanged, while its ClickGUI/diagnostic label and accepted tab-list name are now exactly `Goblin Raid Slayer`. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live diagnostic text after restart remains a manual check.

- 2026-08-08: Live diagnostics showed `area=Dwarven Mines` while the Hypixel Mod API exposed no usable mode and the central tracker remained at `island=NONE`, filtering every Dwarven-scoped Custom ESP rule before scanning. `LocationTracker` now falls back centrally from sanitized tab-list areas whenever Mod API island data is absent or unusable, reports the active source, and keeps refreshing tab-derived islands across area transitions. This restores the island gate for Titanium/polished-diorite and Goblin Raid rules without changing their target or condition matching. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live Titanium rendering and Goblin Raid activation after restart remain manual in-game checks.

- 2026-08-08: A live Goblin Raid scan and saved-config inspection showed a valid enabled rule and many matching raid entities, isolating the failure to the event gate. Goblin Raid detection now reads the authoritative active bossbar in addition to tab and sidebar fallbacks, and `/xclipsen dev esp status` reports `raidSources`; the internal `Creepertamer` base name used by visible Creeperlobbers is also part of the Goblin group. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live bossbar activation and raid rendering after restart remain manual in-game checks.

- 2026-08-08: Custom ESP name rules no longer assign matching Armor-Stand/Text-Display labels to the nearest arbitrary entity. Association now prioritizes passenger ownership, then the bounded sequential entity-ID stack used by Hypixel/SkyHanni, then a strict spatial fallback requiring a living non-real-player target directly beneath the label; ambiguous spatial matches use spawn-age, horizontal hitbox distance, and expected vertical gap. The latest Goblin scan validated seven `base ID -> label ID + 1` pairs with label gaps of `0.349..0.355` blocks above the base hitbox. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; crowded and nonstandard mob stacks remain manual in-game checks.

- 2026-08-08: The Custom ESP condition selector now includes `Goblin Raid (Event)`. Its once-per-second local detection accepts Hypixel's `Mining Event: Goblin Raid` tab widget or `Event: GOBLIN RAID` sidebar line while excluding Slayer commission text; it sends no packets. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; event start/end transitions remain a manual in-game check.

- 2026-08-08: The latest radius-16 world scan confirmed that Dwarven Goblins use `RemotePlayer` base entities named `Goblin` with nearby Armor-Stand labels such as `Goblin` and `Knifethrower`. Custom ESP now offers `Target: Hypixel Mob` and `Hypixel Mob: Goblin`, matching that base signature plus the complete known Goblin/Goblin-Raider variant-name set while excluding the local player and limiting the group to Dwarven Mines and Crystal Hollows. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; every variant and live commission combination remain manual in-game checks.

- 2026-08-08: Custom ESP rules now optionally require an active incomplete `Goblin Slayer` (also accepting `Goblin Raid Slayer`) or `Glacite Walker Slayer` commission. Detection follows the local SkyHanni/Skyblocker tab-list approach, refreshes once per second, sends no packets, and is exposed in ESP diagnostics. `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; both conditions and their `DONE` transitions remain manual in-game checks.

- 2026-08-08: A live `minecraft:polished_diorite` block rule exposed that Custom ESP compared namespaced filter values with numeric runtime registry IDs. All entity, item, display, block, and fallback-label registry lookups now use registry keys; `./gradlew jar` passed with Temurin JDK 25 and `./gradlew copyPrismMods` redeployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`. Polished-diorite detection after restarting the client remains a manual in-game check.

- 2026-08-08: `./gradlew jar` passed with Temurin JDK 25 after adding the all-world, client-only `/xclipsen dev scan [radius]` analyzer and `scan status`. It incrementally aggregates loaded nearby blocks, snapshots entities/displays and player/open-container inventories, serializes bounded item components and lore into schema-versioned timestamped JSON, cancels across lifecycle changes, and sends no packets or backend requests. `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; live report contents, cancellation, command feedback, and radius-32 frame time remain manual in-game checks.

- 2026-08-08: `./gradlew jar` passed with Temurin JDK 25 after adding the player-scoped rule-based Custom ESP editor, bounded shared entity/block scanning, first-match priority, Glow/Box/Tracer/Label rendering, per-rule colors and debounced sounds, island gates, `/xclipsen esp`, and `/xclipsen dev esp status`. `./gradlew copyPrismMods` deployed `xclipsen-mod-1.0.1.jar` to `26.1.2 Normal für clippy`; GUI operation, every target type, label association, F5 tracers, sounds, profile separation, island transitions, and performance remain manual in-game checks.

- 2026-08-01: `./gradlew jar` passed with JDK 25 after implementing shared/player config persistence, flat-config backup migration, profile-change reload/reset handling, and UUID-scoped Hideonleaf tracker files.
- 2026-08-01: `./gradlew jar` passed after centralizing Gradle plugin/loader versions, updating safe build documentation, making CI artifact selection deterministic, and reducing verbose production logging.
- 2026-08-01: Authentication cutover validation passed: backend `npm run check` and 28 tests, bot `npm run check` and 4 tests, and mod `./gradlew jar`. The mod now stores origin/UUID-scoped credentials separately and uses bearer authentication for identity APIs and minigame sessions.
- 2026-08-01: `./gradlew jar` passed after Phase 4 threading, lifecycle, packet dispatch, minigame resilience, image-preview network/resource hardening, and IRC HTTPS enforcement. In-game disconnect, world-replacement, linking, minigame shutdown, and image-preview checks remain manual.
- 2026-08-01: `./gradlew jar` passed after adding the extensible `IslandType` mode mapping and official Hypixel Mod API location subscription. Live island transitions and guest-island classification remain manual checks.
- 2026-08-01: `./gradlew jar` passed after consolidating commands under `/xclipsen`, retaining only `/xclipsen`, `/irc`, and `/i` roots, removing IRC fallback dispatch, validating command and minigame contract inputs, confirming tracker resets, gating developer actions, and adding feature diagnostics. In-game command suggestions, invite click actions, reset warnings, and diagnostic output remain manual checks.
- 2026-08-01: `./gradlew jar` passed with JDK 25 after adding shared UI/color APIs, centralized ClickGUI module descriptors, keyboard and disabled control states, responsive scrolled settings, shared color/sound pickers, Wormhole sound and Shard Tracker controls, and legacy-tolerant Experimentation cleanup. Small-window layout, keyboard navigation, picker previews, and persistence remain manual in-game checks.
- 2026-08-01: Initial in-game startup exposed recursive IRC URL normalization caused by a private helper shadowing the shared validator. The helper was renamed, `./gradlew jar` passed with JDK 25, and the corrected JAR was copied to the test instance; startup confirmation remains outstanding.
- 2026-08-01: Alpha-network testing exposed unsolicited minigame registration without a profile credential while production still serves the obsolete registration contract. The client now skips registration until the active profile has a mod credential and reports the link requirement only when multiplayer is requested; no unauthenticated legacy fallback was added.
- 2026-08-01: `./gradlew jar` passed with JDK 25 after converting movable HUD elements to plain text, clamping placements to current GUI bounds, making minigame parent navigation explicit, guarding local chest/sign screens from Minecraft container actions, and hardening updater downloads with canonical names, response/size/path checks, GitHub SHA-256 verification, full JAR metadata validation, cancellation checks, and install-before-cleanup replacement. HUD, minigame, resize/GUI-scale, updater rejection, updater installation, and Windows replacement behavior remain manual in-game checks.
- 2026-08-01: `./gradlew jar` passed with Temurin JDK 25 after implementing the mod-side revisioned/idempotent Hideonleaf contract with UUID-scoped atomic canonical/queue persistence, stable request IDs, one-at-a-time mutation replay and conflict rebasing, client-thread generation/profile guards, projected local totals, and conservative legacy aggregate migration. Lost-response replay, network restart recovery, 409 rebasing, reset ordering, live duration/price tracking, and two-profile behavior remain manual end-to-end checks.
- 2026-08-01: Final automated contract validation passed: mod `./gradlew jar` with Temurin JDK 25, backend `npm run check` plus 46 tests, bot `npm run check` plus 4 tests, and a live bounded pricing-service fetch for `ASPECT_OF_THE_END` and `OCELOT;4+100`. Hideonleaf now uses server revisions, durable bounded replay protection, canonical item limits, UUID-scoped pending mutations, AFK-safe duration checkpoints, conservative legacy migration, and startup refusal rather than overwriting malformed backend state. Auction pricing now uses the mod backend instead of direct client third-party calls, with bounded bodies, strict source/client validation, independent caches/backoff, one-hour stale limits, backend-origin isolation, safe arithmetic, and level-aware pet keys. Live conflict/replay/profile behavior, in-game underbid behavior, and updater installation/rejection paths remain manual checks.
- Manual two-profile launcher testing remains outstanding; a successful JAR build is not an in-game test.
- 2026-08-02: `./gradlew jar` passed with Temurin JDK 25 after adding the player-scoped Item Update Fix for all Hypixel SkyBlock islands. The two client-only mixins preserve bow rendering and drill breaking only for the same UUID-bound item while ignoring damage, lore, and custom-data updates; they add no packet hooks or sends. Bow use, drill mining, inventory updates, and island gating remain manual in-game checks.
- 2026-08-02: Restored Inventory Preview's visual slot grid, hotbar, item decorations, and optional armor column after an accidental plain-text conversion. `./gradlew jar` passed with Temurin JDK 25; scaled HUD placement and in-game item rendering remain manual checks.
- 2026-08-02: `/xclipsen hud` exposed a deployment race rather than a HUD implementation failure: overwriting the active mod JAR in place caused Fabric's lazy class loading to hit `ZipFile invalid LOC header`. Prism deployment now stages and validates a complete Fabric JAR before atomically replacing the destination, and the HUD opener reports future linkage failures instead of terminating the render thread. `./gradlew jar` passed, and the atomically installed Clippy Normal JAR passed ZIP and SHA-256 verification; opening the HUD after a full client restart remains a manual check.
- 2026-08-02: Updated every registered plain-text HUD element to use Minecraft-style text shadows, including colored tracker segments and editor sample text. `./gradlew jar` passed, and the Clippy Normal JAR passed ZIP and SHA-256 verification after atomic installation; in-game visual checks remain pending.
- 2026-08-02: `./gradlew jar` passed with Temurin JDK 25 after adapting Skyblocker's Pickobulus block prediction into a player-scoped Xclipsen MISC module. The helper is client-only, sends no packets, gates to the five selected Mining Islands, checks held-item lore and tab-list cooldown state, mirrors island-specific exposed-block simulation, resets on world changes, and exposes `/xclipsen dev pickobulus status`. Live target alignment, Glacite sub-area classification, cooldown transitions, and outline rendering remain manual checks.
- 2026-08-02: Live Dwarven Mines testing showed `currentIsland=NONE` after the location event was reset during a world transition while the tab-list area remained available. Pickobulus now resolves Mining Islands from Mod API island, mode, then sanitized area text. `./gradlew jar` passed; live fallback resolution and prediction rendering remain manual checks.
- 2026-08-02: Pickobulus was moved from a separate MISC module row into the Pickaxe Cooldown settings and now requires the parent module. It consumes `PickaxeAbilityCooldownFeature.currentStatus()` as its single ready-state source and only marks blocks currently adjacent to air; simulated later-exposed interior blocks were removed. `./gradlew jar` passed; live ready-state transitions, settings interaction, and surface-only rendering remain manual checks.
- 2026-08-02: Pickobulus outlines now use Minecraft's depth-tested world line layer instead of the X-ray line layer so occluded back edges and lines behind blocks are hidden. `./gradlew jar` passed; visual depth behavior remains a manual in-game check.
- 2026-08-02: The existing Pickaxe Cooldown HUD now shows a shadowed `Predicted: <count>` line for Pickobulus when its helper option is enabled, using the same surface-block prediction set. `./gradlew jar` passed; live count updates and HUD sizing remain manual checks.
- 2026-08-02: Configurable alert sounds now use an unattenuated relative `MASTER` sound instead of a linearly attenuated sound positioned at world origin. `./gradlew jar` passed with Temurin JDK 25, and the JAR was atomically installed and checksum-verified in both Clippy instances; Pickaxe Ready playback and shared sound previews remain manual in-game checks.
- 2026-08-02: Release `v1.0.0` metadata was synchronized across Gradle, README, and changelog. `./gradlew jar` passed with Temurin JDK 25; `xclipsen-mod-1.0.0.jar` passed ZIP validation and embeds mod version `1.0.0` for Minecraft `26.1.2`. Manual in-game checks listed above remain outstanding.
- 2026-08-02: `./gradlew jar` passed with Temurin JDK 25 after adding the player-scoped Duplico ESP for Safari. Live diagnostics then identified the disguised mob as an item display stacked with an interaction entity and silverfish rather than a block display; detection now supports that exact stack plus named displays and uses the interaction hitbox for lime X-ray boxes and tracers. It sends no packets and exposes `/xclipsen dev duplico status`; transformation cleanup, Safari gating, and rendering remain manual checks.
- 2026-08-02: `./gradlew jar` passed with Temurin JDK 25 after adding the independently toggleable Hideyho ESP and a player-scoped global Safari ESP mode shared with Duplico. Hideyho matches remote players by their own or nearby armor-stand name, both features support either the shared box/tracer renderer or the existing through-wall glow pipeline, and neither sends packets. The JAR was automatically deployed to `26.1.2 Normal für clippy`; live detection, independent toggles, and both render modes remain manual checks.
- 2026-08-02: Prepared release `v1.0.1` with a dedicated SAFARI ClickGUI category containing Floor Drop ESP, Duplico ESP, and Hideyho ESP. `./gradlew jar` passed with Temurin JDK 25, and `xclipsen-mod-1.0.1.jar` was automatically deployed to `26.1.2 Normal für clippy`; GitHub publication is tracked by the active release task.
- 2026-08-08: Inventory Preview now extracts current inventory and armor state every HUD frame without retaining old stacks or copying all displayed stacks. A rendering-performance pass moved Floor Drop, Pest, Duplico, and Hideyho detection out of frame callbacks; made Safari glow membership constant-time; interpolated moving ESP boxes, tracers, and Blaze labels; derived tracer starts from the active camera; spread Purple Terracotta scanning across a bounded eight-chunk tick budget with frustum culling; reduced the global color picker from a two-dimensional grid of fills to gradient strips; and restored the disconnected IRC image-preview render hook. `AGENTS.md` now requires bounded, lifecycle-aware, allocation-conscious rendering. `./gradlew jar` passed with Temurin JDK 25, and the checksum-identical `xclipsen-mod-1.0.1.jar` was atomically deployed to `26.1.2 Normal für clippy`; FPS, frametime, F5 camera behavior, moving target alignment, image preview, color picker, and live inventory refresh remain manual in-game checks.
