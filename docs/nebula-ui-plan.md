# Nebula UI Rework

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
- **Sub-screens:** they stay separate screens, but use the same Nebula window chrome with a breadcrumb (`Visuals › Waypoints`) and a back arrow. Back, Close and Escape return to the explicit parent.
- **Search:** it runs across all categories and matches module names, descriptions and individual setting labels.
  - Setting matches are listed under the module card, e.g. `Alert › Sound`.
  - Clicking a match selects the module, switches to the right tab, scrolls to the setting and flashes it briefly.
  - The search index is built once and filtered only when the query changes.
- **Icons:** custom 9×9 single-colour pixel masks, tinted per state. No emojis or unicode glyphs. The masks are listed below.
- **Categories:** two groups. The old `MODULES` and `MISC` categories are removed, and `FORAGING` is renamed `Galatea`. The Wormhole Finder was removed separately in PR #38.

| Group | Category | Modules |
|---|---|---|
| Inseln | Mining | Pickaxe Cooldown, Commissions, Mining Spread, Corpse ESP, Mineshaft AutoWarp |
| Inseln | Garden | Pest Timer, Visitor Helper, Mousemat, Auto Set Spawn |
| Inseln | Galatea | Hideonleaf Helper, Hideonleaf Macro, Purple Terracotta, Foraging Cleanup |
| Inseln | Safari | Floor Drop ESP, Duplico ESP, Hideyho ESP |
| Inseln | Dungeon | M5, Dungeon AutoKick, Door, Red Vignette |
| Allgemein | SkyBlock | Slayer, Fire Freeze, Dailies, Experimentation, Auction House, Chimera Drop, Deployble, Item Update Fix |
| Allgemein | Visuals | Custom ESP, Waypoints, Crosshair, Inventory Preview, Mob Model, Time Changer |
| Allgemein | Steuerung | Profiles, Auto Sprint |
| Allgemein | Social | IRC Bridge, Chat, Minigames, Silent Disconnect |
| Allgemein | System | Setup, Interface (new), Status, GUI Scanner, Shizo Pack Compatibility |

## Architecture

- **Declarative settings model:** each module describes its settings as data.
  - Kinds: `Toggle`, `Slider` (range, step, formatter), `Color`, `Sound` (id, volume, pitch), `Dropdown`, `Text`, `Keybind`, `Button` (action) and `Group`/tab.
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

Visuals     Steuerung   Social      System      HUD Editor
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
- [ ] 2. Settings model: setting kinds, layout engine, search index, and all modules migrated from `draw*Settings`/`*Bounds`/`handleSettingsClick`.
- [ ] 3. Nebula ClickGUI: sidebar, cards, detail column, sub-tabs, search with jump, small-window layout, keyboard focus, and animations.
- [ ] 4. Sub-screens: Waypoints (all screens), Custom ESP, Profiles, Dailies and the HUD editor in the Nebula chrome.
- [ ] 5. Minigames: lobby, boards and pieces in Purple Sky colours.
- [ ] 6. Cleanup and validation: remove dead code, run `./gradlew build`, and update README/CHANGELOG. In-game checks at GUI scales 1–4 and in small windows are manual and done by la.

## Validation Notes

- 2026-12-08, Phase 1: built the Nebula foundation.
  - `XclipsenUiTokens`: `NEBULA_*` surfaces, borders, text, glow and star colours, `RADIUS_WINDOW`/`CARD`/`CONTROL`/`PILL`, and the accent helpers `accentGradientEnd`, `accentTranslucent`, `accentHover` plus the cached `accentPalette(hex)` (`XclipsenAccentPalette`). The classic tokens are unchanged.
  - `XclipsenShapes` (shared, moved from `BoardPainter`, which now delegates): `roundedRect`, `roundedRectGradient` (horizontal, per-vertex colours), `roundedFrame`, `disc`, `ring`, `line` and `radialGlow`. Rounded corners are capped at half the pixel size, so translucent shapes never paint a row twice. `BoardShapeSpans` became `XclipsenShapeSpans` with its test, plus a frame test.
  - `XclipsenNebulaBackdrop.draw` over the vanilla blur: violet wash, three fan glows, 40 one-pixel stars cached per size and GUI scale. Not used by a screen yet (Phase 3).
  - `XclipsenIcons.draw` blits tinted masks from `assets/xclipsen/textures/gui/nebula_icons.png` (99x9, generated from the masks above).
  - `ConfigCategory`/`ConfigCategoryGroup` with labels, groups and icons; every module reassigned per the table. The classic ClickGUI shows the ten categories as panels.
  - `Interface` module (System, no switch) with `uiAccentColor` (`#8B5CF6`, shared colour picker) and `uiAnimationsEnabled`; `uiLastCategory`/`uiLastSection` are stored and normalised but not yet used. All four are shared settings.
  - `./gradlew test` and `./gradlew jar` pass. In-game checks (icons, glows, stars, gradients, the Interface popup) are pending.
