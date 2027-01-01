# The new menu: draft of 2027-01-01

Chosen direction, built from the "Eine Liste" idea of the six drafts. Pictures: `node neu-shot.mjs <ascii.png of the client jar> <folder> [<folder with item textures>]`.

## What is wrong today

- Three columns: the eye jumps between category, card and settings. At 1920x1080 much of the window is empty while texts are cut off.
- Module descriptions are cut after two lines on almost every card; large modules hide their settings behind up to five tabs.
- Values of selects and keys look like plain text; nothing says they can be clicked.
- Editors are separate screens behind a module, a settings panel and a button.
- Waypoints: map and form exclude each other; the selected point's actions sit in the footer, far away, and lose their labels in half a window;
  type, count and position share one cut-off grey line; most route actions exist only in the right-click menu.
- At half a screen the categories are icons without names.

## Decisions

1. One window for everything, tabs at the top: Modules, Waypoints, ESP, Dailies, Profiles, Effects (sounds and particles), Macros, Games, HUD.
   Commands and module rows open the same tabs. Escape goes one step back.
2. Modules are one list. Category chips filter it ("All", "On", "Here" = fits the current island). A row has a name, one short line and the
   switch. A click opens all settings below the row, in 1 to 3 columns with headings instead of tabs.
3. Typing searches at once; settings can be changed in the results. Editor entries are found, too.
4. Every value that can be changed has a visible field. A sound has its play button beside it.
5. Waypoints: the map is always there, the list beside it, the selected point or group below the map. Map actions are buttons on the map.
6. ESP, Dailies, Profiles and Effects share that list and detail pattern; no tabs inside the detail.
7. Changes apply at once. "Undo changes" appears in the header only when there are some and replaces Discard. Delete keeps its two steps.
8. Colours: a nearly neutral dark window, the accent only for what is on or selected. The accent stays configurable; pixel icons only.
9. Half a window: chips wrap, one settings column, the waypoint map on top of the list.

## ESP, decided anew (the owner: the old one is exhausting, above all typing the name twice)

- One field "Add: type a mob, player, block or item". Results: around you now (nearest first, the one you look at when opening on top),
  SkyBlock groups, mobs, blocks, items, skins nearby, and "every name with ...". One click or Enter creates the finished rule.
- The pick sets kind, filter, name and icon. `EspRule.name` may be blank: the shown name then comes from the target. An own name is optional,
  under "More". Names in old configs stay, except the default "New ... Rule" ones, which become blank.
- New rules apply to the current island. Edits apply at once, so the effect shows behind the menu.
- A rule is one page: colour, box or glow, fill, name, line, distance, sound, islands, with a preview and how many it matches now.
  Commissions, events and zone are under "Only when"; group, exact match, case and the limit under "More". Nothing is dropped.
- **Finder for things without a name** (the owner's example: the Rockmite mounds in the Critter Safari; no special feature for them).
  The "around you" results list everything nearby, nearest first, the distance counting live: mobs, NPCs, armour stands, item and block
  displays, interactions, also unnamed ones. Stand next to it and it is on top. The row under the mouse is highlighted in the world.
  The pick makes a "Looks like" rule from what identifies it: entity type plus worn head texture, held or worn item, or the shown item
  with its model data. Today a rule knows the worn head (`SKIN`) and a display's item ID (`DISPLAY`); held items, other armour and model
  data are missing. `EspSkins.nearbySkins` becomes that general scan. Parts of one thing (stacked stands or displays) are one result.
  According to the wiki a mound holds a Rockmite in 1 of 4 cases and shows it only after breaking: the rule marks mounds, it cannot know
  which one is full. What a mound is made of is unknown until someone stands next to one in the game.

## Macro window

- Larger, grouped into "works here" and "somewhere else". Each macro shows its last run, profile, loadout, settings and a start button.
  A switched-off module is turned on right there, instead of naming the module to enable.
- Opening any screen stops a running macro (`BotScreenPolicy`). It stays that way; the window offers Continue for the macro it interrupted.
- Run time is there for every macro; profit and items only where they are measured (`LootTracker`, the Hideonleaf tracker). No invented numbers.

## More in the backend (the owner's wish; two repos, backend PR first)

What is there: `/api/trackers/<kind>` keeps lifetime totals, but only for `experiments` and `hideonleaf-profit`; debug traces have a store of
their own. The profit of Mob Killing (`LootTracker`) is only on the PC.

1. **Macro runs**: one record per run when it ends: macro, island, start, active time, why it stopped, mod version, and kills, items and
   profit where they are measured. The Macros tab reads its last runs and a history from it. Sent with a request id from a bounded queue on disk, so
   nothing is lost offline or counted twice.
2. **Profit trackers**: the `LootTracker` lifetime totals go through the existing tracker route as new kinds.
3. **Settings backup**: yes, per player. Uploaded some time after the last change, the newest versions kept; restoring is a button with
   a preview, never automatic, so a second PC cannot overwrite the first. Never included: tokens, backend addresses, other credentials.
   Waypoints, ESP rules and profiles are part of it.
4. **Account progress** (`players/<uuid>.json`): Visitor logbook, NPCs, slayer meter, in the same backup.
5. Left out: chat, other players' names, positions all the time. Nobody needs them.

- One switch "Backend sync", off by default, because other people use the mod, too; what it sends is listed beside it.
  Everything belongs to the signed-in Minecraft UUID and can be deleted from the menu.
- The backend rewrites its one state file on every save: runs and backups get files per account, with limits on size, count and age.
  Check in the same PR that the server backup covers them.

## Found on the way

- HUD defaults overlap: Auto Fairy Souls and Mob Killing (4, 120), Dailies and M5 (20, 120), Fire Freeze (20, 112), Commissions (20, 140).
- Every macro repeats its start profile and loadout fields by hand (`normalizeMacroStartSetup`, `LauncherMacro.setup`): one shared model.
- The same line cleaner exists in `XclipsenIrcBridgeClient`, `HideonleafShardTracker` and `DeploybleFeature`, each compiling its regex per call.
- `XclipsenIrcBridgeClient` (2,500 lines) and `HideonleafBot` (7,400 lines) hold too much; split only along parts that have tests.
- A review of the whole mod for bugs, by area with subagents, runs next to the rebuild. Each fix is its own small PR.

## Order of the PRs

1. Shared pieces: tabs, chips, visible fields, setting columns. 2. Modules tab and search. 3. Waypoints. 4. ESP, Dailies, Profiles, Effects.
5. Macros, Games and HUD editor in the same frame. 6. Backend: macro runs, trackers, settings backup. 7. Remove what is left of the old screens, docs.
Each with screenshot targets at 1920x1080 and half a window.

## State and decisions of 2027-01-01, evening

**Decided since the draft**

- Style: glass instead of violet (see-through window, rounder, turquoise `#35C2D6`), merged with #222.
- ESP "Only when": first the kind (commission, event, zone), only then its choice opens. Extras per rule: title on
  screen, arrow at the screen edge, distance and health in the name, only the nearest.
- Space: no long switch lists. Chosen entries are small chips, a search adds more (`chipList`); also for the islands and
  loadouts in Profiles.
- Routes with actions (Move, Walk, Etherwarp, Mine, Place, Use item, Wait, Click) and their in-game editor are planned in
  a thread of their own.

**Gestures: a lot by dragging, so the menu never feels limiting.** All four groups, in this order, each its own PR:

1. *Selection and undo.* Ctrl-click, Shift-click or a frame selects several entries; they are dragged, coloured, switched
   off or deleted together. Ctrl+Z and Ctrl+Y everywhere. Changes are saved at once, so "Discard" goes and "Done" only
   closes; undo takes their place. Undo therefore comes before or together with saving at once.
2. *Dragging between lists.* Waypoints: into another group, from the list onto the map and back, pull a new point out of
   a route line, Alt+drag copies. ESP: something nearby into the list, rules between categories, the colour of one rule
   onto another. Profiles: islands, macros and loadouts as chips onto a profile. Modules: up into "Favorites". Holding
   something over a tab opens that tab.
3. *Wheel and wipe.* The wheel over a slider or number changes it (only while the pointer rests on the control, so that
   scrolling the page never changes a value), a double click resets it, holding and wiping over switches flips several.
4. *Window.* Its size by dragging the edge, the divider between list and map; HUD elements by their corner, several at once.

Dropped outside the window an entry jumps back; deleting stays Delete or the right-click menu. Everything also works by
click or key, nothing only by dragging. The dragging itself is one shared piece in the sub-screen base, not one per page.

**Done (20:25, all merged):** glass style, Waypoints (#223), ESP (#224), all four gesture groups (#226 to #230), Profiles
(#231), Macros (#232), Dailies and Effects (#233), HUD editor and Games colours (#234), Favorites and search over all tabs
(#236), Backend Sync (#237, backend #17), Mob Killing lifetime in the backend (#239), bug fixes (#240, #241), unused code
(#242), slayer odds from the new wiki (backend #18), a third round of
bug fixes (#243). Nothing of it is tested in the game yet.

**Left out on purpose:** holding something over a tab to open it (no page takes things from another one), "Warp there" on
the Macros page (screens send no commands; only the owner can change that rule).

**Open**

1. What the owner finds in the game.
2. Found by the bug review, traced in the code, **not fixed yet** (one or two small PRs):
   - `MobModelFeature.renderReplacement`: the mob model "Mannequin" renders through the same mixin with the player's id
     and recurses until a `StackOverflowError`, every frame, for everyone who sees that player. Needs a re-entrancy guard.
   - `MobModelFeature.onTick`: after a failed upload `uploadDirty`/`lastUploadAt` stay, so it posts again every tick while
     the backend is down. Count the attempt, with a minimum gap.
   - `MobModelFeature.prepareRenderEntity`: the cache holds one player, two models in view evict each other every frame;
     every remote fetch (from the sync thread) and every saved setting clears it. Key it per player.
   - `CustomEspFeature.collectBlockCandidates`: the candidate cap fills from the lowest section up, so a rule for a
     common block marks nothing near the player. Collect within the rule's distance, from the player's height outward.
   - `autominer/walk/OreIndex.stateFamily` caches an answer that depends on island and zone (`HypixelOres::family`), so
     Walk to Ore looks for the wrong ores after a change of island. Clear it at run start and on island or zone change.
   - `MinerWalk.tickWaiting`: a mouse nudge during AOTV travel leaves the AOTV in hand until the idle timeout; `toolBack`
     is ignored there.
   - `DeploybleFeature`: one check per 1,000 ms in a 1,000 ms window misses some Umberella and lantern placements, and the
     alert needs exactly "10s".
   - `MobKillingBot.idle()` does not release the sneak of `keepRunningUp`; `MobHealer.tick` stays BUSY without a limit
     while a chest or door is in view.
   - Waypoint types "Waypoint"/"Highlight" and their outlined versions look the same since the beam went: owner decides.
3. Shared line cleaner and shared macro start setup ("Found on the way").
