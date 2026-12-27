package de.xclipsen.ircbridge.autominer

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.CommissionTracker
import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MiningFaceAim
import de.xclipsen.ircbridge.MiningSpeedTracker
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.PickaxeAbilityCooldownFeature
import de.xclipsen.ircbridge.PickobulusHelperFeature
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotMaxRuntime
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.autominer.walk.MinerWalk
import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.mixin.MultiPlayerGameModeAccessor
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The shared mining engine of the Auto Miner and the Commission Macro: it mines the ore in reach on the mining islands
 * (Dwarven Mines with the Glacite Tunnels, Crystal Hollows, Gold Mine, Deep Caverns; never inside a Glacite Mineshaft)
 * for the module that started it, its [MinerDriver]: the stationary Auto Miner ([AutoMinerDriver]) or the Commission
 * Macro ([CommissionMacro]), which chooses the commission, travels to its ore (walking, etherwarping, `/warp camp`) and
 * claims. The driver gives the plan and the settings ([MinerSettings]); everything around the mining it does through its
 * hooks. The player may walk, sneak, sprint and jump meanwhile ([AutomationInput.playerMovement]) while the engine keeps
 * the camera: it re-aims at the target from the moving eye every tick, keeps digging while the block stays in reach and
 * sight, lets it go otherwise, and picks from the new surroundings (the next block is checked again once the eye moved).
 *
 * Digging is vanilla's own: the bot holds the attack key ([AutomationInput.holdAttack]) and turns the camera onto the
 * target ([HumanRotation], [steer]: a lazy point near where the camera comes from, a loose aim that drifts only within
 * the block's face, and a lean towards the next block while the dig runs); `continueDestroyBlock` starts and continues the dig, and Hypixel breaks the block when its
 * server-side mining ticks are done (the client predicts nothing, Mining Fatigue keeps its own progress at zero). The
 * bot never times a break: it reacts to the block change from the server, turns to the next target picked ahead
 * ([AutoMinerTargeting.pick] with `after`) and keeps the key held while it turns, so the ticks spent on the broken
 * block count towards the next one (carry-over). The held key only reads down while the crosshair is on the target
 * (or on the block that just broke), so nothing else is ever dug. A dig vanilla would not start again on the same block
 * (a regenerated block, a dig the key let go of) is restarted with one real click. No packet is sent by the mod.
 *
 * Targets come from [AutoMinerTargeting] under the driver's plan ([AutoMinerPlan]); the Auto Miner's Mithril Gourmand
 * mines Mithril (Titanium only while no Mithril can be mined) with the ability always on. Picks follow the last targets
 * (vein, direction) so the order looks human. The pickaxe ability is used when the tab list says it is ready (Pickobulus
 * aimed by [AutoMinerTargeting.pickobulusAim] at the plan's targets; the driver may hold it back). Failsafes go through
 * the shared [BotFailsafe]; screens through [BotScreenPolicy] (a server menu right after the player's own key press is a
 * quiet stop); the run limit through [BotMaxRuntime].
 *
 * Client thread only. Started through the Macro Launcher (each module's row and toggle key, `/xclipsen miner start`,
 * `/xclipsen commissionmacro start`); one module runs at a time.
 */
object AutoMinerBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/autominer")

	enum class State(val label: String) {
		SWITCH_TOOL("Switching to the pickaxe"),
		MINING("Mining"),
		WAITING("Waiting for ore, mouse free"),
		ABILITY("Using the ability"),
		WALKING("Walking to ore"),
		CLAIM("Claiming commissions"),
		/** The driver travels by a server warp ([MinerDriver.tickTravel]); the player may be between worlds. */
		TRAVEL("Travelling"),
	}

	/** How a dig on the current target has to be (re)started. */
	private enum class Restart { NONE, RELEASE, CLICK }

	private enum class AbilityPhase { AIM, CLICKED }

	/** Start/stop key, also in the module settings (Start/Stop Key). */
	internal val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.auto_miner", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	var isRunning = false
		private set
	var state = State.MINING
		private set
	/** The module running the engine (the last one after a stop). */
	internal var driver: MinerDriver = AutoMinerDriver
		private set
	private val settings: MinerSettings get() = driver.settings
	internal var stateTicks = 0
		private set
	private var runTicks = 0
	private var runStartMs = 0L
	private var lastStopReason = ""
	private var pauseScreenOpen = false
	private var screenGraceTicks = 0
	internal var toolSlot = -1
		private set
	private var toolSwitchTicks = 0

	/** One per module, so its chat lines and records carry the module's name. */
	private val failsafes = HashMap<String, BotFailsafe>()
	internal var failsafe = failsafeFor(AutoMinerDriver)
		private set
	private val failsafeAlert = BotFailsafeAlert { driver.settings.failsafeAlertSound() }
	private val alarm = RepeatingSound()

	// ── Target and dig ───────────────────────────────────────────────

	private var target: AutoMinerTargeting.TargetPick? = null
	/** The block being mined or turned to. */
	internal val targetBlock: BlockPos? get() = target?.pos
	/** The next target, picked ahead with `after` = [target] once its dig runs. */
	private var next: AutoMinerTargeting.TargetPick? = null
	private var nextPickTick = Long.MIN_VALUE / 2
	private var targetTick = 0L
	/** Tick the dig on [target] was seen starting (a START sent by vanilla), or -1. */
	private var digStartTick = -1L
	private var restart = Restart.NONE
	private var restartTick = 0L
	private var staleTicks = 0
	private var offTargetSettledTicks = 0
	/**
	 * The block that just broke under the crosshair: the held key may stay on it until the dig of the next one starts,
	 * so the ticks spent on it carry over. [carryState] is what it turned into (bedrock, air).
	 */
	private var carryPos: BlockPos? = null
	private var carryState: BlockState? = null
	private var lastDestroying = false
	private var lastDestroyPos: BlockPos? = null
	/** Blocks given up on (stuck, not hittable), with the tick they may be picked again. */
	private val excluded = HashMap<BlockPos, Long>()
	/** Blocks given up at least once this run ([exclude]). */
	private val excludedBefore = HashSet<BlockPos>()
	private var pickTick = Long.MIN_VALUE / 2
	private var waitingSinceMs = 0L
	/** The driver's mined blocks still due to grow back ([MinerDriver.regrowthDue]) at the last waiting tick. */
	private var regrowthDue = 0
	private var lastWaitPickTick = Long.MIN_VALUE / 2

	// ── The player's own movement ────────────────────────────────────

	/** The eye in the last tick, and the last tick it moved (the player walks, sneaks, jumps or falls). */
	private var lastEye: Vec3? = null
	internal var lastMoveTick = Long.MIN_VALUE / 2
		private set
	/** Camera and held slot of the last tick, and the player's own presses seen so far ([trackPlayerInput]). */
	private var lookYaw = 0.0f
	private var lookPitch = 0.0f
	private var lastSlot = -1
	private var seenPresses = 0L
	private var seenUses = 0L
	/** When the player last acted themselves (turn, press, own slot change), and last used an item while waiting. */
	internal var lastPlayerInputTick = Long.MIN_VALUE / 2
		private set
	private var lastPlayerUseTick = Long.MIN_VALUE / 2
	/** Mouse turns swallowed by the lock ([onLockedMouseTurn]) and whether they asked for a handover. */
	private var lockedTurnDegrees = 0.0
	private var lockedTurnMs = 0L
	private var mouseHandover = false
	private var handovers = 0
	/** The player acted themselves: the next pick from nothing takes the block nearest the crosshair ([request]). */
	private var crosshairPick = false
	/** The eye the camera's aim was last turned from; a moved eye re-aims ([followTarget]). */
	private var aimEye: Vec3? = null
	/** The point on [target] the camera heads for: its aim, or the lean towards [next] ([leanTowardsNext]). */
	private var lookPoint: Vec3? = null
	/** The next block the camera leans towards while the target's dig runs; null before the lean. */
	private var leanFor: BlockPos? = null
	/** The crosshair box of [target]'s face around its ray-checked aim, from [aimEye] ([AutoMinerTargeting.faceBox]). */
	private var aimBox: HumanRotation.AimBox? = null
	/** Ticks the crosshair has been off [target] while its dig runs, and how often the camera went back for it. */
	private var offDigTicks = 0
	private var offDigReturns = 0
	private val random = java.util.Random()
	/** The rare pauses between two blocks: a hesitation before a long turn, a glance away now and then. */
	private val quirks = AutoMinerLookQuirks()
	/** The last block broke by the bot's own dig: the turn to the next one may pause first ([startQuirk]). */
	private var quirkReady = false
	/** The turn to the new target waits for this tick (a hesitation or glance runs), or -1. */
	private var holdUntilTick = -1L
	private val glanceTurn = DoubleArray(2)
	private var hesitations = 0
	private var glances = 0
	/** The small body moves while mining (steps and sneak taps). */
	private val bodyMoves = AutoMinerBodyMoves()
	/** The bot's sneak tap holds the key until this tick, or -1. */
	private var sneakTapEnd = -1L
	/** The second tap of a double tap starts at this tick, or -1. */
	private var sneakTapNext = -1L
	/** Tick the bot last pressed or let go of sneak: the eye's crouch move after it is not the player's move. */
	private var crouchChangeTick = Long.MIN_VALUE / 2
	private var sneakTaps = 0
	/** The bot's step holds its movement key ([WalkKeys]) until this tick, or -1. */
	private var stepEnd = -1L
	/** Eye moves until this tick are the bot's own step (its key, then the coast), not the player's. */
	private var stepMoveUntil = Long.MIN_VALUE / 2
	/** Where the steps began (feet x, z): NaN until the first step and after a move of the player's own or the walker's. */
	private var stepAnchorX = Double.NaN
	private var stepAnchorZ = Double.NaN
	private var steps = 0
	private var sneakSteps = 0
	/**
	 * Pickobulus is ready but no throw starts here: no centre is reachable and a block sits right above the head (the
	 * throw starts above the eye). The next body move is a step out from under it ([tryStep] with `throwStep`), at once.
	 */
	private var throwStepWanted = false
	private var throwStepRetryTick = Long.MIN_VALUE / 2
	private var throwSteps = 0
	/** A sneaked step crouches first; its movement key starts once the player crouches ([tickBodyMoves]). */
	private var pendingStep: PendingStep? = null

	private class PendingStep(val key: Int, val plan: AutoMinerBodyMoves.StepPlan, val slippery: Boolean, val since: Long)
	/** The eye when [next] was picked, and when the last pick while waiting ran. */
	private var nextEye: Vec3? = null
	private var waitPickEye: Vec3? = null
	private var walkedBlocks = 0.0
	/** Targets let go because the walk took them out of reach or sight, and new aim points on the same block. */
	private var leftBehind = 0
	private var reaims = 0
	/** Targets and throws given up because another player stood in the line. */
	private var playerBlocks = 0
	/** Another player in the way of the mining or the walk ([MinerWalk] reports its own), and the time lost to them. */
	internal val inWay = PlayerInWay()

	// ── Human-like order ─────────────────────────────────────────────

	/** The last target and the one before it ([AutoMinerTargeting.Trail]), and when the last one was taken. */
	private var trailLast: BlockPos? = null
	private var trailFamily: String? = null
	private var trailBefore: BlockPos? = null
	private var trailTick = Long.MIN_VALUE / 2

	// ── Plan ─────────────────────────────────────────────────────────

	/** What the bot mines this tick ([AutoMinerPlan], from the driver); resolved every tick while it runs. */
	internal var plan: AutoMinerPlan.Plan? = null
		private set

	// ── Pickaxe ability ──────────────────────────────────────────────

	private var abilityPhase = AbilityPhase.AIM
	private var abilityName = ""
	private var abilityClickTick = -1L
	private var abilityClickMs = 0L
	private var abilityRetryMs = 0L
	/** The use lines seen before the click ([PickaxeAbilityCooldownFeature.usedLines]): one more means it was used. */
	private var usedLinesAtClick = 0
	/** Clicks again after "on cooldown for Ns." in this cooldown, and whether one is due once [abilityRetryMs] passed. */
	private var reclicks = 0
	private var reclickPending = false
	private var abilityAim: Vec3? = null
	/** Pickobulus: the point on [abilityCenter] the throw hits; the aim follows it while the eye moves. */
	private var abilityHit: Vec3? = null
	private var abilityCenter: BlockPos? = null

	// ── Mithril Gourmand ─────────────────────────────────────────────

	/** The Mithril Gourmand runs (from its chat lines; reset on a world change). */
	var gourmandActive = false
		private set
	private val tasty = TastyMithrilCounter()
	/** A Mithril Gourmand ran during this run: only then does the stop summary name the Tasty Mithril. */
	private var gourmandInRun = false
	/**
	 * A Pickobulus thrown during the Mithril Gourmand, for the debug trace (whether its blocks drop Tasty Mithril is not
	 * documented): the Tasty Mithril, counted and in the inventory, and the miner's own breaks at the click, the throw's
	 * predicted targets and Hypixel's destroyed count, logged [GOURMAND_THROW_LOG_TICKS] after the click.
	 */
	private class GourmandThrow(val tick: Long, val tasty: Int, val inventory: Int, val mined: Int, val predicted: Int) {
		var used = false
		var destroyed = -1
	}
	private var gourmandThrow: GourmandThrow? = null
	/** Target blocks the aimed Pickobulus throw is predicted to break. */
	private var abilityTargets = 0

	/** When the player last held one of their own movement keys: a driver's walk yields to them. */
	internal var playerInputMs = 0L
		private set
	/** The pickaxe ability: when it was seen ready, its last use and measured cooldown (for the driver's throw rules). */
	private var abilityReadySeenMs = 0L
	private var abilityUsedMs = 0L
	private var abilityCooldownMs = (PickobulusPolicy.DEFAULT_COOLDOWN_TICKS * MS_PER_TICK).toLong()

	// ── Statistics ───────────────────────────────────────────────────

	private var blocksMined = 0
	private var takenByOthers = 0
	private var stuckTargets = 0
	private var missedAims = 0
	private var restarts = 0
	private var abilityUses = 0
	private var lastBreakTicks = 0L

	// ── HUD text, rebuilt on ticks ────────────────────────────────────

	@Volatile
	internal var hudLines: List<String> = emptyList()
		private set

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() = Unit

	// ── Lifecycle hooks ──────────────────────────────────────────────

	fun onTick(client: Minecraft) {
		failsafeAlert.tick(client)
		alarm.tick()
		pollKey(client, AutoMinerDriver)
		pollKey(client, CommissionMacro)
		if (!isRunning) return
		tickRun(client)
		if (isRunning) client.player?.let { MinerReplayTrace.onTick(it, settings.label, state.name) }
	}

	private fun tickRun(client: Minecraft) {
		runTicks++
		stateTicks++
		HumanRotation.speedFactor = settings.lookSpeed
		if (state == State.TRAVEL) {
			tickTravel(client)
			if (runTicks % HUD_REFRESH_TICKS == 0 || stateTicks == 1) refreshHud()
			return
		}
		val player = client.player
		val level = client.level
		val gameMode = client.gameMode
		if (player == null || level == null || gameMode == null) {
			stop("no player", BotStopCause.FAILSAFE)
			return
		}
		HumanRotation.onTick(player)
		// Mining Spread feeds the Mining Speed while it runs; without it the miner keeps the tab value fresh itself.
		if (!MiningSpreadFeature.isActive) MiningSpeedTracker.onTick(client)
		if (!settings.moduleEnabled) {
			stop("${settings.label} module disabled", BotStopCause.USER)
			return
		}
		val screen = client.gui.screen()
		pauseScreenOpen = screen is PauseScreen
		if (screen != null && !(screenGraceTicks > 0 && screen is ChatScreen) && !driver.ownsScreen(screen)) {
			// The player's own screens stop quietly, also a server menu right after their own key or click; one the server
			// shows by itself (a menu, a loading screen) is a failsafe.
			val kind = BotScreenPolicy.kindOf(screen)
			val sincePress = BotOwnInput.msSincePress()
			val ownMenu = BotScreenPolicy.isOwnMenu(screen, sincePress)
			val cause = BotScreenPolicy.stopCause(kind, travelling = false, hopping = false, ownMenu = ownMenu)
			if (cause != null) {
				AutoMinerDebug.log {
					"SCREEN ${screen.javaClass.simpleName} '${screen.title.string.take(SCREEN_TITLE_LOG_LENGTH)}' kind=$kind " +
						"ownPress=${if (sincePress == Long.MAX_VALUE) "never" else "${sincePress}ms ago"} -> ${cause.name.lowercase(Locale.ROOT)}"
				}
				stop(if (ownMenu) "you opened a server menu" else BotScreenPolicy.stopReason(screen, cause), cause)
				return
			}
		}
		if (screenGraceTicks > 0) screenGraceTicks--
		if (WalkKeys.playerPressing()) playerInputMs = System.currentTimeMillis()
		failsafe.check(player, moveGuards = true)?.let {
			stop(it, BotStopCause.FAILSAFE)
			return
		}
		if (LocationTracker.isInMineshaft) {
			failsafe.record("island", "inside a Glacite Mineshaft", "stop")
			stop("entered a Glacite Mineshaft", BotStopCause.FAILSAFE)
			return
		}
		if (tickMaxRuntime()) return
		if (inWay.stuck) {
			val reason = "a player is in the way for ${PlayerInWay.LIMIT_TICKS / TICKS_PER_SECOND} s"
			failsafe.record("player in the way", "$reason in $state", "stop")
			stop(reason, BotStopCause.FAILSAFE)
			return
		}
		trackMovement(player)
		trackPlayerInput(client, player)
		if (state == State.CLAIM) {
			endBodyMoves()
			driver.tickClaim(client, player)
			if (runTicks % HUD_REFRESH_TICKS == 0 || stateTicks == 1) refreshHud()
			return
		}
		if (!driver.beforeMining(client, player)) {
			endBodyMoves()
			return
		}
		val current = resolvePlan()
		plan = current
		PickaxeAbilityCooldownFeature.automationTracking = current.useAbility
		if (current.useAbility) trackAbilityReady(System.currentTimeMillis())
		expireExcluded()
		if (gourmandActive && driver.followsGourmand && runTicks % TASTY_SAMPLE_TICKS == 0) tasty.onInventory(countTastyMithril(player), HotbarSwapGuard.currentTick())
		logGourmandThrow(player)
		when (state) {
			State.SWITCH_TOOL -> tickSwitchTool(player)
			State.ABILITY -> tickAbility(client, player, gameMode)
			State.MINING, State.WAITING -> tickMining(client, player, gameMode)
			State.WALKING -> driver.tickWalking(client, player)
			State.CLAIM, State.TRAVEL -> Unit
		}
		observeDig(gameMode)
		tickBodyMoves(client, player)
		// While waiting the player has the hands: their use click (AOTV) and attack key pass through.
		AutomationInput.playerHands = state == State.WAITING
		if (runTicks % HUD_REFRESH_TICKS == 0 || stateTicks == 1) refreshHud()
	}

	/** Per frame, before mouse turning: applies the eased rotation. */
	fun onFrame() {
		if (!isRunning) return
		val player = Minecraft.getInstance().player ?: return
		HumanRotation.onFrame(player)
		MinerReplayTrace.onFrame(player)
	}

	/**
	 * Per frame, the player's mouse turn that [locksMouse] swallows (vanilla `turn` arguments): turns in quick
	 * succession that add up to [MOUSE_HANDOVER_DEGREES] hand over on the next tick ([trackPlayerInput]); a bumped
	 * mouse does not.
	 */
	fun onLockedMouseTurn(yaw: Double, pitch: Double) {
		if (!isRunning || (yaw == 0.0 && pitch == 0.0)) return
		val now = System.currentTimeMillis()
		if (now - lockedTurnMs > MOUSE_TURN_WINDOW_MS) lockedTurnDegrees = 0.0
		lockedTurnMs = now
		lockedTurnDegrees += (abs(yaw) + abs(pitch)) * VANILLA_TURN_SCALE
		if (lockedTurnDegrees >= MOUSE_HANDOVER_DEGREES) mouseHandover = true
	}

	/**
	 * User mouse turning is ignored while the bot steers the camera; while it waits for ore the mouse is free, so the
	 * player can walk (or AOTV, [trackPlayerInput]) to the next spot, and the miner goes on there by itself.
	 */
	fun locksMouse(): Boolean = isRunning && state != State.WAITING && state != State.TRAVEL

	/** [key]'s Start/Stop key: stops its own run; starts go through the Macro Launcher (its profile and loadout first). */
	private fun pollKey(client: Minecraft, key: MinerDriver) {
		while (key.toggleKey.consumeClick()) {
			when {
				isRunning && driver === key -> stop("stopped by keybind", BotStopCause.USER)
				isRunning -> announce("stop the ${settings.label} first.")
				else -> MacroLauncher.startOrCancel(client, key.launcher)
			}
		}
	}

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (isRunning) driver.onMessage(message.string, overlay)
		if (overlay || !(isRunning || AutoMinerOptions.moduleEnabled)) return
		val text = message.string
		if (isRunning) {
			failsafe.onChat(text)?.let { result ->
				if (result.stops) {
					stop(result.message, BotStopCause.FAILSAFE)
					return
				}
				announce(result.message)
			}
		}
		when (val event = AutoMinerChat.parse(text)) {
			AutoMinerChat.Event.GourmandStarted -> {
				if (gourmandActive) return
				gourmandActive = true
				tasty.reset()
				if (isRunning && driver.followsGourmand) gourmandInRun = true
				AutoMinerDebug.log { "GOURMAND started" }
				if (isRunning && driver.followsGourmand) {
					dropTargets("Mithril Gourmand")
					announce("Mithril Gourmand: mining Mithril in ${if (AutoMinerOptions.gourmandFastest) "Fastest" else "Best"} mode.")
				}
			}
			AutoMinerChat.Event.GourmandEnded -> {
				if (!gourmandActive) return
				gourmandActive = false
				AutoMinerDebug.log { "GOURMAND ended, tasty=${tasty.count}" }
				if (isRunning && driver.followsGourmand) {
					dropTargets("Mithril Gourmand ended")
					announce("Mithril Gourmand ended (${tasty.count} Tasty Mithril): back to your targets.")
				}
			}
			is AutoMinerChat.Event.DonLeaving -> {
				if (!AutoMinerOptions.moduleEnabled || !AutoMinerOptions.gourmandAlert || !((isRunning && driver.followsGourmand) || gourmandActive)) return
				alarm.start(AutoMinerOptions.gourmandSound, DON_ALERT_REPEATS, DON_ALERT_INTERVAL_TICKS)
				val left = if (event.seconds >= 60) "${event.seconds / 60} min" else "${event.seconds} s"
				announce("Don Expresso leaves in $left: hand in your Tasty Mithril.")
			}
			AutoMinerChat.Event.Portal -> if (isRunning) driver.onPortal()
			is AutoMinerChat.Event.TastyMithril -> if (isRunning && gourmandActive) tasty.onChat(event.amount, HotbarSwapGuard.currentTick())
			is AutoMinerChat.Event.PickobulusDestroyed -> gourmandThrow?.destroyed = event.blocks
			null -> Unit
		}
	}

	/** Every client-side block change ([de.xclipsen.ircbridge.mixin.LevelChunkMixin]): to the running driver. */
	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (!isRunning) return
		MinerReplayTrace.onBlockChanged(pos, oldState, newState)
		driver.onBlockChanged(pos, oldState, newState)
	}

	/**
	 * World change or disconnect: a run stops (a world change the failsafe did not expect is a failsafe), unless the
	 * driver travels (its own server warp) or expects this one ([MinerDriver.expectsWorldChange], a server restart's
	 * evacuation): then the driver goes on from wherever the player lands.
	 */
	fun onWorldChange(disconnect: Boolean) {
		gourmandActive = false
		alarm.cancel()
		if (!isRunning) return
		if (disconnect) {
			val own = pauseScreenOpen || Minecraft.getInstance().gui.screen() is PauseScreen
			stop("disconnected", BotScreenPolicy.disconnectCause(own), disconnectAlert = true)
			return
		}
		val expected = state != State.TRAVEL && driver.expectsWorldChange()
		if (state == State.TRAVEL || expected) {
			// The driver's own server warp: the run goes on once the player stands where it warped to.
			failsafe.onWorldChange()
			if (expected) travel("the server restarted")
			driver.onTravelWorldChange()
			lastEye = null
			AutoMinerDebug.log { "WORLD change while travelling${if (expected) " (expected by the ${settings.label})" else ""}" }
			return
		}
		val reason = failsafe.onWorldChange() ?: "moved to another world"
		stop(reason, BotStopCause.FAILSAFE)
	}

	fun shutdown() {
		stop("client stopping", BotStopCause.USER, announce = false)
		alarm.cancel()
	}

	// ── Start / stop ─────────────────────────────────────────────────

	/**
	 * Why [start] would refuse [module] before it looks at the hotbar, or null. The Macro Launcher shows it on the module's
	 * row; field reads only.
	 */
	internal fun startBlocker(module: MinerDriver): String? = when {
		!module.settings.moduleEnabled -> "enable the ${module.settings.label} module first"
		isRunning && driver !== module -> "stop the ${settings.label} first"
		// All of them share the automation inputs and the camera rotation.
		HideonleafBot.isRunning -> "stop the Hideonleaf Macro first"
		EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
		!LocationTracker.isOnHypixelSkyBlock -> "join SkyBlock first"
		LocationTracker.isInMineshaft -> "doesn't work inside a Glacite Mineshaft"
		else -> module.startBlocker()
	}

	/** [module] runs the engine. */
	internal fun isRunning(module: MinerDriver): Boolean = isRunning && driver === module

	/** The running module's name for other features' messages ("stop the Commission Macro first"). */
	fun runningLabel(): String = settings.label

	/** Starts the engine for [module]; returns an error message (already announced in chat) or null. */
	internal fun start(client: Minecraft, module: MinerDriver): String? {
		if (isRunning) return "already running"
		driver = module
		val player = client.player ?: return fail("no player")
		startBlocker(module)?.let { return fail(it) }
		val slot = findToolSlot(player) ?: return fail(NO_TOOL)
		AutoMinerDebug.resetKeys()
		AutomationDebug.sink = AutoMinerDebug.sink
		AutomationInput.activate()
		// The player keeps walking, sneaking, sprinting and jumping themselves; the bot keeps the camera and the attack key.
		AutomationInput.playerMovement = true
		// The player may take another item (AOTV) any time: the bot hands over and takes its tool back at the next ore.
		AutomationInput.playerHotbar = true
		HumanRotation.clear()
		HumanRotation.speedFactor = settings.lookSpeed
		toolSlot = slot
		failsafe = failsafeFor(module)
		failsafe.start(player, failsafeOptions(slot))
		resetRun()
		val startPlan = resolvePlan()
		plan = startPlan
		PickaxeAbilityCooldownFeature.automationTracking = startPlan.useAbility
		gourmandInRun = gourmandActive && module.followsGourmand
		runStartMs = System.currentTimeMillis()
		screenGraceTicks = SCREEN_GRACE_TICKS
		isRunning = true
		if (module.onStart(player, runStartMs)) {
			setState(State.TRAVEL, "start away from where it mines")
		} else {
			setState(if (player.inventory.selectedSlot == slot) State.MINING else State.SWITCH_TOOL, "start")
		}
		AutoMinerDebug.log {
			"START ${settings.label} at ${AutomationDebug.xyz(player.x, player.y, player.z)} island=${miningIsland()} area='${LocationTracker.currentArea}' " +
				"zone='${LocationTracker.currentZone}' tool=${slot + 1} mode=${modeLabel()} " +
				"families=${startPlan.families.sorted()} ability=${startPlan.useAbility}"
		}
		MinerReplayTrace.onStart(settings.label)
		announce(if (state == State.TRAVEL) "started: ${modeLabel()}, warping to the Dwarven Base Camp first." else "started: ${modeLabel()}.")
		LOGGER.info("{} started on {} ({})", settings.label, miningIsland(), modeLabel())
		refreshHud()
		return null
	}

	/** Stops the bot for [reason]; [cause] decides whether the failsafe alert plays. */
	fun stop(reason: String, cause: BotStopCause, announce: Boolean = true, disconnectAlert: Boolean = false) {
		if (!isRunning) return
		AutoMinerDebug.log { "STOP '$reason' (${cause.name.lowercase(Locale.ROOT)}) in $state | ${statusLine(driver)}" }
		isRunning = false
		MinerReplayTrace.onStop()
		lastStopReason = reason
		driver.onStop()
		AutomationInput.deactivate()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		HumanRotation.clear()
		// The rotation is shared with the etherwarp waypoint assist, which always turns at the normal speed.
		HumanRotation.speedFactor = 1.0
		if (AutomationDebug.sink === AutoMinerDebug.sink) AutomationDebug.sink = null
		PickaxeAbilityCooldownFeature.automationTracking = false
		val summary = summaryLine()
		target = null
		next = null
		carryPos = null
		excluded.clear()
		excludedBefore.clear()
		plan = null
		hudLines = emptyList()
		if (announce) {
			announce(cause.announcement(reason))
			announce(summary)
		}
		if (cause.alerts || disconnectAlert) failsafeAlert.request(disconnectAlert)
		LOGGER.info("{} stopped ({}): {} | {}", settings.label, cause.name.lowercase(Locale.ROOT), reason, summary)
	}

	private fun resetRun() {
		target = null
		next = null
		carryPos = null
		excluded.clear()
		excludedBefore.clear()
		digStartTick = -1L
		restart = Restart.NONE
		staleTicks = 0
		offTargetSettledTicks = 0
		pickTick = Long.MIN_VALUE / 2
		nextPickTick = Long.MIN_VALUE / 2
		lastWaitPickTick = Long.MIN_VALUE / 2
		waitingSinceMs = 0L
		regrowthDue = 0
		abilityRetryMs = 0L
		abilityClickTick = -1L
		abilityClickMs = 0L
		reclicks = 0
		reclickPending = false
		abilityAim = null
		abilityHit = null
		abilityCenter = null
		lastEye = null
		lastMoveTick = Long.MIN_VALUE / 2
		aimEye = null
		lookPoint = null
		leanFor = null
		aimBox = null
		offDigTicks = 0
		offDigReturns = 0
		quirkReady = false
		holdUntilTick = -1L
		hesitations = 0
		glances = 0
		quirks.reset(HotbarSwapGuard.currentTick())
		sneakTapEnd = -1L
		sneakTapNext = -1L
		crouchChangeTick = Long.MIN_VALUE / 2
		sneakTaps = 0
		stepEnd = -1L
		stepMoveUntil = Long.MIN_VALUE / 2
		stepAnchorX = Double.NaN
		stepAnchorZ = Double.NaN
		steps = 0
		sneakSteps = 0
		throwStepWanted = false
		throwStepRetryTick = Long.MIN_VALUE / 2
		throwSteps = 0
		pendingStep = null
		bodyMoves.reset(HotbarSwapGuard.currentTick())
		nextEye = null
		waitPickEye = null
		walkedBlocks = 0.0
		leftBehind = 0
		reaims = 0
		playerBlocks = 0
		inWay.cleared()
		trailLast = null
		trailFamily = null
		trailBefore = null
		trailTick = Long.MIN_VALUE / 2
		blocksMined = 0
		takenByOthers = 0
		stuckTargets = 0
		missedAims = 0
		restarts = 0
		abilityUses = 0
		lastBreakTicks = 0L
		runTicks = 0
		toolSwitchTicks = 0
		pauseScreenOpen = false
		lastDestroying = false
		lastDestroyPos = null
		playerInputMs = 0L
		gourmandThrow = null
		abilityTargets = 0
		abilityReadySeenMs = 0L
		abilityUsedMs = 0L
		abilityCooldownMs = (PickobulusPolicy.DEFAULT_COOLDOWN_TICKS * MS_PER_TICK).toLong()
		lastPlayerInputTick = Long.MIN_VALUE / 2
		lastPlayerUseTick = Long.MIN_VALUE / 2
		lockedTurnDegrees = 0.0
		mouseHandover = false
		handovers = 0
		crosshairPick = false
		lastSlot = -1
		seenPresses = BotOwnInput.pressCount
		seenUses = BotOwnInput.usePressCount
	}

	private fun failsafeOptions(slot: Int) = BotFailsafe.Options(
		watchedSlots = intArrayOf(slot),
		lowHealthFraction = if (settings.lowHealth) BotFailsafe.DEFAULT_LOW_HEALTH_FRACTION else 0.0,
		forcedRotationDegrees = if (settings.forcedRotation) BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES else 0.0f,
		heldSlot = true,
		playerSlotChanges = true,
		// The player's own teleports while they have the hands (AOTV, etherwarp): a jump soon after their use click.
		expectedMove = object : BotFailsafe.ExpectedMove {
			override fun isExpected(tick: Long): Boolean =
				tick - lastPlayerUseTick <= PLAYER_TELEPORT_WINDOW_TICKS || driver.expectsTeleport(tick)
			override fun describe(tick: Long): String = listOfNotNull(
				if (lastPlayerUseTick < 0) null else "your last use click while waiting ${tick - lastPlayerUseTick}t ago",
				driver.describeTeleports(tick),
			).joinToString(", ")
		},
		stopOnDeath = true,
		stayOnIsland = true,
		stayOnServer = true,
		stopOnWorldChange = true,
		chatStaff = settings.staffChat,
		chatNameMention = settings.nameMention,
		chatWords = settings.chatWords,
		chatTriggers = listOf(BotFailsafe.ChatTrigger.inventoryFull(stops = false, message = "your inventory is full: new drops may be lost.")),
	)

	internal fun setState(next: State, why: String) {
		if (state != next) AutoMinerDebug.log { "STATE $state -> $next ($why)" }
		state = next
		stateTicks = 0
	}

	/** Max Runtime: a miner standing still is always safe to stop, unless its ability use is in flight; a walk ends first. */
	private fun tickMaxRuntime(): Boolean {
		val limit = settings.maxRuntimeMinutes
		if (limit <= 0) return false
		val elapsed = System.currentTimeMillis() - runStartMs
		val safe = BotMaxRuntime.safeToStop(busy = state == State.ABILITY || state == State.CLAIM, standingStill = state != State.WALKING, sneakHeld = false)
		return when (BotMaxRuntime.decide(elapsed, limit, safe)) {
			BotMaxRuntime.Decision.RUN, BotMaxRuntime.Decision.WIND_DOWN -> false
			BotMaxRuntime.Decision.STOP, BotMaxRuntime.Decision.FORCE_STOP -> {
				stop(BotMaxRuntime.reason(limit), BotStopCause.END)
				true
			}
		}
	}

	// ── Tool ─────────────────────────────────────────────────────────

	internal fun findToolSlot(player: LocalPlayer): Int? {
		if (HypixelOres.isMiningTool(player.mainHandItem)) return player.inventory.selectedSlot
		return (0 until HOTBAR_SLOTS).firstOrNull { HypixelOres.isMiningTool(player.inventory.getItem(it)) }
	}

	private fun tickSwitchTool(player: LocalPlayer) {
		AutomationInput.releaseAttack()
		if (AutomationInput.selectHotbar(player, toolSlot) && HypixelOres.isMiningTool(player.mainHandItem)) {
			setState(State.MINING, "tool in hand")
			return
		}
		if (++toolSwitchTicks > TOOL_SWITCH_TIMEOUT_TICKS) stop("could not switch to the mining tool in slot ${toolSlot + 1}", BotStopCause.FAILSAFE)
	}

	/**
	 * The driver sets out on a server warp in the middle of the run (cold, a server restart): the mining lets go of its
	 * targets, the attack key, the camera and body moves, and [State.TRAVEL] hands every tick to [MinerDriver.tickTravel].
	 */
	internal fun travel(why: String) {
		releaseForTrip(why)
		endBodyMoves()
		HumanRotation.clear()
		setState(State.TRAVEL, why)
	}

	/** The tool back in hand, then mining (after a claim, a travel or the player's own item). */
	internal fun resumeTool(why: String) {
		toolSwitchTicks = 0
		setState(State.SWITCH_TOOL, why)
	}

	/** Lets go of the targets and the attack key for a trip of the driver (a claim). */
	internal fun releaseForTrip(why: String) {
		AutomationInput.releaseAttack()
		dropTargets(why)
		carryPos = null
	}

	/**
	 * The player stands somewhere new after the driver's travel (another island or server): the failsafes take it as the
	 * place to stay on and the hotbar as it is now; the tool is looked up again.
	 */
	internal fun adoptPlace(player: LocalPlayer) {
		findToolSlot(player)?.let { toolSlot = it }
		failsafe.start(player, failsafeOptions(toolSlot))
		lastEye = null
	}

	/** A sound played [repeats] times, [intervalTicks] apart (the Don Expresso and portal alarms). */
	internal fun alarm(sound: BotFailsafeAlert.Sound, repeats: Int, intervalTicks: Int) = alarm.start(sound, repeats, intervalTicks)

	/**
	 * The player's own input. A held-slot change the bot did not make (scroll wheel, hotbar key; one the server forced
	 * already stopped the run in the failsafe) or a deliberate mouse turn ([onLockedMouseTurn]) hands over: the bot lets
	 * go and waits, mouse and hands free. While waiting,
	 * a turn of the free mouse or an own key or button press holds off the next pick and the claim trip
	 * ([PLAYER_SETTLE_TICKS]); a use click there (AOTV) makes the teleport after it the player's own.
	 */
	private fun trackPlayerInput(client: Minecraft, player: LocalPlayer) {
		val tick = HotbarSwapGuard.currentTick()
		val yaw = player.yRot
		val pitch = player.xRot
		val slot = player.inventory.selectedSlot
		val presses = BotOwnInput.pressCount
		val uses = BotOwnInput.usePressCount
		val mouse = mouseHandover
		mouseHandover = false
		val swapped = lastSlot in 0 until HOTBAR_SLOTS && slot != lastSlot &&
			!BotFailsafe.isOwnSlotChange(tick, AutomationInput.lastHotbarRequestTick, AutomationInput.hasPendingHotbarSwap)
		val waiting = state == State.WAITING
		// The first waiting tick may still carry the bot's last eased frame.
		val turned = waiting && stateTicks > 1 && (yaw != lookYaw || pitch != lookPitch)
		if (swapped || turned || mouse || (waiting && presses != seenPresses)) {
			lastPlayerInputTick = tick
			// Once the player rests, the miner goes on where they look.
			crosshairPick = true
		}
		if (waiting && uses != seenUses) lastPlayerUseTick = tick
		lookYaw = yaw
		lookPitch = pitch
		lastSlot = slot
		seenPresses = presses
		seenUses = uses
		if (waiting) return
		if (swapped) {
			handOver(client, player, "you took hotbar slot ${slot + 1}")
		} else if (mouse) {
			handOver(client, player, "you moved the mouse")
		}
	}

	/** The player took another item: the bot lets go of everything and waits with the mouse and hands free. */
	private fun handOver(client: Minecraft, player: LocalPlayer, why: String) {
		AutoMinerDebug.log { "HANDOVER in $state: $why" }
		when (state) {
			State.CLAIM -> driver.abortClaim(client)
			State.ABILITY -> endAbility(player, "handed over", failed = false)
			else -> Unit
		}
		AutomationInput.releaseAttack()
		driver.onHandOver(why)
		dropTargets(why)
		carryPos = null
		lockedTurnDegrees = 0.0
		handovers++
		enterWaiting(why)
	}

	private fun enterWaiting(why: String) {
		setState(State.WAITING, why)
		waitingSinceMs = System.currentTimeMillis()
		regrowthDue = 0
		// The mouse is free while waiting ([locksMouse]): the camera stays where the player turns it.
		HumanRotation.clear()
	}

	// ── Mining ───────────────────────────────────────────────────────

	private fun tickMining(client: Minecraft, player: LocalPlayer, gameMode: MultiPlayerGameMode) {
		val toolInHand = player.inventory.selectedSlot == toolSlot
		if (!toolInHand && state != State.WAITING) {
			resumeTool("the tool is not in hand")
			return
		}
		if (toolInHand && !HypixelOres.isMiningTool(player.mainHandItem)) {
			// The hotbar guard stops a changed tool slot; this only covers an item that lost its lore.
			stop(NO_TOOL, BotStopCause.FAILSAFE)
			return
		}
		val tick = HotbarSwapGuard.currentTick()
		val level = client.level ?: return
		// The broken block regenerated (or changed again): no longer a block the held key may rest on.
		carryPos?.let { pos -> if (level.getBlockState(pos) != carryState) carryPos = null }
		target?.let { current ->
			val now = level.getBlockState(current.pos)
			when {
				now != current.state -> onTargetGone(current, now.isAir || HypixelOres.family(now) == null)
				!AutoMinerTargeting.isStillMinable(client, current) -> {
					if (isMoving(tick)) leftBehind++
					dropTarget(if (isMoving(tick)) "out of reach after your move" else "no longer minable")
				}
				// Another player stepped between the eye and the block: never dig towards them.
				AutoMinerTargeting.playerInLine(client, player.eyePosition, current.aim) -> onPlayerInLine(client, player, current, tick)
				// Keeps digging while the player moves: the camera follows the block from the moving eye (after a pause).
				else -> if (holdUntilTick < 0) followTarget(client, player, current)
			}
		}
		if (target == null) {
			val prepared = next
			next = null
			val usable = prepared?.let { revalidated(client, player, it) }
			// One pick per tick: a second one waits for the next tick (the held key stays on the broken block meanwhile).
			if (usable == null && pickTick == tick) return
			val chosen = usable ?: pick(client, after = null)
			if (chosen == null) {
				tickWaiting(client, player)
				return
			}
			// Ore in reach while the player holds another item (AOTV): the tool first, then a fresh pick.
			if (!toolInHand) {
				resumeTool("ore in reach")
				return
			}
			beginTarget(client, chosen, player, gameMode)
		}
		target?.let { if (holdUntilTick >= 0 && (tick >= holdUntilTick || digStartTick >= 0)) endHold(client, player, it, tick) }
		val current = target ?: return
		if (state == State.WAITING) setState(State.MINING, "ore in reach")
		val hit = client.hitResult
		val onTarget = hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos == current.pos
		val accessor = gameMode as MultiPlayerGameModeAccessor
		val digging = gameMode.isDestroying && accessor.xclipsenDestroyBlockPos() == current.pos
		// Between two blocks only: a running dig is not thrown away for the ability, also not one vanilla started this
		// tick (observeDig only stamps it at the end of the tick).
		if (digStartTick < 0 && !digging && (tryAbility(client, player) || driver.tryClaim(player))) {
			// Both turn to the target again themselves afterwards.
			holdUntilTick = -1L
			return
		}
		when (restart) {
			Restart.RELEASE -> {
				// Vanilla still counts an old dig on this block: let go for a tick, so the click below starts a new one.
				AutomationInput.releaseAttack()
				if (!gameMode.isDestroying) restart = Restart.CLICK
			}
			Restart.CLICK -> {
				AutomationInput.holdAttack(::attackGuard)
				if (onTarget && tick - restartTick >= RESTART_CLICK_GAP_TICKS && AutomationInput.clickAttack(client, ::attackGuard)) {
					restartTick = tick
					restarts++
					AutoMinerDebug.log { "RESTART click on ${current.pos.toShortString()}" }
				}
				if (digging && digStartTick >= 0) restart = Restart.NONE
			}
			Restart.NONE -> {
				AutomationInput.holdAttack(::attackGuard)
				// The key went up on this block (the camera drifted off it): vanilla goes on without a new start.
				staleTicks = if (onTarget && !digging && accessor.xclipsenDestroyBlockPos() == current.pos) staleTicks + 1 else 0
				if (staleTicks >= STALE_TICKS) {
					staleTicks = 0
					restart = Restart.CLICK
					restartTick = Long.MIN_VALUE / 2
					AutoMinerDebug.log { "STALE dig on ${current.pos.toShortString()}: restarting" }
				}
			}
		}
		if (digStartTick >= 0 && !onTarget && !isMoving(tick) && restart == Restart.NONE) {
			// Again every OFF_DIG_RETRY_TICKS while it stays off (the return found no seen point, or lands short).
			if (++offDigTicks % OFF_DIG_RETRY_TICKS == OFF_DIG_TICKS) returnToAim(client, player, current)
		} else {
			offDigTicks = 0
		}
		if (holdUntilTick < 0) checkTimeouts(current, player, onTarget, tick)
		prePickNext(client, current, tick)
		leanTowardsNext(player, current)
	}

	private fun beginTarget(client: Minecraft, chosen: AutoMinerTargeting.TargetPick, player: LocalPlayer, gameMode: MultiPlayerGameMode) {
		if (crosshairPick) AutoMinerDebug.log { "CROSSHAIR pick ${chosen.pos.toShortString()} after your input" }
		crosshairPick = false
		driver.onOreInReach()
		// A player aims at the part of the block nearest to where they look, not at a random point of it.
		val pick = AutoMinerTargeting.lazyAimPoint(client, chosen.pos, player.lookAngle)?.let { chosen.copy(aim = it) } ?: chosen
		target = pick
		targetTick = HotbarSwapGuard.currentTick()
		if (trailLast != pick.pos) trailBefore = trailLast
		trailLast = pick.pos
		trailFamily = pick.family
		trailTick = targetTick
		digStartTick = -1L
		staleTicks = 0
		offTargetSettledTicks = 0
		waitingSinceMs = 0L
		val accessor = gameMode as MultiPlayerGameModeAccessor
		// The same block as vanilla's last dig (it regenerated, or the key let go of it): vanilla would not start it again.
		restart = when {
			accessor.xclipsenDestroyBlockPos() != pick.pos -> Restart.NONE
			gameMode.isDestroying -> Restart.RELEASE
			else -> Restart.CLICK
		}
		restartTick = Long.MIN_VALUE / 2
		leanFor = null
		offDigTicks = 0
		holdUntilTick = -1L
		val pause = quirkReady && state == State.MINING && startQuirk(client, player, pick, targetTick)
		quirkReady = false
		if (!pause) {
			aimBox = boxAround(client, player, pick.pos, pick.aim)
			steer(player, pick.aim, aimBox, fresh = true)
		}
		AutoMinerDebug.log {
			"TARGET ${pick.pos.toShortString()} ${pick.family} ticks=${pick.ticks} score=${AutomationDebug.d2(pick.score)} " +
				"vis=${AutomationDebug.d2(pick.visibility)} restart=$restart aim=${AutomationDebug.xyz(pick.aim.x, pick.aim.y, pick.aim.z)} " +
				"eye=${AutomationDebug.xyz(player.eyePosition.x, player.eyePosition.y, player.eyePosition.z)}"
		}
	}

	/**
	 * Between two blocks, now and then a human pause before the turn to [pick]: a short glance away (only where the
	 * crosshair meets no block in reach, so the held key digs nothing) or, before a long turn, a short hesitation. The
	 * turn to the block follows in [endHold]. False when neither comes now.
	 */
	private fun startQuirk(client: Minecraft, player: LocalPlayer, pick: AutoMinerTargeting.TargetPick, tick: Long): Boolean {
		if (quirks.glanceDue(tick)) {
			if (glance(client, player, pick.pos, tick)) return true
			quirks.postponeGlance(tick)
		}
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, pick.aim.x, pick.aim.y, pick.aim.z)
		val degrees = kotlin.math.hypot(Mth.wrapDegrees(rotation[0] - player.yRot).toDouble(), (rotation[1] - player.xRot).toDouble())
		val ticks = quirks.hesitationTicks(degrees)
		if (ticks == 0) return false
		hesitations++
		holdUntilTick = tick + ticks
		AutoMinerDebug.log { "HESITATE ${ticks}t before a ${AutomationDebug.d2(degrees)}deg turn to ${pick.pos.toShortString()}" }
		return true
	}

	/**
	 * A glance of 10 to 25 degrees, mostly sideways or up, at a direction without a block in reach whose turn does not
	 * sweep over the next block [next] (the held left click would start its dig on the way); false if none.
	 */
	private fun glance(client: Minecraft, player: LocalPlayer, next: BlockPos, tick: Long): Boolean {
		val level = client.level ?: return false
		val eye = player.eyePosition
		val reach = player.blockInteractionRange() + GLANCE_REACH_MARGIN
		repeat(AutoMinerLookQuirks.GLANCE_TRIES) {
			quirks.glanceOffset(glanceTurn)
			val yaw = player.yRot + glanceTurn[0].toFloat()
			val pitch = (player.xRot + glanceTurn[1].toFloat()).coerceIn(-GLANCE_MAX_PITCH, GLANCE_MAX_PITCH)
			val end = eye.add(Vec3.directionFromRotation(pitch, yaw).scale(reach))
			val hit = level.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
			if (hit.type != HitResult.Type.MISS) return@repeat
			if (sweepsOver(client, player, yaw, pitch, next)) return@repeat
			val ticks = quirks.glanceTicks()
			HumanRotation.setTarget(player, yaw, pitch, slack = GLANCE_SLACK, overshoot = false, fresh = true)
			holdUntilTick = tick + ticks
			quirks.glanced(tick)
			glances++
			AutoMinerDebug.log {
				"GLANCE ${ticks}t turn=${AutomationDebug.d2(glanceTurn[0])}/${AutomationDebug.d2(glanceTurn[1])}deg before the next block"
			}
			return true
		}
		return false
	}

	/** The turn from the camera's look to ([yaw], [pitch]) passes the crosshair over [pos] within reach (sampled rays). */
	private fun sweepsOver(client: Minecraft, player: LocalPlayer, yaw: Float, pitch: Float, pos: BlockPos): Boolean {
		val level = client.level ?: return false
		val eye = player.eyePosition
		val reach = player.blockInteractionRange()
		val yawTurn = Mth.wrapDegrees(yaw - player.yRot)
		val pitchTurn = pitch - player.xRot
		for (sample in 1 until GLANCE_SWEEP_SAMPLES) {
			val share = sample.toFloat() / GLANCE_SWEEP_SAMPLES
			val direction = Vec3.directionFromRotation(player.xRot + pitchTurn * share, player.yRot + yawTurn * share)
			val hit = level.clip(ClipContext(eye, eye.add(direction.scale(reach)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
			if (hit.type == HitResult.Type.BLOCK && hit.blockPos == pos) return true
		}
		return false
	}

	/** The pause before the turn to [current] ends (or its dig started anyway): the turn from where the camera is now. */
	private fun endHold(client: Minecraft, player: LocalPlayer, current: AutoMinerTargeting.TargetPick, tick: Long) {
		holdUntilTick = -1L
		targetTick = tick
		offTargetSettledTicks = 0
		val pick = if (digStartTick >= 0) {
			current
		} else {
			AutoMinerTargeting.lazyAimPoint(client, current.pos, player.lookAngle)?.let { current.copy(aim = it) } ?: current
		}
		target = pick
		aimBox = boxAround(client, player, pick.pos, pick.aim)
		steer(player, pick.aim, aimBox, fresh = true)
	}

	/** A precise turn to [point] (the Pickobulus throw, whose click waits for the exact settle). */
	private fun aimPrecise(player: LocalPlayer, point: Vec3) {
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		HumanRotation.setTarget(player, rotation[0], rotation[1])
	}

	/** The crosshair box of the face of [pos] around the ray-checked [aim], seen from the eye now. */
	private fun boxAround(client: Minecraft, player: LocalPlayer, pos: BlockPos, aim: Vec3): HumanRotation.AimBox? {
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, aim.x, aim.y, aim.z)
		return AutoMinerTargeting.faceBox(client, pos, aim, rotation[0], rotation[1])
	}

	/**
	 * Turns towards [point] on the target's face as a loose aim bounded by [box] (the face's crosshair box, the target
	 * moved into it): the camera glides there and then drifts a little, never leaving the block once on it, so its dig
	 * never restarts. [fresh] makes the turn a move of its own (the next block), [track] follows a moving eye,
	 * [durationMs] times a lean.
	 */
	private fun steer(
		player: LocalPlayer,
		point: Vec3,
		box: HumanRotation.AimBox?,
		fresh: Boolean = false,
		track: Boolean = false,
		durationMs: IntRange? = null,
	) {
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		HumanRotation.setTarget(
			player, rotation[0], rotation[1], track = track, slack = MINING_SLACK, durationMs = durationMs,
			overshoot = if (durationMs != null) false else null, box = box, fresh = fresh,
		)
		lookPoint = point
		aimEye = eye
	}

	/**
	 * Safety net: the crosshair left the target while its dig runs (a part of the face the box rays missed is hidden):
	 * straight back to a ray-checked point held there without drift, before the dig is lost. The point is seen from the
	 * eye where it is now (the body may have moved since the aim was picked): the aim, else the last look point, else a
	 * new point of the block.
	 */
	private fun returnToAim(client: Minecraft, player: LocalPlayer, current: AutoMinerTargeting.TargetPick) {
		offDigReturns++
		val seen = current.aim.takeIf { AutoMinerTargeting.canHit(client, current.pos, it) }
			?: lookPoint?.takeIf { AutoMinerTargeting.canHit(client, current.pos, it) }
			?: AutoMinerTargeting.lazyAimPoint(client, current.pos, player.lookAngle)
		val point = seen ?: current.aim
		if (point != current.aim) target = current.copy(aim = point)
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		AutoMinerDebug.log {
			"OFF ${current.pos.toShortString()} for ${offDigTicks}t during its dig: back to ${if (point == current.aim) "the aim" else "a point seen from here"}"
		}
		aimBox = HumanRotation.AimBox(rotation[0], rotation[0], rotation[1], rotation[1])
		leanFor = next?.pos
		steer(player, point, aimBox, fresh = true)
	}

	/**
	 * While the target's dig runs and the next block is known, the camera drifts part of the way towards the edge of the
	 * target's face that looks at the next block (never past [MiningFaceAim.AIM_LIMIT]), over about the rest of the dig:
	 * the turn after the break starts there, already moving. Once per next block.
	 */
	private fun leanTowardsNext(player: LocalPlayer, current: AutoMinerTargeting.TargetPick) {
		val upcoming = next ?: return
		if (state != State.MINING || digStartTick < 0 || leanFor == upcoming.pos || target !== current) return
		// The bot's own step moves the eye: followTarget keeps the camera on the aim, a lean waits for the next block.
		if (HotbarSwapGuard.currentTick() <= stepMoveUntil + STEP_SETTLE_TICKS) return
		leanFor = upcoming.pos
		val eye = player.eyePosition
		val center = Vec3.atCenterOf(current.pos)
		val from = lookPoint ?: current.aim
		val face = MiningFaceAim.faceOf(center, from)
		val towards = Vec3.atCenterOf(upcoming.pos).subtract(eye).normalize()
		val edge = MiningFaceAim.nearestPoint(center, face, eye, towards, MiningFaceAim.AIM_LIMIT)
		val share = LEAN_MIN_SHARE + random.nextDouble() * (LEAN_MAX_SHARE - LEAN_MIN_SHARE)
		val lean = from.add(edge.subtract(from).scale(share))
		if (lean.distanceToSqr(from) < LEAN_MIN_DISTANCE_SQ) return
		AutoMinerDebug.log { "LEAN on ${current.pos.toShortString()} towards ${upcoming.pos.toShortString()} share=${AutomationDebug.d2(share)}" }
		steer(player, lean, aimBox, durationMs = LEAN_MS)
	}

	/**
	 * Keeps the camera on [current] once the eye moved since the last aim (the player walks, sneaks, jumps): the same aim
	 * point seen from the new eye, or a new point of the block when a ray no longer reaches the old one (one ray; up to
	 * 16 more for a new point). No point in sight: the target is let go without an exclusion, the next pick takes over.
	 */
	private fun followTarget(client: Minecraft, player: LocalPlayer, current: AutoMinerTargeting.TargetPick) {
		val eye = player.eyePosition
		if (aimEye?.let { it.distanceToSqr(eye) < AIM_FOLLOW_EPSILON_SQ } == true) return
		aimEye = eye
		var point = lookPoint ?: current.aim
		if (!AutoMinerTargeting.canHit(client, current.pos, point)) {
			point = AutoMinerTargeting.lazyAimPoint(client, current.pos, player.lookAngle) ?: run {
				leftBehind++
				dropTarget("out of sight after your move")
				return
			}
			target = current.copy(aim = point)
			reaims++
		}
		aimBox = boxAround(client, player, current.pos, (target ?: current).aim)
		steer(player, point, aimBox, track = true)
	}

	/**
	 * Another player stands in the line to [current]: the camera goes to a part of the block that shows past them (the
	 * dig runs on), else the block rests ([PlayerInWay.REST_TICKS]) and the next pick takes another one.
	 */
	private fun onPlayerInLine(client: Minecraft, player: LocalPlayer, current: AutoMinerTargeting.TargetPick, tick: Long) {
		val point = AutoMinerTargeting.lazyAimPoint(client, current.pos, player.lookAngle)
		if (point == null) {
			playerBlocks++
			inWay.blocked(tick)
			excluded[current.pos] = tick + PlayerInWay.REST_TICKS
			dropTarget("a player is in the line")
			return
		}
		reaims++
		target = current.copy(aim = point)
		// A pause before the turn picks its own point once it ends ([endHold]).
		if (holdUntilTick >= 0) return
		aimBox = boxAround(client, player, current.pos, point)
		steer(player, point, aimBox, fresh = true)
	}

	/**
	 * The next target picked ahead, if it still stands, is in reach and not given up on. Its aim point must be in sight
	 * (the eye moved, a player stepped into the line, the spread left a block in front of it), else a new point of it,
	 * else none.
	 */
	private fun revalidated(client: Minecraft, player: LocalPlayer, prepared: AutoMinerTargeting.TargetPick): AutoMinerTargeting.TargetPick? {
		if (prepared.pos in excluded || !AutoMinerTargeting.isStillMinable(client, prepared)) return null
		if (AutoMinerTargeting.canHit(client, prepared.pos, prepared.aim)) return prepared
		return AutoMinerTargeting.aimPoint(client, prepared.pos)?.let { prepared.copy(aim = it) }
	}

	/** Records the eye every tick: a moved eye restarts the idle wait and spares a target the stuck and aim-miss checks. */
	private fun trackMovement(player: LocalPlayer) {
		val eye = player.eyePosition
		val previous = lastEye
		lastEye = eye
		if (previous == null) return
		val distance = previous.distanceToSqr(eye)
		if (distance < MOVE_EPSILON_SQ) return
		val tick = HotbarSwapGuard.currentTick()
		// The bot's own sneak tap only lowers or raises the eye: not a move of the player.
		val dx = eye.x - previous.x
		val dz = eye.z - previous.z
		if (dx * dx + dz * dz < MOVE_EPSILON_SQ && tick - crouchChangeTick <= CROUCH_SETTLE_TICKS) return
		lastMoveTick = tick
		walkedBlocks += kotlin.math.sqrt(distance)
		// A move that is not the bot's own step (the player's, the walker's, a push): the steps begin anew from there.
		if (tick > stepMoveUntil) stepAnchorX = Double.NaN
	}

	/**
	 * The small body moves while mining ([bodyMoves]): every 8 to 15 s a short step ([tryStep]) or a sneak tap, sometimes
	 * a double tap, while a dig runs and neither the player (their own walking or sneaking) nor the walker (Walk to Ore:
	 * searching or walking) moves the body. The crouch drops the eye at once, so a tap starts only when the crosshair from
	 * the lower eye still meets the block (the camera unmoved) and the aim point stays in sight from there, and it lets go
	 * only once the standing eye keeps the target too ([standingKeepsTarget]); the dig never breaks off. A sneaked step
	 * (a fast player, [AutoMinerBodyMoves.stepPlan]) crouches first, presses its movement key once crouched and lets go
	 * of sneak by the same rule. A step ends early on the player's own movement key or sneak, a sneaked one with its
	 * sneak. Either starts only with the camera at rest on its aim. Any state but mining ends either at once.
	 */
	private fun tickBodyMoves(client: Minecraft, player: LocalPlayer) {
		val tick = HotbarSwapGuard.currentTick()
		val mining = state == State.MINING && !driver.movesBody()
		// The player's own movement or sneak key (their sneak under the bot's own held one too) ends a step at once.
		val playerActs = WalkKeys.playerPressing() || AutomationInput.playerSneaking() || (!AutomationInput.sneak && player.isShiftKeyDown)
		pendingStep?.let { pending ->
			if (!mining || playerActs) {
				pendingStep = null
				releaseSneak(tick)
			} else if (player.isCrouching) {
				pendingStep = null
				startStep(pending.key, pending.plan, tick, pending.slippery)
			} else if (tick - pending.since >= CROUCH_WAIT_TICKS) {
				// No crouch came (no room for it): the held sneak lets go like a tap's.
				pendingStep = null
				sneakTapEnd = tick
				AutoMinerDebug.log { "STEP ${AutoMinerBodyMoves.keyName(pending.key)} dropped: no crouch after ${tick - pending.since}t" }
			}
			return
		}
		if (stepEnd >= 0) {
			if (mining && tick < stepEnd && !playerActs) return
			endStep()
			// The player took over: a sneaked step's sneak goes with the movement key.
			if (playerActs && sneakTapEnd >= 0) releaseSneak(tick)
			return
		}
		if (sneakTapEnd >= 0) {
			if (mining && tick < sneakTapEnd) return
			if (mining && tick < sneakTapEnd + SNEAK_MAX_EXTRA_TICKS && !standingKeepsTarget(client, player)) return
			// Held long enough (the targets after it were picked crouched): let go between two blocks, never in a dig.
			if (mining && tick < sneakTapEnd + SNEAK_HARD_LIMIT_TICKS && digStartTick >= 0 && !standingDigs(client, player)) return
			AutomationInput.sneak = false
			sneakTapEnd = -1L
			crouchChangeTick = tick
			return
		}
		if (!mining) {
			sneakTapNext = -1L
			return
		}
		if (throwStepWanted) {
			// The throw went or is no longer due: no step for it.
			if (!pickobulusSoon()) {
				throwStepWanted = false
			} else if (tick >= throwStepRetryTick) {
				if (isMoving(tick) || player.isShiftKeyDown || WalkKeys.playerPressing() || !HumanRotation.isSettled(player)) return
				if (tryStep(client, player, tick, throwStep = true)) {
					throwStepWanted = false
					throwSteps++
					bodyMoves.moved(tick)
					// The throw looks again once the step and its coast are over.
					abilityRetryMs = System.currentTimeMillis() + ((stepMoveUntil - tick + STEP_SETTLE_TICKS) * MS_PER_TICK).toLong()
				} else {
					throwStepRetryTick = tick + THROW_STEP_RETRY_TICKS
				}
				return
			}
		}
		if (sneakTapNext >= 0) {
			if (tick >= sneakTapNext) {
				sneakTapNext = -1L
				if (sneakTapSafe(client, player)) startSneakTap(tick, second = true)
			}
			return
		}
		if (!bodyMoves.due(tick)) return
		// Only with the camera at rest on its aim: a move during a turn or lean can pull the crosshair off the block.
		if (isMoving(tick) || player.isShiftKeyDown || WalkKeys.playerPressing() || !HumanRotation.isSettled(player)) {
			bodyMoves.postpone(tick)
			return
		}
		val stepFirst = bodyMoves.prefersStep()
		if (stepFirst && tryStep(client, player, tick)) {
			bodyMoves.moved(tick)
			return
		}
		if (sneakTapSafe(client, player)) {
			bodyMoves.moved(tick)
			startSneakTap(tick, second = false)
			if (bodyMoves.doubleTap()) sneakTapNext = sneakTapEnd + bodyMoves.tapGapTicks()
			return
		}
		if (!stepFirst && tryStep(client, player, tick)) {
			bodyMoves.moved(tick)
			return
		}
		bodyMoves.postpone(tick)
	}

	/**
	 * A short step while a dig runs: a tap of one movement key ([WalkKeys], the walker's key driver) for [bodyMoves]'
	 * 0.1 to 0.3 s (1 or 2 ticks on ice), sneaked when it would carry a fast player farther than a vanilla step
	 * ([AutoMinerBodyMoves.stepPlan]; then only if the crouch keeps the crosshair on the block, [sneakTapSafe], and
	 * checked from the lowered eye). Only standing on the ground, and only towards level, safe ground
	 * ([AutoMinerBodyMoves.stepClear], no other player in the way) from which the aim point stays in sight all along
	 * ([pointHits] from the predicted eyes) and turns at most [AutoMinerBodyMoves.MAX_AIM_TURN]: [followTarget] keeps
	 * the camera on it as the eye moves. While Pickobulus is about to be thrown ([pickobulusSoon]) no step ends under a
	 * block right above the head, where no throw starts. A [throwStep] ([throwStepWanted]) takes the longest tap and must
	 * end inside the driver's area ([MinerDriver.allowsStandingAt]).
	 */
	private fun tryStep(client: Minecraft, player: LocalPlayer, tick: Long, throwStep: Boolean = false): Boolean {
		val current = target ?: return false
		val level = client.level ?: return false
		if (digStartTick < 0 || holdUntilTick >= 0 || current.visibility < BODY_MOVE_MIN_VISIBLE) return false
		if (!player.onGround() || player.isInWater || player.isInLava || player.isPassenger || player.isFallFlying) return false
		val friction = level.getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble()
		val slippery = friction > WalkFollower.NORMAL_FRICTION + 0.01
		val speed = player.getAttributeValue(Attributes.MOVEMENT_SPEED)
		val plan = bodyMoves.stepPlan(slippery, speed, player.getAttributeValue(Attributes.SNEAKING_SPEED), friction, longest = throwStep)
		val ticks = plan.ticks
		val distance = plan.distance
		// A sneaked step crouches first: the crosshair must stay on the block from the lowered eye (as for a sneak tap).
		if (plan.sneak && !sneakTapSafe(client, player)) {
			AutoMinerDebug.log { "STEP${if (throwStep) " out" else ""} none ${ticks}t ~${AutomationDebug.d2(distance)} blocks sneaked: the crouch would lose the block" }
			return false
		}
		val cells = EtherwarpRays.levelCells(level)
		val feetCell = TravelRays.feetCell(cells, player.x, player.y, player.z)
		if (!WalkCells.standable(cells, feetCell)) return false
		val cellY = BlockPos.getY(feetCell)
		val feet = WalkCells.feetY(cells, feetCell)
		if (stepAnchorX.isNaN()) {
			stepAnchorX = player.x
			stepAnchorZ = player.z
		}
		val point = lookPoint ?: current.aim
		val eye = if (plan.sneak) player.eyePosition.subtract(0.0, crouchDrop(player), 0.0) else player.eyePosition
		val vector = DoubleArray(2)
		val keys = bodyMoves.stepOrder(player.x - stepAnchorX, player.z - stepAnchorZ, player.yRot, distance)
		val throwSoon = pickobulusSoon()
		val rejected = StringBuilder()
		for (key in keys) {
			AutoMinerBodyMoves.stepVector(key, player.yRot, vector)
			val dx = vector[0]
			val dz = vector[1]
			val reach = distance + AutoMinerBodyMoves.STEP_MARGIN
			val body = player.y + STEP_BODY_HEIGHT
			val why = when {
				// The camera follows the aim point as the eye moves: a step that swings it far would pull the crosshair off.
				AutoMinerBodyMoves.aimTurn(eye.x, eye.y, eye.z, point.x, point.y, point.z, dx * distance, dz * distance) > AutoMinerBodyMoves.MAX_AIM_TURN -> "turn"
				!AutoMinerBodyMoves.stepClear(cells, player.x, player.z, cellY, feet, dx, dz, distance) -> "ground"
				// Under a block right above the head no Pickobulus throw starts (its start lies above the eye).
				throwSoon && ceilingAboveHead(level, player.x + dx * distance, feet, player.z + dz * distance) -> "ceiling"
				throwStep && !driver.allowsStandingAt(player.x + dx * distance, feet, player.z + dz * distance) -> "area"
				AutoMinerTargeting.playerInLine(client, Vec3(player.x, body, player.z), Vec3(player.x + dx * reach, body, player.z + dz * reach)) -> "player"
				!STEP_SIGHT_SAMPLES.all { share -> pointHits(client, player, eye.add(dx * distance * share, 0.0, dz * distance * share), current.pos, point) } -> "sight"
				else -> null
			}
			if (why == null) {
				if (throwStep) AutoMinerDebug.log { "STEP out from under the block over the head (Pickobulus ready): ${AutoMinerBodyMoves.keyName(key)}" }
				if (plan.sneak) crouchForStep(key, plan, tick, slippery) else startStep(key, plan, tick, slippery)
				return true
			}
			rejected.append(' ').append(AutoMinerBodyMoves.keyName(key)).append('=').append(why)
		}
		AutoMinerDebug.log {
			"STEP${if (throwStep) " out" else ""} none ${ticks}t ~${AutomationDebug.d2(distance)} blocks${if (plan.sneak) " sneaked" else ""}:" +
				if (rejected.isEmpty()) " all keys too far from the spot" else rejected
		}
		return false
	}

	/** Pickobulus is the plan's ability and ready, or ready within [STEP_THROW_SOON_MS]. */
	private fun pickobulusSoon(): Boolean {
		if (plan?.useAbility != true) return false
		val status = PickaxeAbilityCooldownFeature.currentStatus() ?: return false
		if (!status.name.equals(PICKOBULUS, ignoreCase = true)) return false
		val readyIn = PickaxeAbilityCooldownFeature.readyInMs() ?: return false
		return readyIn <= STEP_THROW_SOON_MS
	}

	/** A collision block right above the head of a player standing with the feet at [feet] at ([x], [z]). */
	private fun ceilingAboveHead(level: Level, x: Double, feet: Double, z: Double): Boolean {
		val pos = BlockPos.containing(x, ceil(feet + STANDING_HEIGHT), z)
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty
	}

	/**
	 * A sneaked step: sneak first ([AutomationInput], the sneak taps' key; [WalkKeys] has none), the movement key once
	 * the player crouches, so the slowed input moves them from the first tick (the distance assumed it).
	 */
	private fun crouchForStep(key: Int, plan: AutoMinerBodyMoves.StepPlan, tick: Long, slippery: Boolean) {
		AutomationInput.sneak = true
		crouchChangeTick = tick
		// Held through the step; [startStep] sets when it lets go.
		sneakTapEnd = tick
		pendingStep = PendingStep(key, plan, slippery, tick)
		stepMoveUntil = tick + CROUCH_WAIT_TICKS + plan.ticks + if (slippery) STEP_SLIPPERY_COAST_TICKS else STEP_COAST_TICKS
	}

	private fun startStep(key: Int, plan: AutoMinerBodyMoves.StepPlan, tick: Long, slippery: Boolean) {
		WalkKeys.activate()
		when (key) {
			AutoMinerBodyMoves.FORWARD -> WalkKeys.forward = true
			AutoMinerBodyMoves.BACK -> WalkKeys.back = true
			AutoMinerBodyMoves.LEFT -> WalkKeys.left = true
			else -> WalkKeys.right = true
		}
		stepEnd = tick + plan.ticks
		stepMoveUntil = stepEnd + if (slippery) STEP_SLIPPERY_COAST_TICKS else STEP_COAST_TICKS
		steps++
		// A sneaked step holds sneak a little past its key; letting go then follows the sneak taps' rules.
		if (plan.sneak) {
			sneakTapEnd = stepEnd + bodyMoves.sneakHoldTicks()
			sneakSteps++
		}
		AutoMinerDebug.log {
			"STEP ${AutoMinerBodyMoves.keyName(key)} ${plan.ticks}t ~${AutomationDebug.d2(plan.distance)} blocks" +
				(if (plan.sneak) " sneaked" else "") + if (slippery) " on ice" else ""
		}
	}

	/** Lets go of the bot's sneak at once. */
	private fun releaseSneak(tick: Long) {
		if (sneakTapEnd < 0) return
		AutomationInput.sneak = false
		sneakTapEnd = -1L
		crouchChangeTick = tick
	}

	/** Lets go of the step's key; once the driver's walker walks, the keys are its own (it activated them itself). */
	private fun endStep() {
		stepEnd = -1L
		if (!driver.holdsMovementKeys()) WalkKeys.deactivate()
	}

	/** Ends a running step or sneak tap at once (a claim trip or a commission change takes over). */
	private fun endBodyMoves() {
		pendingStep = null
		if (stepEnd >= 0) endStep()
		releaseSneak(HotbarSwapGuard.currentTick())
		sneakTapNext = -1L
	}

	/**
	 * A dig runs on a block that shows at least half its face, and from the crouched eye both the unmoved crosshair and
	 * the aim point still reach it.
	 */
	private fun sneakTapSafe(client: Minecraft, player: LocalPlayer): Boolean {
		val current = target ?: return false
		if (digStartTick < 0 || holdUntilTick >= 0 || current.visibility < BODY_MOVE_MIN_VISIBLE) return false
		val eye = player.eyePosition.subtract(0.0, crouchDrop(player), 0.0)
		val point = lookPoint ?: current.aim
		return lookHits(client, player, eye, current.pos) && pointHits(client, player, eye, current.pos, point)
	}

	/**
	 * Letting go of sneak keeps the target (a block picked while crouched may be hidden from the standing eye): its aim
	 * point is in sight from the standing eye, and a running dig's unmoved crosshair still meets it from there.
	 */
	private fun standingKeepsTarget(client: Minecraft, player: LocalPlayer): Boolean {
		val current = target ?: return true
		val eye = player.eyePosition.add(0.0, crouchDrop(player), 0.0)
		if (!pointHits(client, player, eye, current.pos, lookPoint ?: current.aim)) return false
		return digStartTick < 0 || lookHits(client, player, eye, current.pos)
	}

	/** The running dig's unmoved crosshair still meets its block from the standing eye. */
	private fun standingDigs(client: Minecraft, player: LocalPlayer): Boolean {
		val current = target ?: return true
		return lookHits(client, player, player.eyePosition.add(0.0, crouchDrop(player), 0.0), current.pos)
	}

	/** How far (blocks) the crouch lowers the eye. */
	private fun crouchDrop(player: LocalPlayer): Double = (player.getEyeHeight(Pose.STANDING) - player.getEyeHeight(Pose.CROUCHING)).toDouble()

	/** The crosshair from [eye] along the camera's current look meets [pos] within reach. */
	private fun lookHits(client: Minecraft, player: LocalPlayer, eye: Vec3, pos: BlockPos): Boolean {
		val level = client.level ?: return false
		val end = eye.add(player.lookAngle.scale(player.blockInteractionRange()))
		val hit = level.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
		return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
	}

	/** A ray from [eye] to [point] (on [pos]) meets [pos] within reach. */
	private fun pointHits(client: Minecraft, player: LocalPlayer, eye: Vec3, pos: BlockPos, point: Vec3): Boolean {
		val level = client.level ?: return false
		val reach = player.blockInteractionRange()
		if (eye.distanceToSqr(point) > reach * reach) return false
		val hit = level.clip(ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
		return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
	}

	private fun startSneakTap(tick: Long, second: Boolean) {
		val ticks = bodyMoves.tapTicks()
		AutomationInput.sneak = true
		sneakTapEnd = tick + ticks
		crouchChangeTick = tick
		sneakTaps++
		AutoMinerDebug.log { "SNEAK tap ${ticks}t${if (second) " (second)" else ""}" }
	}

	/** The player moved within the last [MOVE_GRACE_TICKS]. */
	internal fun isMoving(tick: Long): Boolean = tick - lastMoveTick <= MOVE_GRACE_TICKS

	/** The eye moved more than [distance] blocks from [from] (or there is no [from]). */
	private fun movedFrom(from: Vec3?, distance: Double): Boolean {
		val eye = lastEye ?: return false
		return from == null || from.distanceToSqr(eye) > distance * distance
	}

	/** The target changed: broken by the bot's dig (its carry-over starts), or taken by spread or another player. */
	private fun onTargetGone(current: AutoMinerTargeting.TargetPick, broken: Boolean) {
		val tick = HotbarSwapGuard.currentTick()
		val ours = digStartTick >= 0
		quirkReady = ours
		holdUntilTick = -1L
		if (ours) {
			blocksMined++
			inWay.cleared()
			lastBreakTicks = tick - digStartTick
			if (broken) measureSpeed(current, tick - digStartTick)
			driver.onBlockMined(tick)
		} else {
			takenByOthers++
		}
		val level = Minecraft.getInstance().level
		carryPos = if (ours && broken) current.pos else null
		carryState = level?.getBlockState(current.pos)
		AutoMinerDebug.log {
			"BROKEN ${current.pos.toShortString()} ${current.family} ${if (ours) "by the dig in ${tick - digStartTick}t (expected ${current.ticks})" else "before the dig started"}" +
				" next=${next?.pos?.toShortString() ?: "none"}"
		}
		target = null
		digStartTick = -1L
		restart = Restart.NONE
		lookPoint = null
		leanFor = null
	}

	/** Mining Spread measures the Mining Speed from the player's breaks while it runs; without it the miner's own digs do. */
	private fun measureSpeed(mined: AutoMinerTargeting.TargetPick, digTicks: Long) {
		if (MiningSpreadFeature.isActive) return
		val client = Minecraft.getInstance()
		val ping = client.player?.let { client.connection?.getPlayerInfo(it.uuid)?.latency } ?: return
		MiningSpeedTracker.onPlayerBreak(HypixelOres.strength(mined.state) ?: return, mined.family, digTicks, ping)
	}

	private fun dropTarget(why: String) {
		val current = target ?: return
		AutoMinerDebug.log { "DROP ${current.pos.toShortString()}: $why" }
		target = null
		next = null
		digStartTick = -1L
		restart = Restart.NONE
		lookPoint = null
		leanFor = null
		holdUntilTick = -1L
	}

	/** Mode change (the Mithril Gourmand): the current and next targets were picked under the old one. */
	internal fun dropTargets(why: String) {
		dropTarget(why)
		next = null
	}

	/**
	 * Gives [pos] up for [EXCLUDE_TICKS]; a block given up again in the same run (one the server never breaks, such as
	 * protected ice) for [EXCLUDE_AGAIN_TICKS], so the miner does not keep returning to it instead of moving on.
	 */
	private fun exclude(pos: BlockPos, why: String) {
		val again = excludedBefore.add(pos).not()
		val ticks = if (again) EXCLUDE_AGAIN_TICKS else EXCLUDE_TICKS
		excluded[pos] = HotbarSwapGuard.currentTick() + ticks
		AutoMinerDebug.log { "EXCLUDE ${pos.toShortString()} for ${ticks}t${if (again) " (again)" else ""}: $why" }
		dropTarget(why)
	}

	private fun expireExcluded() {
		if (excluded.isEmpty()) return
		val tick = HotbarSwapGuard.currentTick()
		excluded.values.removeIf { it <= tick }
	}

	/**
	 * Stuck and aim-miss checks. While the player moves the camera chases the block and the key lets go whenever the
	 * crosshair slips off it, so then a timeout only lets the target go (no exclusion, no stuck count) and the aim-miss
	 * check rests.
	 */
	private fun checkTimeouts(current: AutoMinerTargeting.TargetPick, player: LocalPlayer, onTarget: Boolean, tick: Long) {
		val moving = isMoving(tick)
		if (digStartTick >= 0) {
			// Without a known Mining Speed the expected ticks assume a fast pickaxe: a slow player must not lose every
			// slow block (Titanium at 700 speed takes over 80 ticks) as "stuck".
			val unknownSpeed = MiningSpreadFeature.miningSpeed(current.family) == null
			val limit = maxOf(STUCK_FACTOR * current.ticks + STUCK_EXTRA_TICKS, if (unknownSpeed) UNKNOWN_SPEED_STUCK_TICKS else MIN_STUCK_TICKS)
			if (tick - digStartTick > limit) {
				if (moving) {
					leftBehind++
					dropTarget("not broken after ${tick - digStartTick}t while you moved")
				} else {
					stuckTargets++
					exclude(current.pos, "not broken after ${tick - digStartTick}t (expected ${current.ticks})")
				}
			}
			return
		}
		// No dig yet: the camera must reach the block, and the crosshair must find it once the aim has settled.
		offTargetSettledTicks = if (!onTarget && !moving && HumanRotation.isSettled(player)) offTargetSettledTicks + 1 else 0
		if (offTargetSettledTicks >= AIM_MISS_TICKS) {
			missedAims++
			exclude(current.pos, "crosshair not on the block after the aim settled")
		} else if (tick - targetTick > START_TIMEOUT_TICKS) {
			if (moving) {
				leftBehind++
				dropTarget("no dig started in ${tick - targetTick}t while you moved")
			} else {
				stuckTargets++
				exclude(current.pos, "no dig started in ${tick - targetTick}t")
			}
		}
	}

	/** Once the dig runs, the next target is picked as if this block were gone, so the turn starts the tick it breaks. */
	/**
	 * Once the dig runs, the next target is picked as if this block were gone, so the turn starts the tick it breaks.
	 * Picked again once the eye moved half a block since (the surroundings changed), at most every [MOVING_REPICK_TICKS].
	 */
	private fun prePickNext(client: Minecraft, current: AutoMinerTargeting.TargetPick, tick: Long) {
		if (digStartTick < 0 || pickTick == tick) return
		val prepared = next
		val moved = movedFrom(nextEye, NEXT_STALE_DISTANCE)
		if (prepared != null) {
			if (!moved && prepared.pos !in excluded && client.level?.getBlockState(prepared.pos) == prepared.state) return
			next = null
		}
		if (tick - nextPickTick < if (moved) MOVING_REPICK_TICKS else NEXT_RETRY_TICKS) return
		nextPickTick = tick
		nextEye = lastEye
		next = pick(client, after = current.pos)
	}

	private fun tickWaiting(client: Minecraft, player: LocalPlayer) {
		AutomationInput.releaseAttack()
		val tick = HotbarSwapGuard.currentTick()
		// Not while the player is busy with the free mouse or their own item.
		if ((state != State.WAITING || tick - lastPlayerInputTick >= PLAYER_SETTLE_TICKS) && driver.tryClaim(player)) return
		val now = System.currentTimeMillis()
		if (state != State.WAITING) enterWaiting(AutoMinerTargeting.statusLine())
		// The player walks or acts for new ore: no idle stop meanwhile.
		if (lastMoveTick == tick || lastPlayerInputTick == tick) waitingSinceMs = now
		if (driver.tickWaiting(client, now)) return
		// The vein is due to grow back nearby: waiting for it does not count towards the idle stop (la 2026-12-20).
		val due = driver.regrowthDue(now)
		if ((due > 0) != (regrowthDue > 0)) {
			AutoMinerDebug.log { if (due > 0) "REGROWTH $due due: the idle stop holds" else "REGROWTH none due: Idle Timeout ${settings.idleTimeoutSeconds} s runs" }
		}
		regrowthDue = due
		// A player who hides the ore has a limit of their own ([PlayerInWay.stuck]).
		if (due > 0 || inWay.isBlocked(tick)) waitingSinceMs = now
		val idleMs = now - waitingSinceMs
		if (idleMs >= settings.idleTimeoutSeconds * 1000L) {
			val what = if (plan?.kind == AutoMinerPlan.Kind.COMMISSIONS) "commission ore" else "ore"
			stop("no $what to mine for ${settings.idleTimeoutSeconds} s${driver.idleNote(now)}", BotStopCause.END)
		}
	}

	/**
	 * At most one pick per tick; while waiting, one every [WAIT_REPICK_TICKS], or every [MOVING_REPICK_TICKS] once the
	 * eye moved half a block since the last one (the player walks into new ore).
	 */
	private fun pick(client: Minecraft, after: BlockPos?): AutoMinerTargeting.TargetPick? {
		val tick = HotbarSwapGuard.currentTick()
		if (pickTick == tick || driver.pausesPicks()) return null
		if (after == null && state == State.WAITING) {
			// The player is turning the free mouse or using an item: the camera is theirs until they rest a moment.
			if (tick - lastPlayerInputTick < PLAYER_SETTLE_TICKS) return null
			val gap = if (movedFrom(waitPickEye, NEXT_STALE_DISTANCE)) MOVING_REPICK_TICKS else WAIT_REPICK_TICKS
			if (tick - lastWaitPickTick < gap) return null
		}
		pickTick = tick
		if (after == null) {
			lastWaitPickTick = tick
			waitPickEye = lastEye
		}
		val picked = AutoMinerTargeting.pick(client, request(after))
		if (picked == null) AutoMinerDebug.sink.writeThrottled("pick", 40, "PICK none: ${AutoMinerTargeting.statusLine()}")
		if (after == null && picked == null && AutoMinerTargeting.hiddenByPlayer) {
			// While the player of this client moves themselves they look for another spot.
			if (MinerWalk.playerActive(System.currentTimeMillis())) inWay.cleared() else inWay.blocked(tick)
		}
		return picked
	}

	/**
	 * The targeting request of this tick. After the player's own input ([crosshairPick]) the first pick takes the block
	 * nearest the crosshair: no trail, no variation and turns made [CROSSHAIR_TURN_WEIGHT] times dearer.
	 */
	private fun request(after: BlockPos?): AutoMinerTargeting.TargetRequest {
		val current = plan ?: resolvePlan()
		val excludedNow = if (excluded.isEmpty()) emptySet() else HashSet(excluded.keys)
		val crosshair = after == null && crosshairPick
		return AutoMinerTargeting.TargetRequest(
			mode = current.mode, families = current.families, fallbackFamilies = current.fallbackFamilies,
			wishedShaft = current.wishedShaft,
			variation = if (crosshair) 0.0 else settings.variation, excluded = excludedNow, after = after,
			trail = if (crosshair) null else trail(after),
			lookSpeed = if (crosshair) settings.lookSpeed / CROSSHAIR_TURN_WEIGHT else settings.lookSpeed,
			tool = plannedTool(),
		)
	}

	/** The bot's tool while the player holds another item (the AOTV), so the next ore is found; null: the held one. */
	internal fun plannedTool(): ItemStack? {
		val player = Minecraft.getInstance().player ?: return null
		if (toolSlot !in 0 until HOTBAR_SLOTS || player.inventory.selectedSlot == toolSlot) return null
		return player.inventory.getItem(toolSlot)
	}

	/**
	 * Where the pick continues from: the block being mined ([after]) with the target before it, or with nothing mined now
	 * the last target, as long as it was taken in the last [TRAIL_MAX_AGE_TICKS] and is still near the eye.
	 */
	private fun trail(after: BlockPos?): AutoMinerTargeting.Trail? {
		val last = trailLast ?: return null
		val family = trailFamily ?: return null
		if (after != null) return AutoMinerTargeting.Trail(after, family, trailBefore.takeIf { after == last } ?: last.takeIf { it != after })
		if (HotbarSwapGuard.currentTick() - trailTick > TRAIL_MAX_AGE_TICKS) return null
		val eye = lastEye ?: return null
		if (Vec3.atCenterOf(last).distanceToSqr(eye) > TRAIL_MAX_DISTANCE * TRAIL_MAX_DISTANCE) return null
		return AutoMinerTargeting.Trail(last, family, trailBefore)
	}

	/** The plan of this tick from the driver ([MinerDriver.plan]): where the player is and the Mithril Gourmand. */
	private fun resolvePlan(): AutoMinerPlan.Plan = driver.plan(miningIsland(), gourmandActive && driver.followsGourmand)

	/** Vanilla's dig record after this tick's key handling: a START on the target is the dig the bot waits for. */
	private fun observeDig(gameMode: MultiPlayerGameMode) {
		val destroying = gameMode.isDestroying
		val pos = (gameMode as MultiPlayerGameModeAccessor).xclipsenDestroyBlockPos()
		val current = target
		if (current != null && state != State.ABILITY && digStartTick < 0 && destroying && pos == current.pos && restart != Restart.RELEASE &&
			!(lastDestroying && lastDestroyPos == pos)
		) {
			digStartTick = HotbarSwapGuard.currentTick()
			restart = Restart.NONE
			// The START of this dig ended the carry-over; going back to the broken block would abort it.
			carryPos = null
			AutoMinerDebug.log { "DIG started on ${pos.toShortString()} ${digStartTick - targetTick}t after the target" }
		}
		lastDestroying = destroying
		lastDestroyPos = pos
	}

	/**
	 * la (2026-12-19): the attack key stays down the whole time the bot mines, like a held left click, also between two
	 * blocks and while the camera turns over other blocks (vanilla then digs whatever the crosshair passes). It goes up
	 * only over an entity, so neither the hold nor a click ever lands on a player or NPC; screens, the ability use, the
	 * restart's release tick, waiting and the stop release it themselves.
	 */
	internal fun attackGuard(hit: HitResult?): String? = if (hit is EntityHitResult) "an entity is under the crosshair" else null

	// ── Pickaxe ability ──────────────────────────────────────────────

	/** Starts the ability use when it is ready; true when the tick belongs to it. */
	private fun tryAbility(client: Minecraft, player: LocalPlayer): Boolean {
		val now = System.currentTimeMillis()
		if (plan?.useAbility != true || now < abilityRetryMs) return false
		if (driver.holdsAbility()) return false
		val status = PickaxeAbilityCooldownFeature.currentStatus() ?: return false
		// A fresh countdown after the delay: the early click's re-click is moot.
		if (!status.ready) reclickPending = false
		// The countdown's ready runs up to a second early: wait for the server's word or a margin (or a scheduled re-click).
		if (!AutoMinerAbilityTiming.mayUse(status.ready, status.confirmed, status.readySinceMs, now, reclickPending)) return false
		abilityAim = null
		abilityHit = null
		abilityCenter = null
		abilityTargets = 0
		if (status.name.equals(PICKOBULUS, ignoreCase = true)) {
			// The plan's targets only (the Commission Macro: the commission's ore); no throw that would hit none.
			val aim = AutoMinerTargeting.pickobulusAim(client, request(after = null))
			if (aim == null) {
				// No throw would break a target here: look again later. Under a block right above the head (the throw starts
				// above the eye) the next body move steps out from under it first.
				AutoMinerDebug.sink.writeThrottled("pickoNone", 100, "ABILITY Pickobulus no throw: ${AutoMinerTargeting.statusLine()}")
				if (!throwStepWanted && ceilingAboveHead(client.level ?: return false, player.x, player.y, player.z)) {
					throwStepWanted = true
					throwStepRetryTick = Long.MIN_VALUE / 2
					AutoMinerDebug.log { "ABILITY Pickobulus blocked by the block over the head: stepping out" }
				}
				abilityRetryMs = System.currentTimeMillis() + PICKOBULUS_RECHECK_MS
				return false
			}
			throwStepWanted = false
			// The driver's throw rules (the Commission Macro: not past the commission's end, worth holding no longer).
			val hold = plan?.let { driver.throwHoldMs(aim, it, now, abilityReadySeenMs, abilityCooldownMs) } ?: 0L
			if (hold > 0L) {
				abilityRetryMs = now + hold
				return false
			}
			abilityAim = aim.lookAt
			abilityHit = aim.hitPoint
			abilityCenter = aim.center
			abilityTargets = aim.targetBlocks
			AutoMinerDebug.log { "ABILITY Pickobulus at ${aim.center.toShortString()} value=${AutomationDebug.d2(aim.value)} blocks=${aim.targetBlocks}" }
			aimPrecise(player, aim.lookAt)
			aimEye = player.eyePosition
		}
		abilityName = status.name
		abilityPhase = AbilityPhase.AIM
		abilityClickTick = -1L
		AutomationInput.releaseAttack()
		setState(State.ABILITY, "${status.name} ready")
		return true
	}

	/**
	 * When the ability became ready (also while walking, so a hold counts from then), and the cooldown measured from the
	 * last use to that moment.
	 */
	private fun trackAbilityReady(now: Long) {
		if (abilityReadySeenMs != 0L) return
		val status = PickaxeAbilityCooldownFeature.currentStatus() ?: return
		if (!status.ready) return
		abilityReadySeenMs = now
		if (abilityUsedMs > 0L) abilityCooldownMs = (now - abilityUsedMs).coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
	}

	private fun tickAbility(client: Minecraft, player: LocalPlayer, gameMode: MultiPlayerGameMode) {
		AutomationInput.releaseAttack()
		when (abilityPhase) {
			AbilityPhase.AIM -> {
				if (stateTicks > ABILITY_AIM_TIMEOUT_TICKS) return endAbility(player, "aim or dig did not end in time", failed = true)
				// Vanilla refuses a use while it still counts a dig.
				if (gameMode.isDestroying) return
				if (abilityAim != null) {
					followThrow(player)
					// Standing: the settled aim. Moving: the camera chases the throw, so it goes once its ray hits the block.
					val center = abilityCenter
					val aimed = HumanRotation.isSettledPrecise(player) ||
						(isMoving(HotbarSwapGuard.currentTick()) && center != null && AutoMinerTargeting.throwHits(client, center))
					if (!aimed) return
					val hitPoint = abilityHit
					if (hitPoint != null && AutoMinerTargeting.playerInLine(client, PickobulusHelperFeature.throwStart(player), hitPoint)) {
						playerBlocks++
						endAbility(player, "a player is in the throw line", failed = true)
						abilityRetryMs = System.currentTimeMillis() + PICKOBULUS_RECHECK_MS
						return
					}
				}
				if (AutomationInput.clickUse(client, ::abilityGuard)) {
					abilityClickTick = HotbarSwapGuard.currentTick()
					abilityClickMs = System.currentTimeMillis()
					if (plan?.kind == AutoMinerPlan.Kind.GOURMAND && abilityName.equals(PICKOBULUS, ignoreCase = true)) {
						gourmandThrow = GourmandThrow(abilityClickTick, tasty.count, countTastyMithril(player), blocksMined, abilityTargets)
					}
					usedLinesAtClick = PickaxeAbilityCooldownFeature.usedLines
					reclickPending = false
					abilityPhase = AbilityPhase.CLICKED
				}
			}
			AbilityPhase.CLICKED -> {
				val tick = HotbarSwapGuard.currentTick()
				if (AutomationInput.lastDroppedUseClickTick == abilityClickTick) {
					return endAbility(player, "the click was dropped (crosshair on an entity)", failed = true)
				}
				// Only Hypixel's use line counts as used; "on cooldown for Ns." (an early click) schedules a click right after.
				val cooldown = PickaxeAbilityCooldownFeature.cooldownLineSeconds
					.takeIf { PickaxeAbilityCooldownFeature.cooldownLineAtMs >= abilityClickMs }
				val used = PickaxeAbilityCooldownFeature.usedLines != usedLinesAtClick
				when (AutoMinerAbilityTiming.outcome(used, cooldown, tick - abilityClickTick, ABILITY_RESULT_TIMEOUT_TICKS)) {
					AutoMinerAbilityTiming.Outcome.USED -> {
						abilityUses++
						reclicks = 0
						abilityUsedMs = System.currentTimeMillis()
						abilityReadySeenMs = 0L
						gourmandThrow?.used = true
						driver.onThrowUsed()
						endAbility(player, "used", failed = false)
					}
					AutoMinerAbilityTiming.Outcome.ON_COOLDOWN -> {
						val seconds = cooldown ?: 0.0
						if (reclicks < AutoMinerAbilityTiming.MAX_RECLICKS) {
							reclicks++
							endAbility(player, "on cooldown for ${seconds}s, again then (${reclicks}/${AutoMinerAbilityTiming.MAX_RECLICKS})", failed = false)
							abilityRetryMs = System.currentTimeMillis() + AutoMinerAbilityTiming.reclickDelayMs(seconds)
							reclickPending = true
						} else {
							reclicks = 0
							endAbility(player, "still on cooldown for ${seconds}s after ${AutoMinerAbilityTiming.MAX_RECLICKS} clicks", failed = true)
						}
					}
					AutoMinerAbilityTiming.Outcome.FAILED -> {
						reclicks = 0
						endAbility(player, "no use line after the click", failed = true)
					}
					AutoMinerAbilityTiming.Outcome.WAIT -> Unit
				}
			}
		}
	}

	private fun endAbility(player: LocalPlayer, why: String, failed: Boolean) {
		AutoMinerDebug.log { "ABILITY $abilityName ${if (failed) "failed" else "done"}: $why" }
		if (gourmandThrow?.used == false) gourmandThrow = null
		if (failed) abilityRetryMs = System.currentTimeMillis() + ABILITY_RETRY_MS
		abilityAim = null
		abilityHit = null
		abilityCenter = null
		// The key went up for the ability: a dig of the target before it is gone, and its ticks must not count.
		digStartTick = -1L
		setState(State.MINING, "ability $why")
		// Back on the target: the dig let go of it and is restarted by the stale check.
		target?.let {
			leanFor = null
			offDigTicks = 0
			aimBox = boxAround(Minecraft.getInstance(), player, it.pos, it.aim)
			steer(player, it.aim, aimBox, fresh = true)
		}
	}

	/** Pickobulus aim while the eye moves: the throw from the new start towards the same hit point. */
	private fun followThrow(player: LocalPlayer) {
		val hit = abilityHit ?: return
		val eye = player.eyePosition
		if (aimEye?.let { it.distanceToSqr(eye) < AIM_FOLLOW_EPSILON_SQ } == true) return
		aimEye = eye
		val lookAt = eye.add(hit.subtract(PickobulusHelperFeature.throwStart(player)))
		abilityAim = lookAt
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, lookAt.x, lookAt.y, lookAt.z)
		HumanRotation.follow(player, rotation[0], rotation[1])
	}

	/** The Tasty Mithril around a Pickobulus thrown during the Mithril Gourmand ([GourmandThrow]), once its window is over. */
	private fun logGourmandThrow(player: LocalPlayer) {
		val thrown = gourmandThrow?.takeIf { it.used } ?: return
		if (HotbarSwapGuard.currentTick() - thrown.tick < GOURMAND_THROW_LOG_TICKS) return
		gourmandThrow = null
		val inventory = countTastyMithril(player)
		AutoMinerDebug.log {
			"GOURMAND Pickobulus: tasty ${thrown.tasty}->${tasty.count} inventory ${thrown.inventory}->$inventory " +
				"destroyed=${thrown.destroyed.takeIf { it >= 0 } ?: "no line"} predicted=${thrown.predicted} " +
				"ownBreaks=${blocksMined - thrown.mined} in ${GOURMAND_THROW_LOG_TICKS}t"
		}
	}

	/** The ability click: never onto an entity, and never with another item the player scrolled to meanwhile. */
	private fun abilityGuard(hit: HitResult?): String? = when {
		hit is EntityHitResult -> "an entity is under the crosshair"
		Minecraft.getInstance().player?.inventory?.selectedSlot != toolSlot -> "the tool is no longer in hand"
		else -> null
	}

	// ── Helpers ──────────────────────────────────────────────────────

	internal fun miningIsland(): IslandType? =
		PickobulusHelperFeature.resolveMiningIsland()?.takeIf { it != IslandType.MINESHAFT }

	internal fun inGlaciteTunnels(): Boolean =
		HypixelOres.isGlaciteName(LocationTracker.currentArea) || HypixelOres.isGlaciteName(LocationTracker.currentZone)

	/** At the Dwarven Base Camp (the sidebar zone): the gate to the Glacite Tunnels, without ore of its own. */
	internal fun atBaseCamp(): Boolean =
		miningIsland() == IslandType.DWARVEN_MINES && CommissionTracker.currentZone().contains(BASE_CAMP_ZONE, ignoreCase = true)

	/**
	 * TRAVEL: the driver's server warp ([MinerDriver.tickTravel]). The failsafes keep off the warp's move and server change;
	 * the player's own screens and keys are free meanwhile (the camera is not locked), a server menu nobody asked for, a
	 * failsafe or a Mineshaft still stops.
	 */
	private fun tickTravel(client: Minecraft) {
		failsafe.allowTeleports()
		if (!settings.moduleEnabled) {
			stop("${settings.label} module disabled", BotStopCause.USER)
			return
		}
		val screen = client.gui.screen()
		if (screen != null) {
			val ownMenu = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
			BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = true, hopping = false, ownMenu = ownMenu)?.let { cause ->
				stop(if (ownMenu) "you opened a server menu" else BotScreenPolicy.stopReason(screen, cause), cause)
				return
			}
		}
		val player = client.player
		if (player != null && client.level != null) {
			failsafe.check(player, moveGuards = false)?.let {
				stop(it, BotStopCause.FAILSAFE)
				return
			}
			if (LocationTracker.isInMineshaft) {
				stop("entered a Glacite Mineshaft", BotStopCause.FAILSAFE)
				return
			}
		}
		driver.tickTravel(client)
	}

	private fun countTastyMithril(player: LocalPlayer): Int {
		var count = 0
		val inventory = player.inventory
		for (index in 0 until minOf(INVENTORY_SLOTS, inventory.containerSize)) {
			val stack = inventory.getItem(index)
			if (stack.isEmpty) continue
			val id = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("").orEmpty()
			if (id in TASTY_MITHRIL_IDS || BotChat.plain(stack.hoverName.string).equals(TASTY_MITHRIL_NAME, ignoreCase = true)) count += stack.count
		}
		return count
	}

	private fun modeLabel(): String = driver.modeLabel(plan ?: resolvePlan())

	private fun blocksPerMinute(): Double {
		val minutes = (System.currentTimeMillis() - runStartMs) / 60_000.0
		return if (minutes <= 0.0) 0.0 else blocksMined / minutes
	}

	private fun runtimeText(): String {
		val seconds = (System.currentTimeMillis() - runStartMs) / 1000
		return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
	}

	private fun refreshHud() {
		if (!isRunning) {
			hudLines = emptyList()
			return
		}
		val lines = ArrayList<String>(6)
		val stateText = when {
			state == State.WAITING && inWay.isBlocked(HotbarSwapGuard.currentTick()) -> "A player is in the way, mouse free"
			state == State.WAITING && regrowthDue > 0 -> "Waiting for regrowth ($regrowthDue due), mouse free"
			state == State.WAITING && waitingSinceMs > 0L -> "${state.label} (${(System.currentTimeMillis() - waitingSinceMs) / 1000} s)"
			else -> driver.stateLabel(state) ?: state.label
		}
		lines += "${settings.label}: $stateText"
		lines += "Mode: ${modeLabel()}"
		driver.hudLines(lines)
		lines += String.format(Locale.ROOT, "Blocks/min: %.1f (%d)", blocksPerMinute(), blocksMined)
		lines += "Runtime: ${runtimeText()}"
		if (gourmandActive && driver.followsGourmand) lines += "Tasty Mithril: ${tasty.count}"
		hudLines = lines
	}

	private fun summaryLine(): String = String.format(
		Locale.ROOT, "%d blocks in %s (%.1f/min)%s", blocksMined, runtimeText(), blocksPerMinute(),
		if (gourmandInRun && tasty.count > 0) ", ${tasty.count} Tasty Mithril" else "",
	)

	/**
	 * `/xclipsen dev miner status` and `/xclipsen dev commissionmacro status`: the engine as [module] last ran it, then the
	 * module's own part. While the other module holds the engine, only [module]'s own part.
	 */
	internal fun statusLine(module: MinerDriver): String {
		if (driver !== module) {
			return "running=false module='${module.settings.label}' engine=${if (isRunning) "'${settings.label}' running" else "idle"} " +
				"${module.statusLine()} lastStop='${lastStopReason.ifEmpty { "none" }}'"
		}
		val current = target
		val dig = when {
			current == null -> "none"
			digStartTick >= 0 -> "${HotbarSwapGuard.currentTick() - digStartTick}t of ${current.ticks}"
			else -> "not started (restart=$restart)"
		}
		return "running=$isRunning module='${settings.label}' state=$state mode=${modeLabel()} " +
			"target=${current?.let { "${it.pos.toShortString()} ${it.family}" } ?: "none"} " +
			"dig=$dig next=${next?.pos?.toShortString() ?: "none"} carry=${carryPos?.toShortString() ?: "none"} blocks=$blocksMined " +
			String.format(Locale.ROOT, "(%.1f/min, last %dt)", blocksPerMinute(), lastBreakTicks) +
			" taken=$takenByOthers stuck=$stuckTargets missedAims=$missedAims restarts=$restarts offDig=$offDigReturns " +
			"boxClamps=${HumanRotation.boxClamps} hesitations=$hesitations glances=$glances sneakTaps=$sneakTaps steps=$steps sneakSteps=$sneakSteps throwSteps=$throwSteps excluded=${excluded.size} " +
			String.format(Locale.ROOT, "walked=%.1f moving=%s leftBehind=%d reaims=%d playerBlocks=%d playerLost=%dt ", walkedBlocks, isMoving(HotbarSwapGuard.currentTick()), leftBehind, reaims, playerBlocks, inWay.lostTicks) +
			"ability=${if ((plan ?: resolvePlan()).useAbility) "on" else "off"} uses=$abilityUses gourmand=$gourmandActive tasty=${tasty.count} " +
			"${driver.statusLine()} mouseFree=${!locksMouse()} handovers=$handovers " +
			"debug=${AutoMinerDebug.statusText()} lastStop='${lastStopReason.ifEmpty { "none" }}' | targeting: ${AutoMinerTargeting.statusLine()}"
	}

	/** `/xclipsen dev miner failsafe` and `/xclipsen dev commissionmacro failsafe`: [module]'s failsafes. */
	internal fun failsafeStatusLine(module: MinerDriver): String {
		val running = isRunning(module)
		return failsafeFor(module).statusLine(
			running, hopping = false,
			botGuards = listOf("screens=${if (running) "on" else "off"}", "mineshaft=${if (running) "on" else "off"}"),
			extra = "module='${module.settings.label}' alert=${if (module.settings.failsafeAlert) "on" else "off"}",
		)
	}

	private fun fail(reason: String): String {
		announce("can't start: $reason.")
		return reason
	}

	internal fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[${settings.label}] §f$message"))
	}

	private fun failsafeFor(module: MinerDriver): BotFailsafe =
		failsafes.getOrPut(module.settings.label) { BotFailsafe(module.settings.label, LOGGER, AutoMinerDebug.sink) }

	/** A sound played [repeats] times, [intervalTicks] apart: the Don Expresso and portal alarms. */
	private class RepeatingSound {
		private var sound: BotFailsafeAlert.Sound? = null
		private var remaining = 0
		private var countdown = 0
		private var interval = 1

		fun start(sound: BotFailsafeAlert.Sound, repeats: Int, intervalTicks: Int) {
			this.sound = sound
			remaining = repeats
			interval = intervalTicks.coerceAtLeast(1)
			countdown = 0
		}

		fun cancel() {
			remaining = 0
			sound = null
		}

		fun tick() {
			if (remaining <= 0) return
			if (--countdown > 0) return
			val current = sound ?: return cancel()
			SoundCatalog.playMaster(current.id, current.pitch, current.volume)
			remaining--
			countdown = interval
		}
	}

	private const val NO_TOOL = "no mining tool (a pickaxe or drill with Breaking Power) in the hotbar"
	private const val PICKOBULUS = "Pickobulus"
	private val TASTY_MITHRIL_IDS = setOf("TASTY_MITHRIL", "MITHRIL_GOURMAND")
	private const val TASTY_MITHRIL_NAME = "Tasty Mithril"
	private const val HOTBAR_SLOTS = 9
	private const val INVENTORY_SLOTS = 36
	/** The chat screen of the start command may still be open in the first ticks. */
	private const val SCREEN_GRACE_TICKS = 5
	private const val TOOL_SWITCH_TIMEOUT_TICKS = 40
	private const val HUD_REFRESH_TICKS = 10
	private const val TASTY_SAMPLE_TICKS = 10
	/** A Gourmand Pickobulus is logged this long after its click: the blast, its drops and the destroyed line are in. */
	private const val GOURMAND_THROW_LOG_TICKS = 60L
	/** A dig not broken after STUCK_FACTOR × its expected ticks + STUCK_EXTRA_TICKS (at least MIN_STUCK_TICKS) is stuck. */
	private const val STUCK_FACTOR = 3
	private const val STUCK_EXTRA_TICKS = 20
	private const val MIN_STUCK_TICKS = 40
	/** The stuck limit while the Mining Speed is unknown (no tab value, menu read or measured breaks yet). */
	private const val UNKNOWN_SPEED_STUCK_TICKS = 200
	/** A target whose dig has not started this long after it was chosen is given up. */
	private const val START_TIMEOUT_TICKS = 60L
	/** Drift (degrees) of the camera on a block being dug: micro-saccades of a fifth to half of it, all inside the face. */
	private const val MINING_SLACK = 0.6f
	/** The lean towards the next block goes this share of the way to the face's edge, over about this long. */
	private const val LEAN_MIN_SHARE = 0.55
	private const val LEAN_MAX_SHARE = 0.95
	private val LEAN_MS = 220..420
	/** A lean shorter than this (squared blocks; 0.05 blocks) is left out. */
	private const val LEAN_MIN_DISTANCE_SQ = 0.0025
	/** Ticks the crosshair may be off the target during its dig before the camera goes straight back ([returnToAim]). */
	private const val OFF_DIG_TICKS = 2
	/** While the crosshair stays off the dig's block, the safety net turns back again this often (ticks). */
	private const val OFF_DIG_RETRY_TICKS = 10
	/** A glance looks only where no block is this much beyond the reach (blocks), so the held key digs nothing. */
	private const val GLANCE_REACH_MARGIN = 0.5
	private const val GLANCE_MAX_PITCH = 80.0f
	/** The camera drifts this much (degrees) while it glances away. */
	private const val GLANCE_SLACK = 1.0f
	/** Rays along a glance's turn checked for the next block. */
	private const val GLANCE_SWEEP_SAMPLES = 8
	/** Ticks the settled aim may miss the block before it is given up. */
	private const val AIM_MISS_TICKS = 8
	/** Ticks a block given up on stays excluded, and once given up again in the same run (5 minutes). */
	private const val EXCLUDE_TICKS = 400L
	private const val EXCLUDE_AGAIN_TICKS = 6_000L
	/** Ticks the crosshair rests on the target without a running dig before the dig is restarted by a click. */
	private const val STALE_TICKS = 2
	private const val RESTART_CLICK_GAP_TICKS = 4
	private const val NEXT_RETRY_TICKS = 10L
	private const val WAIT_REPICK_TICKS = 10L
	private const val ABILITY_AIM_TIMEOUT_TICKS = 40
	private const val ABILITY_RESULT_TIMEOUT_TICKS = 30L
	private const val ABILITY_RETRY_MS = 30_000L
	private const val PICKOBULUS_RECHECK_MS = 5_000L
	/** A step does not end under a low ceiling while Pickobulus is ready within this ([pickobulusSoon]). */
	private const val STEP_THROW_SOON_MS = 3_000L
	/** A step out from under a block over the head that found no way looks again this much later (ticks). */
	private const val THROW_STEP_RETRY_TICKS = 40L
	/** A standing player's height (feet to the top of the head). */
	private const val STANDING_HEIGHT = 1.8
	/** An eye that moved less than this (squared blocks) in a tick stands still; 0.01 blocks. */
	private const val MOVE_EPSILON_SQ = 1.0E-4
	/** Ticks after the bot's sneak press or release in which a purely vertical eye move is the crouch, not the player. */
	private const val CROUCH_SETTLE_TICKS = 4L
	/** After a step's key lets go, its coast moves the eye this many ticks more (normal ground, ice). */
	private const val STEP_COAST_TICKS = 15L
	private const val STEP_SLIPPERY_COAST_TICKS = 45L
	/** A sneaked step's movement key waits at most this long (ticks) for the crouch. */
	private const val CROUCH_WAIT_TICKS = 3L
	/** After a step's coast the camera settles on the aim this many ticks before a lean may move it again. */
	private const val STEP_SETTLE_TICKS = 10L
	/** A step or sneak tap only while the dug block shows at least this share from the eye: a sliver hides from a moved eye. */
	private const val BODY_MOVE_MIN_VISIBLE = 0.5
	/** Height (blocks above the feet) of the line a step checks for other players. */
	private const val STEP_BODY_HEIGHT = 0.9
	/** Shares of a step's predicted travel at which the aim point must stay in sight. */
	private val STEP_SIGHT_SAMPLES = doubleArrayOf(0.25, 0.5, 0.75, 1.0)
	/** A sneak tap holds on at most this much longer while letting go would lose the target ([standingKeepsTarget]). */
	private const val SNEAK_MAX_EXTRA_TICKS = 40L
	/** Past [SNEAK_MAX_EXTRA_TICKS] a tap waits only for the running dig to end, at most this long after its end. */
	private const val SNEAK_HARD_LIMIT_TICKS = 100L
	/** Ticks after the last move the player still counts as moving (timeouts let go instead of excluding). */
	private const val MOVE_GRACE_TICKS = 10L
	/** The player's own input while waiting holds off the next pick and the claim trip this long (they look for the next spot). */
	private const val PLAYER_SETTLE_TICKS = 8L
	/** Mouse turns against the lock that add up to this many degrees, each within [MOUSE_TURN_WINDOW_MS] of the last, hand over. */
	private const val MOUSE_HANDOVER_DEGREES = 2.0
	private const val MOUSE_TURN_WINDOW_MS = 250L
	/** Vanilla `Entity.turn` turns by its arguments times this (degrees). */
	private const val VANILLA_TURN_SCALE = 0.15
	/** Turns cost this many times more in the first pick after the player's input: the block nearest the crosshair wins. */
	private const val CROSSHAIR_TURN_WEIGHT = 20.0
	/** A position jump this soon after the player's own use click while waiting is their teleport (AOTV, etherwarp). */
	private const val PLAYER_TELEPORT_WINDOW_TICKS = 40L
	/** A moved eye re-aims at the target from this far on (squared blocks; 0.01 blocks). */
	private const val AIM_FOLLOW_EPSILON_SQ = 1.0E-4
	/** The next block and the picks while waiting are taken again once the eye moved this far (blocks). */
	private const val NEXT_STALE_DISTANCE = 0.5
	/** Picks again at most this often while the player moves (the snapshot and its rays per pick are bounded). */
	private const val MOVING_REPICK_TICKS = 4L
	/** The human-like order continues from a last target at most this old and this far from the eye. */
	private const val TRAIL_MAX_AGE_TICKS = 100L
	private const val TRAIL_MAX_DISTANCE = 8.0
	/** The sidebar zone in front of the Glacite Tunnels ("Dwarven Base Camp"). */
	private const val BASE_CAMP_ZONE = "Base Camp"
	private const val MS_PER_TICK = 50.0
	private const val TICKS_PER_SECOND = 20L
	/** The measured Pickobulus cooldown is kept within these bounds. */
	private const val MIN_COOLDOWN_MS = 20_000L
	private const val MAX_COOLDOWN_MS = 120_000L
	private const val SCREEN_TITLE_LOG_LENGTH = 48
	private const val DON_ALERT_REPEATS = 3
	private const val DON_ALERT_INTERVAL_TICKS = 8
	internal const val PORTAL_ALERT_REPEATS = 6
	internal const val PORTAL_ALERT_INTERVAL_TICKS = 10
}
