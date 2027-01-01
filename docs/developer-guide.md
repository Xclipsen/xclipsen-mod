# Xclipsen Mod: Developer Guide

How new code plugs into the mod. [`AGENTS.md`](../AGENTS.md) says **what** is required everywhere; the **Rules** parts of
chapters 3, 4 and 6 do the same for HUD, commands and UI, and need la's okay to change (`AGENTS.md` → AGENTS.md Approval).
Everything else here shows **how** the code base does it today, with real files and APIs. If the two ever disagree, the
rules win; fix the guide.

Paths are relative to the
repo root; Kotlin sources live in `src/main/kotlin/de/xclipsen/ircbridge/` (shortened to `ircbridge/`).

---

## 0. Where does it go? (decide before writing code)

**First ask la which islands the feature works on** (`AGENTS.md` → Features and Configuration). The answers below
depend on it.

### a) New module, or an option of an existing one?

Default: **extend an existing module**. Add a group or a few settings to it and reuse its detection and runtime state.
Create a new module only when its purpose is clearly distinct. Before writing a detector, look for one:

| Need | Reuse |
|---|---|
| Island / area / zone | `LocationTracker` (`currentIsland`, `isOnGarden`, `isInMineshaft`, …), `IslandType` |
| SkyBlock profile (id, name) | `SkyBlockProfile`; null until Hypixel named it, never guess. Progress of a profile hangs on its id, inside an account-scoped field |
| Mining island incl. area fallback | `PickobulusHelperFeature.resolveMiningIsland()` (also used by `MiningSpreadFeature`) |
| Commissions, mining speed | `CommissionTracker`, `MiningSpeedTracker` |
| Glacite corpses | `FrozenCorpseDetector`; the whole shaft at once: `MineshaftCorpseWidget` (tab list "Frozen Corpses:") |
| The labels above mobs (Hypixel's armor stands and text displays): which one belongs to which mob, and its name, level and health | `EntityLabels.associate(entities)` / `names(entity)` on a bounded tick interval, `MobNametag.parse(text)` (Custom ESP, Mob Killing). `names` always holds the type's name, too (`Zombie`), also for a mob without a label |
| What is around the player, also without a name, and the Custom ESP rule that finds it | `EspNearby.scan()`: things nearest first with label, icon, count and `EspSuggestion`; `boxOf(id, partialTick)` for a highlight. What an entity looks like (type, worn head, held and worn items, shown item or block) as text and matcher: `EspLook` (pure), read by `EspLooks.of(entity)` |
| Tab list widgets ("Commissions:", "Powders:", …) | `TabListLines.read(client)`: plain lines in display order |
| Hypixel party (members, leader, joins, their own mineshafts) from chat | `MineshaftPartyTracker`, `MineshaftChat.partyEvent` / `shaftReport` (`MineshaftAutoWarpLogic.kt`) |
| World/session changed, stale async results | `ClientSessionLifecycle` |
| X-ray box (fill, wireframe or both) and tracer around an entity or block | `SafariEspRenderer.renderBoxes` / `renderBox` with `EspBoxStyle` (Safari ESPs, Visitor Helper, Sven Solver) |
| A macro (a bot that plays for the player) the B launcher can start and stop | one `LauncherMacro` in `MacroLauncher.macros`: `isRunning`, a cheap `blocker` (why it cannot start now), `setup` (one `MacroStart` entry: its "Profile on Start" / "Loadout on Start" fields, shown by `macroStartSetup(MacroStart.…)` in its settings and by the Profiles screen), `start` (runs after the loadout swap; the profile follows once the macro runs), `stop`, `place` (where it works), `stopReason` and `progress` (its counters, for the run it shows and keeps: `MacroRuns`). Its own key and commands start it through `MacroLauncher.start` / `startOrCancel`, never `start` directly |
| Equip a loadout before an automated action | `ProfilesFeature.equipLoadoutForMacro` (sends `/loadouts`, clicks through the loadout-key safety checks, closes the menu, waits for "You equipped"); `activateProfileForMacro` for a profile |
| A way through SkyBlock menus (open one, click on, read, close) | `automation/MenuWalk`, one per way: a command or an NPC the caller just clicked, `isOwn(title)` and a pure `step(title, items, clicked)` that answers `Click`, `Done`, `Wait` or `Fail`; see the notes below the table and `HideonleafJumpBoostOff`. Loadouts keep their own flow in `ProfilesFeature` |
| A `/warp` of a bot | `automation/travel`: `WarpCommand` for a module's own warp with its retries (the Commission Macro's `/warp camp`), `TripWarp` for the shortcut or the way out of a trip, `IslandTrip` for the way to another island with everything around it (lobby change, restart, locked warps, the failsafe calls), `Warps` for the destinations. Never send the command yourself: the limits, answers and locked destinations are there (`docs/travel-warps.md`) |
| Launch pads, portals and lifts on a bot's way | `automation/travel`: `TravelPads` (the list per island, places without AOTV and Etherwarp) and `PadGuard` (closes them for the search and the warps, keeps a slide off them): walls for every trip of the `Traveler`; rides on them are not built (`docs/travel-pads.md`) |
| A bot's genuine inputs (use/attack clicks, held keys, hotbar swaps) | `automation/AutomationInput` (`activate` while the bot runs): `clickUse`/`clickAttack` with a guard on the fresh crosshair, `holdUse`, `holdAttack`/`releaseAttack` (renewed every tick; vanilla's own `continueDestroyBlock` digs while the guard accepts the block; a dig vanilla already counts on the same block starts again only after a release and a `clickAttack`, see `AutoMinerBot`), `selectHotbar`. `playerMovement` lets the player's own sneak pass through like the movement keys (the Auto Miner; off for bots that steer the body). Camera turns through `HumanRotation` |
| A bot's camera turn | `automation/HumanRotation`, applied per frame (`onFrame`, `onTick` below 20 fps): a precise aim (`slack` 0) lands exactly and gates teleport clicks with `isSettledPrecise`; a loose aim (`slack` > 0) keeps a slight drift, and an `AimBox` keeps it inside angular bounds once there (the Auto Miner's block face: `BlockSight.lazyAimPoint` for the nearest point of a block from where the camera looks, `BlockSight.faceBox` for the crosshair box of a face, pure geometry in `MiningFaceAim`). A point that slides, or that a moving body passes, is a `glide` once per tick instead of a new turn: `AutoMinerCamera` hops onto a block and glides over it (`FaceGlide`). Never set the player's rotation directly |
| A bot that has to be somewhere else (on foot, by etherwarp and transmission) | `automation/travel/Traveler`: `goTo(TravelGoal, label)`, `tick`, `Status`; ten lines per module, `docs/travel.md`. It never imports a module |
| A mining module that walks to its next ore | `autominer/walk`: `OreTrips` chooses the spot by the ways there and lets its `Traveler` go (`Settings.spotAllowed`/`oreAllowed` bound where spots stand and which ores they count); `MinerWalk` drives it from a `MinerDriver`'s hooks (waiting, walking, hand-over, ore in reach, the player's own input, the walk failsafes) for the Commission Macro, the Auto Miner and the Route Miner; a fixed place to go to is `OreTrips.Place`; `CampReturn` is the way over the Base Camp (Cold, freeze, restart), `OreThrows` when a Pickobulus is worth it, `AutoMinerBot.travel` to set out on a `/warp camp` mid-run |
| A mining macro (mines ore in reach with the human-like camera, digging, pickaxe ability and failsafes) | the shared mining engine `autominer/AutoMinerBot` with one `MinerDriver` per module: `AutoMinerDriver` (the stationary Auto Miner), `CommissionMacro` (chooses the work, travels, claims) and `RouteMiner` (goes round a fixed route, `docs/route-miner.md`). The driver brings its own `MinerSettings` (Look Speed, Variation, Idle Timeout, Max Runtime, failsafes, alert, HUD; read and normalized from the module's config fields, named once in its `MinerFields`; their settings rows are `settings/MinerSettingsRows.kt`), its key, its `LauncherMacro`, `plan` and hooks; the engine starts it with `start(client, driver)`, and `isRunning(driver)`, `statusLine(driver)`, `failsafeStatusLine(driver)` answer per module. Do not copy the engine for a new mining macro |
| Crystal Hollows structures (Mines of Divan, King, Grottos, …) | `ChScannerFeature` finds them; `ChScannerFeature.divanMarkerPos` is the Mines of Divan marker (read by the Divan Treasure Macro), `MinesOfDivan` its field |
| The hotbar's AOTV, its ranges, mana and costs | `AotvItems.findAotv(player)`, in the Rift `findLeech(player)` (the Aspect of the Leech, the only one that works there); `AotvMana.currentMana()` (action bar), `affords(cost, reserve)`, `manaRegenPerTick()`. A module that needs mana for something else says how much in `TravelOptions.manaReserve`, and no warp touches it |
| Where a player stands (feet cell and height on slabs and layers), where an instant transmission lands | `automation/travel`: `TravelRays`, `Transmission` |
| Where to stand to click an NPC, a chest or a lever | `automation/travel/ReachStands.find(cells, x, y, z, reach, apart)`: the feet cells that see it in reach; travel to `TravelGoal.AnyOf` them (the Divan Treasure Macro's Keepers) |
| An NPC of Hypixel's by the name above it | `automation/NamedNpc.find(level, isNamed)`: its body, never a real player who stands in it, or the name stand; `findAll` for a name several have, `at` for whoever stands at a place |
| Up to an NPC | `automation/travel/NpcApproach` (pure): to its known place, then next to it. Where the NPCs of SkyBlock stand: `path/NpcList` |
| A command that goes somewhere and does nothing else | a `PathJob` for `path/PathBot`, which has the traveler, the failsafes, the stops and the hooks (`/path <npc>`, `/xclipsen dev path goto`) |
| A vanilla key mapping (Options, Controls) | `KeyMappingHelper.registerKeyMapping` with `XclipsenKeys.CATEGORY`; never register the category again (vanilla throws) |
| A macro's variation (0..1): a weighted pick among near-best options | `automation/NearBestChoice` (Hideonleaf through `HideonleafVariation`, `AutoMinerScoring.pickIndex`); variation 0 takes the best without drawing |
| Which ore block in reach to mine (reach, open face, Breaking Power, expected Mining Spread, visibility, break time) | `MiningScene` (pure parts in `MiningSearchCore`) with a `MiningValueModel` for the goal: the Next Block Advisor's `NextBlockValue`, the Auto Miner's modes in `AutoMinerScoring`; a macro calls `AutoMinerTargeting.pick` / `lookForThrow` (Pickobulus, on the planner's thread) (a `Trail` of its last targets adds the human-like order: vein, direction, distance, camera turn; what a mined block leaves behind, air or bedrock, is `HypixelOres.leavesAir`; its turn time comes from `lookSpeed`; other players' inflated hitboxes are `MiningScene.obstacles` for the line of sight, `playerInLine` checks a held target) |
| How loud a sound plays | `effects/SoundManagerFeature`: `SoundEngineMixin` applies the player's level (0 to 200 %) to every sound that starts or runs, the mod's own included, after Minecraft's own clamp; `AudioChannelMixin` raises OpenAL's gain cap above 100 %. A feature that recognises sounds must read them before the engine (`ClientWorldMixin.onPlaySound`), so a muted sound still counts. `EffectLevelsScreen` with an `EffectIndex` is the editor for any kind of levels per entry and group. Which levels apply is `EffectSets.layers`: the active profile's named set, then Default |
| How many particles appear | `effects/ParticleManagerFeature`: `ClientWorldMixin` asks it for every particle the game or the server adds (`doAddParticle`, the end of every path) and for block splinters, `FireworkSparkMixin` for the sparks fireworks make themselves. Hiding a particle is a level there, not a hook of a feature; a feature that recognises particles reads them earlier (`addParticle`, or the packet) |
| A debug trace read on the backend instead of `latest.log` | one `debug/DebugUploadChannel` per feature (route `/api/<feature>/debug`, capture gate; queue, retries and chat redaction are shared), wired into tick, disconnect, account change and client stop like `HideonleafDebugUpload` and `MiningDiagnostics`; the backend route must exist first |
| What a bot earns (kills, coins, Motes, drops, profit per run, island and lifetime) and its HUD rows | `loot/LootTracker`: `start(source, placeId, placeName)`, `countKill(label)`, `stop()`, `snapshot(scope, sellOffer)`; `LootHud.layout` turns a snapshot into the rows. Drops, purse and Motes are read by the tracker itself; its client hooks are wired already (`docs/loot-tracking.md`) |
| Whose a slayer boss is, and what the sidebar and chat say about a slayer quest | `slayer/SlayerOwnerTag.owner(label)` (`<name>'s SLAYER BOSS`), `SlayerSidebar.parse(lines)`, `SlayerChat.parse(line)` |
| A left click on a slot of an open server menu | `automation/MenuClicks.leftClick(client, menu, slot)`, only in a menu the bot itself asked for (`docs/bot-safety.md`); a whole way through menus is a `MenuWalk` |
| The price of any item by id (both Bazaar sides, else the lowest BIN) | `loot/ItemPrices.quotes(ids, sellOffer)`: cached, looked up in the background. The id of an item, pets, books and runes included, is `SkyBlockItemIds.priceId` |
| A plain-text tracker HUD (columns, rates, title with the run state) | `TrackerHud` in `TrackerSupport.kt`: `Row`, `layout`, `title`, `rate` and `Cache`, which rebuilds the rows a few times per second instead of per frame. `TrackerFormat` has the number and time formats, `TrackerFileStore` the per-account file |
| The hover texts of a chat message ("[Sacks]" item lists, …) | `ChatHover.texts(message)` |

`MenuWalk` notes: call `tick()` every client tick, **also after its end** (it closes a menu that comes late), and `cancel()`
when the module stops or the world changes; give the next walk the last one as `previous`. The step finds items by name and lore, never by a fixed slot, and gets only the
chest's own slots. `Click(item, opens = true)` opens the next menu and is repeated after 20 ticks without an answer;
`opens = false` (a toggle, an exchange) goes out again only once its slot has shown something else. After a click the slot is
empty until the server answers, so a step waits when its item is missing. `onDone` gets null or a `Failure`
with its `Cause` and a sentence for chat; what a walk came to read is in `lastMenu`. Pauses and limits are `MenuWalk.Options`.
The player closing a menu or opening a screen ends the walk at once; `MenuCloses` tells their close from the server's. A
bot also passes `expects(screen)` to its screen check (`docs/bot-safety.md`). Tests use `FakeMenuWorld` with a trimmed scan.

Examples in the code: Pickobulus Helper and Block Abilities in Mineshaft are toggles inside Pickaxe Cooldown. Duplico ESP and Hideyho ESP share one
`safariEspMode` field (`settings/SafariSettings.kt`).

### b) Which category?

There are exactly ten categories (`ConfigCategory.kt`), the filter chips above the module list. A new category needs la's UI decision.

| Group | Category | Put it here when… | Current modules |
|---|---|---|---|
| Islands | `MINING` | it only works on mining islands | Pickaxe Cooldown, Commissions, Mining Spread, Corpse ESP, CH Scanner, Divan Treasure Macro, Mineshaft AutoWarp, Auto Miner, Commission Macro |
| Islands | `GARDEN` | it only works in the Garden | Pest Timer, Visitor Helper, Mousemat, Auto Set Spawn |
| Islands | `GALATEA` | it only works on Galatea / Torrhus Canyon | Hideonleaf Helper, Hideonleaf Macro, Foraging Cleanup |
| Islands | `SAFARI` | it only works in the Safari | Floor Drop ESP, Duplico ESP, Hideyho ESP |
| Islands | `DUNGEON` | it only works in dungeons / Party Finder | M5, Dungeon AutoKick, Door, Red Vignette |
| General | `SKYBLOCK` | SkyBlock gameplay that is not tied to one of the island categories | Slayer, Sven Solver, Fire Freeze, Dailies, Experimentation (Private Island), Auction House, Chimera Drop, Deployble, Item Update Fix, Mob Killing, Auto Fairy Souls |
| General | `VISUALS` | client-side rendering that works anywhere | Custom ESP, Waypoints, Crosshair, Inventory Preview, Mob Model, Time Changer, Spotify Lyrics, Sound Manager, Particle Manager |
| General | `CONTROLS` | keybinds, input, movement | Profiles, Macro Launcher, Auto Sprint |
| General | `SOCIAL` | chat, other players, IRC, online play | IRC Bridge, Chat, Minigames, Silent Disconnect |
| General | `SYSTEM` | the mod itself | Interface, Status, GUI Scanner, Shizo Pack Compatibility |

Rule of thumb: if the feature works on one island group only, use that island category. If it works on an island
that has no category (Private Island, Hub, Crimson Isle, …) or on several groups, use a General category. A
multi-island feature goes where it is mainly used (Floor Drop ESP: Galatea, Torrhus Canyon and Safari → `SAFARI`).

### c) Where does its configuration and UI belong?

| What | Where | Example |
|---|---|---|
| Plain options (toggles, values, colours, sounds) | **Settings below the module's row** (default), see §2.5 | Pickaxe Cooldown |
| A small editor that fits in a row | A setting kind in the shared model (add one if none fits) | Crosshair grid (`cellGrid`), Auto Set Spawn heights (`actionValue`) |
| A **collection of records** (add/remove/reorder), or a canvas/editor | A **sub-screen**, opened by a `button` in the settings (§6.2), and a menu tab if players go there often | Waypoints, Custom ESP rules, Profiles, Dailies, Mob Killing's mob list, HUD editor |
| Something shown in-game | A **HUD element** (§3) | Pickaxe cooldown HUD |
| Actions and diagnostics | A **subcommand** of `/xclipsen` (§4), plus `/xclipsen dev <feature> status` | `/xclipsen miningspread stats` |

### d) Groups

You only declare groups; `SettingsLayout` places them. Every group gets its caption and stays whole in one of one to
three columns, as many as fit at 200 px each, in reading order. A module with a single group of 8 settings or more
(`SPLIT_THRESHOLD`) has that group divided between the columns. An unlabeled `group { }` is only allowed as the module's
single group. Nothing hides behind a tab: everything a module has is on one page.

### e) Shared or account-scoped?

**Shared by default.** Every new field lands in `config/Xclipsen/config.json` for all Minecraft accounts. A field is
account-scoped (`config/Xclipsen/players/<uuid>.json`) only if it records **progress or state of one account**. Then add
its name to `ACCOUNT_FIELDS` in `BridgeConfigManager.kt`. Today that set holds `visitorLogbookProgress`,
`visitorSpokenTo`, `slayerRngMeterState`, `silentDisconnectLastStatus`, `silentDisconnectRestorePending`,
`linkedDiscordDisplayName`, `dailiesProgress`, `travelWarpsLocked`, `minigameProgress` and `fairySoulProgress` (by SkyBlock
profile). A field that only the running game changes also goes into `adoptRuntimeProgress` (`ConfigRuntimeState.kt`), so that an
open ClickGUI does not take it back. Mod backend credentials never go into
`BridgeConfig`; they belong in `ModBackendCredentialManager` (`credentials.json`).

---

## 1. Architecture map

| Area | Where |
|---|---|
| Loader (what users install) | `loader/`: pure Java, mod id `xclipsen_mod`. It fetches and verifies the core. Feature work never touches it (`docs/loader-plan.md`). |
| Core mod | root project, mod id `xclipsen_mod_core`, entrypoint `ircbridge/XclipsenIrcBridgeClient.kt` |
| Features | `ircbridge/*Feature.kt`: one Kotlin `object` per feature, plus helpers (`*Tracker`, `*Detector`, `*Catalog`) |
| Settings model | `ircbridge/settings/`: `SettingsModel.kt` (kinds + DSL), `SettingsLayout.kt`, `SettingsSearchIndex.kt`, `ModuleSettingsRegistry.kt`, one `<Category>Settings.kt` per category |
| Config | `BackendModels.kt` (`BridgeConfig` and nested models), `BridgeConfigManager.kt` (load, merge, normalise, migrate, save) |
| Module list | `ConfigSection.kt` (enum `ConfigSection`) |
| Menu (ClickGUI) | `XclipsenNebulaScreen.kt`, the Modules tab (opened by `/xclipsen`); `XclipsenMenuTabs.kt`, the tabs |
| UI building blocks | `XclipsenUiTokens`, `XclipsenShapes`, `XclipsenIcons`, `XclipsenMotion`, `XclipsenWidgets` (`XclipsenNebulaControls`), `XclipsenPickerWidgets` (popups), `XclipsenNebulaChrome`, `ClientColor`, `SoundCatalog` |
| HUD | `XclipsenHudElement.kt`, `XclipsenHudManager.kt`, `XclipsenHudEditorScreen.kt` |
| World rendering | `XclipsenWorldRenderUtils`, `XclipsenGeometryBuffers` |
| Network | `ClientBackendBridgeService.kt` (mod backend + IRC bridge), `ModBackendSessionLogin.kt`, `minigame/client/MinigameNetwork.kt` |
| Sub-packages | `mixin/` (Kotlin mixins, listed in `src/main/resources/xclipsen-mod.mixins.json`), `minigame/{core,games,client,ui}` (`docs/minigames.md`), `hideonleaf/`, `automation/` (shared input, rotation and etherwarp helpers; `automation/travel/`: shared walking and warping, imports no feature module; `automation/safety/`: the bot failsafes, `docs/bot-safety.md`), `debug/` (debug-trace upload to the mod backend), `slayer/` (slayer quests: texts, owners, Maddox; pure, `docs/mob-killing.md`), `loot/` (loot and profit tally of the bots, item prices by id, `docs/loot-tracking.md`), `divan/` (Divan Treasure Macro and its Metal Detector solver), `mobkill/` (Mob Killing, `docs/mob-killing.md`), `fairysouls/` (which Fairy Souls a profile has found, `docs/auto-fairy-souls.md`) |
| Java | only `src/main/java/net/minecraft/...` for package-private helpers |
| Tests | `src/test` (JUnit), `src/gametest` (headless client screenshots), `src/testmod` (dev-only fake Hypixel) |

Mixins only hook. They call into the feature object (`mixin/EntityGlowMixin.kt` → `CorpseEspFeature.shouldGlow(entity)`)
and hold no feature logic.

---

## 2. Adding a feature module end to end

Corpse ESP (`CorpseEspFeature.kt`) is the smallest complete module. Pickaxe Cooldown (`PickaxeAbilityCooldownFeature.kt`)
is a full one with tick, chat, HUD, sound and dev status. Copy their shape.

### 2.1 Feature object and lifecycle

```kotlin
object ExampleFeature {                       // placeholder name; pattern from PickaxeAbilityCooldownFeature
	private var tickCounter = 0
	private var cached: Status? = null

	fun onTick(client: Minecraft) {
		if (++tickCounter < UPDATE_INTERVAL_TICKS) return   // bounded tick interval
		tickCounter = 0
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config?.exampleModuleEnabled != true || client.player == null || !LocationTracker.isOnGarden) {
			cached = null                                     // gate off = clear state
			return
		}
		cached = detect(client)
	}

	fun onWorldChange() { tickCounter = 0; cached = null }
	fun statusLine(): String = "enabled=…, island=${LocationTracker.currentIsland}"   // key=value, key=value
	private const val UPDATE_INTERVAL_TICKS = 5
}
```

Wire it in `XclipsenIrcBridgeClient.kt`. There is no plugin registry; you add a call in each place that applies:

| Hook | Where in `XclipsenIrcBridgeClient` | Example |
|---|---|---|
| Startup (after the config is loaded) | `onInitializeClient()` | `VisitorHelperFeature.init()` |
| Every tick | `handleEndTick(client)` | `PickaxeAbilityCooldownFeature.onTick(client)` |
| Input guards before the tick | `ClientTickEvents.START_CLIENT_TICK` | `ProfilesFeature.onStartClientTick()` |
| Chat / action bar | `ClientReceiveMessageEvents.GAME.register { … }` | `PickaxeAbilityCooldownFeature.onIncomingGameMessage(message, overlay)` |
| World rendering | `LevelRenderEvents.COLLECT_SUBMITS.register { … }` | `{ context -> DuplicoEspFeature.render(context) }` |
| Config saved / reloaded / account switched | `applyConfigToFeatures()` | `PestTimerFeature.onConfigChanged(config)` |
| World change, disconnect, account switch | `resetPlayerRuntimeState(playDisconnect)` | `PickaxeAbilityCooldownFeature.onWorldChange()` |
| Client stop (executors!) | `ClientLifecycleEvents.CLIENT_STOPPING` | `DungeonAutoKickFeature.shutdown()` |
| HUD | not here: `XclipsenHudManager.elements` (§3) | |
| Glowing outline | not here: `mixin/EntityGlowMixin.kt`, `shouldGlow(entity)` in the `isCurrentlyGlowing` and `shouldRenderAtSqrDistance` checks, `colorValue(entity)` in the `getTeamColor` chain; they run per entity per frame, so read cached state only | `SvenSolverFeature.shouldGlow(entity)` |
| Particle packets (count and centre, before they spread into particles) | not here: `mixin/ClientPacketListenerMixin.kt` → `handleParticleEvent`, after `ensureRunningOnSameThread` (client thread); forward only while the feature needs them, never cancel or send | `if (SvenSolverFeature.listening) SvenSolverFeature.onLevelParticles(packet)` |

`resetPlayerRuntimeState` runs on level change (`playDisconnect = false`), on disconnect (`true`) and on account
switch (`true`). Fabric fires `DISCONNECT` on the network thread, so the client re-posts it with `client.execute`; your
reset always runs on the client thread. Chat events can also arrive off-thread: `PickaxeAbilityCooldownFeature`
hands its state change to `Minecraft.getInstance().execute { … }`.

### 2.2 Island gating

Gate in the feature, every tick or event, through `LocationTracker`. Never parse the scoreboard yourself.

- Booleans: `isOnHypixelSkyBlock`, `isOnGalatea` (includes Torrhus Canyon and Safari), `isInSafariArea`, `isOnEndIsland`,
  `isOnGarden`, `isOnOwnGarden` (excludes guest visits), `isInMineshaft`.
- Anything else: `LocationTracker.currentIsland in setOf(IslandType.GALATEA, IslandType.TORRHUS_CANYON)`
  (`ForagingCleanupFeature.TREE_ISLANDS`); for the Dwarven Mines zone use `currentZone`.
- When the gate turns off, clear cached detections so render and HUD draw nothing.

### 2.3 `BridgeConfig` fields (`BackendModels.kt` + `BridgeConfigManager.kt`)

```kotlin
// class BridgeConfig: one @JvmField var with its default
@JvmField var corpseEspModuleEnabled: Boolean = false
@JvmField var corpseEspLapisEnabled: Boolean = true
// fun copy(): every field, deep-copying collections and nested objects
it.corpseEspModuleEnabled = corpseEspModuleEnabled
it.hudElements = hudElements.mapValues { entry -> entry.value.copy() }.toMutableMap()
// BridgeConfigManager.normalized(): clamp and repair on every load and save
value.pickaxeAbilityCooldownAlertSoundId = SoundCatalog.normalizeSoundId(value.pickaxeAbilityCooldownAlertSoundId)
value.pickaxeAbilityCooldownAlertSoundVolume = value.pickaxeAbilityCooldownAlertSoundVolume.coerceIn(0.0f, 2.0f)
value.uiAccentColor = normalizedHexColor(value.uiAccentColor, XclipsenUiTokens.DEFAULT_ACCENT_HEX)
```

- **Persistence is automatic.** Gson serialises every field by its Kotlin name. A key missing from an old file gets the
  default from `BridgeConfig()`. Renaming or removing a field is a migration: follow `migrateHideonleafMacroToggle` +
  `backupBeforeMigration` (atomic, backup under `config/Xclipsen/backups/`).
- **Working copy.** Screens edit `mod.config().copy()` and save it with `mod.saveAndApplyConfig(copy)`. If your feature
  changes a field **at runtime** (progress, counters), an open ClickGUI would overwrite it on close. Add it to
  `adoptLiveRuntimeState` in `ConfigRuntimeState.kt` (or give the feature an `adoptLiveState(target)` like `DailiesFeature`).
- Colours: canonical `#RRGGBB` through `ClientColor.normalize`. Sounds: id/volume/pitch triple, limits `0.0..2.0` /
  `0.1..2.0`.

### 2.4 `ConfigSection` entry (`ConfigSection.kt`)

```kotlin
CORPSE_ESP("Corpse ESP", "Highlights corpses in Glacite Mineshafts", "Highlights Glacite Mineshaft corpses by armor-stand helmet ID.", ConfigCategory.MINING,
	enabledGetter = { it.corpseEspModuleEnabled }, enabledSetter = { c, v -> c.corpseEspModuleEnabled = v }),
```

- `label` must be unique. `summary` is the one short line beside it in the list (at most 60 characters, no full stop);
  `description` shows in full when the module is open. Both are searchable; write them for players.
- Without `enabledGetter`/`enabledSetter` the module has no switch (`INTERFACE`, `STATUS`).
- `hasSettings = false`: the row does not open, and a click on it toggles the module (`ITEM_UPDATE_FIX`, `GUI_SCANNER`).

### 2.5 Declare the settings (`settings/<Category>Settings.kt`)

```kotlin
// settings/MiningSettings.kt (trimmed)
private val alertEnabled: ConfigCondition = { it.pickaxeAbilityCooldownAlertEnabled }

private val pickaxeCooldown = moduleSettings(ConfigSection.PICKAXE_COOLDOWN) {
	group("General") {
		toggle("Show When Ready", { it.pickaxeAbilityCooldownShowReady }, { config, value -> config.pickaxeAbilityCooldownShowReady = value })
	}
	group("Alert") {
		toggle("Enable Alert", { it.pickaxeAbilityCooldownAlertEnabled }, { config, value -> config.pickaxeAbilityCooldownAlertEnabled = value })
		sound("Alert Sound",
			{ it.pickaxeAbilityCooldownAlertSoundId }, { config, value -> config.pickaxeAbilityCooldownAlertSoundId = value },
			{ it.pickaxeAbilityCooldownAlertSoundVolume }, { config, value -> config.pickaxeAbilityCooldownAlertSoundVolume = value },
			{ it.pickaxeAbilityCooldownAlertSoundPitch }, { config, value -> config.pickaxeAbilityCooldownAlertSoundPitch = value },
			enabledWhen = alertEnabled)
		button("Preview Alert", enabledWhen = alertEnabled) { context -> PickaxeAbilityCooldownFeature.playAlertPreview(context.config) }
	}
	normalize { config ->
		config.pickaxeAbilityCooldownAlertText = config.pickaxeAbilityCooldownAlertText.trim().ifBlank { PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT }
	}
}
val modules: List<ModuleSettings> = listOf(pickaxeCooldown, commissions, miningSpread, corpseEsp, mineshaftAutoWarp)
```

Builders on `SettingGroupBuilder` (all take `description`, `visibleWhen`, `enabledWhen`):

| Builder | Use | Notes |
|---|---|---|
| `toggle` | on/off | |
| `slider` / `intSlider` | stepped number | `format` is cached per value |
| `color` | `#RRGGBB` | always the shared colour picker |
| `sound` | id + volume + pitch | shared sound picker; id normalised automatically |
| `dropdown` | a few options | `onChange` for values outside `BridgeConfig` (`LoaderBridge.setChannel`); options may come from the working copy (`{ config -> ... }`, e.g. the Profiles list in `macroStartSetup`) |
| `searchList` | long lists (every mob) | filtered only when the query changes |
| `text` | free text | `validate`, `maxLength`, `masked = true` for secrets |
| `number` | whole number in a text field | `min`/`max`, `invalidMessage`, `rangeMessage`, `parse` |
| `keybind` | a key or mouse button | `fromKey`, `displayName`, `unboundValue` |
| `button` | action or "Open editor" | `danger`; `confirmLabel`/`confirmPrompt` = two-step for irreversible actions |
| `actionValue` | live value plus click action | `stateKey` must cover everything `valueText` reads |
| `cellGrid` | grid of toggle cells | plot picker, crosshair |
| `chipList` | the chosen ones of many options as wrapped chips, "Add" opens a searchable list for several picks | the islands of an ESP rule; use it instead of a switch per option. `noneLabel` is the chip for "nothing chosen" ("Everywhere"), `quickLabel`/`quickOption` the first entry of the list ("This island"). `entryNote` is a muted remark behind an entry (which profile has the island already), `draggable` lets a chip be dragged into the list pane (`onChipDrop`, 6.3) |
| `keyChips` | a row of numbered chips, each with its own key; a click waits for the key | the loadout keys of a profile; use it instead of a `keybind` row per number |
| `keyText` | a key, a text field and a cross in one line | a command of a profile |
| `addChip` | a chip "+ Name" that adds a row, on request after asking for a key | "Command" of a profile |
| `chips` | two to six choices as chips, each on or off; `toggle` decides what a click means | the alerts and conditions of an ESP rule |
| `summary` | the head of a sub-screen form: item, title, one line, one button | an ESP rule's target |
| `expander` | opens the less used rows after it, which ask its state in `visibleWhen` | "More" of an ESP rule |

Rules in practice:

- Getters and setters work on the screen's **working copy**. Module switches save at once; everything else is saved on
  close, after `normalize`.
- `visibleWhen` removes the row (relayout). `enabledWhen` dims it and blocks input. Prefer `enabledWhen` for "only
  with X on".
- **Who normalises what:** every invariant a field must always satisfy (ranges, canonical `#RRGGBB`, sound ids,
  non-blank defaults) belongs in `BridgeConfigManager.normalized()`, because only that also runs on load and covers
  hand-edited files. A module's `normalize { }` runs before every UI save and button action and is only for
  edit-time cleanup on top of that (trimming typed text, keeping two dependent fields consistent). It must never be
  the only place an invariant is enforced.
- Only changeable options. No status, scope or info rows; put status into `/xclipsen dev <feature> status`.
- If no existing kind fits, add a kind to `SettingsModel.kt` (class + builder), give it a height in
  `SettingsLayout.piecesOf`, and draw, click and keyboard handling in `XclipsenSettingsPanel`. Never write per-module
  draw code.

### 2.6 Register

Add the module to its category object's `modules` list. `ModuleSettingsRegistry` already collects every category file.
`SettingsLayoutTest` ("every module with settings is migrated") fails when `hasSettings` and the declaration disagree.

---

## 3. HUD elements

### Rules

- Implement new movable HUD content through `XclipsenHudElement` and register it in `XclipsenHudManager.elements`.
- Every HUD element requires a permanently stable, unique ID, separate `isEnabled`/`shouldDraw` logic, and meaningful sample data for the HUD editor.
- Keep positions within screen bounds and preserve the existing scaling range of `0.5..4.0`. Do not introduce custom placement or hitbox infrastructure when the shared HUD abstraction is sufficient.
- By default, render new HUD elements exclusively as plain text. Do not add backgrounds, panels, borders, outlines, shadows, or other decoration unless explicitly requested for the specific element.
- Render all plain-text HUD elements with a Minecraft-style text shadow, equivalent to `drawTextWithShadow`. Intentionally shadowless text outside HUD rendering, such as ClickGUI and other screen text, is exempt.

### How

```kotlin
// adapted from PickaxeAbilityReadyAlertHudElement (PickaxeAbilityCooldownFeature.kt)
object PickaxeAbilityReadyAlertHudElement : XclipsenHudElement(
	id = "pickaxe_ability_ready_alert",          // persisted in config.hudElements: never change it
	displayName = "Pickaxe Ready Alert",         // shown in the HUD editor
) {
	override fun isEnabled(config: BridgeConfig) = config.pickaxeAbilityCooldownModuleEnabled && config.pickaxeAbilityCooldownAlertEnabled
	override fun shouldDraw(config: BridgeConfig) = isEnabled(config) && PickaxeAbilityCooldownFeature.shouldDrawAlert(config)

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val text = if (example) "Pickobulus is ready!" else PickaxeAbilityCooldownFeature.currentAlertText()
		context.text(font, text, 0, 0, XclipsenUiTokens.TEXT_WHITE, true)   // true = text shadow
		return font.width(text).toFloat() to font.lineHeight.toFloat()      // size for editor hitbox and clamping
	}
}
```

- Register it in `XclipsenHudManager.elements`. Placement, scale (`0.5..4.0`), clamping and dragging come from the base
  class; do not add your own. The HUD editor (`XclipsenHudEditorScreen`, the HUD tab of the menu on a full canvas) draws
  every enabled element with `drawEditor(…, selected, accent)` and edits it through `moveTo`, `scaleBy`, `setScale`,
  `reset()` and `editorPlacement`. Snapping, scaling at a corner and the way out of another element's place are the pure
  rules in `HudLayout.kt`.
- Elements that were never moved may share a default place: `XclipsenHudManager.makeRoom` puts each one below the ones
  already shown there, every frame, in the game and in the editor. A moved element stays where it is.
- Saved and shown place are two things. `HudElementPlacement` (in `config.hudElements`) is where the player put the element,
  with the GUI size it was set on and the edge or middle it belongs to per axis; only the HUD editor writes it, and an
  element that was never moved has none. `HudPosition` (`editorPlacement`, `shownPosition`) is where it is in the current
  window, worked out per frame. Use that for hit boxes, and never write it back: a small window would move the element for good.
- `isEnabled` decides whether the editor lists it. `shouldDraw` decides whether it renders now. Both run every frame,
  so keep them to field reads.
- `example = true` is the HUD editor: always draw meaningful sample data.
- Plain text with shadow, no panels or backgrounds unless la asks for one. Cache layout strings
  (`PickaxeAbilityCooldownHudElement.updateLayout` rebuilds only when the drawn values change).

---

## 4. Commands

### Rules

- Implement all command handling for new features exclusively as a subcommand of `/xclipsen`, for example `/xclipsen <feature> ...`. Do not register new top-level commands or top-level aliases. The one exception is `/path`, the short form of `/xclipsen path` (la, 2026-12-29).
- For every feature with status or detection logic, provide a suitable diagnostic command under `/xclipsen dev <feature> status`, for example `/xclipsen dev pickaxecd status`.
- Register new subcommands with the Fabric Client Command API and Brigadier on the existing `xclipsen` command tree. Do not manually parse new command namespaces through `ClientSendMessageEvents.ALLOW_COMMAND`.
- Use appropriate Brigadier argument types with explicit bounds. Offer limited values as literals or with suggestions, and additionally validate player, ID, and code arguments semantically.
- Do not perform synchronous HTTP calls, long file access, sleeps, or extensive processing on the client thread in command handlers. Perform background work through the feature's executor and return Minecraft, UI, and chat access to the client thread.
- Validate and length-limit command inputs before file, network, or server use, and encode them when used in URLs. Do not output secrets, sensitive response bodies, or stack traces in chat.
- Check feature, connection, and dev gates before backend calls, configuration changes, or other side effects. A `dev` namespace alone does not constitute authorization.
- Clearly name destructive or irreversible subcommands and warn beforehand. Require explicit confirmation or a `confirm` subcommand when substantial data loss is possible.

### How

Everything hangs off the `xclipsen` literal in `ClientCommandRegistrationCallback.EVENT` (`XclipsenIrcBridgeClient`); only `/path` is also there on its own.
`/irc` and `/i` are legacy roots. Never add a new root.

```kotlin
.then(ClientCommandManager.literal("miningspread")
	.then(ClientCommandManager.literal("stats").executes { context ->
		MiningSpreadFeature.statsLines().forEach { context.source.sendFeedback(Component.literal(it)) }; 1 })
	.then(ClientCommandManager.literal("reset")
		.executes { context -> context.source.sendFeedback(Component.literal("This deletes the learned Mining Spread model; … Run /xclipsen miningspread reset confirm to continue.")); 1 }
		.then(ClientCommandManager.literal("confirm").executes { context -> MiningSpreadFeature.resetModel(); …; 1 })))
```

- **Diagnostics:** add one line to the `dev` subtree: `.then(devStatusCommand("pickaxecd", PickaxeAbilityCooldownFeature::statusLine))`.
  `devStatusCommand` checks `requireDevMode`, and `DevStatusFormatter` formats your `key=value, key=value` line. A
  larger dev subtree can live in the feature (`HideonleafScanner.devCommand(::requireDevMode)`).
- **Arguments:** bounded Brigadier types (`IntegerArgumentType.integer(MIN_RADIUS, MAX_RADIUS)`), literals for fixed
  choices, and semantic checks for names and codes (`USERNAME_PATTERN` in `showCataStats`).
- **Destructive:** warn on the bare literal and act only on `… confirm` (pattern above).
- **Gates first:** feature on, connected, `requireDevMode(context)` before any side effect.
- **No blocking:** hand work to the feature's executor (§5). To open a screen from a command, set a `pending…` flag and
  let `handleEndTick` open it, because the closing chat screen would replace a screen opened directly.

---

## 5. Network and backend

- **Two backends, never mixed.** Mod feature backend: `modBackendRequestBuilder` / `authenticatedModBackendRequest`
  (mod credential). IRC/bot bridge: `ircRequestBuilder`, the only user of `backendAuthToken` with `ircServerBaseUrl`.
  Add new endpoints as methods on `ClientBackendBridgeService` (`fetchDungeonStats` is the template), not as a new
  `HttpClient`.
- **Contract changes** (paths, JSON fields, events) are made in the backend repo too (`~/workspace/xclipsen-mod-backend`).
- **Backend sync** (`PlayerSync`, switch `backendSyncEnabled` in Status, off by default): finished macro runs and backups of
  the settings and of the account's progress. Contract: README "Backend sync" in the backend repo. `SettingsSnapshot` says
  what a backup holds: a new **shared** field goes along by itself, so add it to `LEFT_OUT` when it holds names of other
  players, a place the player was at, or what changes without the player; a new **account** field goes along only when it is
  in `PROGRESS`. A backup is laid into `config/Xclipsen/restore/` and taken over by the next `load()`, because the running
  game would write its own values over it. New routes for the account use `callModBackend`.
- **Inputs:** `sanitizeInline(value, maxLength)`, `URLEncoder.encode(…, StandardCharsets.UTF_8)`, `readBounded(input, max)`,
  10 s timeouts, catch `IOException` / `RuntimeException` / `InterruptedException`, map them to a short player message.
  Never log or show tokens or response bodies.
- **Threading:** run network work on the feature's own executor, then go back to the client thread and drop stale
  results:

```kotlin
// DungeonAutoKickFeature.showCataStats (trimmed)
val generation = ClientSessionLifecycle.snapshot()
executor.execute {
	val response = XclipsenIrcBridgeClient.instance?.backendBridge()?.fetchDungeonStats(safePlayerName)
	client.execute {
		if (!ClientSessionLifecycle.isCurrent(generation)) return@execute   // world changed meanwhile
		sendOdinStatsCard(response, …)                                       // chat, UI, config only here
	}
}
```

- **Executors:** a named daemon thread with a **bounded** queue, like `waypointImportExecutor`
  (`ThreadPoolExecutor(1, 1, 0L, MILLISECONDS, ArrayBlockingQueue(1), …, AbortPolicy())`). Catch
  `RejectedExecutionException` when you submit. Shut it down in `CLIENT_STOPPING` and clear pending state in
  `onDisconnect`.

---

## 6. UI and screens

### 6.0 Rules

- New ClickGUI, screen, and HUD interfaces must use shared semantic UI tokens for the primary accent, neutral colors, text colors, spacing, and standard sizes. Do not duplicate existing neutral values as raw ARGB literals.
- Feature-specific accent colors may remain local but must be named and justified by their purpose.
- Implement recurring UI components such as panels, alerts, toggles, sliders, dropdowns, search fields, and text-field borders through shared renderers or widgets. Do not create a copy of an existing renderer; parameterize or extend the shared component.
- Interactive controls must have consistent normal, hover, active/selected, disabled, and keyboard-focus states. Disabled controls must not accept input and must be visibly dimmed.
- Prefer native Minecraft widgets or shared focusable widget abstractions. Do not represent focus exclusively through hover.
- A new configurable module is considered integrated only when all applicable locations have been maintained together: config default, `copy()`, normalization, working copy, `ConfigSection`, category, toggle/enabled mapping, its settings declaration, searchable description, runtime lifecycle, and HUD registration where applicable.
- Declare module settings only through the declarative settings model, in the module's category file under `settings/` (for example `settings/MiningSettings.kt`). Do not add per-module draw, bounds, or click code to the ClickGUI; add a new setting kind to the shared model when an existing one does not fit.
- Assign new modules to exactly one existing category. Islands group: `MINING`, `GARDEN`, `GALATEA`, `SAFARI`, `DUNGEON`. General group: `SKYBLOCK`, `VISUALS`, `CONTROLS`, `SOCIAL`, `SYSTEM`. A new category requires a deliberate UI decision beforehand.
- Use the Nebula tokens in `XclipsenUiTokens` and derive accent colors through `accentPalette(...)` from the configured `uiAccentColor`; do not hard-code the accent.
- Do not use emojis or Unicode symbols as icons. Use the pixel icons in `XclipsenIcons` or plain text.
- Every module requires a unique label and a searchable description. Interactions such as toggling and opening settings must remain visually understandable.
- Module settings (below its row in the list) may contain only genuinely changeable options such as toggles, sliders, selection fields, colors, or sounds. Do not display status-only, scope, type, or description cards in settings panels.
- If a module has no configurable options, it must not have an empty or purely informational settings panel; a click on its row only toggles it.
- Constrain settings panels, popups, and overlays to the current screen size, keep them within the window, and make larger content scissored and scrollable. All controls must remain accessible even in small windows.
- Sub-screens receive their parent explicitly and return consistently on Back, Close, or Escape. Purely local screens must not trigger unintended server packets or server-side container actions.
- Every mod screen except HUD rendering builds on `XclipsenNebulaSubScreen`: shared chrome, the menu tabs (or, for a screen that is no tab, the `Category › Module` breadcrumb with its back arrow), and footer action bar. Back, Done, and Escape return to the ClickGUI with the owning module selected, also when the screen was opened by a command; Escape closes an open popup first. Exception: the Macro Launcher, opened in game by its key, returns to the game.
- Sub-screen forms use the declarative settings kinds (`settingsForm { }`, drawn by `XclipsenSettingsPanel`); extend the model generically instead of drawing form rows by hand.
- Lists use `XclipsenNebulaList` with the shared rows, search, and scrolling.
- Destructive actions use the two-step confirm (a `DESTRUCTIVE` `FooterAction` or a `ButtonSetting` with a confirm label).
- Do not create screen-local copies of chrome, buttons, tabs, list rows, or popups; extend the shared pieces.
- Do not improvise new animations and timed UI states locally within a feature using custom time- or tick-based interpolation. Either preserve the existing immediate state change or use shared duration, delta, and easing helpers.

**Colors and sounds**

- Store persisted custom colors canonically as uppercase `#RRGGBB`.
- Implement parsing, normalization, RGB/ARGB conversion, alpha application, HSB conversion, and color mixing through a shared client-side color API. Do not introduce new local copies of `HEX_COLOR_PATTERN` or `parseColor`.
- Edit every color configurable in the ClickGUI exclusively through the shared global color-picker renderer. Do not implement feature-local color selections or different pickers.
- Model configurable UI sounds as related values for sound ID, volume, and pitch.
- Normalize and play sound IDs through `SoundCatalog`. Use the same searchable selection with preview in the ClickGUI for all configurable sounds.
- Edit every sound option configurable in the ClickGUI exclusively through the shared global sound-picker renderer. Do not implement feature-local sound lists or different selection interfaces.
- Preserve the existing limits for sound options: volume `0.0..2.0`, pitch `0.1..2.0`. Use hard-coded sounds only for effects that are intentionally not configurable.

### 6.1 Building blocks

- **Colours:** `XclipsenUiTokens.NEBULA_*` for surfaces, borders and text (`NEBULA_WINDOW`, `NEBULA_CARD`, `NEBULA_INPUT`,
  `NEBULA_POPUP`, `NEBULA_TEXT_PRIMARY/MUTED/DISABLED`, `NEBULA_DANGER`). The accent comes from
  `XclipsenUiTokens.accentPalette(config.uiAccentColor)` (cached, safe per frame): `.accent`, `.gradientEnd`, `.hover`,
  `.focus`, `.selectedSurface`, `.selectedBorder`. `.onAccent` (texts on it). Never hard-code the accent. No raw ARGB neutrals; a feature accent
  is a named, commented constant.
- **Sizes:** `SPACING_XS..XL`, `RADIUS_WINDOW/CARD/CONTROL/PILL`.
- **Shapes:** `XclipsenShapes.roundedRect`, `roundedRectGradient`, `roundedFrame`, `disc`, `ring`, `line`,
  `radialGlow` (allocation-free). Window and dimmed game: `XclipsenNebulaChrome.beginWindow`.
- **Controls:** `XclipsenNebulaControls.drawSwitch/drawSlider/drawSwatch/drawCell/drawCheckbox/drawFocus`. Popups in
  `XclipsenPickerWidgets` (`XclipsenColorPickerPopup`, `XclipsenSoundPickerPopup`, `XclipsenDropdownPopup`,
  `XclipsenSearchListPopup`) framed by `XclipsenPopupFrame`. Text fitting: `XclipsenNebulaChrome.trim`.
- **Icons:** `XclipsenIcons.draw(graphics, XclipsenIcon.MINING, x, y, tint)`. These are 9×9 masks in
  `assets/xclipsen/textures/gui/nebula_icons.png`, in enum order. A new icon is a new enum entry plus its mask in the
  atlas. No emojis or Unicode glyphs as icons.
- **Menu search:** `MenuEntries.all` lists what the search finds on the other tabs. A new page with entries of its own adds
  them there and selects one in `openEntry(key)`.
- **Motion:** only `XclipsenMotion` (`progress(start, STANDARD_MILLIS)`, `easeOutCubic`, `fade`, `lerpColor`). A start
  of `0L` means idle. Respect `uiAnimationsEnabled`.
- **Text:** player-facing strings are English (`EnglishMessagesTest`). MC 26.3 screens render in
  `extractRenderState(context: GuiGraphicsExtractor, …)`.

### 6.2 How a screen fits in

1. **Configuration first lives in the module's settings.** A sub-screen exists only for a collection of records (add,
   remove, reorder) or a canvas/editor (§0c). It belongs to exactly one module.
2. **Opened from a `button`** in that module's settings, never from a new top-level command. A `/xclipsen <feature>`
   shortcut may exist next to it (`/xclipsen profiles`; see §4 for the pending flag):

```kotlin
// settings/ControlsSettings.kt
button("Manage Profiles", description = "Create, edit and switch the activity profiles.") { context ->
	context.saveAndOpen { parent -> context.mod.openProfilesEditorScreen(parent) }   // saves the working copy first
}
```

3. **Back always leads to the ClickGUI.** Back, Done and Escape return to the Nebula ClickGUI with the owning module
   selected, also when a command opened the screen without a parent (the base then builds that ClickGUI). Escape
   closes an open popup first. A screen that is a menu tab (`menuTab = XclipsenMenuTab.…`) shows the
   tabs on top, and a click on another one saves and goes there; any other screen shows the breadcrumb
   `Category › Module`, taken from the `ConfigSection`. The one
   exception is the Macro Launcher (`MacroLauncherScreen`): its key opens it in game, so `backScreen()` returns its
   parent (the game).
4. **Local only.** No packets, no container clicks, no commands sent from a screen. The one exception (la, 2027-01-01) is
   "Warp there" in the Macros window: a click closes the window, and `MacroLauncher` then sends exactly one `/warp`.
5. **Save, then refresh the parent.** Edit your own copy, persist with `mod.saveAndApplyConfig(config)` inside
   `save(closing)`, and call `notifyParentConfigChanged()` so the ClickGUI reloads its working copy.

### 6.3 Building a sub-screen (`XclipsenNebulaSubScreen`)

Every mod screen except HUD rendering extends `XclipsenNebulaSubScreen` (`ircbridge/XclipsenNebulaSubScreen.kt`).
`ProfilesScreen.kt` is the reference implementation (its changes are pure functions in `ProfileEdits`); `WaypointScreen.kt` and `CustomEspScreen.kt` show trees and
drag, `DailiesScreens.kt` list modes, `XclipsenHudEditorScreen.kt` the full canvas, `minigame/ui/MatchScreen.kt` a
detail canvas without a list (game board, footer actions that appear by state). The base draws the
window, menu tabs or breadcrumb and back arrow, status line and footer bar, and handles scrolling, Tab/Shift-Tab focus,
hover/active/disabled states, the compact layout (below 420 px the list fills the window and the detail slides in as
a layer) and the motion gated by `uiAnimationsEnabled`. You supply data, a form and actions:

```kotlin
class ExampleScreen(parent: Screen?, mod: XclipsenIrcBridgeClient) :
	XclipsenNebulaSubScreen(parent, mod, ConfigSection.EXAMPLE, "Examples", listSearchHint = "Search examples...") {

	override fun footerActions() = listOf(
		FooterAction("Delete", XclipsenIcon.TRASH, XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			confirmLabel = "Confirm", confirmPrompt = { "Delete ${selected?.name}?" }) { deleteSelected() },
		FooterAction("Done", style = XclipsenNebulaChrome.ButtonStyle.PRIMARY) { onClose() },
	)

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		panel.setForm(item?.let { buildForm(it.key as Example) })   // keepState = true when only values changed
	}

	private fun buildForm(example: Example) = settingsForm {
		group("General") {
			text("Name", { example.name }, { _, value -> example.name = value })   // setters edit your object
			toggle("Enabled", { example.enabled }, { _, value -> example.enabled = value })
			note({ validationIssue(example) }, { it != null })                       // one-line hint, red on error
			paragraph { example.about }                                              // a longer text, wrapped to the column
			actions(ChipAction({ "Play" }) { play() }, ChipAction({ "Remove" }, danger = true) { remove() })   // small buttons in one line
		}
	}

	override fun save(closing: Boolean): Boolean { /* persist, then */ notifyParentConfigChanged(); return true }
}
```

| Piece | API |
|---|---|
| List pane | `list` (`XclipsenNebulaList`): `list.setItems(items)` with `Item(key)` (title, subtitle, `subtitleError`, marker, `markerColor`, tooltip, `itemIcon` (a 16px `ItemStack`), `keywords` (extra lower-case search text, e.g. the parent's name)); `selectItem(item, open)`; optional search via `listSearchHint`; `hasList = false` for a form-only screen |
| Search | Ctrl+F focuses it; in the field Escape clears the query, Enter or Down hand the focus to the list (selecting the first match). A search keeps the tree readable: a parent stays for a matching child, a matching parent keeps its children. `list.query()`, `visibleItems()`, `firstVisible()`; `onListSearchChanged()` runs after a query change, e.g. to rebuild the rows with every group expanded. Page Up/Down move the focused list's selection by a page |
| Tree rows | `Item.depth` (0/1), `expanded` (chevron), `check` (`XclipsenNebulaControls.Check` ON/OFF/PARTIAL), `swatch` (RGB), `dimmed`; hooks `onListExpand` (chevron, Left/Right), `onListCheck` (checkbox, Space) |
| Drag to reorder | rows with the same `Item.dragScope` can be dragged (insertion line, edge scrolling); the drop calls `onListReorder(item, toIndex)`. An `Item.freeDrag` row can be dropped between any two visible rows: `onListDrop(items, slot, copy)` gets the slot in `list.visibleItems()` and decides from the rows around it, e.g. which category a rule lands in (`CustomEspScreen`). `startListDrag(item, click)` starts such a drag from outside the list, e.g. from a result of the ESP finder. With `list.colorDrag` a swatch can be dragged onto another row (`onListColor(from, to)`) |
| Several rows | `list.multiSelect = true`: Ctrl+click, Shift+click and Ctrl+A mark rows of one level (`list.marked()`, also for a single selection; `list.mark(rows)` after a move). `onListMarksChanged()` shows a shared form, `onListDelete()` is the Delete key, `onListDrop(items, slot, copy)` gets every dragged row (`copy` with Alt), and `list.snapSlot` moves a drop line to where the row may go (`list.blockSlot` for whole groups). A held press on a checkbox wipes over others: `onListCheck` per row, then `onListChecked()` once, so it can be one undo step (`isChecking()`). `UndoHistory` keeps the steps (`WaypointScreen`, `CustomEspScreen`) |
| Drag between list and canvas | a row dragged onto the canvas goes to `DetailCanvas.takeDrag(lead, click)`; the canvas hands a drag of its own over with `dragToList(item, click)` as soon as the pointer reaches the list, which then drops it through `onListDrop` (`WaypointScreen` and `WaypointMapView`) |
| Chips onto a row | a chip or key of a `draggable` row can be dragged onto a row of the list: `onChipDrop(option, to, copy)` gets what the chip stands for and `copy` with Alt (`ProfilesScreen`: an island, a macro, a key or a command onto another profile) |
| Window size and dividers | `XclipsenMenuGrips` holds the draggable edges, corners and dividers of every menu window; the sizes live in `BridgeConfig.menuLayout` under the keys of `MenuDimension`. A new divider is one `addDivider` in `layoutDividers` plus a `MenuDimension` with its range |
| Undo | `onUndo(redo)` for Ctrl+Z, Ctrl+Y and Ctrl+Shift+Z by the letter on the keyboard layout. `UndoHistory` keeps the steps; `WaypointScreen` saves every finished change at once (`changed()`), fields and sliders a moment after the last one (`markChanged()`), so it has neither Discard nor a confirmation for Delete. `EditSteps` bundles both for a screen whose state is one value: `changed(delay)` after a change, `tick`, `flush` on close, `step(redo)` (`ProfilesScreen`, `CustomEspScreen`). Where the mod changes the same state while the screen is open (chat ticks off dailies), a step holds only what the player changed: `DailiesUndo` |
| Right-click menus | `onListContextMenu(item, x, y)` (the row is selected first) and `openContextMenu(x, y, entries)` with the shared `XclipsenContextMenu` (`Action(label, enabled, danger, checked)`, `Separator`); it takes every click, scroll and key while open and Escape closes it first. `pressFooterAction(action)` arms a two-step footer action from a menu |
| Field on top | constructor `topFieldHint`: `topField`, a text field across the window above the list and the detail; read it in `tick` and take its keys in `handleKey`. `CustomEspScreen` shows results for it in a `detailCanvas()` (`EspFinderCanvas`) while it is in use |
| Canvas | `detailCanvas()` returns a `DetailCanvas` (draw with the accent palette, mouse events, `busy()`) shown in the detail pane instead of the form, e.g. the waypoint map; set the form to null meanwhile. `detailArea()` is its rectangle. With the constructor flag `canvasAbove` the canvas stays visible above the form, with the list beside both, or all three stacked in a narrow window (`WaypointScreen`); `isSplit()` tells whether the window has the room, otherwise canvas and form share the pane as before. Call `relayout()` when the canvas appears or goes |
| Full canvas | `fullCanvas = true` (with `hasList = false`): no window and no list; the canvas covers the whole screen over the faintly dimmed game, and the header and footer float as glass panels centred at the top and bottom that hide while `DetailCanvas.busy()` (e.g. during a drag). With a `menuTab` the floating header is the tab bar of the menu. `XclipsenHudEditorScreen` is the user |
| List header tools | `listTools()`: `ListTool(icon, tooltip, enabled) { … }` (move up/down, add) and `listCaption()`. A tool with a `label` is a button in a second header row, `caption = true` makes the caption itself the button (the island choice of `WaypointScreen`). `singleLineList = true` puts title, marker and subtitle of a row on one line |
| Detail pane | `panel` (`XclipsenSettingsPanel`, the same renderer as the ClickGUI): `panel.setForm(settingsForm { … }, keepState)`; all setting kinds from §2.5 plus `note` and `caption`; `text(…, onSubmit = { … })` runs on Enter in the focused field (e.g. apply a typed duration). `panel.reload()` recreates the text fields after your code rewrote their values (e.g. a kind switch), `panel.focusTextLater(setting)` focuses a field (e.g. the name of a new entry), `panel.onValueChanged()` after a button changed values the form shows |
| Footer | `footerActions()`: `FooterAction(label, icon, style = PRIMARY / SECONDARY / DESTRUCTIVE, tooltip, confirmLabel, confirmPrompt, enabled, selected, visible, confirmGuardMillis, confirmTimeoutMillis) { … }`; destructive actions always get a `confirmLabel` (two-step); `selected` marks a view switch (Map, Share) as active; `visible` hides a button that does not apply (the footer lays out again when it changes); `confirmGuardMillis` ignores the confirming press that soon after arming (a double click), `confirmTimeoutMillis` disarms by itself (the match screen's Resign). `label` may change, e.g. "Invites (2)"; `disarmFooterAction()` drops an armed action when the situation changed. Settings buttons (`button(…)`) take the same `confirmGuardMillis` and `confirmTimeoutMillis` |
| Status | `setStatus(message, error, prompt)`, `setIdleStatus`, `clearStatus`, `setSubtitle` |
| Cards | `hasList = false` and a `DetailCanvas` that lays out once and draws from it, e.g. `MacroCanvas`: what every card says is a pure `MacroCard`, and presses come back to `MacroLauncherScreen` |
| Hooks | `onListSelect`, `onListActivate` (Enter / double-click on the same row), `onFormValueChanged`, `handleKey`, `emptyDetailText`, `emptyListText`, `detailTitle` (the compact layer's title), `onDetailClosed`, `backScreen()` (where Back and Escape lead; the minigame screens return to the hub) |
| Layout | `openDetail()`, `closeDetail()`, `isCompact()`, `isDetailOpen()`, `hasKeyboardFocus()`, `clearKeyboardFocus()`; Escape closes the compact layer before the screen |

One screen with views beats a chain of sub-screens: `WaypointScreen.kt` shows the map with the selection's form below it, or
an import/export form in the same place, and module-wide options
live in the module's ClickGUI settings, not in a separate Options screen. `CustomEspScreen.kt` does the same for its
templates and nearby skins (former sheets), `DailiesScreen` (`DailiesScreens.kt`) switches the list between the
overview and Choose mode.

Rules (§6.0): no screen-local copies of chrome, buttons, tabs, list rows or popups; if something is
missing, extend `XclipsenNebulaChrome`, `XclipsenNebulaList`, `XclipsenSettingsPanel` or the settings model. Add a
screenshot provider for every new screen (§8) and look at the PNGs before opening the PR.

---

## 7. Performance in practice

| Pattern | Where to copy it from |
|---|---|
| Tick throttling: `if (++tickCounter < UPDATE_INTERVAL_TICKS) return` | `PickaxeAbilityCooldownFeature` (5 ticks), `LocationTracker` (20) |
| Budgeted world scans: N chunks per tick instead of the whole world | `CustomEspFeature` (`BLOCK_SCAN_BUDGET_CHUNKS`) |
| Render reads caches only: detections and island flags are computed on tick | `CorpseEspFeature` (via `FrozenCorpseDetector`), `PickaxeAbilityCooldownFeature` |
| One entity list per tick, shared by features | `handleEndTick` → `DuplicoEspFeature.onTick(client, safariEntities)` |
| HUD text layout rebuilt only on change | `PickaxeAbilityCooldownHudElement.updateLayout` |
| Interpolated positions | `XclipsenWorldRenderUtils.interpolatedPosition(entity, partialTick)` |
| World geometry buffers | `XclipsenGeometryBuffers().begin(context)` |
| UI: layouts cached per size/selection/value, labels cached on `SettingsRow`, search index built once | `XclipsenNebulaScreen`, `SettingsLayout` |

Not allowed in render callbacks or `shouldDraw`: list or `Component` allocation, `String.format`, regexes, sorting,
item copies, world or entity scans.

---

## 8. Testing and validation

| Command | Does | Uploads to `privat`? |
|---|---|---|
| `./gradlew test` (`--tests …` for some) | JUnit tests in `src/test` (benchmarks excluded) | no |
| `./gradlew jar -PskipUpload` | CI-equivalent build: the check before a merge | no |
| `./gradlew build -PskipUpload` | all unit tests + jar; runs every night on `main` | no |
| `./gradlew jar` (or `build`) without the flag | the same build, signed and uploaded (`uploadPrivateBuild`): only when la should try it, from current `origin/main` | **yes** (skipped with `CI` set or without secrets; aborts when the commit lacks `origin/main`) |

- **Unit tests:** `src/test/kotlin/de/xclipsen/ircbridge/<package>/…Test.kt`, JUnit 5 + `kotlin.test`, pure logic, no
  client. Good models: `settings/SettingsModelTest.kt`, `settings/SettingsLayoutTest.kt`. Put parsing, rules and
  state machines in plain functions so they can be tested.
- **Headless screenshots** (`docs/testing.md`): `scripts/client-screenshots.sh nebula-mining` (or `all`, `list`). For a
  new module, add a `screens.register(...)` target to `src/gametest/.../NebulaScreenshots.kt` (it selects category and
  module through `uiLastCategory`/`uiLastSection`). For a new screen, add a provider and list it under
  `xclipsen-screenshots` in `src/gametest/resources/fabric.mod.json`. Names use `a-z0-9-`; set `needsWorld = true`
  if the screen needs a player; no network, no packets. The script needs ~3 GB free RAM and takes the Gradle lock.
- **Fake Hypixel:** `./gradlew runTestmodClient` (`src/testmod`, Galatea and Hub only).
- **Manual, in-game (la):** mixins, world rendering, real Hypixel detection, island gating, HUD in game, GUI scales 1–4
  and small windows. A green `jar` is not an in-game test; say what was not checked.
- **Promotion:** `privat` → `dev` → `stable` only on la's explicit word (`AGENTS.md` → Loader and Release Channels).

---

## 9. Before you open a PR

- [ ] la confirmed the islands; you chose extend vs. new module and the category per §0.
- [ ] Feature object gates on config + `LocationTracker`, clears state when gated off.
- [ ] Wired into `onTick`/events, `resetPlayerRuntimeState`, `applyConfigToFeatures` and `CLIENT_STOPPING` as needed.
- [ ] Every new `BridgeConfig` field: default, `copy()` (deep), `BridgeConfigManager.normalized()`, shared or
      `ACCOUNT_FIELDS`, `adoptLiveRuntimeState` if changed at runtime, migration + backup if renamed.
- [ ] `ConfigSection`: unique label, player-facing searchable description, category, enabled getter/setter,
      `hasSettings`.
- [ ] Settings declared in `settings/<Category>Settings.kt`, in its `modules` list; only changeable options;
      `normalize { }` where needed.
- [ ] HUD element: stable id, `isEnabled`/`shouldDraw`, sample data, plain text with shadow, in `XclipsenHudManager.elements`.
- [ ] Commands under `/xclipsen`, `dev <feature> status`, bounded arguments, `confirm` for destructive actions.
- [ ] Network off the client thread, results via `client.execute` + `ClientSessionLifecycle`, right backend, no secrets.
- [ ] UI: Nebula tokens and `accentPalette`, shared widgets, no raw neutrals, no emoji, English text, `XclipsenMotion` only.
- [ ] No per-frame allocation; detection cached on tick intervals.
- [ ] `./gradlew jar -PskipUpload` and the tests that fit the change green, screenshot target added for UI changes, manual checks listed in the PR.
- [ ] Only if la should try it in game: after the merge one `./gradlew jar` from `origin/main` (uploads to `privat`), then tell la the version.
- [ ] README/CHANGELOG updated and one `RELEASE_NOTES.md` line added for player-visible changes; `docs/nebula-ui-plan.md` markers kept current
      if you worked on it.

---

## 10. Known gaps (read before trusting a rule blindly)

- Most features own an unbounded `Executors.newSingleThreadExecutor`. There is no shared bounded executor yet; use the
  bounded pattern from §5 for new code.
