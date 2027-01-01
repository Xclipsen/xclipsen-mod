package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.travel.LearnedWarp
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import de.xclipsen.ircbridge.autominer.RouteOre
import de.xclipsen.ircbridge.autominer.AutoMinerTargets
import de.xclipsen.ircbridge.effects.EffectLevels
import de.xclipsen.ircbridge.effects.EffectSet
import de.xclipsen.ircbridge.fairysouls.FairySoulProfile
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.minigame.client.MinigameProgress
import de.xclipsen.ircbridge.mobkill.MobKillingRule
import de.xclipsen.ircbridge.spotify.SpotifyLyricsOptions

class BackendLinkCompleteRequest {
	@JvmField var code: String = ""
}

class BackendMinecraftAccount {
	@JvmField var uuid: String = ""
	@JvmField var name: String = ""
}

class BackendLinkCompleteResponse {
	@JvmField var linked: Boolean = false
	@JvmField var credential: String = ""
	@JvmField var expiresAt: Long = 0L
	@JvmField var discordUserId: String = ""
	@JvmField var account: BackendMinecraftAccount = BackendMinecraftAccount()
	@JvmField var error: String = ""
}

class BackendLinkStatusResponse {
	/** A Discord link exists (IRC needs one); [authenticated] alone means the mod credential is valid. */
	@JvmField var linked: Boolean = false
	@JvmField var authenticated: Boolean = false
	@JvmField var discordUserId: String = ""
	@JvmField var discordDisplayName: String = ""
	@JvmField var playerName: String = ""
	@JvmField var error: String = ""
	@JvmField var minecraftUsernames: MutableList<String> = mutableListOf()
	@JvmField var account: BackendMinecraftAccount = BackendMinecraftAccount()
	@JvmField var credentialExpiresAt: Long = 0L
}

class BackendMessage {
	@JvmField var id: Long = 0L
	@JvmField var source: String = "discord"
	@JvmField var user: String = ""
	@JvmField var content: String = ""
	@JvmField var title: String = ""
	@JvmField var eventKey: String = ""
}

class BackendMessagesResponse {
	@JvmField var messages: MutableList<BackendMessage> = mutableListOf()
}

class BackendOutgoingMessage {
	@JvmField var type: String = "chat"
	@JvmField var playerName: String = ""
	@JvmField var message: String = ""
	@JvmField var forwardedPlayerName: String = ""
}

class BackendStatusSnapshot(
	@JvmField val state: String,
	@JvmField val lastHttpStatus: Int,
	@JvmField val lastSuccessAt: Long,
	@JvmField val lastPollAt: Long,
	@JvmField val lastMessageAt: Long,
	@JvmField val lastError: String,
)

class BridgeConfig {
	@JvmField var backendBaseUrl: String = "https://api.xclipsen.de"
	@JvmField var minigameBackendBaseUrl: String = "https://api.xclipsen.de"
	@JvmField var devModeEnabled: Boolean = false
	@JvmField var devBackendBaseUrl: String = BridgeConfigManager.DEFAULT_DEV_BACKEND_BASE_URL
	@JvmField var ircServerBaseUrl: String = "http://127.0.0.1:8765"
	@JvmField var backendAuthToken: String = "change-me"
	@JvmField var backendPollIntervalMs: Long = 2000L
	@JvmField var checkForUpdatesEnabled: Boolean = true
	@JvmField var autoUpdateEnabled: Boolean = true
	/** Status module: post the running version's release notes in chat once per connection on joining Hypixel SkyBlock. */
	@JvmField var releaseNotesOnJoinEnabled: Boolean = true
	@JvmField var linkedDiscordDisplayName: String = ""
	@JvmField var ircCommandFormat: String = "[IRC] <%player%> %message%"
	@JvmField var ircBridgeEnabled: Boolean = false
	@JvmField var coopChatRelayEnabled: Boolean = false
	@JvmField var chatModuleEnabled: Boolean = false
	@JvmField var chatImplosionHiderEnabled: Boolean = true
	@JvmField var hideonleafHelperEnabled: Boolean = false
	@JvmField var shulkerGlowEnabled: Boolean = true
	@JvmField var shulkerGlowColorHex: String = "#36C5F0"
	@JvmField var shulkerProjectileGlowColorHex: String = "#FF4D4D"
	@JvmField var shulkerTracerLineEnabled: Boolean = true
	@JvmField var shulkerTracerLineMode: Int = 1
	@JvmField var shulkerTracerLineColorHex: String = "#36C5F0"
	@JvmField var shulkerTracerLineWidth: Float = 2.0f
	@JvmField var hideonleafLostFightAlertEnabled: Boolean = true
	@JvmField var hideonleafShareDataEnabled: Boolean = true
	@JvmField var hideonleafLostFightAlertSoundId: String = "minecraft:block.note_block.pling"
	@JvmField var hideonleafLostFightAlertSoundVolume: Float = 1.0f
	@JvmField var hideonleafLostFightAlertSoundPitch: Float = 1.5f
	/** Draws the Hideonleaf macro's planned route; part of the Hideonleaf Macro module (JSON name kept from the bot). */
	@JvmField var hideonleafBotShowPath: Boolean = true
	@JvmField var hideonleafMacroEnabled: Boolean = false
	@JvmField var hideonleafMacroAutoWarpToGalatea: Boolean = true
	/** "Profile on Start": the Profiles profile id activated on every start (blank: keep the current one). */
	@JvmField var hideonleafMacroStartProfileId: String = ""
	/** "Loadout on Start": the Loadouts page-one slot 1..12 equipped before every start (0: none). */
	@JvmField var hideonleafMacroStartLoadoutSlot: Int = 0
	/** "Disable Jump Boost": a start with Jump Boost active first switches off Jump Boost and Rabbit in /boostercookie. */
	@JvmField var hideonleafMacroDisableJumpBoost: Boolean = true
	@JvmField var hideonleafMacroLobbyHopping: Boolean = true
	@JvmField var hideonleafMacroVariationPercent: Int = 50
	@JvmField var hideonleafMacroLookSpeedPercent: Int = 100
	@JvmField var hideonleafMacroLookAround: Boolean = true
	@JvmField var hideonleafMacroInterceptBullets: Boolean = true
	/** Horizontal blocks from the shulker the macro fights from, spamming left clicks (walk-in and step-back distance). */
	@JvmField var hideonleafMacroClickDistance: Double = HideonleafMacroOptions.DEFAULT_CLICK_DISTANCE
	/** The fight look follows an incoming bullet so the left click lands on it; off (default), it stays on the shulker. */
	@JvmField var hideonleafMacroFollowBullet: Boolean = false
	/** 0 runs the macro until it is stopped; otherwise it stops itself after this many minutes. */
	@JvmField var hideonleafMacroMaxRuntimeMinutes: Int = 0
	@JvmField var hideonleafMacroFailsafeAlertEnabled: Boolean = true
	@JvmField var hideonleafMacroFailsafeAlertSoundId: String = HideonleafMacroOptions.DEFAULT_FAILSAFE_SOUND_ID
	@JvmField var hideonleafMacroFailsafeAlertSoundVolume: Float = 1.0f
	@JvmField var hideonleafMacroFailsafeAlertSoundPitch: Float = 1.0f
	/** The macro's profit HUD (shards, coins, kills, Hunting XP per hour), shown while the macro runs. */
	@JvmField var hideonleafMacroProfitHudEnabled: Boolean = true
	/** Profit HUD values at the Bazaar sell-offer price instead of the instant-sell price. */
	@JvmField var hideonleafMacroProfitSellOffer: Boolean = false
	/** Learned Hideonleaf spawn points as "x,y,z", shared by every account. */
	@JvmField var hideonleafSpawnPoints: MutableList<String> = mutableListOf()
	@JvmField var shardTrackerEnabled: Boolean = true
	@JvmField var foragingCleanupModuleEnabled: Boolean = false
	@JvmField var foragingHideTreeBlocks: Boolean = true
	@JvmField var svenSolverModuleEnabled: Boolean = false
	@JvmField var svenSolverHighlightEnabled: Boolean = true
	@JvmField var svenSolverBoxEnabled: Boolean = true
	@JvmField var svenSolverTracerEnabled: Boolean = true
	@JvmField var svenSolverColorHex: String = SvenSolverFeature.DEFAULT_COLOR_HEX
	/** [EspBoxStyle.serializedName] of the target's box. */
	@JvmField var svenSolverBoxStyle: String = EspBoxStyle.BOX.serializedName
	/** Hides Hypixel's glow on your boss and its wolves that are not the target. */
	@JvmField var svenSolverOnlyTargetGlows: Boolean = true
	@JvmField var svenSolverFightLogEnabled: Boolean = false
	@JvmField var floorDropEspModuleEnabled: Boolean = true
	@JvmField var floorDropEspTracerEnabled: Boolean = true
	@JvmField var duplicoEspModuleEnabled: Boolean = false
	@JvmField var hideyhoEspModuleEnabled: Boolean = false
	@JvmField var safariEspMode: Int = SafariEspMode.BOX_TRACER
	@JvmField var autoSprintModuleEnabled: Boolean = false
	@JvmField var autoSprintDisableWhenFullySubmerged: Boolean = true
	@JvmField var macroLauncherModuleEnabled: Boolean = true
	@JvmField var timeChangerEnabled: Boolean = false
	@JvmField var timeChangerMode: Int = 0
	@JvmField var auctionHouseModuleEnabled: Boolean = false
	@JvmField var auctionHouseAutoCopyUnderbidEnabled: Boolean = true
	@JvmField var highClassDiceTrackerEnabled: Boolean = false
	@JvmField var experimentationTableModuleEnabled: Boolean = false
	@JvmField var autoExperimentsClickDelayMs: Int = 200
	@JvmField var autoExperimentsDelayVarietyMs: Int = 50
	@JvmField var autoExperimentsAutoClose: Boolean = true
	@JvmField var autoExperimentsAutoPairs: Boolean = true
	@JvmField var autoExperimentsSerumCount: Int = 0
	@JvmField var autoExperimentsGetMaxXp: Boolean = false
	@JvmField var autoExperimentsAutoSuperpairs: Boolean = true
	@JvmField var autoExperimentsAvoidXpPairs: Boolean = false
	@JvmField var autoExperimentsUseGuardianPet: Boolean = false
	/** "Profile on Start" of the Auto Experiments macro, like [hideonleafMacroStartProfileId]. */
	@JvmField var autoExperimentsStartProfileId: String = ""
	/** "Loadout on Start" of the Auto Experiments macro, like [hideonleafMacroStartLoadoutSlot]. */
	@JvmField var autoExperimentsStartLoadoutSlot: Int = 0
	@JvmField var autoExperimentsBuyRenewals: Boolean = false
	@JvmField var autoExperimentsRenewalCount: Int = 1
	@JvmField var autoExperimentsProfitTrackerEnabled: Boolean = true
	@JvmField var dungeonDoorModuleEnabled: Boolean = false
	@JvmField var dungeonDoorEnabled: Boolean = false
	@JvmField var dungeonDoorDebugEnabled: Boolean = false
	@JvmField var dungeonDoorMode: Int = 0
	@JvmField var dungeonRedVignetteModuleEnabled: Boolean = false
	@JvmField var dungeonRedVignetteEnabled: Boolean = false
	@JvmField var mousematModuleEnabled: Boolean = false
	@JvmField var mousematAutoLockEnabled: Boolean = true
	@JvmField var mousematUnlockOnHotbarChange: Boolean = false
	@JvmField var mousematFarmingKeybindsEnabled: Boolean = false
	@JvmField var mousematFarmingKeybindsIncludeMousemat: Boolean = true
	@JvmField var mousematFarmingKeybindsIncludeSunsGrasp: Boolean = true
	@JvmField var mousematFarmingKeybindsExcludeBarn: Boolean = true
	@JvmField var mousematFarmingKeybindsAttackKey: String = "key.keyboard.space"
	@JvmField var mousematFarmingKeybindsUseItemKey: String = "key.mouse.right"
	@JvmField var mousematFarmingKeybindsLeftKey: String = "key.keyboard.a"
	@JvmField var mousematFarmingKeybindsRightKey: String = "key.keyboard.d"
	@JvmField var mousematFarmingKeybindsForwardKey: String = "key.keyboard.w"
	@JvmField var mousematFarmingKeybindsBackKey: String = "key.keyboard.s"
	@JvmField var mousematFarmingKeybindsJumpKey: String = "key.mouse.left"
	@JvmField var mousematFarmingKeybindsSneakKey: String = "key.keyboard.left.shift"
	@JvmField var pestTimerModuleEnabled: Boolean = false
	@JvmField var pestTimerWarnSeconds: Int = 5
	@JvmField var pestTimerCustomCooldownEnabled: Boolean = true
	@JvmField var pestTimerCustomCooldownSeconds: Int = 135
	@JvmField var pestTimerFinneganEnabled: Boolean = false
	@JvmField var pestTimerRepeatUntilLoadout: Boolean = false
	@JvmField var pestTimerHudEnabled: Boolean = true
	@JvmField var pestTimerTitleEnabled: Boolean = true
	@JvmField var pestTimerSpawnAlertEnabled: Boolean = true
	@JvmField var pestTimerSoundId: String = "minecraft:block.note_block.pling"
	@JvmField var pestTimerSoundVolume: Float = 1.0f
	@JvmField var pestTimerSoundPitch: Float = 1.0f
	@JvmField var autoSetSpawnModuleEnabled: Boolean = false
	/** Garden plot ids (0 = Barn) in which the spawn may be set; empty allows it everywhere. */
	@JvmField var autoSetSpawnPlots: MutableList<Int> = mutableListOf()
	/** Up to two Y levels at which the spawn may be set; empty allows every height. */
	@JvmField var autoSetSpawnHeights: MutableList<Int> = mutableListOf()
	@JvmField var visitorHelperModuleEnabled: Boolean = false
	@JvmField var visitorHelperEspEnabled: Boolean = true
	@JvmField var visitorHelperTracerEnabled: Boolean = true
	@JvmField var visitorHelperNearestTracerOnly: Boolean = true
	@JvmField var visitorHelperLogbookChecksEnabled: Boolean = true
	@JvmField var visitorHelperIncludeUnknown: Boolean = false
	@JvmField var visitorLogbookProgress: MutableMap<String, Boolean> = mutableMapOf()
	@JvmField var visitorSpokenTo: MutableList<String> = mutableListOf()
	@JvmField var corpseEspModuleEnabled: Boolean = false
	@JvmField var corpseEspLapisEnabled: Boolean = true
	@JvmField var corpseEspTungstenEnabled: Boolean = true
	@JvmField var corpseEspUmberEnabled: Boolean = true
	@JvmField var corpseEspVanguardEnabled: Boolean = true
	@JvmField var chScannerModuleEnabled: Boolean = false
	@JvmField var chScannerCrystalsEnabled: Boolean = true
	@JvmField var chScannerMobSpotsEnabled: Boolean = true
	@JvmField var chScannerGrottosEnabled: Boolean = true
	@JvmField var chScannerWormFishingEnabled: Boolean = true
	@JvmField var chScannerBoxStyle: String = EspBoxStyle.BOTH.serializedName
	@JvmField var chScannerTracerEnabled: Boolean = false
	@JvmField var chScannerChatEnabled: Boolean = true
	@JvmField var chScannerTitleEnabled: Boolean = true
	@JvmField var divanMacroModuleEnabled: Boolean = false
	/** "Profile on Start": the Profiles profile id activated on every start (blank: keep the current one). */
	@JvmField var divanMacroStartProfileId: String = ""
	/** "Loadout on Start": the Loadouts page-one slot 1..12 equipped before every start (0: none). */
	@JvmField var divanMacroStartLoadoutSlot: Int = 0
	/** "When All Tools Are Found": the serialized name of a `divan.DivanEndMode` (keeper, backpack, stop). */
	@JvmField var divanMacroEndMode: String = "keeper"
	/** The /bp slots the backpack end mode fills, from..to (1..18). */
	@JvmField var divanMacroBackpackFrom: Int = 1
	@JvmField var divanMacroBackpackTo: Int = 18
	/** 0 runs the macro until it is stopped; otherwise it stops itself after this many minutes. */
	@JvmField var divanMacroMaxRuntimeMinutes: Int = 0
	@JvmField var divanMacroAlarmSoundId: String = "minecraft:block.anvil.land"
	@JvmField var divanMacroAlarmSoundVolume: Float = 1.0f
	@JvmField var divanMacroAlarmSoundPitch: Float = 1.0f
	/** Box and "Treasure" label on the solved spot while the Metal Detector is held in the Mines of Divan. */
	@JvmField var divanTreasureDisplayEnabled: Boolean = true
	@JvmField var divanTreasureTracerEnabled: Boolean = false
	@JvmField var mobKillingModuleEnabled: Boolean = false
	/** The mobs of the Mob Killing module, in the order of its list. */
	@JvmField var mobKillingRules: MutableList<MobKillingRule> = mutableListOf()
	@JvmField var mobKillingStartProfileId: String = ""
	@JvmField var mobKillingStartLoadoutSlot: Int = 0
	/** Hotbar slot 1..9 of the weapon. */
	@JvmField var mobKillingWeaponSlot: Int = 1
	/** Hotbar slot 1..9 of the heal item, 0 for none. */
	@JvmField var mobKillingHealSlot: Int = 0
	@JvmField var mobKillingHealBelowPercent: Int = 50
	/** Hotbar slot 1..9 of the blowgun for the Puffs of the Rift, 0 for none: then the weapon has to do. */
	@JvmField var mobKillingBlowgunSlot: Int = 0
	/** In the Rift: a warp may take the mana kept for the heal item while the health is nearly full. */
	@JvmField var mobKillingWarpWithHealMana: Boolean = false
	/** Right-clicks the weapon where it has the Wither Impact (a Hyperion with all three scrolls). */
	@JvmField var mobKillingWitherImpact: Boolean = true
	@JvmField var mobKillingBreaksEnabled: Boolean = true
	/** Revenant quests from Maddox: the tier of a fresh one, the weapons for the boss and the minibosses (hotbar slot 1..9, 0: the module's), and the coins the purse keeps. */
	@JvmField var mobKillingSlayerEnabled: Boolean = false
	@JvmField var mobKillingSlayerTier: Int = 4
	@JvmField var mobKillingBossWeaponSlot: Int = 0
	@JvmField var mobKillingMinibossWeaponSlot: Int = 0
	@JvmField var mobKillingSlayerMinPurse: Int = 0
	@JvmField var mobKillingHudEnabled: Boolean = true
	@JvmField var mobKillingAlarmSoundId: String = "minecraft:block.anvil.land"
	@JvmField var mobKillingAlarmSoundVolume: Float = 1.0f
	@JvmField var mobKillingAlarmSoundPitch: Float = 1.0f

	@JvmField var autoFairySoulsModuleEnabled: Boolean = false
	@JvmField var autoFairySoulsStartProfileId: String = ""
	@JvmField var autoFairySoulsStartLoadoutSlot: Int = 0
	/** One island after another by `/warp`, instead of stopping after the one the player is on. */
	@JvmField var autoFairySoulsAllIslands: Boolean = false
	/** The [IslandType] names a run over all islands leaves out. */
	@JvmField var autoFairySoulsIslandsOff: MutableSet<String> = LinkedHashSet()
	/** Boxes and labels on the souls the last run left out. */
	@JvmField var autoFairySoulsShowLeftOut: Boolean = true
	@JvmField var autoFairySoulsHudEnabled: Boolean = true
	@JvmField var autoFairySoulsBreaksEnabled: Boolean = true
	@JvmField var autoFairySoulsAlarmSoundId: String = "minecraft:block.anvil.land"
	@JvmField var autoFairySoulsAlarmSoundVolume: Float = 1.0f
	@JvmField var autoFairySoulsAlarmSoundPitch: Float = 1.0f
	@JvmField var waypointsModuleEnabled: Boolean = true
	@JvmField var waypointFormatVersion: Int = 0
	@JvmField var waypointGroups: MutableList<XclipsenWaypointGroup> = mutableListOf()
	@JvmField var waypointDefaultType: String = XclipsenWaypointType.WAYPOINT.serializedName
	@JvmField var waypointRenderLine: Boolean = true
	@JvmField var waypointLineColorHex: String = "#00FF00"
	@JvmField var waypointLineAlpha: Float = 1.0f
	@JvmField var waypointLineWidth: Float = 5.0f
	@JvmField var waypointAllowSkipping: Boolean = true
	@JvmField var waypointAllowGoingBackwards: Boolean = true
	@JvmField var waypointActivationRadius: Float = 2.0f
	@JvmField var waypointChatEnabled: Boolean = true
	@JvmField var waypointEtherwarpEnabled: Boolean = true
	@JvmField var waypointEtherwarpColorHex: String = "#B04DFF"
	@JvmField var waypointEtherwarpLookMinMs: Int = 90
	@JvmField var waypointEtherwarpLookMaxMs: Int = 150
	@JvmField var waypointEtherwarpOvershoot: Boolean = true
	/** Extra ticks the camera rests on the target before the click; 0 clicks on the first settled tick. */
	@JvmField var waypointEtherwarpClickDelayTicks: Int = 0
	/** Switch back to the previously held hotbar slot after the warp. */
	@JvmField var waypointEtherwarpRestoreSlot: Boolean = true
	/** Distance (blocks) to the top of an etherwarp waypoint within which its route counts it as reached. */
	@JvmField var waypointEtherwarpReachRadius: Float = 3.0f
	/** Keys you hold (attack, sneak) stay pressed while the etherwarp assist runs; only the use key stays blocked. */
	@JvmField var waypointEtherwarpKeepHeldKeys: Boolean = true
	/** After the warp, turn the camera back to where it looked before the key press. */
	@JvmField var waypointEtherwarpLookBack: Boolean = false
	/** Chained etherwarp: ticks to wait on each landing before aiming at the next one (plus up to one random tick). */
	@JvmField var waypointEtherwarpChainPauseTicks: Int = 2
	@JvmField var espModuleEnabled: Boolean = false
	@JvmField var espRules: MutableList<EspRule> = mutableListOf()
	@JvmField var espCategories: MutableList<EspCategory> = mutableListOf()
	@JvmField var mobModelModuleEnabled: Boolean = false
	@JvmField var mobModelEntityType: String = "minecraft:zombie"
	@JvmField var mobModelVariant: String = ""
	@JvmField var mobModelBaby: Boolean = false
	@JvmField var mobModelShowArmor: Boolean = true
	@JvmField var mobModelShowHeldItems: Boolean = true
	@JvmField var mobModelScale: Float = 1.0f
	@JvmField var inventoryPreviewModuleEnabled: Boolean = false
	@JvmField var inventoryPreviewShowArmor: Boolean = true
	/** Spotify Lyrics (Visuals): Spotifast's now-playing card on SkyBlock. */
	@JvmField var spotifyLyricsModuleEnabled: Boolean = false
	/** Shifts the lyrics, -2000..2000 ms in steps of 50; positive shows each line earlier. */
	@JvmField var spotifyLyricsOffsetMs: Int = 0
	/** Lines in the lyric view: 3, 5 or 7. */
	@JvmField var spotifyLyricsVisibleLines: Int = SpotifyLyricsOptions.DEFAULT_VISIBLE_LINES
	@JvmField var spotifyLyricsShowCover: Boolean = true
	/** Sound Manager (Visuals): on by default, because levels nobody changed change nothing. */
	@JvmField var soundManagerModuleEnabled: Boolean = true
	/** Particle Manager (Visuals): on by default like the Sound Manager. */
	@JvmField var particleManagerModuleEnabled: Boolean = true
	/** The player's sound and particle levels ("Default"). */
	@JvmField var effectLevels: EffectLevels = EffectLevels()
	/** Named levels a profile can choose; they apply before [effectLevels]. */
	@JvmField var effectSets: MutableList<EffectSet> = mutableListOf()
	@JvmField var itemUpdateFixModuleEnabled: Boolean = false
	@JvmField var guiScannerModuleEnabled: Boolean = false
	@JvmField var profilesModuleEnabled: Boolean = false
	@JvmField var profilesAutoCloseLoadoutMenu: Boolean = false
	@JvmField var profilesPreventLoadoutReopen: Boolean = true
	@JvmField var profilesHudEnabled: Boolean = false
	@JvmField var activityProfiles: MutableList<ActivityProfile> = mutableListOf()
	@JvmField var activeActivityProfileId: String = ""
	/** The profile picked before the island auto-swap took over; restored on an island no profile claims. */
	@JvmField var activityProfileReturnId: String = ""
	/** The profile the island auto-swap activated last; empty while the active profile was picked by hand. */
	@JvmField var activityProfileAutoId: String = ""
	@JvmField var shizoPackCompatibilityModuleEnabled: Boolean = true
	@JvmField var customCrosshairModuleEnabled: Boolean = false
	@JvmField var customCrosshairShowInFirstPerson: Boolean = false
	@JvmField var customCrosshairVisibleInF5: Boolean = false
	@JvmField var customCrosshairPattern: String = CustomCrosshairFeature.defaultPattern
	@JvmField var silentDisconnectModuleEnabled: Boolean = false
	@JvmField var silentDisconnectLastStatus: String = "online"
	@JvmField var silentDisconnectRestorePending: Boolean = false
	@JvmField var chimeraBookDropEffectsModuleEnabled: Boolean = true
	@JvmField var chimeraBookDropEffectsSoundId: String = "minecraft:ui.toast.challenge_complete"
	@JvmField var chimeraBookDropEffectsSoundVolume: Float = 1.0f
	@JvmField var chimeraBookDropEffectsSoundPitch: Float = 1.0f
	@JvmField var m5ModuleEnabled: Boolean = false
	@JvmField var m5LividFinderEnabled: Boolean = true
	@JvmField var m5TracerEnabled: Boolean = true
	@JvmField var m5IceSprayTimerEnabled: Boolean = true
	@JvmField var m5RagAxeAlertEnabled: Boolean = true
	@JvmField var dungeonAutoKickModuleEnabled: Boolean = false
	@JvmField var dungeonAutoKickStatsDisplayEnabled: Boolean = true
	@JvmField var dungeonAutoKickSendKickLineEnabled: Boolean = true
	@JvmField var dungeonAutoKickAutoKickEnabled: Boolean = true
	@JvmField var dungeonAutoKickFloor: String = "7"
	@JvmField var dungeonAutoKickMasterMode: Boolean = true
	@JvmField var dungeonAutoKickMaxPbSeconds: Int = 400
	@JvmField var dungeonAutoKickMinSecretsThousands: Int = 0
	@JvmField var dungeonAutoKickMinMagicalPower: Int = 1300
	@JvmField var dungeonAutoKickApiOffKickEnabled: Boolean = false
	@JvmField var dungeonAutoKickInformKickedEnabled: Boolean = true
	@JvmField var dungeonAutoKickCacheEnabled: Boolean = true
	@JvmField var partyFinderGuiStatsEnabled: Boolean = true
	@JvmField var partyFinderHighlightsEnabled: Boolean = true
	@JvmField var partyFinderMemberCountEnabled: Boolean = true
	@JvmField var partyFinderRightClickEnabled: Boolean = true
	@JvmField var pickaxeAbilityCooldownModuleEnabled: Boolean = false
	@JvmField var pickaxeAbilityCooldownShowReady: Boolean = true
	@JvmField var pickaxeAbilityCooldownAlertEnabled: Boolean = false
	@JvmField var pickaxeAbilityCooldownAlertSoundId: String = SoundCatalog.defaultSoundId
	@JvmField var pickaxeAbilityCooldownAlertSoundVolume: Float = 1.0f
	@JvmField var pickaxeAbilityCooldownAlertSoundPitch: Float = 1.0f
	@JvmField var pickaxeAbilityCooldownAlertText: String = PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT
	@JvmField var pickobulusHelperModuleEnabled: Boolean = false
	@JvmField var pickaxeAbilityBlockInMineshaftEnabled: Boolean = true
	@JvmField var miningSpreadModuleEnabled: Boolean = false
	@JvmField var miningSpreadRecordEnabled: Boolean = true
	@JvmField var miningSpreadShowLastEnabled: Boolean = true
	@JvmField var miningSpreadPreviewEnabled: Boolean = true
	@JvmField var miningSpreadAdvisorEnabled: Boolean = false
	@JvmField var commissionsModuleEnabled: Boolean = false
	@JvmField var commissionsHudEnabled: Boolean = true
	@JvmField var commissionsHighlightEnabled: Boolean = true
	@JvmField var commissionsAutoClaimEnabled: Boolean = false
	@JvmField var commissionsAdvisorEnabled: Boolean = true
	@JvmField var commissionsHudShowLeft: Boolean = true
	@JvmField var commissionsHudHideDone: Boolean = false
	@JvmField var commissionsHighlightMithril: Boolean = true
	@JvmField var commissionsHighlightTitanium: Boolean = true
	@JvmField var commissionsHighlightMineshaftPortals: Boolean = true
	@JvmField var commissionsTitaniumWait: Boolean = true
	@JvmField var commissionsFaceOverlay: Boolean = false
	@JvmField var miningSpreadAdvisorTracer: Boolean = true
	@JvmField var miningSpreadAdvisorFollowUp: Boolean = true
	@JvmField var miningSpreadAdvisorFaceOverlay: Boolean = false
	@JvmField var fireFreezeModuleEnabled: Boolean = false
	@JvmField var fireFreezeMobTimerEnabled: Boolean = true
	@JvmField var fireFreezeFreezeTimerEnabled: Boolean = true
	@JvmField var fireFreezeStrongMobsOnly: Boolean = false
	@JvmField var fireFreezeBoxFrozenMobsEnabled: Boolean = true
	@JvmField var fireFreezeCustomCircleEnabled: Boolean = true
	@JvmField var fireFreezeCircleColorHex: String = "#00F5FF"
	@JvmField var fireFreezeCircleLineWidth: Float = 2.0f
	@JvmField var fireFreezeRefreezeAlertEnabled: Boolean = true
	@JvmField var fireFreezeRefreezeAlertSoundId: String = SoundCatalog.defaultSoundId
	@JvmField var fireFreezeRefreezeAlertSoundVolume: Float = 1.0f
	@JvmField var fireFreezeRefreezeAlertSoundPitch: Float = 1.0f
	@JvmField var mineshaftAutoWarpModuleEnabled: Boolean = false
	@JvmField var mineshaftAutoWarpCorpseRule: String = ""
	@JvmField var mineshaftAutoWarpDelayMs: Long = 3500L
	@JvmField var mineshaftAutoWarpWindowMs: Long = 55000L
	/** Auto Miner (Mining): the miner macro; the bot reads them through AutoMinerOptions. Shared, not account-scoped. */
	@JvmField var autoMinerModuleEnabled: Boolean = false
	@JvmField var autoMinerStartProfileId: String = ""
	@JvmField var autoMinerStartLoadoutSlot: Int = 0
	@JvmField var autoMinerMode: String = AutoMinerOptions.MODE_BEST
	@JvmField var autoMinerVariationPercent: Int = AutoMinerOptions.DEFAULT_VARIATION_PERCENT
	@JvmField var autoMinerLookSpeedPercent: Int = 100
	@JvmField var autoMinerIdleTimeoutSeconds: Int = AutoMinerOptions.DEFAULT_IDLE_TIMEOUT_SECONDS
	@JvmField var autoMinerUseAbility: Boolean = true
	@JvmField var autoMinerGourmandMode: String = AutoMinerOptions.MODE_FASTEST
	@JvmField var autoMinerGourmandAlertEnabled: Boolean = true
	@JvmField var autoMinerGourmandAlertSoundId: String = AutoMinerOptions.DEFAULT_GOURMAND_SOUND_ID
	@JvmField var autoMinerGourmandAlertSoundVolume: Float = 1.0f
	@JvmField var autoMinerGourmandAlertSoundPitch: Float = 1.0f
	@JvmField var autoMinerMineshaftHunting: Boolean = false
	@JvmField var autoMinerWishedShaft: String = ""
	@JvmField var autoMinerWarpsBack: Boolean = true
	@JvmField var autoMinerPortalAlertSoundId: String = AutoMinerOptions.DEFAULT_PORTAL_SOUND_ID
	@JvmField var autoMinerPortalAlertSoundVolume: Float = AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME
	@JvmField var autoMinerPortalAlertSoundPitch: Float = 1.0f
	@JvmField var autoMinerMaxRuntimeMinutes: Int = 0
	@JvmField var autoMinerFailsafeRotation: Boolean = true
	@JvmField var autoMinerFailsafeStaffChat: Boolean = true
	@JvmField var autoMinerFailsafeNameMention: Boolean = true
	@JvmField var autoMinerFailsafeChatWords: String = ""
	@JvmField var autoMinerFailsafeLowHealth: Boolean = true
	@JvmField var autoMinerFailsafeAlertEnabled: Boolean = true
	@JvmField var autoMinerFailsafeAlertSoundId: String = AutoMinerOptions.DEFAULT_FAILSAFE_SOUND_ID
	@JvmField var autoMinerFailsafeAlertSoundVolume: Float = 1.0f
	@JvmField var autoMinerFailsafeAlertSoundPitch: Float = 1.0f
	@JvmField var autoMinerStatusHudEnabled: Boolean = true
	/** Commission Macro (Mining): the Glacite Tunnels commission macro on the Auto Miner's engine; read through CommissionMacroOptions. Shared. */
	@JvmField var commissionMacroModuleEnabled: Boolean = false
	@JvmField var commissionMacroStartProfileId: String = ""
	@JvmField var commissionMacroStartLoadoutSlot: Int = 0
	@JvmField var commissionMacroPigeonClaim: Boolean = true
	@JvmField var commissionMacroUseAbility: Boolean = true
	@JvmField var commissionMacroStopAtMineshaft: Boolean = true
	@JvmField var commissionMacroMineshaftSoundId: String = AutoMinerOptions.DEFAULT_PORTAL_SOUND_ID
	@JvmField var commissionMacroMineshaftSoundVolume: Float = AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME
	@JvmField var commissionMacroMineshaftSoundPitch: Float = 1.0f
	@JvmField var commissionMacroEtherwarp: Boolean = true
	@JvmField var commissionMacroVariationPercent: Int = AutoMinerOptions.DEFAULT_VARIATION_PERCENT
	@JvmField var commissionMacroLookSpeedPercent: Int = 100
	@JvmField var commissionMacroIdleTimeoutSeconds: Int = AutoMinerOptions.DEFAULT_IDLE_TIMEOUT_SECONDS
	@JvmField var commissionMacroMaxRuntimeMinutes: Int = 0
	@JvmField var commissionMacroFailsafeRotation: Boolean = true
	@JvmField var commissionMacroFailsafeStaffChat: Boolean = true
	@JvmField var commissionMacroFailsafeNameMention: Boolean = true
	@JvmField var commissionMacroFailsafeChatWords: String = ""
	@JvmField var commissionMacroFailsafeLowHealth: Boolean = true
	@JvmField var commissionMacroFailsafeAlertEnabled: Boolean = true
	@JvmField var commissionMacroFailsafeAlertSoundId: String = AutoMinerOptions.DEFAULT_FAILSAFE_SOUND_ID
	@JvmField var commissionMacroFailsafeAlertSoundVolume: Float = 1.0f
	@JvmField var commissionMacroFailsafeAlertSoundPitch: Float = 1.0f
	@JvmField var commissionMacroStatusHudEnabled: Boolean = true
	/** Route Miner (Mining): the ticked ores of the Glacite Tunnels on a fixed round, on the Auto Miner's engine; read through RouteMinerOptions. Shared. */
	@JvmField var routeMinerModuleEnabled: Boolean = false
	@JvmField var routeMinerStartProfileId: String = ""
	@JvmField var routeMinerStartLoadoutSlot: Int = 0
	/** Ids of the ticked ores ([RouteOre]). */
	@JvmField var routeMinerOres: MutableSet<String> = RouteOre.DEFAULT.mapTo(LinkedHashSet()) { it.id }
	/** What the "Route Miner" waypoint group was built for, to tell an edited one ([de.xclipsen.ircbridge.autominer.MiningRoute.stamp]). */
	@JvmField var routeMinerBuiltRoute: String = ""
	@JvmField var routeMinerUseAbility: Boolean = true
	@JvmField var routeMinerAotvTravel: Boolean = true
	@JvmField var routeMinerMineshaftAlertEnabled: Boolean = true
	@JvmField var routeMinerMineshaftSoundId: String = AutoMinerOptions.DEFAULT_PORTAL_SOUND_ID
	@JvmField var routeMinerMineshaftSoundVolume: Float = AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME
	@JvmField var routeMinerMineshaftSoundPitch: Float = 1.0f
	@JvmField var routeMinerVariationPercent: Int = AutoMinerOptions.DEFAULT_VARIATION_PERCENT
	@JvmField var routeMinerLookSpeedPercent: Int = 100
	@JvmField var routeMinerIdleTimeoutSeconds: Int = AutoMinerOptions.DEFAULT_IDLE_TIMEOUT_SECONDS
	@JvmField var routeMinerMaxRuntimeMinutes: Int = 0
	@JvmField var routeMinerFailsafeRotation: Boolean = true
	@JvmField var routeMinerFailsafeStaffChat: Boolean = true
	@JvmField var routeMinerFailsafeNameMention: Boolean = true
	@JvmField var routeMinerFailsafeChatWords: String = ""
	@JvmField var routeMinerFailsafeLowHealth: Boolean = true
	@JvmField var routeMinerFailsafeAlertEnabled: Boolean = true
	@JvmField var routeMinerFailsafeAlertSoundId: String = AutoMinerOptions.DEFAULT_FAILSAFE_SOUND_ID
	@JvmField var routeMinerFailsafeAlertSoundVolume: Float = 1.0f
	@JvmField var routeMinerFailsafeAlertSoundPitch: Float = 1.0f
	@JvmField var routeMinerStatusHudEnabled: Boolean = true
	@JvmField var mineshaftAutoWarpInviteNames: String = ""
	@JvmField var mineshaftAutoWarpInviteTimeoutSeconds: Int = 60
	@JvmField var mineshaftAutoWarpAskWhenBusy: Boolean = true
	@JvmField var deploybleModuleEnabled: Boolean = false
	@JvmField var slayerModuleEnabled: Boolean = false
	@JvmField var slayerSpawnAnnouncerEnabled: Boolean = true
	@JvmField var slayerBlazePhaseDisplayEnabled: Boolean = true
	@JvmField var slayerBlazeColoredMobsEnabled: Boolean = false
	@JvmField var slayerRngMeterDisplayEnabled: Boolean = true
	@JvmField var slayerRngMeterOptimalRemovalEnabled: Boolean = true
	@JvmField var slayerRngMeterCompactMode: Boolean = false
	@JvmField var slayerRngMeterUseMagicFind: Boolean = false
	@JvmField var slayerRngMeterMagicFind: Int = 0
	@JvmField var slayerRngMeterActiveSlayer: String = ""
	@JvmField var slayerRngMeterState: MutableMap<String, SlayerRngMeterState> = mutableMapOf()
	@JvmField var slayerRngMeterWikiCacheUpdatedAtMs: Long = 0L
	@JvmField var slayerRngMeterWikiCache: MutableMap<String, SlayerRngMeterDropCache> = mutableMapOf()
	@JvmField var slayerSpawnAnnouncerText: String = SlayerFeature.DEFAULT_ANNOUNCER_TEXT
	@JvmField var slayerSpawnAnnouncerSoundId: String = SoundCatalog.defaultSoundId
	@JvmField var slayerSpawnAnnouncerSoundVolume: Float = 1.0f
	@JvmField var slayerSpawnAnnouncerSoundPitch: Float = 1.0f
	@JvmField var dailiesModuleEnabled: Boolean = false
	@JvmField var dailiesSelectedTasks: MutableList<String> = mutableListOf()
	@JvmField var dailiesReminderEnabled: Boolean = true
	@JvmField var dailiesReminderTitleEnabled: Boolean = true
	@JvmField var dailiesMutedReminders: MutableList<String> = mutableListOf()
	@JvmField var dailiesReminderSoundId: String = "minecraft:block.note_block.pling"
	@JvmField var dailiesReminderSoundVolume: Float = 1.0f
	@JvmField var dailiesReminderSoundPitch: Float = 1.3f
	@JvmField var dailiesHudEnabled: Boolean = true
	@JvmField var dailiesHudMaxLines: Int = 6
	@JvmField var dailiesHudHideWhenDone: Boolean = true
	@JvmField var dailiesHudShowTimers: Boolean = true
	@JvmField var dailiesCooldownOverrides: MutableMap<String, Int> = mutableMapOf()
	@JvmField var dailiesHoneyGoal: String = "UNCOMMON"
	@JvmField var dailiesCustomTasks: MutableList<DailyCustomTask> = mutableListOf()
	@JvmField var dailiesProgress: MutableMap<String, DailyProgress> = mutableMapOf()
	/** Stay online for invites and online matches; games against the computer work either way. */
	@JvmField var minigamesOnline: Boolean = true
	@JvmField var minigameInviteToasts: Boolean = true
	@JvmField var minigameSounds: Boolean = true
	@JvmField var minigameProgress: MinigameProgress = MinigameProgress()
	/** `/warp` destinations this account has not unlocked, by id with the time Hypixel said so (account progress). */
	@JvmField var travelWarpsLocked: MutableMap<String, Long> = mutableMapOf()
	/** The found Fairy Souls per SkyBlock profile id ([SkyBlockProfile]; account progress). */
	@JvmField var fairySoulProgress: MutableMap<String, FairySoulProfile> = mutableMapOf()
	/** Where `/warp` destinations land and how long they take, as measured in the game. */
	@JvmField var travelWarpsLearned: MutableMap<String, LearnedWarp> = mutableMapOf()
	/** Interface module: the Nebula UI accent, canonical uppercase `#RRGGBB`. */
	@JvmField var uiAccentColor: String = XclipsenUiTokens.DEFAULT_ACCENT_HEX
	/** 1 since the glass menu: a config from before it takes the new default accent when it still has the former one. */
	@JvmField var uiStyleVersion: Int = 0
	@JvmField var uiAnimationsEnabled: Boolean = true
	/** The ClickGUI category ([ConfigCategory] name) and module the screen reopens at; empty for the default. */
	@JvmField var uiLastCategory: String = ""
	@JvmField var uiLastSection: String = ""
	/** Sizes the player dragged in the menu, by [MenuDimension.key]; a missing one has its default. */
	@JvmField var menuLayout: MutableMap<String, Double> = mutableMapOf()
	/** Macro runs and a backup of the settings go to the mod backend, see [PlayerSync]. */
	@JvmField var backendSyncEnabled: Boolean = false
	/** The modules kept on top of the module list, see [ModuleFavorites]. */
	@JvmField var menuFavorites: MutableList<String> = mutableListOf()
	@JvmField var hudElements: MutableMap<String, HudElementPlacement> = mutableMapOf()

	fun copy(): BridgeConfig = BridgeConfig().also {
		it.backendBaseUrl = backendBaseUrl
		it.minigameBackendBaseUrl = minigameBackendBaseUrl
		it.devModeEnabled = devModeEnabled
		it.devBackendBaseUrl = devBackendBaseUrl
		it.ircServerBaseUrl = ircServerBaseUrl
		it.backendAuthToken = backendAuthToken
		it.backendPollIntervalMs = backendPollIntervalMs
		it.checkForUpdatesEnabled = checkForUpdatesEnabled
		it.autoUpdateEnabled = autoUpdateEnabled
		it.releaseNotesOnJoinEnabled = releaseNotesOnJoinEnabled
		it.linkedDiscordDisplayName = linkedDiscordDisplayName
		it.ircCommandFormat = ircCommandFormat
		it.ircBridgeEnabled = ircBridgeEnabled
		it.coopChatRelayEnabled = coopChatRelayEnabled
		it.chatModuleEnabled = chatModuleEnabled
		it.chatImplosionHiderEnabled = chatImplosionHiderEnabled
		it.hideonleafHelperEnabled = hideonleafHelperEnabled
		it.shulkerGlowEnabled = shulkerGlowEnabled
		it.shulkerGlowColorHex = shulkerGlowColorHex
		it.shulkerProjectileGlowColorHex = shulkerProjectileGlowColorHex
		it.shulkerTracerLineEnabled = shulkerTracerLineEnabled
		it.shulkerTracerLineMode = shulkerTracerLineMode
		it.shulkerTracerLineColorHex = shulkerTracerLineColorHex
		it.shulkerTracerLineWidth = shulkerTracerLineWidth
		it.hideonleafLostFightAlertEnabled = hideonleafLostFightAlertEnabled
		it.hideonleafShareDataEnabled = hideonleafShareDataEnabled
		it.hideonleafLostFightAlertSoundId = hideonleafLostFightAlertSoundId
		it.hideonleafLostFightAlertSoundVolume = hideonleafLostFightAlertSoundVolume
		it.hideonleafLostFightAlertSoundPitch = hideonleafLostFightAlertSoundPitch
		it.hideonleafBotShowPath = hideonleafBotShowPath
		it.hideonleafMacroEnabled = hideonleafMacroEnabled
		it.hideonleafMacroAutoWarpToGalatea = hideonleafMacroAutoWarpToGalatea
		it.hideonleafMacroStartProfileId = hideonleafMacroStartProfileId
		it.hideonleafMacroStartLoadoutSlot = hideonleafMacroStartLoadoutSlot
		it.hideonleafMacroDisableJumpBoost = hideonleafMacroDisableJumpBoost
		it.hideonleafMacroLobbyHopping = hideonleafMacroLobbyHopping
		it.hideonleafMacroVariationPercent = hideonleafMacroVariationPercent
		it.hideonleafMacroLookSpeedPercent = hideonleafMacroLookSpeedPercent
		it.hideonleafMacroLookAround = hideonleafMacroLookAround
		it.hideonleafMacroInterceptBullets = hideonleafMacroInterceptBullets
		it.hideonleafMacroClickDistance = hideonleafMacroClickDistance
		it.hideonleafMacroFollowBullet = hideonleafMacroFollowBullet
		it.hideonleafMacroMaxRuntimeMinutes = hideonleafMacroMaxRuntimeMinutes
		it.hideonleafMacroFailsafeAlertEnabled = hideonleafMacroFailsafeAlertEnabled
		it.hideonleafMacroFailsafeAlertSoundId = hideonleafMacroFailsafeAlertSoundId
		it.hideonleafMacroFailsafeAlertSoundVolume = hideonleafMacroFailsafeAlertSoundVolume
		it.hideonleafMacroFailsafeAlertSoundPitch = hideonleafMacroFailsafeAlertSoundPitch
		it.hideonleafMacroProfitHudEnabled = hideonleafMacroProfitHudEnabled
		it.hideonleafMacroProfitSellOffer = hideonleafMacroProfitSellOffer
		it.hideonleafSpawnPoints = hideonleafSpawnPoints.toMutableList()
		it.shardTrackerEnabled = shardTrackerEnabled
		it.foragingCleanupModuleEnabled = foragingCleanupModuleEnabled
		it.foragingHideTreeBlocks = foragingHideTreeBlocks
		it.svenSolverModuleEnabled = svenSolverModuleEnabled
		it.svenSolverHighlightEnabled = svenSolverHighlightEnabled
		it.svenSolverBoxEnabled = svenSolverBoxEnabled
		it.svenSolverTracerEnabled = svenSolverTracerEnabled
		it.svenSolverColorHex = svenSolverColorHex
		it.svenSolverBoxStyle = svenSolverBoxStyle
		it.svenSolverOnlyTargetGlows = svenSolverOnlyTargetGlows
		it.svenSolverFightLogEnabled = svenSolverFightLogEnabled
		it.floorDropEspModuleEnabled = floorDropEspModuleEnabled
		it.floorDropEspTracerEnabled = floorDropEspTracerEnabled
		it.duplicoEspModuleEnabled = duplicoEspModuleEnabled
		it.hideyhoEspModuleEnabled = hideyhoEspModuleEnabled
		it.safariEspMode = safariEspMode
		it.autoSprintModuleEnabled = autoSprintModuleEnabled
		it.autoSprintDisableWhenFullySubmerged = autoSprintDisableWhenFullySubmerged
		it.macroLauncherModuleEnabled = macroLauncherModuleEnabled
		it.timeChangerEnabled = timeChangerEnabled
		it.timeChangerMode = timeChangerMode
		it.auctionHouseModuleEnabled = auctionHouseModuleEnabled
		it.auctionHouseAutoCopyUnderbidEnabled = auctionHouseAutoCopyUnderbidEnabled
		it.highClassDiceTrackerEnabled = highClassDiceTrackerEnabled
		it.experimentationTableModuleEnabled = experimentationTableModuleEnabled
		it.autoExperimentsClickDelayMs = autoExperimentsClickDelayMs
		it.autoExperimentsDelayVarietyMs = autoExperimentsDelayVarietyMs
		it.autoExperimentsAutoClose = autoExperimentsAutoClose
		it.autoExperimentsAutoPairs = autoExperimentsAutoPairs
		it.autoExperimentsSerumCount = autoExperimentsSerumCount
		it.autoExperimentsGetMaxXp = autoExperimentsGetMaxXp
		it.autoExperimentsAutoSuperpairs = autoExperimentsAutoSuperpairs
		it.autoExperimentsAvoidXpPairs = autoExperimentsAvoidXpPairs
		it.autoExperimentsUseGuardianPet = autoExperimentsUseGuardianPet
		it.autoExperimentsStartProfileId = autoExperimentsStartProfileId
		it.autoExperimentsStartLoadoutSlot = autoExperimentsStartLoadoutSlot
		it.autoExperimentsBuyRenewals = autoExperimentsBuyRenewals
		it.autoExperimentsRenewalCount = autoExperimentsRenewalCount
		it.autoExperimentsProfitTrackerEnabled = autoExperimentsProfitTrackerEnabled
		it.dungeonDoorModuleEnabled = dungeonDoorModuleEnabled
		it.dungeonDoorEnabled = dungeonDoorEnabled
		it.dungeonDoorDebugEnabled = dungeonDoorDebugEnabled
		it.dungeonDoorMode = dungeonDoorMode
		it.dungeonRedVignetteModuleEnabled = dungeonRedVignetteModuleEnabled
		it.dungeonRedVignetteEnabled = dungeonRedVignetteEnabled
		it.mousematModuleEnabled = mousematModuleEnabled
		it.mousematAutoLockEnabled = mousematAutoLockEnabled
		it.mousematUnlockOnHotbarChange = mousematUnlockOnHotbarChange
		it.mousematFarmingKeybindsEnabled = mousematFarmingKeybindsEnabled
		it.mousematFarmingKeybindsIncludeMousemat = mousematFarmingKeybindsIncludeMousemat
		it.mousematFarmingKeybindsIncludeSunsGrasp = mousematFarmingKeybindsIncludeSunsGrasp
		it.mousematFarmingKeybindsExcludeBarn = mousematFarmingKeybindsExcludeBarn
		it.mousematFarmingKeybindsAttackKey = mousematFarmingKeybindsAttackKey
		it.mousematFarmingKeybindsUseItemKey = mousematFarmingKeybindsUseItemKey
		it.mousematFarmingKeybindsLeftKey = mousematFarmingKeybindsLeftKey
		it.mousematFarmingKeybindsRightKey = mousematFarmingKeybindsRightKey
		it.mousematFarmingKeybindsForwardKey = mousematFarmingKeybindsForwardKey
		it.mousematFarmingKeybindsBackKey = mousematFarmingKeybindsBackKey
		it.mousematFarmingKeybindsJumpKey = mousematFarmingKeybindsJumpKey
		it.mousematFarmingKeybindsSneakKey = mousematFarmingKeybindsSneakKey
		it.pestTimerModuleEnabled = pestTimerModuleEnabled
		it.pestTimerWarnSeconds = pestTimerWarnSeconds
		it.pestTimerCustomCooldownEnabled = pestTimerCustomCooldownEnabled
		it.pestTimerCustomCooldownSeconds = pestTimerCustomCooldownSeconds
		it.pestTimerFinneganEnabled = pestTimerFinneganEnabled
		it.pestTimerRepeatUntilLoadout = pestTimerRepeatUntilLoadout
		it.pestTimerHudEnabled = pestTimerHudEnabled
		it.pestTimerTitleEnabled = pestTimerTitleEnabled
		it.pestTimerSpawnAlertEnabled = pestTimerSpawnAlertEnabled
		it.pestTimerSoundId = pestTimerSoundId
		it.pestTimerSoundVolume = pestTimerSoundVolume
		it.pestTimerSoundPitch = pestTimerSoundPitch
		it.autoSetSpawnModuleEnabled = autoSetSpawnModuleEnabled
		it.autoSetSpawnPlots = autoSetSpawnPlots.toMutableList()
		it.autoSetSpawnHeights = autoSetSpawnHeights.toMutableList()
		it.visitorHelperModuleEnabled = visitorHelperModuleEnabled
		it.visitorHelperEspEnabled = visitorHelperEspEnabled
		it.visitorHelperTracerEnabled = visitorHelperTracerEnabled
		it.visitorHelperNearestTracerOnly = visitorHelperNearestTracerOnly
		it.visitorHelperLogbookChecksEnabled = visitorHelperLogbookChecksEnabled
		it.visitorHelperIncludeUnknown = visitorHelperIncludeUnknown
		it.visitorLogbookProgress = visitorLogbookProgress.toMutableMap()
		it.visitorSpokenTo = visitorSpokenTo.toMutableList()
		it.corpseEspModuleEnabled = corpseEspModuleEnabled
		it.corpseEspLapisEnabled = corpseEspLapisEnabled
		it.corpseEspTungstenEnabled = corpseEspTungstenEnabled
		it.corpseEspUmberEnabled = corpseEspUmberEnabled
		it.corpseEspVanguardEnabled = corpseEspVanguardEnabled
		it.chScannerModuleEnabled = chScannerModuleEnabled
		it.chScannerCrystalsEnabled = chScannerCrystalsEnabled
		it.chScannerMobSpotsEnabled = chScannerMobSpotsEnabled
		it.chScannerGrottosEnabled = chScannerGrottosEnabled
		it.chScannerWormFishingEnabled = chScannerWormFishingEnabled
		it.chScannerBoxStyle = chScannerBoxStyle
		it.chScannerTracerEnabled = chScannerTracerEnabled
		it.chScannerChatEnabled = chScannerChatEnabled
		it.chScannerTitleEnabled = chScannerTitleEnabled
		it.divanMacroModuleEnabled = divanMacroModuleEnabled
		it.divanMacroStartProfileId = divanMacroStartProfileId
		it.divanMacroStartLoadoutSlot = divanMacroStartLoadoutSlot
		it.divanMacroEndMode = divanMacroEndMode
		it.divanMacroBackpackFrom = divanMacroBackpackFrom
		it.divanMacroBackpackTo = divanMacroBackpackTo
		it.divanMacroMaxRuntimeMinutes = divanMacroMaxRuntimeMinutes
		it.divanMacroAlarmSoundId = divanMacroAlarmSoundId
		it.divanMacroAlarmSoundVolume = divanMacroAlarmSoundVolume
		it.divanMacroAlarmSoundPitch = divanMacroAlarmSoundPitch
		it.divanTreasureDisplayEnabled = divanTreasureDisplayEnabled
		it.divanTreasureTracerEnabled = divanTreasureTracerEnabled
		it.mobKillingModuleEnabled = mobKillingModuleEnabled
		it.mobKillingRules = mobKillingRules.map(MobKillingRule::copy).toMutableList()
		it.mobKillingStartProfileId = mobKillingStartProfileId
		it.mobKillingStartLoadoutSlot = mobKillingStartLoadoutSlot
		it.mobKillingWeaponSlot = mobKillingWeaponSlot
		it.mobKillingHealSlot = mobKillingHealSlot
		it.mobKillingHealBelowPercent = mobKillingHealBelowPercent
		it.mobKillingBlowgunSlot = mobKillingBlowgunSlot
		it.mobKillingWarpWithHealMana = mobKillingWarpWithHealMana
		it.mobKillingWitherImpact = mobKillingWitherImpact
		it.mobKillingBreaksEnabled = mobKillingBreaksEnabled
		it.mobKillingSlayerEnabled = mobKillingSlayerEnabled
		it.mobKillingSlayerTier = mobKillingSlayerTier
		it.mobKillingBossWeaponSlot = mobKillingBossWeaponSlot
		it.mobKillingMinibossWeaponSlot = mobKillingMinibossWeaponSlot
		it.mobKillingSlayerMinPurse = mobKillingSlayerMinPurse
		it.mobKillingHudEnabled = mobKillingHudEnabled
		it.mobKillingAlarmSoundId = mobKillingAlarmSoundId
		it.mobKillingAlarmSoundVolume = mobKillingAlarmSoundVolume
		it.mobKillingAlarmSoundPitch = mobKillingAlarmSoundPitch
		it.autoFairySoulsModuleEnabled = autoFairySoulsModuleEnabled
		it.autoFairySoulsStartProfileId = autoFairySoulsStartProfileId
		it.autoFairySoulsStartLoadoutSlot = autoFairySoulsStartLoadoutSlot
		it.autoFairySoulsAllIslands = autoFairySoulsAllIslands
		it.autoFairySoulsIslandsOff = LinkedHashSet(autoFairySoulsIslandsOff)
		it.autoFairySoulsShowLeftOut = autoFairySoulsShowLeftOut
		it.autoFairySoulsHudEnabled = autoFairySoulsHudEnabled
		it.autoFairySoulsBreaksEnabled = autoFairySoulsBreaksEnabled
		it.autoFairySoulsAlarmSoundId = autoFairySoulsAlarmSoundId
		it.autoFairySoulsAlarmSoundVolume = autoFairySoulsAlarmSoundVolume
		it.autoFairySoulsAlarmSoundPitch = autoFairySoulsAlarmSoundPitch
		it.waypointsModuleEnabled = waypointsModuleEnabled
		it.waypointFormatVersion = waypointFormatVersion
		it.waypointGroups = waypointGroups.map(XclipsenWaypointGroup::copy).toMutableList()
		it.waypointDefaultType = waypointDefaultType
		it.waypointRenderLine = waypointRenderLine
		it.waypointLineColorHex = waypointLineColorHex
		it.waypointLineAlpha = waypointLineAlpha
		it.waypointLineWidth = waypointLineWidth
		it.waypointAllowSkipping = waypointAllowSkipping
		it.waypointAllowGoingBackwards = waypointAllowGoingBackwards
		it.waypointActivationRadius = waypointActivationRadius
		it.waypointChatEnabled = waypointChatEnabled
		it.waypointEtherwarpEnabled = waypointEtherwarpEnabled
		it.waypointEtherwarpColorHex = waypointEtherwarpColorHex
		it.waypointEtherwarpLookMinMs = waypointEtherwarpLookMinMs
		it.waypointEtherwarpLookMaxMs = waypointEtherwarpLookMaxMs
		it.waypointEtherwarpOvershoot = waypointEtherwarpOvershoot
		it.waypointEtherwarpClickDelayTicks = waypointEtherwarpClickDelayTicks
		it.waypointEtherwarpRestoreSlot = waypointEtherwarpRestoreSlot
		it.waypointEtherwarpReachRadius = waypointEtherwarpReachRadius
		it.waypointEtherwarpKeepHeldKeys = waypointEtherwarpKeepHeldKeys
		it.waypointEtherwarpLookBack = waypointEtherwarpLookBack
		it.waypointEtherwarpChainPauseTicks = waypointEtherwarpChainPauseTicks
		it.espModuleEnabled = espModuleEnabled
		it.espRules = espRules.map(EspRule::copy).toMutableList()
		it.espCategories = espCategories.map(EspCategory::copy).toMutableList()
		it.mobModelModuleEnabled = mobModelModuleEnabled
		it.mobModelEntityType = mobModelEntityType
		it.mobModelVariant = mobModelVariant
		it.mobModelBaby = mobModelBaby
		it.mobModelShowArmor = mobModelShowArmor
		it.mobModelShowHeldItems = mobModelShowHeldItems
		it.mobModelScale = mobModelScale
		it.inventoryPreviewModuleEnabled = inventoryPreviewModuleEnabled
		it.inventoryPreviewShowArmor = inventoryPreviewShowArmor
		it.spotifyLyricsModuleEnabled = spotifyLyricsModuleEnabled
		it.spotifyLyricsOffsetMs = spotifyLyricsOffsetMs
		it.spotifyLyricsVisibleLines = spotifyLyricsVisibleLines
		it.spotifyLyricsShowCover = spotifyLyricsShowCover
		it.soundManagerModuleEnabled = soundManagerModuleEnabled
		it.particleManagerModuleEnabled = particleManagerModuleEnabled
		it.effectLevels = effectLevels.copy()
		it.effectSets = effectSets.map(EffectSet::copy).toMutableList()
		it.itemUpdateFixModuleEnabled = itemUpdateFixModuleEnabled
		it.guiScannerModuleEnabled = guiScannerModuleEnabled
		it.profilesModuleEnabled = profilesModuleEnabled
		it.profilesAutoCloseLoadoutMenu = profilesAutoCloseLoadoutMenu
		it.profilesPreventLoadoutReopen = profilesPreventLoadoutReopen
		it.profilesHudEnabled = profilesHudEnabled
		it.activityProfiles = activityProfiles.map(ActivityProfile::copy).toMutableList()
		it.activeActivityProfileId = activeActivityProfileId
		it.activityProfileReturnId = activityProfileReturnId
		it.activityProfileAutoId = activityProfileAutoId
		it.shizoPackCompatibilityModuleEnabled = shizoPackCompatibilityModuleEnabled
		it.customCrosshairModuleEnabled = customCrosshairModuleEnabled
		it.customCrosshairShowInFirstPerson = customCrosshairShowInFirstPerson
		it.customCrosshairVisibleInF5 = customCrosshairVisibleInF5
		it.customCrosshairPattern = customCrosshairPattern
		it.silentDisconnectModuleEnabled = silentDisconnectModuleEnabled
		it.silentDisconnectLastStatus = silentDisconnectLastStatus
		it.silentDisconnectRestorePending = silentDisconnectRestorePending
		it.chimeraBookDropEffectsModuleEnabled = chimeraBookDropEffectsModuleEnabled
		it.chimeraBookDropEffectsSoundId = chimeraBookDropEffectsSoundId
		it.chimeraBookDropEffectsSoundVolume = chimeraBookDropEffectsSoundVolume
		it.chimeraBookDropEffectsSoundPitch = chimeraBookDropEffectsSoundPitch
		it.m5ModuleEnabled = m5ModuleEnabled
		it.m5LividFinderEnabled = m5LividFinderEnabled
		it.m5TracerEnabled = m5TracerEnabled
		it.m5IceSprayTimerEnabled = m5IceSprayTimerEnabled
		it.m5RagAxeAlertEnabled = m5RagAxeAlertEnabled
		it.dungeonAutoKickModuleEnabled = dungeonAutoKickModuleEnabled
		it.dungeonAutoKickStatsDisplayEnabled = dungeonAutoKickStatsDisplayEnabled
		it.dungeonAutoKickSendKickLineEnabled = dungeonAutoKickSendKickLineEnabled
		it.dungeonAutoKickAutoKickEnabled = dungeonAutoKickAutoKickEnabled
		it.dungeonAutoKickFloor = dungeonAutoKickFloor
		it.dungeonAutoKickMasterMode = dungeonAutoKickMasterMode
		it.dungeonAutoKickMaxPbSeconds = dungeonAutoKickMaxPbSeconds
		it.dungeonAutoKickMinSecretsThousands = dungeonAutoKickMinSecretsThousands
		it.dungeonAutoKickMinMagicalPower = dungeonAutoKickMinMagicalPower
		it.dungeonAutoKickApiOffKickEnabled = dungeonAutoKickApiOffKickEnabled
		it.dungeonAutoKickInformKickedEnabled = dungeonAutoKickInformKickedEnabled
		it.dungeonAutoKickCacheEnabled = dungeonAutoKickCacheEnabled
		it.partyFinderGuiStatsEnabled = partyFinderGuiStatsEnabled
		it.partyFinderHighlightsEnabled = partyFinderHighlightsEnabled
		it.partyFinderMemberCountEnabled = partyFinderMemberCountEnabled
		it.partyFinderRightClickEnabled = partyFinderRightClickEnabled
		it.pickaxeAbilityCooldownModuleEnabled = pickaxeAbilityCooldownModuleEnabled
		it.pickaxeAbilityCooldownShowReady = pickaxeAbilityCooldownShowReady
		it.pickaxeAbilityCooldownAlertEnabled = pickaxeAbilityCooldownAlertEnabled
		it.pickaxeAbilityCooldownAlertSoundId = pickaxeAbilityCooldownAlertSoundId
		it.pickaxeAbilityCooldownAlertSoundVolume = pickaxeAbilityCooldownAlertSoundVolume
		it.pickaxeAbilityCooldownAlertSoundPitch = pickaxeAbilityCooldownAlertSoundPitch
		it.pickaxeAbilityCooldownAlertText = pickaxeAbilityCooldownAlertText
		it.pickobulusHelperModuleEnabled = pickobulusHelperModuleEnabled
		it.pickaxeAbilityBlockInMineshaftEnabled = pickaxeAbilityBlockInMineshaftEnabled
		it.miningSpreadModuleEnabled = miningSpreadModuleEnabled
		it.miningSpreadRecordEnabled = miningSpreadRecordEnabled
		it.miningSpreadShowLastEnabled = miningSpreadShowLastEnabled
		it.miningSpreadPreviewEnabled = miningSpreadPreviewEnabled
		it.miningSpreadAdvisorEnabled = miningSpreadAdvisorEnabled
		it.commissionsModuleEnabled = commissionsModuleEnabled
		it.commissionsHudEnabled = commissionsHudEnabled
		it.commissionsHighlightEnabled = commissionsHighlightEnabled
		it.commissionsAutoClaimEnabled = commissionsAutoClaimEnabled
		it.commissionsAdvisorEnabled = commissionsAdvisorEnabled
		it.commissionsHudShowLeft = commissionsHudShowLeft
		it.commissionsHudHideDone = commissionsHudHideDone
		it.commissionsHighlightMithril = commissionsHighlightMithril
		it.commissionsHighlightTitanium = commissionsHighlightTitanium
		it.commissionsHighlightMineshaftPortals = commissionsHighlightMineshaftPortals
		it.commissionsTitaniumWait = commissionsTitaniumWait
		it.commissionsFaceOverlay = commissionsFaceOverlay
		it.miningSpreadAdvisorTracer = miningSpreadAdvisorTracer
		it.miningSpreadAdvisorFollowUp = miningSpreadAdvisorFollowUp
		it.miningSpreadAdvisorFaceOverlay = miningSpreadAdvisorFaceOverlay
		it.fireFreezeModuleEnabled = fireFreezeModuleEnabled
		it.fireFreezeMobTimerEnabled = fireFreezeMobTimerEnabled
		it.fireFreezeFreezeTimerEnabled = fireFreezeFreezeTimerEnabled
		it.fireFreezeStrongMobsOnly = fireFreezeStrongMobsOnly
		it.fireFreezeBoxFrozenMobsEnabled = fireFreezeBoxFrozenMobsEnabled
		it.fireFreezeCustomCircleEnabled = fireFreezeCustomCircleEnabled
		it.fireFreezeCircleColorHex = fireFreezeCircleColorHex
		it.fireFreezeCircleLineWidth = fireFreezeCircleLineWidth
		it.fireFreezeRefreezeAlertEnabled = fireFreezeRefreezeAlertEnabled
		it.fireFreezeRefreezeAlertSoundId = fireFreezeRefreezeAlertSoundId
		it.fireFreezeRefreezeAlertSoundVolume = fireFreezeRefreezeAlertSoundVolume
		it.fireFreezeRefreezeAlertSoundPitch = fireFreezeRefreezeAlertSoundPitch
		it.mineshaftAutoWarpModuleEnabled = mineshaftAutoWarpModuleEnabled
		it.mineshaftAutoWarpCorpseRule = mineshaftAutoWarpCorpseRule
		it.mineshaftAutoWarpDelayMs = mineshaftAutoWarpDelayMs
		it.mineshaftAutoWarpWindowMs = mineshaftAutoWarpWindowMs
		it.autoMinerModuleEnabled = autoMinerModuleEnabled
		it.autoMinerStartProfileId = autoMinerStartProfileId
		it.autoMinerStartLoadoutSlot = autoMinerStartLoadoutSlot
		it.autoMinerMode = autoMinerMode
		it.autoMinerVariationPercent = autoMinerVariationPercent
		it.autoMinerLookSpeedPercent = autoMinerLookSpeedPercent
		it.autoMinerIdleTimeoutSeconds = autoMinerIdleTimeoutSeconds
		it.autoMinerUseAbility = autoMinerUseAbility
		it.autoMinerGourmandMode = autoMinerGourmandMode
		it.autoMinerGourmandAlertEnabled = autoMinerGourmandAlertEnabled
		it.autoMinerGourmandAlertSoundId = autoMinerGourmandAlertSoundId
		it.autoMinerGourmandAlertSoundVolume = autoMinerGourmandAlertSoundVolume
		it.autoMinerGourmandAlertSoundPitch = autoMinerGourmandAlertSoundPitch
		it.autoMinerMineshaftHunting = autoMinerMineshaftHunting
		it.autoMinerWishedShaft = autoMinerWishedShaft
		it.autoMinerWarpsBack = autoMinerWarpsBack
		it.autoMinerPortalAlertSoundId = autoMinerPortalAlertSoundId
		it.autoMinerPortalAlertSoundVolume = autoMinerPortalAlertSoundVolume
		it.autoMinerPortalAlertSoundPitch = autoMinerPortalAlertSoundPitch
		it.autoMinerMaxRuntimeMinutes = autoMinerMaxRuntimeMinutes
		it.autoMinerFailsafeRotation = autoMinerFailsafeRotation
		it.autoMinerFailsafeStaffChat = autoMinerFailsafeStaffChat
		it.autoMinerFailsafeNameMention = autoMinerFailsafeNameMention
		it.autoMinerFailsafeChatWords = autoMinerFailsafeChatWords
		it.autoMinerFailsafeLowHealth = autoMinerFailsafeLowHealth
		it.autoMinerFailsafeAlertEnabled = autoMinerFailsafeAlertEnabled
		it.autoMinerFailsafeAlertSoundId = autoMinerFailsafeAlertSoundId
		it.autoMinerFailsafeAlertSoundVolume = autoMinerFailsafeAlertSoundVolume
		it.autoMinerFailsafeAlertSoundPitch = autoMinerFailsafeAlertSoundPitch
		it.autoMinerStatusHudEnabled = autoMinerStatusHudEnabled
		it.commissionMacroModuleEnabled = commissionMacroModuleEnabled
		it.commissionMacroStartProfileId = commissionMacroStartProfileId
		it.commissionMacroStartLoadoutSlot = commissionMacroStartLoadoutSlot
		it.commissionMacroPigeonClaim = commissionMacroPigeonClaim
		it.commissionMacroUseAbility = commissionMacroUseAbility
		it.commissionMacroStopAtMineshaft = commissionMacroStopAtMineshaft
		it.commissionMacroMineshaftSoundId = commissionMacroMineshaftSoundId
		it.commissionMacroMineshaftSoundVolume = commissionMacroMineshaftSoundVolume
		it.commissionMacroMineshaftSoundPitch = commissionMacroMineshaftSoundPitch
		it.commissionMacroEtherwarp = commissionMacroEtherwarp
		it.commissionMacroVariationPercent = commissionMacroVariationPercent
		it.commissionMacroLookSpeedPercent = commissionMacroLookSpeedPercent
		it.commissionMacroIdleTimeoutSeconds = commissionMacroIdleTimeoutSeconds
		it.commissionMacroMaxRuntimeMinutes = commissionMacroMaxRuntimeMinutes
		it.commissionMacroFailsafeRotation = commissionMacroFailsafeRotation
		it.commissionMacroFailsafeStaffChat = commissionMacroFailsafeStaffChat
		it.commissionMacroFailsafeNameMention = commissionMacroFailsafeNameMention
		it.commissionMacroFailsafeChatWords = commissionMacroFailsafeChatWords
		it.commissionMacroFailsafeLowHealth = commissionMacroFailsafeLowHealth
		it.commissionMacroFailsafeAlertEnabled = commissionMacroFailsafeAlertEnabled
		it.commissionMacroFailsafeAlertSoundId = commissionMacroFailsafeAlertSoundId
		it.commissionMacroFailsafeAlertSoundVolume = commissionMacroFailsafeAlertSoundVolume
		it.commissionMacroFailsafeAlertSoundPitch = commissionMacroFailsafeAlertSoundPitch
		it.commissionMacroStatusHudEnabled = commissionMacroStatusHudEnabled
		it.routeMinerModuleEnabled = routeMinerModuleEnabled
		it.routeMinerStartProfileId = routeMinerStartProfileId
		it.routeMinerStartLoadoutSlot = routeMinerStartLoadoutSlot
		it.routeMinerOres = LinkedHashSet(routeMinerOres)
		it.routeMinerBuiltRoute = routeMinerBuiltRoute
		it.routeMinerUseAbility = routeMinerUseAbility
		it.routeMinerAotvTravel = routeMinerAotvTravel
		it.routeMinerMineshaftAlertEnabled = routeMinerMineshaftAlertEnabled
		it.routeMinerMineshaftSoundId = routeMinerMineshaftSoundId
		it.routeMinerMineshaftSoundVolume = routeMinerMineshaftSoundVolume
		it.routeMinerMineshaftSoundPitch = routeMinerMineshaftSoundPitch
		it.routeMinerVariationPercent = routeMinerVariationPercent
		it.routeMinerLookSpeedPercent = routeMinerLookSpeedPercent
		it.routeMinerIdleTimeoutSeconds = routeMinerIdleTimeoutSeconds
		it.routeMinerMaxRuntimeMinutes = routeMinerMaxRuntimeMinutes
		it.routeMinerFailsafeRotation = routeMinerFailsafeRotation
		it.routeMinerFailsafeStaffChat = routeMinerFailsafeStaffChat
		it.routeMinerFailsafeNameMention = routeMinerFailsafeNameMention
		it.routeMinerFailsafeChatWords = routeMinerFailsafeChatWords
		it.routeMinerFailsafeLowHealth = routeMinerFailsafeLowHealth
		it.routeMinerFailsafeAlertEnabled = routeMinerFailsafeAlertEnabled
		it.routeMinerFailsafeAlertSoundId = routeMinerFailsafeAlertSoundId
		it.routeMinerFailsafeAlertSoundVolume = routeMinerFailsafeAlertSoundVolume
		it.routeMinerFailsafeAlertSoundPitch = routeMinerFailsafeAlertSoundPitch
		it.routeMinerStatusHudEnabled = routeMinerStatusHudEnabled
		it.mineshaftAutoWarpInviteNames = mineshaftAutoWarpInviteNames
		it.mineshaftAutoWarpInviteTimeoutSeconds = mineshaftAutoWarpInviteTimeoutSeconds
		it.mineshaftAutoWarpAskWhenBusy = mineshaftAutoWarpAskWhenBusy
		it.deploybleModuleEnabled = deploybleModuleEnabled
		it.slayerModuleEnabled = slayerModuleEnabled
		it.slayerSpawnAnnouncerEnabled = slayerSpawnAnnouncerEnabled
		it.slayerBlazePhaseDisplayEnabled = slayerBlazePhaseDisplayEnabled
		it.slayerBlazeColoredMobsEnabled = slayerBlazeColoredMobsEnabled
		it.slayerRngMeterDisplayEnabled = slayerRngMeterDisplayEnabled
		it.slayerRngMeterOptimalRemovalEnabled = slayerRngMeterOptimalRemovalEnabled
		it.slayerRngMeterCompactMode = slayerRngMeterCompactMode
		it.slayerRngMeterUseMagicFind = slayerRngMeterUseMagicFind
		it.slayerRngMeterMagicFind = slayerRngMeterMagicFind
		it.slayerRngMeterActiveSlayer = slayerRngMeterActiveSlayer
		it.slayerRngMeterState = slayerRngMeterState.mapValues { entry -> entry.value.copy() }.toMutableMap()
		it.slayerRngMeterWikiCacheUpdatedAtMs = slayerRngMeterWikiCacheUpdatedAtMs
		it.slayerRngMeterWikiCache = slayerRngMeterWikiCache.mapValues { entry -> entry.value.copy() }.toMutableMap()
		it.slayerSpawnAnnouncerText = slayerSpawnAnnouncerText
		it.slayerSpawnAnnouncerSoundId = slayerSpawnAnnouncerSoundId
		it.slayerSpawnAnnouncerSoundVolume = slayerSpawnAnnouncerSoundVolume
		it.slayerSpawnAnnouncerSoundPitch = slayerSpawnAnnouncerSoundPitch
		it.dailiesModuleEnabled = dailiesModuleEnabled
		it.dailiesSelectedTasks = dailiesSelectedTasks.toMutableList()
		it.dailiesReminderEnabled = dailiesReminderEnabled
		it.dailiesReminderTitleEnabled = dailiesReminderTitleEnabled
		it.dailiesMutedReminders = dailiesMutedReminders.toMutableList()
		it.dailiesReminderSoundId = dailiesReminderSoundId
		it.dailiesReminderSoundVolume = dailiesReminderSoundVolume
		it.dailiesReminderSoundPitch = dailiesReminderSoundPitch
		it.dailiesHudEnabled = dailiesHudEnabled
		it.dailiesHudMaxLines = dailiesHudMaxLines
		it.dailiesHudHideWhenDone = dailiesHudHideWhenDone
		it.dailiesHudShowTimers = dailiesHudShowTimers
		it.dailiesCooldownOverrides = dailiesCooldownOverrides.toMutableMap()
		it.dailiesHoneyGoal = dailiesHoneyGoal
		it.dailiesCustomTasks = dailiesCustomTasks.map { task -> task.copy() }.toMutableList()
		it.dailiesProgress = dailiesProgress.mapValues { entry -> entry.value.copy() }.toMutableMap()
		it.minigamesOnline = minigamesOnline
		it.minigameInviteToasts = minigameInviteToasts
		it.minigameSounds = minigameSounds
		it.minigameProgress = minigameProgress.copy()
		it.travelWarpsLocked = travelWarpsLocked.toMutableMap()
		it.fairySoulProgress = FairySoulProfile.copyAll(fairySoulProgress)
		it.travelWarpsLearned = travelWarpsLearned.mapValues { entry -> entry.value.copy() }.toMutableMap()
		it.uiAccentColor = uiAccentColor
		it.uiStyleVersion = uiStyleVersion
		it.uiAnimationsEnabled = uiAnimationsEnabled
		it.uiLastCategory = uiLastCategory
		it.uiLastSection = uiLastSection
		it.menuLayout = menuLayout.toMutableMap()
		it.menuFavorites = menuFavorites.toMutableList()
		it.backendSyncEnabled = backendSyncEnabled
		it.hudElements = hudElements.mapValues { entry -> entry.value.copy() }.toMutableMap()
	}
}

/** Account-bound completion of one daily task; [periodKey] names the reset period the completion belongs to. */
class DailyProgress() {
	@JvmField var completedAtMs: Long = 0L
	@JvmField var periodKey: String = ""
	@JvmField var progress: Int = 0
	@JvmField var automatic: Boolean = false

	fun copy(): DailyProgress = DailyProgress().also {
		it.completedAtMs = completedAtMs
		it.periodKey = periodKey
		it.progress = progress
		it.automatic = automatic
	}
}

/** A user-made, manually tracked daily task. [reset] and [group] hold enum names from [DailiesCatalog]. */
class DailyCustomTask() {
	@JvmField var id: String = ""
	@JvmField var name: String = ""
	@JvmField var group: String = ""
	@JvmField var reset: String = ""
	@JvmField var cooldownMinutes: Int = 24 * 60
	@JvmField var icon: String = ""

	fun copy(): DailyCustomTask = DailyCustomTask().also {
		it.id = id
		it.name = name
		it.group = group
		it.reset = reset
		it.cooldownMinutes = cooldownMinutes
		it.icon = icon
	}
}

class SlayerRngMeterState() {
	@JvmField var currentMeter: Long = -1L
	@JvmField var gainPerBoss: Long = -1L
	@JvmField var goalNeeded: Long = -1L
	@JvmField var itemGoal: String = "?"
	@JvmField var lastSelectedItemGoal: String = ""
	@JvmField var oddsPercent: Double = -1.0
	@JvmField var lastSelectedOddsPercent: Double = -1.0

	fun copy(): SlayerRngMeterState = SlayerRngMeterState().also {
		it.currentMeter = currentMeter
		it.gainPerBoss = gainPerBoss
		it.goalNeeded = goalNeeded
		it.itemGoal = itemGoal
		it.lastSelectedItemGoal = lastSelectedItemGoal
		it.oddsPercent = oddsPercent
		it.lastSelectedOddsPercent = lastSelectedOddsPercent
	}
}

class SlayerRngMeterDropCache() {
	@JvmField var slayer: String = ""
	@JvmField var item: String = ""
	@JvmField var oddsPercent: Double = -1.0
	@JvmField var goalNeeded: Long = -1L

	fun copy(): SlayerRngMeterDropCache = SlayerRngMeterDropCache().also {
		it.slayer = slayer
		it.item = item
		it.oddsPercent = oddsPercent
		it.goalNeeded = goalNeeded
	}
}

class HealthResponse {
	@JvmField var status: String = ""
}

class BackendHideonleafTrackedItem {
	@JvmField var amount: Long = 0L
	@JvmField var timesDropped: Long = 0L
	@JvmField var pricePerUnit: Double = 0.0
}

class BackendHideonleafState {
	@JvmField var minecraftUuid: String = ""
	@JvmField var minecraftUsername: String = ""
	@JvmField var kills: Long = 0L
	@JvmField var totalShards: Long = 0L
	@JvmField var totalProfit: Double = 0.0
	@JvmField var profitPerHour: Double = 0.0
	@JvmField var totalDurationMs: Long = 0L
	@JvmField var updatedAt: Long = 0L
	@JvmField var revision: Long = 0L
	@JvmField var items: MutableMap<String, BackendHideonleafTrackedItem> = mutableMapOf()
}

sealed class BackendHideonleafMutation {
	abstract val type: String
}

class BackendHideonleafIncrementMutation : BackendHideonleafMutation() {
	override val type: String = "increment"
	@JvmField var kills: Long = 0L
	@JvmField var totalDurationMs: Long = 0L
	@JvmField var items: MutableMap<String, BackendHideonleafTrackedItem> = mutableMapOf()
}

class BackendHideonleafResetMutation : BackendHideonleafMutation() {
	override val type: String = "reset"
}

class BackendHideonleafMutationRequest {
	@JvmField var requestId: String = ""
	@JvmField var expectedRevision: Long = 0L
	@JvmField var mutation: BackendHideonleafMutation = BackendHideonleafResetMutation()
}

class BackendHideonleafMutationResponse {
	@JvmField var replayed: Boolean = false
	@JvmField var state: BackendHideonleafState = BackendHideonleafState()
	@JvmField var error: String = ""
}

data class BackendHideonleafMutationResult(
	val httpStatus: Int,
	val response: BackendHideonleafMutationResponse?,
)

/** One profit tracker's lifetime record of `/api/trackers/<kind>` (backend README "Profit trackers"). */
class BackendTrackerState {
	@JvmField var kind: String = ""
	@JvmField var revision: Long = 0L
	@JvmField var updatedAt: Long = 0L
	@JvmField var counters: LinkedHashMap<String, Double> = LinkedHashMap()
	@JvmField var items: LinkedHashMap<String, Long> = LinkedHashMap()
}

sealed class BackendTrackerMutation {
	abstract val type: String
}

class BackendTrackerIncrementMutation : BackendTrackerMutation() {
	override val type: String = "increment"
	@JvmField var counters: Map<String, Double> = emptyMap()
	@JvmField var items: Map<String, Long> = emptyMap()
}

class BackendTrackerResetMutation : BackendTrackerMutation() {
	override val type: String = "reset"
}

class BackendTrackerMutationRequest {
	@JvmField var requestId: String = ""
	@JvmField var expectedRevision: Long = 0L
	@JvmField var mutation: BackendTrackerMutation = BackendTrackerResetMutation()
}

class BackendTrackerMutationResponse {
	@JvmField var replayed: Boolean = false
	@JvmField var state: BackendTrackerState? = null
	@JvmField var error: String = ""
}

data class BackendTrackerMutationResult(
	val httpStatus: Int,
	val response: BackendTrackerMutationResponse?,
)

class BackendMobModelState {
	@JvmField var minecraftUsername: String = ""
	@JvmField var enabled: Boolean = false
	@JvmField var entityType: String = "minecraft:zombie"
	@JvmField var variant: String = ""
	@JvmField var baby: Boolean = false
	@JvmField var showArmor: Boolean = true
	@JvmField var showHeldItems: Boolean = true
	@JvmField var scale: Float = 1.0f
	@JvmField var updatedAt: Long = 0L
}

class BackendMobModelStatesResponse {
	@JvmField var states: MutableList<BackendMobModelState> = mutableListOf()
}

/** Response from GET /api/skyblock/prices */
class BackendPricePayload {
	@JvmField var prices: Map<String, ItemPrice> = emptyMap()
}

class ItemPrice {
	/** Instant-buy price per unit from the Bazaar buy-summary. */
	@JvmField var buyPrice: Double = 0.0
	/** Instant-sell price per unit from the Bazaar sell-summary. */
	@JvmField var sellPrice: Double = 0.0
	/** Unix-ms timestamp when the Bot last fetched this from Hypixel. */
	@JvmField var lastUpdated: Long = 0L
}

class BackendAuctionHousePriceResponse {
	@JvmField var items: MutableList<BackendAuctionHouseItemPrice> = mutableListOf()
	@JvmField var sources: BackendAuctionHouseSources = BackendAuctionHouseSources()
	@JvmField var partial: Boolean = false
}

class BackendAuctionHouseItemPrice {
	@JvmField var itemId: String = ""
	@JvmField var lowestBin: Double? = null
	@JvmField var bazaarSellReference: Double? = null
}

class BackendAuctionHouseSources {
	@JvmField var lowestBin: BackendAuctionHouseSourceStatus = BackendAuctionHouseSourceStatus()
	@JvmField var bazaar: BackendAuctionHouseSourceStatus = BackendAuctionHouseSourceStatus()
}

class BackendAuctionHouseSourceStatus {
	@JvmField var available: Boolean = false
	@JvmField var fetchedAt: Long? = null
	@JvmField var stale: Boolean = false
}

class BackendHighClassDiceTrackerResponse {
	@JvmField var ok: Boolean = false
	@JvmField var itemId: String = ""
	@JvmField var displayName: String = ""
	@JvmField var currentLbin: Long = 0L
	@JvmField var median7d: Long = 0L
	@JvmField var percentAboveMedian: Double = 0.0
	@JvmField var goodToSell: Boolean = false
	@JvmField var thresholdPercentAboveMedian: Double = 15.0
	@JvmField var historyWindowMs: Long = 604800000L
	@JvmField var sampleCount: Int = 0
	@JvmField var lastUpdated: Long = 0L
	@JvmField var source: String = ""
	@JvmField var error: String = ""
}

class BackendSlayerRngMeterResponse {
	@JvmField var ok: Boolean = false
	@JvmField var source: String = ""
	@JvmField var updatedAt: Long = 0L
	@JvmField var code: String = ""
	@JvmField var drops: MutableList<BackendSlayerRngMeterDrop> = mutableListOf()
}

class BackendSlayerRngMeterDrop {
	@JvmField var slayer: String = ""
	@JvmField var item: String = ""
	@JvmField var oddsPercent: Double = -1.0
	@JvmField var goalNeeded: Long = -1L
}

class BackendDungeonStatsResponse {
	@JvmField var ok: Boolean = false
	@JvmField var username: String = ""
	@JvmField var uuid: String = ""
	@JvmField var profileName: String = ""
	@JvmField var selected: Boolean = false
	@JvmField var stats: BackendDungeonStats = BackendDungeonStats()
	@JvmField var cachedAt: Long = 0L
	@JvmField var code: String = ""
	@JvmField var error: String = ""
}

class BackendDungeonPlayersResponse {
	@JvmField var ok: Boolean = false
	@JvmField var players: MutableMap<String, BackendDungeonStatsResponse> = mutableMapOf()
	@JvmField var error: String = ""
}

class BackendDungeonStats {
	@JvmField var catacombsLevel: Double = 0.0
	@JvmField var catacombsXp: Double = 0.0
	@JvmField var secrets: Long = 0L
	@JvmField var bloodMobKills: Long = 0L
	@JvmField var watcherKills: Long = 0L
	@JvmField var adjustedSecrets: Long = 0L
	@JvmField var averageSecrets: Double = 0.0
	@JvmField var totalRuns: Int = 0
	@JvmField var magicalPower: Int = 0
	@JvmField var inventoryApi: Boolean = false
	@JvmField var classAverage: Double = 0.0
	@JvmField var totalClassXp: Double = 0.0
	@JvmField var tunings: MutableList<String> = mutableListOf()
	@JvmField var classes: MutableMap<String, BackendDungeonClassStats> = mutableMapOf()
	@JvmField var floors: BackendDungeonFloors = BackendDungeonFloors()
	@JvmField var armor: MutableList<BackendDungeonArmorPiece> = mutableListOf()
	@JvmField var missingItems: MutableList<BackendDungeonMissingItem> = mutableListOf()
}

class BackendDungeonClassStats {
	@JvmField var level: Double = 0.0
	@JvmField var xp: Double = 0.0
}

class BackendDungeonFloors {
	@JvmField var normal: MutableMap<String, BackendDungeonFloorStats> = mutableMapOf()
	@JvmField var master: MutableMap<String, BackendDungeonFloorStats> = mutableMapOf()
}

class BackendDungeonFloorStats {
	@JvmField var sPbMs: Long = 0L
	@JvmField var sPlusPbMs: Long = 0L
	@JvmField var bestTimeMs: Long = 0L
	@JvmField var completions: Int = 0
}

class BackendDungeonArmorPiece {
	@JvmField var slot: String = ""
	@JvmField var displayName: String = ""
	@JvmField var lore: MutableList<String> = mutableListOf()
}

class BackendDungeonMissingItem {
	@JvmField var name: String = ""
	@JvmField var shortName: String = ""
}

object TextFormatter {
	@JvmStatic
	fun apply(template: String, vararg replacements: String): String {
		var result = template
		var index = 0
		while (index + 1 < replacements.size) {
			result = result.replace(replacements[index], replacements[index + 1])
			index += 2
		}

		return result
	}
}
