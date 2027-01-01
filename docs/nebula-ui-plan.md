# Nebula UI Rework

**Superseded in part (la, 2027-01-01):** the three columns, module cards, settings tabs and the Purple Sky backdrop below are
gone. The menu now has tabs on top, one searchable module list with filter chips, and the settings open below the
module's row in up to three columns (`developer-guide.md`, chapters 0d and 6). The rest still holds.

The plan for replacing the ClickGUI and restyling every mod screen. The decisions below were agreed with la on 2026-12-08. Keep the status markers current while implementing.

Status markers: `[ ]` pending, `[-]` in progress, `[x]` completed, `[!]` blocked.

## Decisions

- **Scope:** everything in one PR (`feat/nebula-ui`). This covers the ClickGUI, the settings, the colour and sound pickers, the Waypoints, Custom ESP, Profiles and Dailies screens, the HUD editor, and the minigame screens in full, including boards and lobby.
- **Layout "Nebula":** one central window with three parts.
  - Left: a sidebar of categories with module counts, and the HUD editor entry at its bottom.
  - Middle: the search field and module cards in 2 columns, each card with a name, a 2-line description and a switch.
  - Right: a fixed detail column with the selected module's settings. There are no settings popups.
- **Clicks:**
  - Clicking a card selects it and shows its settings on the right.
  - Clicking the switch, or right-clicking the card, toggles the module.
  - For a module without settings, a click anywhere on its card toggles it. Such a module never gets a detail panel, empty or informational.
- **Small windows:** below a minimum width the cards use 1 column, the detail column opens as a layer over the cards with a back arrow, and the sidebar collapses to icons with tooltips.
- **Look "Purple Sky":**
  - The vanilla menu blur stays and follows the vanilla blurriness option.
  - Over it go a translucent dark-violet nebula (radial glows) and a few 1px stars. The star positions are computed once per resize.
  - Glass-like window, rounded corners through a shared rounded-rect renderer (based on `minigame/ui/BoardPainter.roundedRect`), no drop shadows.
- **Accent:** configurable in the new `Interface` module, default `#8B5CF6`. Switch, slider and selection gradients and the glows derive from it. The background hue stays Purple Sky.
- **Sub-tabs:** each module declares setting groups. A module with about 8 or more settings shows its groups as tabs; a smaller one shows them as captions.
- **Animation:** subtle, 120–220 ms, only through `XclipsenMotion`. It covers window open, category change, switch knob, hover, the detail-layer slide and the search-jump highlight. The `Interface` module has a switch that turns animations off.
- **Persistence:** the last selected category and module are shared settings in `config.json`, and the screen reopens there.
- **Sub-screens:** they stay separate screens, but use the same Nebula window chrome with a breadcrumb (`Category › Module`, e.g. `Visuals › Waypoints`) and a back arrow. Escape first closes an open popup; otherwise Back, Done and Escape return to the Nebula ClickGUI with the owning module selected, also when a command opened the screen without a parent (la, 2026-12-08).
- **Search:** it runs across all categories and matches module names, descriptions and individual setting labels.
  - Setting matches are listed under the module card, e.g. `Alert › Sound`.
  - Clicking a match selects the module, switches to the right tab, scrolls to the setting and flashes it briefly.
  - The search index is built once and filtered only when the query changes.
- **Icons:** custom 9×9 single-colour pixel masks, tinted per state. No emojis or unicode glyphs. The masks are listed below.
- **Categories:** two groups. The old `MODULES` and `MISC` categories are removed, and `FORAGING` is renamed `Galatea`. The Wormhole Finder was removed separately in PR #38.

| Group | Category | Modules |
|---|---|---|
| Islands | Mining | Pickaxe Cooldown, Commissions, Mining Spread, Corpse ESP, Mineshaft AutoWarp |
| Islands | Garden | Pest Timer, Visitor Helper, Mousemat, Auto Set Spawn |
| Islands | Galatea | Hideonleaf Helper, Hideonleaf Macro, Foraging Cleanup (Purple Terracotta removed 2026-12-08, PR #42) |
| Islands | Safari | Floor Drop ESP, Duplico ESP, Hideyho ESP |
| Islands | Dungeon | M5, Dungeon AutoKick, Door, Red Vignette |
| General | SkyBlock | Slayer, Fire Freeze, Dailies, Experimentation, Auction House, Chimera Drop, Deployble, Item Update Fix |
| General | Visuals | Custom ESP, Waypoints, Crosshair, Inventory Preview, Mob Model, Time Changer |
| General | Controls | Profiles, Auto Sprint |
| General | Social | IRC Bridge, Chat, Minigames, Silent Disconnect |
| General | System | Interface (new), Status, GUI Scanner, Shizo Pack Compatibility (Setup removed 2026-12-08: nothing left to change) |

## Architecture

- **Declarative settings model:** each module describes its settings as data.
  - Kinds: `Toggle`, `Slider` (range, step, formatter), `Color`, `Sound` (id, volume, pitch), `Dropdown`, `Text`, `Number` (a text field with a parsed, range-checked whole number), `Keybind`, `Button` (action, optionally two-step with a confirm label), `ActionValue` (a live value with a click action), `CellGrid` (a grid of toggle cells) and `Group`/tab.
  - Each setting has getters and setters on the working-copy `BridgeConfig` and an optional `visibleWhen`/`enabledWhen` condition.
  - The settings live next to the module definitions, not in the screen.
- **Layout:**
  - One layout pass turns the model into positioned rows, cached until the screen size, selection, tab, scroll, search query or a visibility-relevant value changes.
  - Drawing, hit-testing, keyboard focus and scrolling all read that cached layout.
  - This removes the per-module `draw*Settings`, `*Bounds`, `settingsContentHeight` constants and the large `handleSettingsClick`.
- **Shared widgets:** they extend `XclipsenWidgets.kt` and `XclipsenPickerWidgets.kt` instead of copying them.
  - The colour picker stays the one shared global picker, and the sound picker stays the one shared global picker with `SoundCatalog` search and preview.
  - Every interactive control has normal, hover, active, disabled and keyboard-focus states.
- **Tokens:** `XclipsenUiTokens` gets the Nebula palette (surfaces, borders, text, accent-derived values, radii, glow colours). No raw ARGB neutrals in screens.
- **Per-frame budget:**
  - The render path never allocates lists or `Component`s and never formats strings.
  - Slider labels, trimmed texts and tooltips are cached per layout or value change.
  - The sound list is filtered only when its query changes.
- **Sub-screen base (`XclipsenNebulaSubScreen`):** every mod screen except HUD rendering builds on it instead of drawing its own chrome; the HUD editor uses its full-canvas mode.
  - Constructor: `(parent, mod, ConfigSection, title, listSearchHint = null, hasList = true, fullCanvas = false)`. The section gives the breadcrumb and the Back target. `fullCanvas` drops the window and the list: the `DetailCanvas` covers the screen, header and footer float as panels centred at the top and bottom.
  - The subclass supplies `footerActions()` (`FooterAction(label, icon, style = PRIMARY|SECONDARY|DESTRUCTIVE, confirmLabel, confirmPrompt, enabled) { … }`; a `confirmLabel` makes it two-step), optional `listTools()` (`ListTool(icon, tooltip, enabled) { … }`), `listCaption()`, `save(closing)`, `onListSelect`/`onListActivate`, `onFormValueChanged` and `handleKey`.
  - The list pane is `list` (`XclipsenNebulaList`: `Item(key)` with title, subtitle, `subtitleError`, marker and tooltip; optional search). The detail pane is `panel` (`XclipsenSettingsPanel`, the same one the ClickGUI uses): `panel.setForm(settingsForm { group("General") { text(…); toggle(…); note(…) } })`. Forms use the declarative kinds plus `note` (a one-line hint, red on error) and `caption`; the setters edit the subclass's own objects, not `BridgeConfig`.
  - Status line, idle status, subtitle, scroll, Tab/Shift-Tab focus (back, tools, search, list, form rows, footer), hover/active/disabled states, the compact layout (below 420 px the list fills the window and the detail slides in as a layer with its own back row) and the `uiAnimationsEnabled` motion come from the base.
- **Lifecycle:** the screen keeps working-copy semantics (save on close, as today). Config fields for the `Interface` module and for the last category and module follow the `BridgeConfig` checklist in `AGENTS.md`.

## Icon Masks (9×9, `X` = pixel)

```
Mining      Garden      Galatea     Safari      Dungeon     SkyBlock
..XXXXX..   .XX...XX.   ......XXX   ..XX.XX..   ..XXXXX..   ....X....
.XX.X.XX.   XXXX.XXXX   ....XXXXX   ..XX.XX..   .XXXXXXX.   ...XXX...
X...X...X   .XXX.XXX.   ...XXXX.X   XX.....XX   XXXXXXXXX   ..XXXXX..
....X....   ...XXX...   ..XXX.XXX   XX.XXX.XX   XX..X..XX   ....X....
....X....   ....X....   .XXX.XXX.   ..XXXXX..   XX..X..XX   XXXXXXXXX
....X....   ....X....   .XX.XXX..   .XXXXXXX.   XXXX.XXXX   .XXXXXXX.
....X....   XXXXXXXXX   .X.XXX...   .XXXXXXX.   .XXXXXXX.   ..XXXXX..
....X....   .XXXXXXX.   .XXX.....   ..XX.XX..   ..X.X.X..   ...XXX...
....X....   ..XXXXX..   X........   .........   ..XXXXX..   ....X....

Visuals     Controls    Social      System      HUD Editor
.........   .........   .........   ....X....   ....X....
...XXX...   XXXXXXXXX   XXXXXXXXX   .X.XXX.X.   ...XXX...
.XX...XX.   X.......X   X.......X   ..XXXXX..   ....X....
X..XXX..X   X.X.X.X.X   X.X.X.X.X   .XXX.XXX.   .X..X..X.
X..XXX..X   X.......X   X.......X   XXX...XXX   XXXXXXXXX
.XX...XX.   X.XXXXX.X   XXXXXXXXX   .XXX.XXX.   .X..X..X.
...XXX...   X.......X   ..XX.....   ..XXXXX..   ....X....
.........   XXXXXXXXX   ..X......   .X.XXX.X.   ...XXX...
.........   .........   .........   ....X....   ....X....
```

## Phases

- [x] 1. Foundation: Nebula tokens, rounded-rect and backdrop renderers, the icon atlas, the `Interface` module and its config fields, and the new category enum.
- [x] 2. Settings model: setting kinds, layout engine, search index, and all modules migrated from `draw*Settings`/`*Bounds`/`handleSettingsClick`.
  - Done: `settings/SettingsModel.kt` (kinds, `moduleSettings { group { … } }` DSL, `normalize` hook), `SettingsLayout.kt`, `SettingsSearchIndex.kt`, `ModuleSettingsRegistry.kt`, per-category files `SystemSettings`, `MiningSettings`, `GardenSettings`, `GalateaSettings`, `SafariSettings`, `DungeonSettings`, `VisualsSettings`.
  - Migrated: Interface, Pickaxe Cooldown, Hideonleaf Macro (tabs), Waypoints and Custom ESP ("Open editor" buttons), the modules without settings (Item Update Fix, GUI Scanner, Shizo Pack Compatibility, Silent Disconnect, Deployble), and every module of the island categories: Commissions (tabs), Mining Spread, Corpse ESP, Mineshaft AutoWarp, Pest Timer (tabs), Visitor Helper, Mousemat (tabs), Auto Set Spawn, Hideonleaf Helper (tabs), Purple Terracotta, Foraging Cleanup, Floor Drop ESP, Duplico ESP, Hideyho ESP, M5, Dungeon AutoKick (tabs), Door, Red Vignette.
  - Also migrated: Status, IRC Bridge, Chat, Minigames, Auto Sprint, Profiles, Slayer (tabs), Fire Freeze (tabs), Dailies (tabs), Experimentation (tabs), Auction House, Chimera Drop, Mob Model, Crosshair, Inventory Preview, Time Changer. Setup has nothing to change and no longer has a panel. Every module is declarative; the legacy placeholder and the classic screen's `initialSection` are gone.
  - PR #37 (merged into this branch with `main`): EXPERIMENTS has `autoExperimentsProfitTrackerEnabled` (default true), the "Profit Tracker HUD" toggle at the end of the "Solvers" group in `SkyBlockSettings` and the longer description in `ConfigSection`.
- [-] 3. Nebula ClickGUI: sidebar, cards, detail column, sub-tabs, search with jump, small-window layout, keyboard focus, and animations.
  - Done: `XclipsenNebulaScreen`, the default ClickGUI (`/xclipsen`; the classic screen and `/xclipsen dev nebula` are gone). Backdrop, sidebar with group captions, icons, counts and the HUD editor entry; search plus 2-column cards (1 column when narrow); detail column with breadcrumb, switch, tabs or captions, scissored scrolling and scrollbar; cross-category search with setting matches that jump, switch tab, scroll and flash the row; compact layout (icon sidebar with tooltips, 1 column, detail as a sliding layer with a back arrow); keyboard focus (Tab/Shift-Tab or Up/Down, Enter/Space, Left/Right for sliders and dropdowns); the shared `XclipsenSoundPickerPopup`, the colour and dropdown popups in the Nebula look (`XclipsenPopupFrame`), the shared `XclipsenNebulaControls` (switch, slider, swatch, focus ring); window, hover, switch and layer animations gated by `uiAnimationsEnabled`; `uiLastCategory`/`uiLastSection` are restored.
  - Missing: no category-change animation yet.
- [x] 4. Sub-screens: Waypoints (all screens), Custom ESP, Profiles, Dailies and the HUD editor in the Nebula chrome.
  - Done: the shared base (`XclipsenNebulaSubScreen`, `XclipsenNebulaList`, `XclipsenNebulaChrome`, `XclipsenSettingsPanel`), Profiles, Waypoints (one screen; the Edit, Group, Share and Options screens are gone), Custom ESP (one screen; the sheets are views), Dailies (one screen instead of the fake chest and its editors) and the HUD editor (full canvas). Screenshot targets: `SubScreenScreenshots`, `WaypointsScreenshots`, `EditorScreenshots`.
- [x] 5. Minigames: lobby, boards and pieces in Purple Sky colours.
  - Done: the hub, Invites, match and solo screens run on `XclipsenNebulaSubScreen` (`docs/minigames.md` §8); boards, pieces and player bars use named tokens in `BoardPainter` and per-game seat colours; the HUD line and the invite toast use the Nebula tokens. Screenshot targets: `MinigameScreenshots`.
- [-] 6. Cleanup and validation: remove dead code, run `./gradlew build`, and update README/CHANGELOG. In-game checks at GUI scales 1–4 and in small windows are manual and done by la.
  - Done: the classic `XclipsenConfigScreen` and its widgets are deleted, `./gradlew build` passes, README, CHANGELOG and the developer guide are updated.
  - Open: la's in-game checks.

## Validation Notes

- 2026-12-08, Phase 1: built the Nebula foundation.
  - `XclipsenUiTokens`: `NEBULA_*` surfaces, borders, text, glow and star colours, `RADIUS_WINDOW`/`CARD`/`CONTROL`/`PILL`, and the accent helpers `accentGradientEnd`, `accentTranslucent`, `accentHover` plus the cached `accentPalette(hex)` (`XclipsenAccentPalette`). The classic tokens are unchanged.
  - `XclipsenShapes` (shared, moved from `BoardPainter`, which now delegates): `roundedRect`, `roundedRectGradient` (horizontal, per-vertex colours), `roundedFrame`, `disc`, `ring`, `line` and `radialGlow`. Rounded corners are capped at half the pixel size, so translucent shapes never paint a row twice. `BoardShapeSpans` became `XclipsenShapeSpans` with its test, plus a frame test.
  - `XclipsenNebulaBackdrop.draw` over the vanilla blur: violet wash, three fan glows, 40 one-pixel stars cached per size and GUI scale. Not used by a screen yet (Phase 3).
  - `XclipsenIcons.draw` blits tinted masks from `assets/xclipsen/textures/gui/nebula_icons.png` (99x9, generated from the masks above).
  - `ConfigCategory`/`ConfigCategoryGroup` with labels, groups and icons; every module reassigned per the table. The classic ClickGUI shows the ten categories as panels.
  - `Interface` module (System, no switch) with `uiAccentColor` (`#8B5CF6`, shared colour picker) and `uiAnimationsEnabled`; `uiLastCategory`/`uiLastSection` are stored and normalised but not yet used. All four are shared settings.
  - `./gradlew test` and `./gradlew jar` pass. In-game checks (icons, glows, stars, gradients, the Interface popup) are pending.
- 2026-12-08, Phases 2 and 3 (first batch): declarative settings model, layout engine, search index and the Nebula screen.
  - Tabs rule: groups become tabs when a module has 8 or more declared settings (a sound with its volume and pitch counts as one) and more than one group.
  - The layout is rebuilt only when the module, tab, width or the visibility mask of `visibleWhen` settings changes; slider labels and sound names are cached on their rows per value, card names and 2-line descriptions per card layout.
  - Saving matches the classic screen: module switches save at once, everything else on close, after `adoptLiveRuntimeState` and each migrated module's `normalize`. Sub-screens (legacy settings, Waypoints, Custom ESP, HUD editor) save first and the screen reloads the config when it is shown again (`XclipsenConfigRefreshable`).
  - Deviation: the Pickaxe Cooldown "Alert" group is a caption instead of the old collapsible disclosure.
  - `./gradlew build` passes, including the new `SettingsLayoutTest` and `SettingsSearchIndexTest`. In-game checks (GUI scales 1–4, small windows, keyboard focus, pickers, animations) are pending and manual.
- 2026-12-08, Phase 2 (island categories): Mining, Garden, Galatea, Safari and Dungeon are fully declarative; their classic-screen code stays until phase 6.
  - New kinds: `NumberSetting` (a `TextSetting` with parser, range and the classic error messages; invalid edits turn red and keep the last valid value), `ActionValueSetting` (Auto Set Spawn heights), `CellGridSetting` (the plot picker, cells shrink to fit, keyboard cursor with Left/Right and Enter), and two-step `ButtonSetting`s (`confirmLabel`/`confirmPrompt`, Hideonleaf "Reset Total"). `XclipsenNebulaControls.drawCell` renders grid cells; `parseDurationSeconds` moved into the model and the classic screen uses it.
  - Tabs: Commissions (General, Highlight, Advisor), Pest Timer (Timer, Alerts), Mousemat (Lock, Keybinds, Keys), Hideonleaf Helper (Glow, Tracer, Alert, Tracker), Dungeon AutoKick (Kick, Limits, Party Finder). Captions: Mining Spread, Visitor Helper, Auto Set Spawn.
  - The global Safari ESP mode is one field shown in both Duplico ESP and Hideyho ESP ("Shared by Duplico ESP and Hideyho ESP.").
  - Deviations: invalid text and number edits no longer block the whole save, they are just not stored; Commissions "Advisor Goal" and Door "Mode" are dropdowns instead of click-to-cycle rows; Dungeon AutoKick "Clear Cache" is a button; the floor list uses the shared dropdown popup.
  - `./gradlew build` passes with the new `SettingsModelTest` and extended `SettingsLayoutTest`. In-game checks of these modules are pending and manual.
- 2026-12-08, Phase 2 (remaining modules): SkyBlock, Visuals, Controls, Social and System are fully declarative (`SkyBlockSettings`, `VisualsSettings`, `ControlsSettings`, `SocialSettings`, `SystemSettings`); no module shows "Open legacy settings" any more, and a test checks that every module with settings declares them.
  - Tabs: Slayer (Blaze, RNG Meter, Announcer; the old collapsible Blaze/Misc groups), Fire Freeze (Display, Circle, Alert), Dailies (Tasks, Reminders, HUD), Experimentation (Solvers, Macro, Timing). All others are single groups in the old order.
  - New kinds and model extensions: `SearchListSetting` (a searchable list for the Mob Model mob and variant; options may depend on the working copy, filtered only when the query changes, an empty list shows its message as status), drawn by the shared `XclipsenSearchListPopup`, which the sound picker (`XclipsenSoundPickerPopup`) now extends; `TextSetting.masked` (the IRC Auth Token shows `*`); `DropdownSetting.onChange` (Update Channel reports the change); `SettingsActionContext.save()` (Check Now). The crosshair grid uses `CellGridSetting` with a cached decode.
  - Status info rows: dropped from the panel, as AGENTS.md allows only changeable options. Their content stays available through the existing diagnostics `/xclipsen dev loader status`, `/xclipsen dev updater status` and `/xclipsen dev status` (backend URL); no new commands. Setup (its only row was the fixed Mod API URL) is now a module without settings (`hasSettings = false`).
  - Deviations: Slayer Magic Find is a slider (0–900, step 25) instead of a click-to-cycle row; Time Changer and Update Channel are dropdowns; the IRC token is masked (the classic field showed it in plain text; the cursor may sit slightly off because `*` is narrower than most characters); an unknown stored mob falls back to the zombie and an unfitting variant to the default instead of blocking the save; the Dailies hint reads "Enable the Dailies module first." without "(left-click it)". `LoaderBridge.channel()` caches the channel read from `loader.json`. `adoptLiveRuntimeState` now also keeps Visitor Logbook progress, minigame progress, the Silent Disconnect state and the HUD layout from the live config, as the classic save did.
  - `./gradlew build` passes. In-game checks of these modules (search lists, masked token, Update Channel, Check Now, Dailies/Profiles sub-screens) are pending and manual.
- 2026-12-08, Phase 3 (headless screenshots): `NebulaScreenshots` (gametest) shoots every category, a second tab (Hideonleaf Macro "Safety", Dungeon AutoKick "Limits"), the search for "sound" and the jump to a match, the colour and sound pickers, a hovered card, a keyboard-focused row, and the compact layout with an icon tooltip and the detail layer (`nebula-compact` needs a compact window, e.g. GUI scale 3 at 1280x720).
  - Fixes from the shots: text fields showed their value scrolled (first characters cut off) until focused; tabs that did not fit at full padding were trimmed to equal widths ("Behavio...") instead of narrowing the padding first; popups were slightly translucent, so rows below showed through the sound list (`NEBULA_POPUP` is opaque now); the colour popup was narrower than its row, so the next row's switch peeked out (popups are now at least as wide as their row); in the compact detail layer every row label was empty, because labels were trimmed and cached while the layer was still sliding in (the layer now slides through the pose, laid out at its final position).
- 2026-12-08: the Nebula screen is now the default ClickGUI (`openConfigScreen`). la decided to remove the Setup module (no switch, no settings left); the mod API URL stays visible through `/xclipsen dev status`. Card clicks stay as they are: select on click, toggle with the switch or right-click.
- 2026-12-08, Phase 4 (base and Profiles): the sub-screen foundation and the restyled Profiles screen.
  - Extracted from `XclipsenNebulaScreen` so the ClickGUI and every sub-screen share it: `XclipsenNebulaChrome` (window bounds and open slide, title block with breadcrumb and back arrow, search box, nav rows, scrollbar, footer buttons), `XclipsenNebulaTabs` (pill tabs), `XclipsenSettingsPanel` (the whole detail column: layout cache, rows, popups, key capture, focus, scroll and jump flash) and `XclipsenMotionSlot` (one running animation per target). The ClickGUI looks the same; its compact back arrow is now the `BACK` icon.
  - Model: `SettingsForm`/`settingsForm { }` is the public base of `ModuleSettings`; new `NoteSetting` and `CaptionSetting`; `KeybindSetting` gained `acceptsMouse`, `rejectMessage` and `onAssigned`; the visibility mask is tab-aware. Right-click on a keybind row unbinds it everywhere. New icons: `BACK`, `PLUS`, `TRASH`, `CHEVRON_UP`, `CHEVRON_DOWN`; new tokens `NEBULA_DANGER`/`NEBULA_DANGER_SURFACE`.
  - Labels: the sidebar group and category names are English now (Islands, General, Controls).
  - Profiles: list with ACTIVE marker and key counts, move up/down tools; tabs General, Commands, Loadouts, Actions, Islands; footer Delete (two-step), Duplicate, New, Done; Ctrl+S saves. CRUD, keybinds, loadouts, island auto-swap, normalisation, the skipped-profile report and the parent refresh are unchanged; nothing is sent to the server. Deviations: Copy is called Duplicate; "Remove keybind N" is a full-width row button; Enter on the list opens the detail (double-click or the Active switch activates a profile); a click elsewhere cancels a key capture and still acts.
  - Screenshots: `profiles` (list and General, Commands, key capture, Islands, armed Delete, list focus, Escape back to the ClickGUI on Profiles), `profiles-empty`, and `profiles-compact` (GUI scale 3). Fixes from the shots: the selected row's subtitle had too little contrast; the Commands hint was cut off.
  - `./gradlew build` passes. In-game checks (key capture, island auto-swap, small windows) are pending and manual.
- 2026-12-08, Phase 4 (Waypoints): the whole Waypoints family runs on the sub-screen base.
  - Structure: one `WaypointScreen` with list/detail. The list is the group tree of the shown island (group rows with chevron, all-waypoints checkbox and summary; waypoint rows with checkbox, route number, coordinates, EW/CHAIN marker and colour swatch; drag to reorder). The detail pane has three views: the selection's form (group tabs Group/Route, waypoint tabs Waypoint/Position), the map canvas, and Import/Export. Footer: Delete (two-step), Discard (two-step, closes without saving), Share, Map, + Waypoint, Done; list tools: island menu, new group, move up/down. The former options screen became the module's ClickGUI settings (tabs General, Routes, Etherwarp; the turn speed is a preset dropdown plus the two sliders).
  - Base and model extensions (generic): tree rows, checkboxes, swatches, dimmed rows and drag-reorder in `XclipsenNebulaList`; `onListCheck/onListExpand/onListContextMenu/onListReorder`; `DetailCanvas`; the shared `XclipsenContextMenu` routed through the base (Nebula-only, with checked entries); `FooterAction.selected`; `detailTitle`, `onDetailClosed`, `hasKeyboardFocus`, `pressFooterAction`; Escape now closes the compact layer before the screen; the list caption is trimmed beside the tools. New: `XclipsenNebulaControls.drawCheckbox`, `drawButton(selected)`, icons `CHEVRON_RIGHT`, `CHECK`, `MAP`, `SHARE`, `PIN`.
  - The map keeps its behaviour (terrain, routes, stacks and fans, zoom/pan/drag, order picking) and is restyled with Nebula tokens: the selected route uses the accent, other routes the muted text colour; the warm "route is here" colour and the player blue stay as named map accents. Order picking has Finish/Cancel buttons on the map; hints moved to the status line. Removed: `WaypointScreenUi`, `WaypointForm`, the classic context-menu style.
  - Behaviour differences: edits apply live to the working copy (no per-dialog Apply/Cancel); Back/Done/Escape save and Discard drops; Delete (also from a menu) asks for confirmation; the editor's Module toggle moved to the ClickGUI switch (the subtitle says when the module is off); the map is a view instead of a side pane; Up/Down move the selected waypoint only without keyboard focus (Ctrl+Up/Down always). Fixed on the way: the map compared mouse buttons with GLFW numbers (0/1), so since the SDL input of 26.x a left click acted as a right click and right clicks did nothing; it now uses `InputConstants`.
  - Screenshots: `waypoints` (group form, Route tab, order pick, map, map menu, waypoint form and menu, Import, Export, armed Delete, Escape back), `waypoints-compact` (GUI scale 3) and `waypoints-options` (ClickGUI General and Etherwarp tabs).
- 2026-12-08, Phase 4 (Custom ESP, Dailies, HUD editor): the last mod screens run on the sub-screen base; Phase 4 is done.
  - Custom ESP (`CustomEspScreen`): the list is the category tree (category rows with chevron, checkbox and rule count; rule rows with checkbox, item icon, target summary, a red subtitle for invalid rules, free drag between categories). The rule form has tabs Rule, Target, Islands, When, Look, Sound; categories and "Uncategorized" have their own forms. The template picker and the nearby-skin picker are views of the detail pane. Footer: Delete (two-step), Duplicate, New (templates), Done; list tools move up/down; right-click menus for rules and categories; Ctrl+S saves. Rule CRUD, categories, filters, island and condition checks, the block-rule limit, colour and sound through the shared pickers and the save notes are unchanged.
  - Dailies (`DailiesScreen`): the overview was a client-side fake chest (`ChestLikeScreen`), now it is a normal sub-screen. List: groups with chevron, islands and a done count, tasks with item icon, done checkbox (partial for progress) and timer or progress subtitle, done tasks dimmed; a second mode "Choose" lists every task with an enable checkbox. A task's form has groups Status, Timer, Contest and Custom (as fit the task), a group row has bulk actions. Footer: Delete (custom tasks, two-step), New task, Choose, Done; list tools Filter and bulk enable. Progress, timers, reminders and task settings use the same `DailiesFeature` calls as before; nothing is sent to the server.
  - HUD editor (`XclipsenHudEditorScreen`, owner System › Interface): full canvas over the dimmed game, every enabled element drawn with sample data through `XclipsenHudElement.drawEditor`; click selects, drag moves, the wheel scales (0.5..4.0), right-click opens Reset position and size / Scale 100%. Footer: Reset all (two-step) and Done; Back, Done and Escape save and return to the ClickGUI on Interface. The "Open HUD Editor" button moved to the Interface module.
  - Base and model extensions (generic): `fullCanvas` with floating header/footer panels and `DetailCanvas.busy()`; free drag (`Item.freeDrag`, `onListMove(item, slot)`); `Item.itemIcon` and `Item.keywords`; tree-aware search, `onListSearchChanged`, Ctrl+F, Escape clears, Enter/Down to the list, Page Up/Down; `TextSetting.onSubmit` (Enter); a search-list row without a value now shows its placeholder. New: icon `FILTER` (atlas 198x9, 22 masks), tokens `NEBULA_CANVAS_DIM` and `NEBULA_HUD_ELEMENT`.
  - Behaviour differences: ESP's module switch is only in the ClickGUI (the subtitle says when it is off); template and skin buttons have no item or head icons, their descriptions are tooltips; the ID and sound autocomplete popups became the shared "Pick an ID" search list and the sound picker; Delete asks for confirmation; double-click collapses a group; rule icons are hidden outside a world. Dailies: a row click shows the form, the checkbox or a double-click marks done, right-click opens Mark done/open, Ready now, Enabled, Ready reminder and Delete. HUD editor: the wheel also scales the hovered element, Reset all is two-step (was the immediate "Reset HUD"), per-element menu, Ctrl+S saves.
  - Removed: `DailiesEditScreens.kt` (manage and task settings screens), `minigame/ChestLikeScreen.kt` and its `closeContainer` mixin inject, the unused `XclipsenToggleButton` and `XclipsenSlider`, the old ESP rows, sheets and suggestion popup, and the old HUD editor chrome. `XclipsenScreenChrome`, `XclipsenChipButton` and `XclipsenControlRenderer` stay for the classic config screen and the minigames.
  - Screenshots: `esp` (Target, Islands, colour picker, armed Delete, rule menu, category, templates, Escape back), `esp-compact`, `dailies` (task, Timer, Choose, Escape back), `dailies-compact`, `hud-editor` (selected, scaled, dragging, menu, back). Fixes from the shots: the full-canvas header covered top-left HUD elements (now centred); HUD hint and status were cut off; the empty "Add island" search row showed no placeholder; building rule icons outside a world crashed ("Components not bound yet").
  - `./gradlew build` passes (privat `1.5.0-dev.20261208.233216`). In-game checks (ESP rules on islands, dailies timers and reminders, HUD drag and scale at GUI scales 1-4) are pending and manual.
- 2026-12-08, Phase 5 (minigames): every minigame screen runs on the sub-screen base.
  - Hub: the game list (versus games, then solo games with a `Solo` marker) beside the selected game's form. A versus game has tabs Game (rules, difficulty, game options, record, Play or Resume) and Online (connection, invite by name, recent opponents as a search list, lobby code as a click-to-copy value, join by code, stats); a solo game shows its rules, Play and the best result. The footer has Invites (highlighted while one waits) and Continue (a running match). Back and Escape return to the ClickGUI on Social › Minigames.
  - Invites: one list of incoming and outgoing invites (name, game, direction marker, time left in the subtitle) with Decline, Withdraw and Accept in the footer. Match: the board in the detail canvas with the player bars, Hub and Resign in the footer, Leave and Rematch once the match is over. Solo games: the board with stats, the variant choices, Hub and New game in the footer.
  - Escape: Back, Escape and Hub leave the match screen and keep the match running (Continue in the hub reopens it). Only Resign ends a match: it is two-step ("Confirm?", a second click within 3 s, not sooner than 400 ms), and Escape disarms it first. Play in the hub asks the same way while another computer game runs, because starting it resigns that game.
  - Colours: `BoardPainter` names the board well, cells, grid lines, veil and panels after the Nebula tokens; hover, selection and move markers follow the accent. Seats keep distinct, named colours per game (e.g. Tic-Tac-Toe coral X and sky-blue O, Connect Four red and gold discs, Reversi teal felt, Battleship sky-blue and amber fleets); Snake keeps its greens. The player bar marks the acting seat with the accent surface and an underline in its seat colour.
  - Base extensions: `FooterAction` gained `visible`, `confirmGuardMillis` and `confirmTimeoutMillis`; settings buttons take the same guard and timeout. Removed: `HubDetailsPane`, `HubGameList`, `ScrollArea` and their layout tests.
  - Behaviour differences: hub Back goes to the ClickGUI; recent opponents are a searchable list; invite rows show the countdown as text instead of a bar; Left/Right no longer move focus between footer buttons; the solo variants moved to the footer.
  - Screenshots: `hub` (dropdown, hard difficulty, game options, solo, Online tab, lobby, Continue banner, Invites), `hub-compact` (GUI scale 3), `match-<game>` for each versus game, `solo-minesweeper`, `solo-2048`, `solo-snake`, `invites-sample`. Fixes from the shots: invite rows were cut off ("Steve challeng..."); the solo form repeated a "GAME" caption; the game-over veil had square corners on the rounded board.
- 2026-12-08, Phase 6 (cleanup): the classic ClickGUI is gone.
  - Deleted: `XclipsenConfigScreen.kt`, `XclipsenScreenChrome`, `XclipsenChipButton`, `XclipsenControlRenderer`, `XclipsenPopupStyle` and the classic tokens nothing used any more; `/xclipsen dev nebula`. `XclipsenWidgets.kt` now holds only `XclipsenNebulaControls`. This supersedes the Phase 4 note that these widgets stay for the classic screen and the minigames.
  - Moved: `ConfigSection` to `ConfigSection.kt`, `XclipsenConfigRefreshable` to its own file, `adoptLiveRuntimeState` to `ConfigRuntimeState.kt`; `parseDurationSeconds` already lived in the settings model. Text fitting is `XclipsenNebulaChrome.trim`; the popup frame, rows and scrollbar are `XclipsenPopupFrame`, so the dropdown rows have the Nebula look now.
  - The Profiles guard against a working copy that would undo a profile swap now checks the Nebula ClickGUI. `CoreScreenshots` (`config`, `config-status`) and `HideonleafScreenshots` (`config-hideonleaf`) shoot the Nebula screen.
  - Screenshots: the regression run of `config`, `config-status`, `config-hideonleaf`, every `nebula-*` target, Profiles, Waypoints, ESP, Dailies and the HUD editor (compact targets at GUI scale 3) shows no change beyond the dropdown rows. Fixes from the shots: the dropdown sat 4 px below its row, so the next row's text peeked through the gap (now 2 px, like the other popups), and its row highlight touched the frame.
  - `./gradlew build` passes. The privat upload of `1.5.0-dev.20261209.003638` was rejected (HTTP 400): the backend's version pattern forbids the leading zero in a dev time before 10:00 UTC, so such builds never reach privat.
