package de.xclipsen.ircbridge

/**
 * The ClickGUI modules: label, searchable description, category, whether the module has settings, and its module
 * switch. The persisted `uiLastSection` holds the enum name.
 */
internal enum class ConfigSection(
	val label: String,
	val description: String,
	val category: ConfigCategory,
	val hasSettings: Boolean = true,
	private val enabledGetter: ((BridgeConfig) -> Boolean)? = null,
	private val enabledSetter: ((BridgeConfig, Boolean) -> Unit)? = null,
) {
	INTERFACE("Interface", "Accent color and animations of the Xclipsen screens.", ConfigCategory.SYSTEM),
	IRC_BRIDGE("IRC Bridge", "IRC server, auth, polling, and message format.", ConfigCategory.SOCIAL, enabledGetter = { it.ircBridgeEnabled }, enabledSetter = { c, v -> c.ircBridgeEnabled = v }),
	CHAT("Chat", "Client-side chat cleanup and message hiders.", ConfigCategory.SOCIAL, enabledGetter = { it.chatModuleEnabled }, enabledSetter = { c, v -> c.chatModuleEnabled = v }),
	HIDEONLEAF_HELPER("Hideonleaf Helper", "Shulker glow, tracers and Hideonleaf fight alerts.", ConfigCategory.GALATEA, enabledGetter = { it.hideonleafHelperEnabled }, enabledSetter = { c, v -> c.hideonleafHelperEnabled = v }),
	HIDEONLEAF_MACRO("Hideonleaf Macro", "Bot that hunts Hideonleaf shulkers on Galatea: etherwarp routes, bullet fights, lobby hops, and a profit HUD (shards, coins, kills and Hunting XP per hour). Start with the keybind or /xclipsen hideonleaf start.", ConfigCategory.GALATEA, enabledGetter = { it.hideonleafMacroEnabled }, enabledSetter = { c, v -> c.hideonleafMacroEnabled = v }),
	FORAGING_CLEANUP("Foraging Cleanup", "Hides campfire smoke particles everywhere and the floating wood and leaf blocks of chopped Galatea and Torrhus Canyon trees (fig, mangrove), like SkyHanni's Clean Tree View.", ConfigCategory.GALATEA, enabledGetter = { it.foragingCleanupModuleEnabled }, enabledSetter = { c, v -> c.foragingCleanupModuleEnabled = v }),
	SVEN_SOLVER("Sven 5 Solver", "Highlights your Packmaster Soul or the Alpha Chief it possesses during a Sven Packmaster V fight on Galatea: a glowing outline, a box and a tracer on the wolf to hit.", ConfigCategory.GALATEA, enabledGetter = { it.svenSolverModuleEnabled }, enabledSetter = { c, v -> c.svenSolverModuleEnabled = v }),
	FLOOR_DROP_ESP("Floor Drop ESP", "Highlights floor drops made from three grouped string displays on Galatea, Torrhus Canyon, and the Safari.", ConfigCategory.SAFARI, enabledGetter = { it.floorDropEspModuleEnabled }, enabledSetter = { c, v -> c.floorDropEspModuleEnabled = v }),
	DUPLICO_ESP("Duplico ESP", "Highlights disguised Duplicos in Safari using the global Safari ESP mode.", ConfigCategory.SAFARI, enabledGetter = { it.duplicoEspModuleEnabled }, enabledSetter = { c, v -> c.duplicoEspModuleEnabled = v }),
	HIDEYHO_ESP("Hideyho ESP", "Highlights named Hideyho player entities in Safari using the global Safari ESP mode.", ConfigCategory.SAFARI, enabledGetter = { it.hideyhoEspModuleEnabled }, enabledSetter = { c, v -> c.hideyhoEspModuleEnabled = v }),
	AUTO_SPRINT("Auto Sprint", "Automatically starts sprinting while moving forward.", ConfigCategory.CONTROLS, enabledGetter = { it.autoSprintModuleEnabled }, enabledSetter = { c, v -> c.autoSprintModuleEnabled = v }),
	TIME_CHANGER("Time Changer", "Client-side world time presets.", ConfigCategory.VISUALS, enabledGetter = { it.timeChangerEnabled }, enabledSetter = { c, v -> c.timeChangerEnabled = v }),
	AUCTION_HOUSE("Auction House", "Copies BIN underbids and tracks High Class Dice LBIN sell signals.", ConfigCategory.SKYBLOCK, enabledGetter = { it.auctionHouseModuleEnabled }, enabledSetter = { c, v -> c.auctionHouseModuleEnabled = v }),
	SLAYER("Slayer", "Slayer helpers including Blaze boss phase displays and Autopet spawn announcements.", ConfigCategory.SKYBLOCK, enabledGetter = { it.slayerModuleEnabled }, enabledSetter = { c, v -> c.slayerModuleEnabled = v }),
	MOUSEMAT("Mousemat", "Locks camera rotation after a Squeaky Mousemat snap in your own Garden and again after warping back into it; unlocks on leaving the ground, Plot or Barn teleports, or optionally changing the hotbar slot after the first three seconds. Optional Farming Keybinds remap attack, use item, movement, jump and sneak keys in the Garden while holding a farming tool, Squeaky Mousemat or empty hand with Sun's Grasp, like SkyHanni's custom keybinds.", ConfigCategory.GARDEN, enabledGetter = { it.mousematModuleEnabled }, enabledSetter = { c, v -> c.mousematModuleEnabled = v }),
	PEST_TIMER("Pest Timer", "Pings shortly before pests can spawn again in your own Garden with a PEST SWAP title countdown, alerts with sound and title when pests spawn, and shows a pest cooldown HUD, with a custom cooldown, a Finnegan toggle, and an optional repeat until you open the Loadouts menu.", ConfigCategory.GARDEN, enabledGetter = { it.pestTimerModuleEnabled }, enabledSetter = { c, v -> c.pestTimerModuleEnabled = v }),
	DAILIES("Dailies", "Track SkyBlock dailies and cooldown tasks (Fetchur, Puzzler, commissions, Crimson quests, Garden timers, Honeyhives): enable the ones you do, see what is open, get ready reminders and a HUD.", ConfigCategory.SKYBLOCK, enabledGetter = { it.dailiesModuleEnabled }, enabledSetter = { c, v -> c.dailiesModuleEnabled = v }),
	AUTO_SET_SPAWN("Auto Set Spawn", "Runs /setspawn in your own Garden before a command like /warp hub takes you off the island and when Hypixel announces a server restart, so /warp garden brings you back to where you left. Optionally only in the Garden plots and at the heights (Y levels) you pick, where you farm: everywhere else the spawn is not set and /setspawn or /sethome is held back.", ConfigCategory.GARDEN, enabledGetter = { it.autoSetSpawnModuleEnabled }, enabledSetter = { c, v -> c.autoSetSpawnModuleEnabled = v }),
	VISITOR_HELPER("Visitor Helper", "Checks unlocked Garden visitors in the Logbook and guides to missing Visitor NPCs with ESP and tracers on every NPC island. Clicking an NPC hides its markers. Open each Logbook page to sync; unread visitors remain unknown.", ConfigCategory.GARDEN, enabledGetter = { it.visitorHelperModuleEnabled }, enabledSetter = { c, v -> c.visitorHelperModuleEnabled = v }),
	COMMISSIONS("Commissions", "On the mining islands: a HUD with your commissions, their progress and the Mithril or Titanium still missing, outlines of the blocks the active Mithril/Titanium commissions need, Mineshaft Portals in the Glacite Tunnels marked with a box and tracer, the Next Block Advisor following those commissions, and an optional auto-claim of finished commissions while /commissions is open.", ConfigCategory.MINING, enabledGetter = { it.commissionsModuleEnabled }, enabledSetter = { c, v -> c.commissionsModuleEnabled = v }),
	MINING_SPREAD("Mining Spread", "Records which blocks Mining Spread breaks around the mined block on the mining islands, briefly marks the last spread, and highlights the neighbours most likely to break at your Mining Spread, and can recommend the next ore block that breaks the most blocks. /xclipsen miningspread stats shows the analysis.", ConfigCategory.MINING, enabledGetter = { it.miningSpreadModuleEnabled }, enabledSetter = { c, v -> c.miningSpreadModuleEnabled = v }),
	CORPSE_ESP("Corpse ESP", "Highlights Glacite Mineshaft corpses by armor-stand helmet ID.", ConfigCategory.MINING, enabledGetter = { it.corpseEspModuleEnabled }, enabledSetter = { c, v -> c.corpseEspModuleEnabled = v }),
	CH_SCANNER("CH Scanner", "Crystal Hollows structure scanner: marks King, Queen, City, Temple, Bal, the Mines of Divan with its gold height and how much hardstone under the gold is broken, Corleone, Key Guardian, Xalx, Pete, Odawa, Fairy Grottos, the Golden Dragon nest and Worm Fishing with box, label, chat line and title.", ConfigCategory.MINING, enabledGetter = { it.chScannerModuleEnabled }, enabledSetter = { c, v -> c.chScannerModuleEnabled = v }),
	WAYPOINTS("Waypoints", "Manages Skyblocker-compatible island waypoints, ordered routes, etherwarp waypoints, imports, and chat waypoints. Open the editor from its settings.", ConfigCategory.VISUALS, enabledGetter = { it.waypointsModuleEnabled }, enabledSetter = { c, v -> c.waypointsModuleEnabled = v }),
	CUSTOM_ESP("Custom ESP", "Highlights Hypixel mobs, names, mobs, players, dropped items, blocks, and displays with simple island-aware rules. Open the rule editor from its settings.", ConfigCategory.VISUALS, enabledGetter = { it.espModuleEnabled }, enabledSetter = { c, v -> c.espModuleEnabled = v }),
	MOB_MODEL("Mob Model", "Replaces the player model client-side with any living mob model and syncs it through the backend.", ConfigCategory.VISUALS, enabledGetter = { it.mobModelModuleEnabled }, enabledSetter = { c, v -> c.mobModelModuleEnabled = v }),
	CROSSHAIR("Crosshair", "Overrides the vanilla or texturepack crosshair with a custom editable grid.", ConfigCategory.VISUALS, enabledGetter = { it.customCrosshairModuleEnabled }, enabledSetter = { c, v -> c.customCrosshairModuleEnabled = v }),
	INVENTORY_PREVIEW("Inventory Preview", "Shows your inventory as a HUD element with optional armor slot rendering.", ConfigCategory.VISUALS, enabledGetter = { it.inventoryPreviewModuleEnabled }, enabledSetter = { c, v -> c.inventoryPreviewModuleEnabled = v }),
	SPOTIFY_LYRICS("Spotify Lyrics", "Now playing in Spotify, through Spotifast, as a card on SkyBlock: cover, title, progress and synced lyrics (Songtext) that scroll with the music (Musik). Toggle key under Controls › Xclipsen.", ConfigCategory.VISUALS, enabledGetter = { it.spotifyLyricsModuleEnabled }, enabledSetter = { c, v -> c.spotifyLyricsModuleEnabled = v }),
	PROFILES("Profiles", "Switches command and safe Loadouts-menu keybind sets for SkyBlock activities.", ConfigCategory.CONTROLS, enabledGetter = { it.profilesModuleEnabled }, enabledSetter = { c, v -> c.profilesModuleEnabled = v }),
	MACRO_LAUNCHER("Macro Launcher", "Press B on SkyBlock: one click in the list starts or stops a macro.", ConfigCategory.CONTROLS, hasSettings = false, enabledGetter = { it.macroLauncherModuleEnabled }, enabledSetter = { c, v -> c.macroLauncherModuleEnabled = v }),
	MINIGAMES("Minigames", "Board games and puzzles in /xclipsen game: play against the computer any time; enabled, it also signs in with your Minecraft account (no Discord link needed) for online invites, lobbies and matches against other Xclipsen mod users on any server (playing from a website is planned), with invite chat buttons and game sounds.", ConfigCategory.SOCIAL, enabledGetter = { it.minigamesOnline }, enabledSetter = { c, v -> c.minigamesOnline = v }),
	ITEM_UPDATE_FIX("Item Update Fix", "Keeps bow use and drill mining stable across server inventory updates without sending packets.", ConfigCategory.SKYBLOCK, hasSettings = false, enabledGetter = { it.itemUpdateFixModuleEnabled }, enabledSetter = { c, v -> c.itemUpdateFixModuleEnabled = v }),
	GUI_SCANNER("GUI Scanner", "Exports the currently open SkyBlock container as an AI-readable JSON report.", ConfigCategory.SYSTEM, hasSettings = false, enabledGetter = { it.guiScannerModuleEnabled }, enabledSetter = { c, v -> c.guiScannerModuleEnabled = v }),
	SHIZO_PACK_COMPATIBILITY("Shizo Pack Compatibility", "Prevents Shizo's duplicate Hypixel pack from overriding standalone PackDisabler.", ConfigCategory.SYSTEM, hasSettings = false, enabledGetter = { it.shizoPackCompatibilityModuleEnabled }, enabledSetter = { c, v -> c.shizoPackCompatibilityModuleEnabled = v }),
	SILENT_DISCONNECT("Silent Disconnect", "Sets your Hypixel status offline on disconnect and restores it on rejoin.", ConfigCategory.SOCIAL, hasSettings = false, enabledGetter = { it.silentDisconnectModuleEnabled }, enabledSetter = { c, v -> c.silentDisconnectModuleEnabled = v }),
	CHIMERA_DROP("Chimera Drop", "Shows the Totem-style screen effect when a Chimera book drops.", ConfigCategory.SKYBLOCK, enabledGetter = { it.chimeraBookDropEffectsModuleEnabled }, enabledSetter = { c, v -> c.chimeraBookDropEffectsModuleEnabled = v }),
	M5("M5", "Livid finder, Ice Spray timer, and Rag Axe alert for Master Mode Floor 5.", ConfigCategory.DUNGEON, enabledGetter = { it.m5ModuleEnabled }, enabledSetter = { c, v -> c.m5ModuleEnabled = v }),
	DUNGEON_AUTOKICK("Dungeon AutoKick", "Odin-style Party Finder stats and requirement-based autokick using the Xclipsen backend.", ConfigCategory.DUNGEON, enabledGetter = { it.dungeonAutoKickModuleEnabled }, enabledSetter = { c, v -> c.dungeonAutoKickModuleEnabled = v }),
	PICKAXE_COOLDOWN("Pickaxe Cooldown", "Mining ability cooldown HUD, alerts, and Pickobulus surface-block helper.", ConfigCategory.MINING, enabledGetter = { it.pickaxeAbilityCooldownModuleEnabled }, enabledSetter = { c, v -> c.pickaxeAbilityCooldownModuleEnabled = v }),
	FIRE_FREEZE("Fire Freeze", "SkyHanni-style Fire Freeze timers, circle, mob boxes, and refreeze alert.", ConfigCategory.SKYBLOCK, enabledGetter = { it.fireFreezeModuleEnabled }, enabledSetter = { c, v -> c.fireFreezeModuleEnabled = v }),
	MINESHAFT_AUTOWARP("Mineshaft AutoWarp", "Auto-requests lead and party-warps when configured corpse counts are found; can invite listed friends and warp each one in.", ConfigCategory.MINING, enabledGetter = { it.mineshaftAutoWarpModuleEnabled }, enabledSetter = { c, v -> c.mineshaftAutoWarpModuleEnabled = v }),
	DEPLOYBLE("Deployble", "Alerts when your deployable items are about to expire.", ConfigCategory.SKYBLOCK, hasSettings = false, enabledGetter = { it.deploybleModuleEnabled }, enabledSetter = { c, v -> c.deploybleModuleEnabled = v }),
	EXPERIMENTS("Experimentation", "Taunahi-style auto experiments: Chronomatron, Ultrasequencer and Superpairs solvers plus a table macro (/xclipsen experiments start) and a profit tracker HUD (drops, Enchanting Exp, costs). Private Island only.", ConfigCategory.SKYBLOCK, enabledGetter = { it.experimentationTableModuleEnabled }, enabledSetter = { c, v -> c.experimentationTableModuleEnabled = v }),
	DOOR("Door", "Turns the disappearing blocks behind Mort into local barrier blocks using relative offsets.", ConfigCategory.DUNGEON, enabledGetter = { it.dungeonDoorModuleEnabled }, enabledSetter = { c, v -> c.dungeonDoorModuleEnabled = v }),
	RED_VIGNETTE("Red Vignette", "Matches Devonian's client-side click fix for the red vignette.", ConfigCategory.DUNGEON, enabledGetter = { it.dungeonRedVignetteModuleEnabled }, enabledSetter = { c, v -> c.dungeonRedVignetteModuleEnabled = v }),
	STATUS("Status", "Updates, update channel (stable, dev, privat), release notes, config path and backend state.", ConfigCategory.SYSTEM),
	;

	val toggleable: Boolean get() = enabledGetter != null
	fun isEnabled(config: BridgeConfig): Boolean = enabledGetter?.invoke(config) ?: true
	fun toggle(config: BridgeConfig) = enabledSetter?.invoke(config, !isEnabled(config))

	companion object {
		/** The module id stored in `uiLastSection` when it names a ClickGUI module, else empty. */
		fun normalizedId(id: String?): String {
			val candidate = id?.trim().orEmpty()
			if (candidate.isEmpty()) return ""
			return entries.firstOrNull { it.name.equals(candidate, ignoreCase = true) }?.name.orEmpty()
		}
	}
}
