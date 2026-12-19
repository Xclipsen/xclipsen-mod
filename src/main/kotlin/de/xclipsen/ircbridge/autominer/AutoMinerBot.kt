package de.xclipsen.ircbridge.autominer

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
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
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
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
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * The Auto Miner: a stationary macro that mines the ore in reach on the mining islands (Dwarven Mines with the Glacite
 * Tunnels, Crystal Hollows, Gold Mine, Deep Caverns; never inside a Glacite Mineshaft). It never walks.
 *
 * Digging is vanilla's own: the bot holds the attack key ([AutomationInput.holdAttack]) and turns the camera onto the
 * target ([HumanRotation]); `continueDestroyBlock` starts and continues the dig, and Hypixel breaks the block when its
 * server-side mining ticks are done (the client predicts nothing, Mining Fatigue keeps its own progress at zero). The
 * bot never times a break: it reacts to the block change from the server, turns to the next target picked ahead
 * ([AutoMinerTargeting.pick] with `after`) and keeps the key held while it turns, so the ticks spent on the broken
 * block count towards the next one (carry-over). The held key only reads down while the crosshair is on the target
 * (or on the block that just broke), so nothing else is ever dug. A dig vanilla would not start again on the same block
 * (a regenerated block, a dig the key let go of) is restarted with one real click. No packet is sent by the mod.
 *
 * Targets come from [AutoMinerTargeting] under the module's options ([AutoMinerOptions]): Best or Fastest, the
 * Mithril Gourmand's own mode with Mithril only, or Mineshaft hunting in the Glacite Tunnels. The pickaxe ability is used
 * when the tab list says it is ready (Pickobulus aimed by [AutoMinerTargeting.pickobulusAim]). Failsafes go through
 * the shared [BotFailsafe]; screens through [BotScreenPolicy]; the run limit through [BotMaxRuntime].
 *
 * Client thread only. Started through the Macro Launcher (its row, the toggle key, `/xclipsen miner start`).
 */
object AutoMinerBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/autominer")

	enum class State(val label: String) {
		SWITCH_TOOL("Switching to the pickaxe"),
		MINING("Mining"),
		WAITING("Waiting for ore"),
		ABILITY("Using the ability"),
	}

	/** How a dig on the current target has to be (re)started. */
	private enum class Restart { NONE, RELEASE, CLICK }

	private enum class AbilityPhase { AIM, CLICKED }

	private val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.auto_miner", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	var isRunning = false
		private set
	var state = State.MINING
		private set
	private var stateTicks = 0
	private var runTicks = 0
	private var runStartMs = 0L
	private var lastStopReason = ""
	private var pauseScreenOpen = false
	private var screenGraceTicks = 0
	private var toolSlot = -1
	private var toolSwitchTicks = 0

	private val failsafe = BotFailsafe("Auto Miner", LOGGER, AutoMinerDebug.sink)
	private val failsafeAlert = BotFailsafeAlert(AutoMinerOptions::failsafeAlertSound)
	private val alarm = RepeatingSound()

	// ── Target and dig ───────────────────────────────────────────────

	private var target: AutoMinerTargeting.TargetPick? = null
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
	private var pickTick = Long.MIN_VALUE / 2
	private var waitingSinceMs = 0L
	private var lastWaitPickTick = Long.MIN_VALUE / 2

	// ── Pickaxe ability ──────────────────────────────────────────────

	private var abilityPhase = AbilityPhase.AIM
	private var abilityName = ""
	private var abilityClickTick = -1L
	private var abilityRetryMs = 0L
	private var abilityAim: Vec3? = null

	// ── Mithril Gourmand ─────────────────────────────────────────────

	/** The Mithril Gourmand runs (from its chat lines; reset on a world change). */
	var gourmandActive = false
		private set
	private val tasty = TastyMithrilCounter()
	/** A Mithril Gourmand ran during this run: only then does the stop summary name the Tasty Mithril. */
	private var gourmandInRun = false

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
		while (toggleKey.consumeClick()) {
			// Starts go through the Macro Launcher, which applies the module's profile and loadout first.
			if (isRunning) stop("stopped by keybind", BotStopCause.USER) else MacroLauncher.startOrCancel(client, MacroLauncher.autoMiner)
		}
		if (!isRunning) return
		runTicks++
		stateTicks++
		HumanRotation.speedFactor = AutoMinerOptions.lookSpeed
		PickaxeAbilityCooldownFeature.automationTracking = AutoMinerOptions.useAbility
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
		if (!AutoMinerOptions.moduleEnabled) {
			stop("Auto Miner module disabled", BotStopCause.USER)
			return
		}
		val screen = client.gui.screen()
		pauseScreenOpen = screen is PauseScreen
		if (screen != null && !(screenGraceTicks > 0 && screen is ChatScreen)) {
			// The player's own screens stop quietly; one the server shows (a menu, a loading screen) is a failsafe.
			val cause = BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = false, hopping = false)
			if (cause != null) {
				stop(BotScreenPolicy.stopReason(screen, cause), cause)
				return
			}
		}
		if (screenGraceTicks > 0) screenGraceTicks--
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
		expireExcluded()
		if (gourmandActive && runTicks % TASTY_SAMPLE_TICKS == 0) tasty.onInventory(countTastyMithril(player), HotbarSwapGuard.currentTick())
		when (state) {
			State.SWITCH_TOOL -> tickSwitchTool(player)
			State.ABILITY -> tickAbility(client, player, gameMode)
			State.MINING, State.WAITING -> tickMining(client, player, gameMode)
		}
		observeDig(gameMode)
		if (runTicks % HUD_REFRESH_TICKS == 0 || stateTicks == 1) refreshHud()
	}

	/** Per frame, before mouse turning: applies the eased rotation. */
	fun onFrame() {
		if (!isRunning) return
		val player = Minecraft.getInstance().player ?: return
		HumanRotation.onFrame(player)
	}

	/** User mouse turning is ignored while the bot steers the camera. */
	fun locksMouse(): Boolean = isRunning

	fun onGameMessage(message: Component, overlay: Boolean) {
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
				if (isRunning) gourmandInRun = true
				AutoMinerDebug.log { "GOURMAND started" }
				if (isRunning) {
					dropTargets("Mithril Gourmand")
					announce("Mithril Gourmand: mining Mithril in ${if (AutoMinerOptions.gourmandFastest) "Fastest" else "Best"} mode.")
				}
			}
			AutoMinerChat.Event.GourmandEnded -> {
				if (!gourmandActive) return
				gourmandActive = false
				AutoMinerDebug.log { "GOURMAND ended, tasty=${tasty.count}" }
				if (isRunning) {
					dropTargets("Mithril Gourmand ended")
					announce("Mithril Gourmand ended (${tasty.count} Tasty Mithril): back to your targets.")
				}
			}
			is AutoMinerChat.Event.DonLeaving -> {
				if (!AutoMinerOptions.moduleEnabled || !AutoMinerOptions.gourmandAlert || !(isRunning || gourmandActive)) return
				alarm.start(AutoMinerOptions.gourmandSound, DON_ALERT_REPEATS, DON_ALERT_INTERVAL_TICKS)
				val left = if (event.seconds >= 60) "${event.seconds / 60} min" else "${event.seconds} s"
				announce("Don Expresso leaves in $left: hand in your Tasty Mithril.")
			}
			AutoMinerChat.Event.Portal -> {
				if (!isRunning || !AutoMinerOptions.mineshaftHunting) return
				stop("found a Glacite Mineshaft portal", BotStopCause.END)
				alarm.start(AutoMinerOptions.portalSound, PORTAL_ALERT_REPEATS, PORTAL_ALERT_INTERVAL_TICKS)
			}
			is AutoMinerChat.Event.TastyMithril -> if (isRunning && gourmandActive) tasty.onChat(event.amount, HotbarSwapGuard.currentTick())
			null -> Unit
		}
	}

	/** World change or disconnect: a run stops (a world change the failsafe did not expect is a failsafe). */
	fun onWorldChange(disconnect: Boolean) {
		gourmandActive = false
		alarm.cancel()
		if (!isRunning) return
		if (disconnect) {
			val own = pauseScreenOpen || Minecraft.getInstance().gui.screen() is PauseScreen
			stop("disconnected", BotScreenPolicy.disconnectCause(own), disconnectAlert = true)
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

	/** Why [start] would refuse before it looks at the hotbar, or null. The Macro Launcher shows it on the row; field reads only. */
	fun startBlocker(): String? = when {
		!AutoMinerOptions.moduleEnabled -> "enable the Auto Miner module first"
		// All three share the automation inputs and the camera rotation.
		HideonleafBot.isRunning -> "stop the Hideonleaf Macro first"
		EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
		!LocationTracker.isOnHypixelSkyBlock -> "join SkyBlock first"
		LocationTracker.isInMineshaft -> "doesn't work inside a Glacite Mineshaft"
		miningIsland() == null -> "only works on the mining islands"
		AutoMinerOptions.families.isEmpty() && AutoMinerOptions.blockIds.isEmpty() && !AutoMinerOptions.mineshaftHunting ->
			"choose at least one target in its settings"
		else -> null
	}

	/** Starts the bot; returns an error message (already announced in chat) or null. */
	fun start(client: Minecraft): String? {
		if (isRunning) return "already running"
		val player = client.player ?: return fail("no player")
		startBlocker()?.let { return fail(it) }
		val slot = findToolSlot(player) ?: return fail(NO_TOOL)
		AutoMinerDebug.resetKeys()
		AutomationDebug.sink = AutoMinerDebug.sink
		AutomationInput.activate()
		HumanRotation.clear()
		HumanRotation.speedFactor = AutoMinerOptions.lookSpeed
		toolSlot = slot
		failsafe.start(player, failsafeOptions(slot))
		PickaxeAbilityCooldownFeature.automationTracking = AutoMinerOptions.useAbility
		resetRun()
		gourmandInRun = gourmandActive
		runStartMs = System.currentTimeMillis()
		screenGraceTicks = SCREEN_GRACE_TICKS
		isRunning = true
		setState(if (player.inventory.selectedSlot == slot) State.MINING else State.SWITCH_TOOL, "start")
		AutoMinerDebug.log {
			"START at ${AutomationDebug.xyz(player.x, player.y, player.z)} island=${miningIsland()} area='${LocationTracker.currentArea}' " +
				"zone='${LocationTracker.currentZone}' tool=${slot + 1} mode=${modeLabel()} families=${AutoMinerOptions.families.sorted()} " +
				"blocks=${AutoMinerOptions.blockIds.size}"
		}
		announce("started: ${modeLabel()}.")
		LOGGER.info("Auto Miner started on {} ({})", miningIsland(), modeLabel())
		refreshHud()
		return null
	}

	/** Stops the bot for [reason]; [cause] decides whether the failsafe alert plays. */
	fun stop(reason: String, cause: BotStopCause, announce: Boolean = true, disconnectAlert: Boolean = false) {
		if (!isRunning) return
		AutoMinerDebug.log { "STOP '$reason' (${cause.name.lowercase(Locale.ROOT)}) in $state | ${statusLine()}" }
		isRunning = false
		lastStopReason = reason
		AutomationInput.deactivate()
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
		hudLines = emptyList()
		if (announce) {
			announce(cause.announcement(reason))
			announce(summary)
		}
		if (cause.alerts || disconnectAlert) failsafeAlert.request(disconnectAlert)
		LOGGER.info("Auto Miner stopped ({}): {} | {}", cause.name.lowercase(Locale.ROOT), reason, summary)
	}

	private fun resetRun() {
		target = null
		next = null
		carryPos = null
		excluded.clear()
		digStartTick = -1L
		restart = Restart.NONE
		staleTicks = 0
		offTargetSettledTicks = 0
		pickTick = Long.MIN_VALUE / 2
		nextPickTick = Long.MIN_VALUE / 2
		lastWaitPickTick = Long.MIN_VALUE / 2
		waitingSinceMs = 0L
		abilityRetryMs = 0L
		abilityClickTick = -1L
		abilityAim = null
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
	}

	private fun failsafeOptions(slot: Int) = BotFailsafe.Options(
		watchedSlots = intArrayOf(slot),
		lowHealthFraction = if (AutoMinerOptions.lowHealth) BotFailsafe.DEFAULT_LOW_HEALTH_FRACTION else 0.0,
		forcedRotationDegrees = if (AutoMinerOptions.forcedRotation) BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES else 0.0f,
		heldSlot = true,
		stopOnDeath = true,
		stayOnIsland = true,
		stayOnServer = true,
		stopOnWorldChange = true,
		nearbyPlayerRadius = AutoMinerOptions.playerRadius,
		// la (2026-12-19): another player close by stops the miner at once.
		nearbyPlayerMs = 0L,
		chatStaff = AutoMinerOptions.staffChat,
		chatNameMention = AutoMinerOptions.nameMention,
		chatWords = AutoMinerOptions.chatWords,
		chatTriggers = listOf(BotFailsafe.ChatTrigger.inventoryFull(stops = false, message = "your inventory is full: new drops may be lost.")),
	)

	private fun setState(next: State, why: String) {
		if (state != next) AutoMinerDebug.log { "STATE $state -> $next ($why)" }
		state = next
		stateTicks = 0
	}

	/** Max Runtime: a miner standing still is always safe to stop, unless its ability use is in flight. */
	private fun tickMaxRuntime(): Boolean {
		val limit = AutoMinerOptions.maxRuntimeMinutes
		if (limit <= 0) return false
		val elapsed = System.currentTimeMillis() - runStartMs
		val safe = BotMaxRuntime.safeToStop(busy = state == State.ABILITY, standingStill = true, sneakHeld = false)
		return when (BotMaxRuntime.decide(elapsed, limit, safe)) {
			BotMaxRuntime.Decision.RUN, BotMaxRuntime.Decision.WIND_DOWN -> false
			BotMaxRuntime.Decision.STOP, BotMaxRuntime.Decision.FORCE_STOP -> {
				stop(BotMaxRuntime.reason(limit), BotStopCause.END)
				true
			}
		}
	}

	// ── Tool ─────────────────────────────────────────────────────────

	private fun findToolSlot(player: LocalPlayer): Int? {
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

	// ── Mining ───────────────────────────────────────────────────────

	private fun tickMining(client: Minecraft, player: LocalPlayer, gameMode: MultiPlayerGameMode) {
		if (!HypixelOres.isMiningTool(player.mainHandItem)) {
			// The held-slot and hotbar guards stop a foreign change; this only covers an item that lost its lore.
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
				!AutoMinerTargeting.isStillMinable(client, current) -> dropTarget("no longer minable")
				else -> Unit
			}
		}
		if (target == null) {
			val prepared = next
			next = null
			val usable = prepared?.takeIf { it.pos !in excluded && AutoMinerTargeting.isStillMinable(client, it) }
			// One pick per tick: a second one waits for the next tick (the held key stays on the broken block meanwhile).
			if (usable == null && pickTick == tick) return
			val chosen = usable ?: pick(client, after = null)
			if (chosen == null) {
				tickWaiting(player)
				return
			}
			beginTarget(chosen, player, gameMode)
		}
		val current = target ?: return
		if (state == State.WAITING) setState(State.MINING, "ore in reach")
		val hit = client.hitResult
		val onTarget = hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos == current.pos
		val accessor = gameMode as MultiPlayerGameModeAccessor
		val digging = gameMode.isDestroying && accessor.xclipsenDestroyBlockPos() == current.pos
		// Between two blocks only: a running dig is not thrown away for the ability, also not one vanilla started this
		// tick (observeDig only stamps it at the end of the tick).
		if (digStartTick < 0 && !digging && tryAbility(client, player)) return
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
		checkTimeouts(current, player, onTarget, tick)
		prePickNext(client, current, tick)
	}

	private fun beginTarget(pick: AutoMinerTargeting.TargetPick, player: LocalPlayer, gameMode: MultiPlayerGameMode) {
		target = pick
		targetTick = HotbarSwapGuard.currentTick()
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
		aimAt(player, pick.aim)
		AutoMinerDebug.log {
			"TARGET ${pick.pos.toShortString()} ${pick.family} ticks=${pick.ticks} score=${AutomationDebug.d2(pick.score)} " +
				"vis=${AutomationDebug.d2(pick.visibility)} restart=$restart"
		}
	}

	/** Turns to [point]; a turn to the next block is a deliberate flick ([snappy]), the Pickobulus aim a normal one. */
	private fun aimAt(player: LocalPlayer, point: Vec3, snappy: Boolean = true) {
		val eye = player.eyePosition
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		HumanRotation.setTarget(player, rotation[0], rotation[1], snappy = snappy)
	}

	/** The target changed: broken by the bot's dig (its carry-over starts), or taken by spread or another player. */
	private fun onTargetGone(current: AutoMinerTargeting.TargetPick, broken: Boolean) {
		val tick = HotbarSwapGuard.currentTick()
		val ours = digStartTick >= 0
		if (ours) {
			blocksMined++
			lastBreakTicks = tick - digStartTick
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
	}

	private fun dropTarget(why: String) {
		val current = target ?: return
		AutoMinerDebug.log { "DROP ${current.pos.toShortString()}: $why" }
		target = null
		next = null
		digStartTick = -1L
		restart = Restart.NONE
	}

	/** Mode change (the Mithril Gourmand): the current and next targets were picked under the old one. */
	private fun dropTargets(why: String) {
		dropTarget(why)
		next = null
	}

	private fun exclude(pos: BlockPos, why: String) {
		excluded[pos] = HotbarSwapGuard.currentTick() + EXCLUDE_TICKS
		AutoMinerDebug.log { "EXCLUDE ${pos.toShortString()} for ${EXCLUDE_TICKS}t: $why" }
		dropTarget(why)
	}

	private fun expireExcluded() {
		if (excluded.isEmpty()) return
		val tick = HotbarSwapGuard.currentTick()
		excluded.values.removeIf { it <= tick }
	}

	private fun checkTimeouts(current: AutoMinerTargeting.TargetPick, player: LocalPlayer, onTarget: Boolean, tick: Long) {
		if (digStartTick >= 0) {
			// Without a known Mining Speed the expected ticks assume a fast pickaxe: a slow player must not lose every
			// slow block (Titanium at 700 speed takes over 80 ticks) as "stuck".
			val unknownSpeed = MiningSpreadFeature.miningSpeed(current.family) == null
			val limit = maxOf(STUCK_FACTOR * current.ticks + STUCK_EXTRA_TICKS, if (unknownSpeed) UNKNOWN_SPEED_STUCK_TICKS else MIN_STUCK_TICKS)
			if (tick - digStartTick > limit) {
				stuckTargets++
				exclude(current.pos, "not broken after ${tick - digStartTick}t (expected ${current.ticks})")
			}
			return
		}
		// No dig yet: the camera must reach the block, and the crosshair must find it once the aim has settled.
		offTargetSettledTicks = if (!onTarget && HumanRotation.isSettledPrecise(player)) offTargetSettledTicks + 1 else 0
		if (offTargetSettledTicks >= AIM_MISS_TICKS) {
			missedAims++
			exclude(current.pos, "crosshair not on the block after the aim settled")
		} else if (tick - targetTick > START_TIMEOUT_TICKS) {
			stuckTargets++
			exclude(current.pos, "no dig started in ${tick - targetTick}t")
		}
	}

	/** Once the dig runs, the next target is picked as if this block were gone, so the turn starts the tick it breaks. */
	private fun prePickNext(client: Minecraft, current: AutoMinerTargeting.TargetPick, tick: Long) {
		if (digStartTick < 0 || pickTick == tick) return
		val prepared = next
		if (prepared != null) {
			if (prepared.pos !in excluded && client.level?.getBlockState(prepared.pos) == prepared.state) return
			next = null
		}
		if (tick - nextPickTick < NEXT_RETRY_TICKS) return
		nextPickTick = tick
		next = pick(client, after = current.pos)
	}

	private fun tickWaiting(player: LocalPlayer) {
		AutomationInput.releaseAttack()
		val now = System.currentTimeMillis()
		if (state != State.WAITING) {
			setState(State.WAITING, AutoMinerTargeting.statusLine())
			waitingSinceMs = now
			HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
		}
		val idleMs = now - waitingSinceMs
		if (idleMs >= AutoMinerOptions.idleTimeoutSeconds * 1000L) {
			stop("no ore to mine for ${AutoMinerOptions.idleTimeoutSeconds} s", BotStopCause.END)
		}
	}

	/** At most one pick per tick; while waiting, one every [WAIT_REPICK_TICKS]. */
	private fun pick(client: Minecraft, after: BlockPos?): AutoMinerTargeting.TargetPick? {
		val tick = HotbarSwapGuard.currentTick()
		if (pickTick == tick) return null
		if (after == null && state == State.WAITING && tick - lastWaitPickTick < WAIT_REPICK_TICKS) return null
		pickTick = tick
		if (after == null) lastWaitPickTick = tick
		val picked = AutoMinerTargeting.pick(client, request(after))
		if (picked == null) AutoMinerDebug.sink.writeThrottled("pick", 40, "PICK none: ${AutoMinerTargeting.statusLine()}")
		return picked
	}

	private fun request(after: BlockPos?): AutoMinerTargeting.TargetRequest {
		val island = miningIsland()
		val glacite = island == IslandType.DWARVEN_MINES && inGlaciteTunnels()
		val excludedNow = if (excluded.isEmpty()) emptySet() else HashSet(excluded.keys)
		val variation = AutoMinerOptions.variation
		return when {
			gourmandActive && island == IslandType.DWARVEN_MINES -> AutoMinerTargeting.TargetRequest(
				mode = if (AutoMinerOptions.gourmandFastest) AutoMinerTargeting.Mode.FASTEST else AutoMinerTargeting.Mode.BEST,
				families = GOURMAND_FAMILIES, variation = variation, excluded = excludedNow, after = after,
			)
			AutoMinerOptions.mineshaftHunting && glacite -> AutoMinerTargeting.TargetRequest(
				mode = AutoMinerTargeting.Mode.MINESHAFT, families = AutoMinerTargets.TUNNEL_FAMILIES,
				wishedShaft = AutoMinerOptions.wishedShaft, variation = variation, excluded = excludedNow, after = after,
			)
			else -> AutoMinerTargeting.TargetRequest(
				mode = if (AutoMinerOptions.fastest) AutoMinerTargeting.Mode.FASTEST else AutoMinerTargeting.Mode.BEST,
				families = AutoMinerTargets.usable(AutoMinerOptions.families, island, glacite),
				blockIds = AutoMinerOptions.blockIds, variation = variation, excluded = excludedNow, after = after,
			)
		}
	}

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
	 * The held attack key reads down only with the crosshair on the target, or on the block that just broke (vanilla
	 * keeps "digging" it without a packet, which carries the ticks over to the next block).
	 */
	private fun attackGuard(hit: HitResult?): String? {
		if (hit !is BlockHitResult || hit.type != HitResult.Type.BLOCK) return "crosshair not on a block"
		val pos = hit.blockPos
		if (pos == target?.pos || pos == carryPos) return null
		return "crosshair on ${pos.toShortString()}, not the target"
	}

	// ── Pickaxe ability ──────────────────────────────────────────────

	/** Starts the ability use when it is ready; true when the tick belongs to it. */
	private fun tryAbility(client: Minecraft, player: LocalPlayer): Boolean {
		if (!AutoMinerOptions.useAbility || System.currentTimeMillis() < abilityRetryMs) return false
		val status = PickaxeAbilityCooldownFeature.currentStatus() ?: return false
		if (!status.ready) return false
		abilityAim = null
		if (status.name.equals(PICKOBULUS, ignoreCase = true)) {
			val aim = AutoMinerTargeting.pickobulusAim(client, request(after = null))
			if (aim == null) {
				// No throw would break a target here: look again later.
				abilityRetryMs = System.currentTimeMillis() + PICKOBULUS_RECHECK_MS
				return false
			}
			abilityAim = aim.lookAt
			AutoMinerDebug.log { "ABILITY Pickobulus at ${aim.center.toShortString()} value=${AutomationDebug.d2(aim.value)} blocks=${aim.targetBlocks}" }
			aimAt(player, aim.lookAt, snappy = false)
		}
		abilityName = status.name
		abilityPhase = AbilityPhase.AIM
		abilityClickTick = -1L
		AutomationInput.releaseAttack()
		setState(State.ABILITY, "${status.name} ready")
		return true
	}

	private fun tickAbility(client: Minecraft, player: LocalPlayer, gameMode: MultiPlayerGameMode) {
		AutomationInput.releaseAttack()
		when (abilityPhase) {
			AbilityPhase.AIM -> {
				if (stateTicks > ABILITY_AIM_TIMEOUT_TICKS) return endAbility(player, "aim or dig did not end in time", failed = true)
				// Vanilla refuses a use while it still counts a dig.
				if (gameMode.isDestroying) return
				if (abilityAim != null && !HumanRotation.isSettledPrecise(player)) return
				if (AutomationInput.clickUse(client, ::abilityGuard)) {
					abilityClickTick = HotbarSwapGuard.currentTick()
					abilityPhase = AbilityPhase.CLICKED
				}
			}
			AbilityPhase.CLICKED -> {
				val tick = HotbarSwapGuard.currentTick()
				if (AutomationInput.lastDroppedUseClickTick == abilityClickTick) {
					return endAbility(player, "the click was dropped (crosshair on an entity)", failed = true)
				}
				val status = PickaxeAbilityCooldownFeature.currentStatus()
				if (status == null || !status.ready) {
					abilityUses++
					return endAbility(player, "used", failed = false)
				}
				if (tick - abilityClickTick > ABILITY_RESULT_TIMEOUT_TICKS) endAbility(player, "still ready after the click", failed = true)
			}
		}
	}

	private fun endAbility(player: LocalPlayer, why: String, failed: Boolean) {
		AutoMinerDebug.log { "ABILITY $abilityName ${if (failed) "failed" else "done"}: $why" }
		if (failed) abilityRetryMs = System.currentTimeMillis() + ABILITY_RETRY_MS
		abilityAim = null
		// The key went up for the ability: a dig of the target before it is gone, and its ticks must not count.
		digStartTick = -1L
		setState(State.MINING, "ability $why")
		// Back on the target: the dig let go of it and is restarted by the stale check.
		target?.let { aimAt(player, it.aim) }
	}

	private fun abilityGuard(hit: HitResult?): String? = if (hit is EntityHitResult) "an entity is under the crosshair" else null

	// ── Helpers ──────────────────────────────────────────────────────

	private fun miningIsland(): IslandType? =
		PickobulusHelperFeature.resolveMiningIsland()?.takeIf { it != IslandType.MINESHAFT }

	private fun inGlaciteTunnels(): Boolean =
		HypixelOres.isGlaciteName(LocationTracker.currentArea) || HypixelOres.isGlaciteName(LocationTracker.currentZone)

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

	private fun modeLabel(): String = when {
		gourmandActive && miningIsland() == IslandType.DWARVEN_MINES -> "Gourmand (${if (AutoMinerOptions.gourmandFastest) "Fastest" else "Best"})"
		AutoMinerOptions.mineshaftHunting && miningIsland() == IslandType.DWARVEN_MINES && inGlaciteTunnels() ->
			"Mineshaft hunting${AutoMinerOptions.wishedShaft?.let { " (${AutoMinerOptions.shaftLabel(it)})" } ?: ""}"
		AutoMinerOptions.fastest -> "Fastest"
		else -> "Best"
	}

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
		val lines = ArrayList<String>(5)
		val stateText = if (state == State.WAITING && waitingSinceMs > 0L) {
			"${state.label} (${(System.currentTimeMillis() - waitingSinceMs) / 1000} s)"
		} else {
			state.label
		}
		lines += "Auto Miner: $stateText"
		lines += "Mode: ${modeLabel()}"
		lines += String.format(Locale.ROOT, "Blocks/min: %.1f (%d)", blocksPerMinute(), blocksMined)
		lines += "Runtime: ${runtimeText()}"
		if (gourmandActive) lines += "Tasty Mithril: ${tasty.count}"
		hudLines = lines
	}

	private fun summaryLine(): String = String.format(
		Locale.ROOT, "%d blocks in %s (%.1f/min)%s", blocksMined, runtimeText(), blocksPerMinute(),
		if (gourmandInRun && tasty.count > 0) ", ${tasty.count} Tasty Mithril" else "",
	)

	/** `/xclipsen dev miner status`. */
	fun statusLine(): String {
		val current = target
		val dig = when {
			current == null -> "none"
			digStartTick >= 0 -> "${HotbarSwapGuard.currentTick() - digStartTick}t of ${current.ticks}"
			else -> "not started (restart=$restart)"
		}
		return "running=$isRunning state=$state mode=${modeLabel()} target=${current?.let { "${it.pos.toShortString()} ${it.family}" } ?: "none"} " +
			"dig=$dig next=${next?.pos?.toShortString() ?: "none"} carry=${carryPos?.toShortString() ?: "none"} blocks=$blocksMined " +
			String.format(Locale.ROOT, "(%.1f/min, last %dt)", blocksPerMinute(), lastBreakTicks) +
			" taken=$takenByOthers stuck=$stuckTargets missedAims=$missedAims restarts=$restarts excluded=${excluded.size} " +
			"ability=${if (AutoMinerOptions.useAbility) "on" else "off"} uses=$abilityUses gourmand=$gourmandActive tasty=${tasty.count} " +
			"debug=${AutoMinerDebug.statusText()} lastStop='${lastStopReason.ifEmpty { "none" }}' | targeting: ${AutoMinerTargeting.statusLine()}"
	}

	/** `/xclipsen dev miner failsafe`. */
	fun failsafeStatusLine(): String = failsafe.statusLine(
		isRunning, hopping = false,
		botGuards = listOf("screens=${if (isRunning) "on" else "off"}", "mineshaft=${if (isRunning) "on" else "off"}"),
		extra = "alert=${if (AutoMinerOptions.failsafeAlert) "on" else "off"}",
	)

	private fun fail(reason: String): String {
		announce("can't start: $reason.")
		return reason
	}

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[Auto Miner] §f$message"))
	}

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
	private val GOURMAND_FAMILIES = setOf("mithril")
	private val TASTY_MITHRIL_IDS = setOf("TASTY_MITHRIL", "MITHRIL_GOURMAND")
	private const val TASTY_MITHRIL_NAME = "Tasty Mithril"
	private const val HOTBAR_SLOTS = 9
	private const val INVENTORY_SLOTS = 36
	/** The chat screen of the start command may still be open in the first ticks. */
	private const val SCREEN_GRACE_TICKS = 5
	private const val TOOL_SWITCH_TIMEOUT_TICKS = 40
	private const val HUD_REFRESH_TICKS = 10
	private const val TASTY_SAMPLE_TICKS = 10
	/** A dig not broken after STUCK_FACTOR × its expected ticks + STUCK_EXTRA_TICKS (at least MIN_STUCK_TICKS) is stuck. */
	private const val STUCK_FACTOR = 3
	private const val STUCK_EXTRA_TICKS = 20
	private const val MIN_STUCK_TICKS = 40
	/** The stuck limit while the Mining Speed is unknown (no tab value, menu read or measured breaks yet). */
	private const val UNKNOWN_SPEED_STUCK_TICKS = 200
	/** A target whose dig has not started this long after it was chosen is given up. */
	private const val START_TIMEOUT_TICKS = 60L
	/** Ticks the settled aim may miss the block before it is given up. */
	private const val AIM_MISS_TICKS = 8
	/** Ticks a block given up on stays excluded. */
	private const val EXCLUDE_TICKS = 400L
	/** Ticks the crosshair rests on the target without a running dig before the dig is restarted by a click. */
	private const val STALE_TICKS = 2
	private const val RESTART_CLICK_GAP_TICKS = 4
	private const val NEXT_RETRY_TICKS = 10L
	private const val WAIT_REPICK_TICKS = 10L
	private const val ABILITY_AIM_TIMEOUT_TICKS = 40
	private const val ABILITY_RESULT_TIMEOUT_TICKS = 30L
	private const val ABILITY_RETRY_MS = 30_000L
	private const val PICKOBULUS_RECHECK_MS = 5_000L
	private const val DON_ALERT_REPEATS = 3
	private const val DON_ALERT_INTERVAL_TICKS = 8
	private const val PORTAL_ALERT_REPEATS = 6
	private const val PORTAL_ALERT_INTERVAL_TICKS = 10
}
