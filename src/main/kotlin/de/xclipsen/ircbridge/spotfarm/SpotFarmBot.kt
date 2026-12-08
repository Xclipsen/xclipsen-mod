package de.xclipsen.ircbridge.spotfarm

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.SkyblockItemIds
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationControl
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.MovementInput
import de.xclipsen.ircbridge.automation.travel.TravelTrip
import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import de.xclipsen.ircbridge.hideonleaf.HideonleafMaxRuntime
import de.xclipsen.ircbridge.hideonleaf.HideonleafScreenPolicy
import de.xclipsen.ircbridge.hideonleaf.HideonleafStopCause
import de.xclipsen.ircbridge.hideonleaf.HideonleafVariation
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.dialog.DialogScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.BookViewScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.Random
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The Spot Farming bot: kills the mobs its rules match inside the active farm spot of the current island, one after
 * another. A client-thread state machine (START → TRAVEL_TO_SPOT → SEARCH → APPROACH → ATTACK → SEARCH, PAUSE for
 * breaks, STOPPED) that only presses keys through [AutomationInput] and [MovementInput] and turns the camera through
 * [HumanRotation], holding them through [AutomationControl] while it runs; all movement goes through [SpotFarmTravel]:
 * trips of the travel layer (with AOTV teleports when Teleport Shortcuts allows them and one is in the hotbar, else
 * walking only) and the direct chase of a close target ([SpotFarmMovement]). It finishes the current kill before
 * priority picks the next target, never
 * attacks a mob another player fights, and stops on every failsafe (screens the server opens, world change, an
 * unexpected teleport, death, a changed weapon slot, a player staying close, a full inventory) with the alarm sound.
 * Log lines follow docs/spot-farming.md ("[SpotFarm] STATE/TARGET/KILL/STOP").
 */
object SpotFarmBot {
	enum class State { STOPPED, START, WARP, HOP, TRAVEL_TO_SPOT, SEARCH, APPROACH, ATTACK, PAUSE }

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotfarm")

	/** The toggle keybind (unbound by default), in the same "Xclipsen" category as the Hideonleaf bot's. */
	private val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping(
			"key.xclipsen.spot_farm_bot",
			InputConstants.Type.KEYBOARD,
			InputConstants.UNKNOWN.value,
			KeyMapping.Category(Identifier.fromNamespaceAndPath("xclipsen", "main")),
		),
	)

	var isRunning = false
		private set
	var state = State.STOPPED
		private set

	private val travel = SpotFarmTravel
	private val islandTravel = SpotFarmIslandTravel()
	private val crowd = SpotFarmIslandPlan.Crowd()
	private val blacklist = SpotFarmBlacklist()
	private val contest = SpotFarmContest()
	private val random = Random()

	private class Target(val id: Int, val label: String, val rule: SpotFarmMobRule, val sinceMs: Long) {
		var clicks = 0
		var hits = 0
		var lastHitMs = 0L
		var x = 0.0
		var y = 0.0
		var z = 0.0
		/** Since when it stands outside the chase area (0 while inside). */
		var outsideSinceMs = 0L
		/** Since when it is out of attack range without a trip that brings the bot there (0 otherwise). */
		var waitingSinceMs = 0L
		/** Clicks the guard dropped in a row (the crosshair was not on a farm mob). */
		var droppedInRow = 0
	}

	private var target: Target? = null
	private var spot: SpotFarmSpot? = null
	private var area: SpotFarmArea? = null
	private var stateSinceMs = 0L
	private var runStartMs = 0L
	private var runKills = 0
	private var windingDown = false
	private var nextClickAtMs = 0L
	private var pendingClickTick = -1L
	private var nextGlanceAtMs = 0L
	private var reactionUntilMs = 0L
	private var travelRetryAtMs = 0L
	private var nextBreakAtMs = 0L
	private var breakEndsAtMs = 0L
	private var lastKillMs = 0L
	private var islandWaitSinceMs = 0L
	private var nextWarpAtMs = 0L
	private val lastOurClickMs = HashMap<Int, Long>()
	private val countedKills = LinkedHashSet<Int>()
	/** An AOTV/AOTE in the hotbar (refreshed with the slot checks): without one the bot walks only. */
	private var hasAotv = false
	/** Whether the running approach trip may teleport: decided when it starts, kept while it follows the target. */
	private var approachTeleports = false
	/** Trip options for the way to the spot and for moves inside the area, rebuilt when the config object changes. */
	private var spotOptions = TravelTrip.Options()
	private var areaOptions = TravelTrip.Options()
	private var optionsConfig: BridgeConfig? = null
	/** Cells of the other mobs of the last scan ([blockedSource]): routes walk around them. Shared by both options. */
	private val blockedCells = LongOpenHashSet()
	private var blockedSource: List<SpotFarmScanner.Seen>? = null
	/** The straight-line check of the target (direct chase), refreshed every scan interval. */
	private var straightTargetId = -1
	private var straightCheckedTick = Long.MIN_VALUE / 2
	private var straightLine = false

	// Failsafe bookkeeping.
	private var lastX = Double.NaN
	private var lastY = Double.NaN
	private var lastZ = Double.NaN
	private var lastYaw = Float.NaN
	private var lastPitch = Float.NaN
	private var travelEndedTick = Long.MIN_VALUE / 2
	private var slotSnapshot: Map<Int, String> = emptyMap()
	private var slotCheckCountdown = 0
	private var playerCloseSinceMs = 0L
	private var pauseScreenOpen = false
	private var lastStop = "never started"

	/**
	 * At client start: registers the keybind (the object initializer does) and keeps the freecam area picker closed
	 * while the bot runs (the picker checks its guards when opening and every tick).
	 */
	fun init() {
		FreecamBoxPicker.addGuard { if (isRunning) "the farm bot is running" else null }
	}

	/** Every client tick: the toggle key, then one step of the running bot. */
	fun onTick(client: Minecraft) {
		while (toggleKey.consumeClick()) {
			if (isRunning) stop("stopped with the toggle key", HideonleafStopCause.USER) else start(client)?.let { announce("§cnot started: $it") }
		}
		if (!isRunning) return
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			stop("left the world", HideonleafStopCause.FAILSAFE)
			return
		}
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.spotFarmEnabled) {
			stop("Spot Farming module disabled", HideonleafStopCause.USER)
			return
		}
		val screen = client.gui.screen()
		pauseScreenOpen = screen is PauseScreen
		if (screen != null && screen !is ChatScreen) {
			val cause = HideonleafScreenPolicy.stopCause(screenKind(screen), travelling = false, hopping = state == State.WARP || state == State.HOP)
			if (cause != null) {
				stop(if (cause == HideonleafStopCause.FAILSAFE) "${serverScreen(screen) ?: "a screen"} opened" else "a screen opened", cause)
				return
			}
		}
		if (player.isDeadOrDying) {
			stop("you died", HideonleafStopCause.FAILSAFE)
			return
		}
		val now = System.currentTimeMillis()
		val tick = HotbarSwapGuard.currentTick()
		if (state == State.WARP || state == State.HOP) {
			tickIsland(client, player, config, now)
			return
		}
		if (!onSpotIsland(player, config, now)) return
		failsafeProblem(player, level, config, now, tick)?.let {
			stop(it, HideonleafStopCause.FAILSAFE)
			return
		}
		// Every tick while farming, also between trips: the trip fills the shared world snapshot around the player.
		updateTravelOptions(config)
		travel.tick(client, player)
		if (tickLimits(player, config, now)) return
		if (tickBreak(player, config, now)) return
		val farmSpot = spot ?: return stop("the farm spot is gone", HideonleafStopCause.FAILSAFE)
		SpotFarmScanner.tick(level, player, config.spotFarmRules, area, tick)
		refreshBlockedCells(player)
		observeContests(level, player, now)
		tickClickResult()
		when (state) {
			State.START -> setState(if (insideArea(player, START_AREA_MARGIN)) State.SEARCH else State.TRAVEL_TO_SPOT, "run started")
			State.TRAVEL_TO_SPOT -> tickTravelToSpot(player, config, farmSpot, now)
			State.SEARCH -> tickSearch(client, player, config, now)
			State.APPROACH, State.ATTACK -> tickFight(client, player, level, config, now)
			State.PAUSE, State.STOPPED, State.WARP, State.HOP -> Unit
		}
	}

	/** Checks the island while farming: false when the bot left for a warp, waits for the island, or stopped. */
	private fun onSpotIsland(player: LocalPlayer, config: BridgeConfig, now: Long): Boolean {
		if (devWorld()) return true
		val farmSpot = spot ?: return true
		when (SpotFarmIslandPlan.decide(currentIsland(), farmSpot.islandType(), config.spotFarmAutoWarp, islandTravel.busy)) {
			SpotFarmIslandPlan.Action.FARM -> {
				islandWaitSinceMs = 0L
				return true
			}
			SpotFarmIslandPlan.Action.WAIT -> {
				resetPosition(player)
				endTravel("waiting for the island")
				if (islandWaitSinceMs == 0L) islandWaitSinceMs = now
				if (now - islandWaitSinceMs > ISLAND_WAIT_MS) stop("the island is unknown for ${ISLAND_WAIT_MS / 1000} s", HideonleafStopCause.FAILSAFE)
			}
			SpotFarmIslandPlan.Action.WARP -> enterWarp("not on ${farmSpot.islandName()}", now)
			SpotFarmIslandPlan.Action.STOP -> stop("left ${farmSpot.islandName()}", HideonleafStopCause.FAILSAFE)
		}
		return false
	}

	/** Leaves farming for a warp back to the spot's island (Auto Warp to Spot Island). */
	private fun enterWarp(reason: String, now: Long) {
		endTravel("island change")
		target = null
		islandWaitSinceMs = now
		nextWarpAtMs = now + WARP_SETTLE_MS
		setState(State.WARP, reason)
	}

	/** WARP and HOP: waits for the island travel, warps when on another island, and resumes on the spot's island. */
	private fun tickIsland(client: Minecraft, player: LocalPlayer, config: BridgeConfig, now: Long) {
		resetPosition(player)
		islandTravel.tick(client, player)
		val farmSpot = spot ?: return stop("the farm spot is gone", HideonleafStopCause.FAILSAFE)
		val spotIsland = farmSpot.islandType()
		val action = if (devWorld()) SpotFarmIslandPlan.Action.FARM else SpotFarmIslandPlan.decide(currentIsland(), spotIsland, config.spotFarmAutoWarp, islandTravel.busy)
		when (action) {
			SpotFarmIslandPlan.Action.FARM -> if (now - islandWaitSinceMs >= ARRIVAL_SETTLE_MS) {
				crowd.reset()
				islandWaitSinceMs = 0L
				setState(State.START, "on ${farmSpot.islandName()}")
			}
			SpotFarmIslandPlan.Action.WAIT -> if (now - islandWaitSinceMs > ISLAND_WAIT_MS) {
				stop("no island after ${ISLAND_WAIT_MS / 1000} s", HideonleafStopCause.FAILSAFE)
			}
			SpotFarmIslandPlan.Action.WARP -> if (spotIsland != null && now >= nextWarpAtMs) {
				if (!islandTravel.warpToIsland(spotIsland)) {
					stop("cannot warp to ${farmSpot.islandName()}: ${islandTravel.failure}", HideonleafStopCause.FAILSAFE)
					return
				}
				LOGGER.info("[SpotFarm] warping to {}", farmSpot.islandName())
				islandWaitSinceMs = now
				nextWarpAtMs = now + WARP_RETRY_MS
			}
			SpotFarmIslandPlan.Action.STOP -> stop("left ${farmSpot.islandName()}", HideonleafStopCause.FAILSAFE)
		}
	}

	/** The bot's hold on the movement keys, the mouse lock and the camera frames while it runs ([AutomationControl]). */
	private val inputOwner = object : AutomationControl.Owner {
		override val displayName = "Spot Farming bot"

		/** User mouse turning is ignored while the bot steers the camera; a warp or lobby hop leaves it to the player. */
		override fun locksMouse(): Boolean = isRunning && state != State.WARP && state != State.HOP

		/** Every rendered frame, before mouse turning: the camera pursuit (no entity scans here). */
		override fun onFrame() {
			if (!isRunning) return
			val player = Minecraft.getInstance().player ?: return
			HumanRotation.onFrame(player)
		}

		/** KeyMapping.isDown override: 1/0 while the bot runs, -1 for vanilla. */
		override fun overrideIsDown(mapping: KeyMapping): Int = MovementInput.overrideIsDown(mapping)

		override fun yieldTo(reason: String) = stop(reason, HideonleafStopCause.USER)
	}

	/**
	 * Starts the bot on the active spot of the current island. Null when it started, else why not (also announced to
	 * the caller only; the chat line is the caller's business).
	 */
	fun start(client: Minecraft): String? {
		if (isRunning) return "already running"
		AutomationControl.owner?.takeIf { it !== inputOwner }?.let { return "wait until the ${it.displayName} has stopped" }
		if (EtherwarpWaypointAssist.isActive) return "wait until the etherwarp waypoint assist has finished"
		if (FreecamBoxPicker.active) return "close the freecam area picker first"
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "the config is not loaded"
		if (!config.spotFarmEnabled) return "enable the Spot Farming module in /xclipsen first"
		val player = client.player ?: return "not in a world"
		if (client.level == null) return "not in a world"
		if (player.isDeadOrDying) return "you are dead"
		val island = currentIsland()
		val farmSpot = SpotFarmOptions.spotFor(config, island)
			?: return if (island == null) "not on a SkyBlock island" else "no active farm spot on ${islandLabel(island)}; create one with /xclipsen spotfarm spot new <name> and pos1/pos2"
		val farmArea = farmSpot.area()
		if (farmArea.isEmpty) return "spot ${farmSpot.name} has no box yet; set one with /xclipsen spotfarm pos1 and pos2"
		val rules = config.spotFarmRules.filter { it.enabled && it.hasFilter() }
		if (rules.isEmpty()) return "no enabled mob rule; add one in the Spot Farming editor or /xclipsen spotfarm preset graveyard"
		weaponProblem(player, config)?.let { return it }
		val spotIsland = farmSpot.islandType()
		val plan = if (devWorld()) SpotFarmIslandPlan.Action.FARM else SpotFarmIslandPlan.decide(island, spotIsland, config.spotFarmAutoWarp, islandTravel.busy)
		when (plan) {
			SpotFarmIslandPlan.Action.FARM -> Unit
			SpotFarmIslandPlan.Action.WAIT -> return "not on a SkyBlock island"
			SpotFarmIslandPlan.Action.STOP -> return "spot ${farmSpot.name} is on ${farmSpot.islandName()}; go there or turn Auto Warp to Spot Island on"
			SpotFarmIslandPlan.Action.WARP -> if (spotIsland == null || !islandTravel.warpToIsland(spotIsland)) {
				return "cannot warp to ${farmSpot.islandName()}: ${islandTravel.failure.ifEmpty { "unknown island" }}"
			}
		}

		val now = System.currentTimeMillis()
		spot = farmSpot
		area = farmArea
		isRunning = true
		state = State.STOPPED
		setState(if (plan == SpotFarmIslandPlan.Action.WARP) State.WARP else State.START, "started on ${farmSpot.name}")
		islandWaitSinceMs = now
		nextWarpAtMs = now + WARP_RETRY_MS
		crowd.reset()
		runStartMs = now
		runKills = 0
		windingDown = false
		target = null
		nextClickAtMs = 0L
		pendingClickTick = -1L
		nextGlanceAtMs = now + 1_500L
		reactionUntilMs = 0L
		travelRetryAtMs = 0L
		straightTargetId = -1
		breakEndsAtMs = 0L
		nextBreakAtMs = scheduleBreak(config, now)
		lastOurClickMs.clear()
		countedKills.clear()
		blacklist.clear()
		contest.clear()
		SpotFarmScanner.reset()
		resetFailsafes(player, config)
		travel.reset("start")
		blockedCells.clear()
		blockedSource = null
		optionsConfig = null
		MovementInput.activate()
		AutomationControl.acquire(inputOwner)
		HumanRotation.clear()
		updateTravelOptions(config)
		AutomationInput.selectHotbar(player, config.spotFarmWeaponSlot.coerceIn(1, 9) - 1)
		SpotFarmStats.onRunStart(farmSpot.id, farmSpot.name)
		announce("started on §e${farmSpot.name}§f (${farmSpot.islandName()}, ${rules.size} mob rule${if (rules.size == 1) "" else "s"}).")
		return null
	}

	/** Stops a running bot: keys released, camera freed; [cause] FAILSAFE plays the alarm. `stop(reason)` is the simulation's call. */
	@JvmOverloads
	fun stop(reason: String, cause: HideonleafStopCause = HideonleafStopCause.USER, announce: Boolean = true) {
		if (!isRunning) return
		travel.reset(reason)
		// A trip without the bot (the simulation's) plans with the travel layer's defaults, not the last area options.
		travel.options = TravelTrip.Options()
		islandTravel.cancel()
		crowd.reset()
		MovementInput.deactivate()
		AutomationControl.release(inputOwner)
		HumanRotation.clear()
		HumanRotation.speedFactor = 1.0
		blockedCells.clear()
		blockedSource = null
		optionsConfig = null
		SpotFarmStats.onRunStop()
		LOGGER.info("[SpotFarm] STOP {}", reason)
		setState(State.STOPPED, reason)
		isRunning = false
		target = null
		lastStop = "${cause.name.lowercase(Locale.ROOT)}: $reason"
		blacklist.clear()
		contest.clear()
		lastOurClickMs.clear()
		if (announce) announce(cause.announcement(reason))
		if (cause.alerts) XclipsenIrcBridgeClient.instance?.config()?.let(SpotFarmOptions::playFailsafeAlert)
	}

	/** World change or disconnect: a running bot stops (a failsafe unless the player left through the pause menu). */
	fun onWorldChange(disconnect: Boolean) {
		SpotFarmScanner.reset()
		if (isRunning || travel.active) travel.reset(if (disconnect) "disconnected" else "world changed")
		if (!isRunning) return
		if (disconnect) {
			val own = pauseScreenOpen || Minecraft.getInstance().gui.screen() is PauseScreen
			stop("disconnected", HideonleafScreenPolicy.disconnectCause(own))
		} else if (state == State.WARP || state == State.HOP || XclipsenIrcBridgeClient.instance?.config()?.spotFarmAutoWarp == true) {
			// A warp or hop of the bot, or a server restart or limbo: back to the spot's island (Auto Warp to Spot Island).
			if (state != State.WARP && state != State.HOP) enterWarp("world changed", System.currentTimeMillis())
			else islandWaitSinceMs = System.currentTimeMillis()
		} else {
			stop("world changed", HideonleafStopCause.FAILSAFE)
		}
	}

	fun shutdown() = stop("client stopping", HideonleafStopCause.USER, announce = false)

	/** Chat: Hypixel's full-inventory notice stops the bot (drops would be lost). */
	fun onGameMessage(message: Component, overlay: Boolean) {
		if (!isRunning || overlay) return
		val text = ChatFormatting.stripFormatting(message.string).orEmpty()
		if (text.contains(INVENTORY_FULL_TEXT, ignoreCase = true)) stop("your inventory is full", HideonleafStopCause.FAILSAFE)
	}

	// ── State steps ─────────────────────────────────────────────────

	/** The trip back to the farm area: to the centre of the nearest box, with the travel layer's default search budget. */
	private fun tickTravelToSpot(player: LocalPlayer, config: BridgeConfig, farmSpot: SpotFarmSpot, now: Long) {
		val farmArea = area ?: return
		if (inRangeCandidate(player, config, now) != null) {
			endTravel("a farm mob is in range")
			setState(State.SEARCH, "a farm mob is in range")
			return
		}
		when (travel.status) {
			TravelTrip.Status.RUNNING -> Unit
			TravelTrip.Status.ARRIVED -> {
				endTravel("arrived")
				setState(State.SEARCH, "arrived at the spot")
			}
			TravelTrip.Status.FAILED -> {
				val why = travel.failure.ifEmpty { "no route" }
				travelRetryAtMs = now + TRAVEL_RETRY_MS
				endTravel("failed")
				setState(State.SEARCH, "travel to the spot failed: $why")
			}
			TravelTrip.Status.IDLE -> {
				val box = farmArea.travelBox(player.x, player.y, player.z) ?: return
				val teleports = SpotFarmMovement.teleportsToSpot(config.spotFarmTeleports, hasAotv)
				travel.options = spotOptions
				if (!travel.goTo(player, box.centerX, box.floorY, box.centerZ, box.innerRadius().coerceAtLeast(1.0), teleports, "spot ${farmSpot.name}")) {
					travelRetryAtMs = now + TRAVEL_RETRY_MS
					setState(State.SEARCH, "cannot travel to the spot: ${travel.failure.ifEmpty { "no route" }}")
				}
			}
		}
	}

	private fun tickSearch(client: Minecraft, player: LocalPlayer, config: BridgeConfig, now: Long) {
		if (!windingDown && now >= reactionUntilMs) {
			val choice = SpotFarmTargeting.choose(candidates(player, now), null, config.spotFarmSkipContested) { blacklist.isBlacklisted(it, now) }
			if (choice != null) {
				acquire(choice, player, config, now)
				return
			}
		}
		if (config.spotFarmReturnToSpot && !windingDown && now >= travelRetryAtMs && !insideArea(player, RETURN_AREA_MARGIN)) {
			setState(State.TRAVEL_TO_SPOT, "no target and outside the spot")
			return
		}
		if (config.spotFarmLookAround) idleGlance(player, config, now)
	}

	private fun acquire(choice: SpotFarmTargeting.Choice, player: LocalPlayer, config: BridgeConfig, now: Long) {
		val candidate = choice.candidate
		val seen = SpotFarmScanner.find(candidate.id) ?: return
		val rule = seen.rule ?: return
		target = Target(candidate.id, rule.label, rule, now).also {
			it.x = candidate.x
			it.y = candidate.y
			it.z = candidate.z
		}
		LOGGER.info(
			"[SpotFarm] TARGET {} id={} at {} d={} ({})",
			rule.label, candidate.id, xyz(candidate.x, candidate.y, candidate.z), String.format(Locale.ROOT, "%.1f", candidate.distance), choice.why,
		)
		val weapon = weaponFor(rule, config)
		AutomationInput.selectHotbar(player, weapon.slot)
		val inRange = candidate.distance <= SpotFarmOptions.effectiveRange(config.spotFarmAttackRange, weapon.mode)
		setState(if (inRange) State.ATTACK else State.APPROACH, "target ${rule.label}")
	}

	private fun tickFight(client: Minecraft, player: LocalPlayer, level: ClientLevel, config: BridgeConfig, now: Long) {
		val current = target ?: return setState(State.SEARCH, "no target")
		val entity = level.getEntity(current.id) as? LivingEntity
		val seen = SpotFarmScanner.find(current.id)
		val dead = entity == null || entity.isRemoved || entity.isDeadOrDying || entity.health <= 0.0f ||
			seen?.facts?.bestNametag?.health == 0.0
		if (dead) {
			finishTarget(current, now)
			return
		}
		current.x = entity.x
		current.y = entity.y
		current.z = entity.z
		val farmArea = area
		val inChase = farmArea?.contains(entity.x, entity.y, entity.z, SpotFarmScanner.CHASE_MARGIN) == true
		current.outsideSinceMs = if (inChase) 0L else current.outsideSinceMs.takeIf { it > 0L } ?: now
		dropReason(current, now, config)?.let { reason ->
			dropTarget(current, reason, now, blacklistIt = false)
			return
		}
		val weapon = weaponFor(current.rule, config)
		val range = SpotFarmOptions.effectiveRange(config.spotFarmAttackRange, weapon.mode)
		val distance = eyeDistance(player, entity)
		if (distance > range + if (state == State.ATTACK) RANGE_HYSTERESIS else 0.0) {
			if (state == State.ATTACK) setState(State.APPROACH, "target out of range")
			approach(player, level, config, current, entity, weapon, distance, range, now)
			return
		}
		if (travel.active || travel.chasing) endTravel("target in range")
		if (state != State.ATTACK) setState(State.ATTACK, "target in range")
		current.waitingSinceMs = 0L
		aimAt(player, entity)
		// After a trip (a teleport leaves the AOTV in hand) the weapon slot comes back first: no hit before it is held.
		val held = AutomationInput.selectHotbar(player, weapon.slot)
		if (!held || now < nextClickAtMs || !aimedAt(player, entity, range + 1.0)) return
		val guard = attackGuard(current.id, weapon.mode, range)
		val clicked = if (weapon.mode == SpotFarmAttackMode.LEFT_CLICK) {
			AutomationInput.clickAttack(client, guard)
		} else {
			AutomationInput.clickUse(client, guard)
		}
		if (!clicked) return
		current.clicks++
		pendingClickTick = HotbarSwapGuard.currentTick()
		lastOurClickMs[current.id] = now
		nextClickAtMs = now + SpotFarmClicks.intervalMs(config.spotFarmMinCps, config.spotFarmMaxCps, random)
	}

	/**
	 * Out of attack range. A close target in a straight line: the direct chase (movement keys, the camera on the target,
	 * the weapon ready), no plan. Else a trip of the travel layer that follows the target: [SpotFarmTravel.goTo] every
	 * tick keeps the route while the target stays near the planned goal and replans at most every few ticks; while it
	 * runs, the travel layer owns the camera and the hotbar. Arrived or without a trip, the bot watches the mob with the
	 * weapon ready (aggressive mobs come close) and gives it up after [APPROACH_WAIT_MS].
	 */
	private fun approach(
		player: LocalPlayer, level: ClientLevel, config: BridgeConfig, current: Target, entity: LivingEntity,
		weapon: SpotFarmWeapon.Choice, distance: Double, range: Double, now: Long,
	) {
		val straight = straightLineTo(level, player, entity)
		if (SpotFarmMovement.approach(distance, straight) == SpotFarmMovement.Approach.DIRECT) {
			if (travel.active) endTravel("close target: direct chase")
			aimAt(player, entity)
			AutomationInput.selectHotbar(player, weapon.slot)
			val keys = SpotFarmMovement.chaseKeys(player.yRot, entity.x - player.x, entity.z - player.z, player.horizontalCollision, player.onGround())
			if (travel.chase(keys)) {
				current.waitingSinceMs = 0L
				return
			}
			// No direct chase without the travel layer's movement input: the approach is planned instead.
		} else if (travel.chasing) {
			travel.releaseChase()
		}
		if (travel.status == TravelTrip.Status.FAILED) {
			val why = travel.failure.ifEmpty { "no route" }
			endTravel("failed")
			dropTarget(current, "unreachable: $why", now, blacklistIt = true)
			return
		}
		// A new trip decides once whether it may teleport; the running one keeps its choice while it follows the target
		// (another choice would restart it). An arrived trip stays arrived while the target stays within its radius.
		if (!travel.active) approachTeleports = approachTeleports(level, player, config, entity, distance)
		travel.options = areaOptions
		travel.goTo(player, entity.x, entity.y, entity.z, (range - APPROACH_MARGIN).coerceAtLeast(1.0), approachTeleports, "target ${current.label}")
		if (travel.active) {
			current.waitingSinceMs = 0L
			return
		}
		aimAt(player, entity)
		AutomationInput.selectHotbar(player, weapon.slot)
		if (current.waitingSinceMs == 0L) {
			current.waitingSinceMs = now
		} else if (now - current.waitingSinceMs > APPROACH_WAIT_MS) {
			dropTarget(current, "stayed out of range for ${APPROACH_WAIT_MS / 1000} s (${travel.failure.ifEmpty { "no trip" }})", now, blacklistIt = true)
		}
	}

	/**
	 * Whether a trip toward the target may teleport: Teleport Shortcuts on, an AOTV in the hotbar, and the target at least
	 * the Teleport From distance away, on another level or behind an obstacle ([SpotFarmMovement.teleportsInArea]).
	 */
	private fun approachTeleports(level: ClientLevel, player: LocalPlayer, config: BridgeConfig, entity: LivingEntity, distance: Double): Boolean {
		val otherLevel = SpotFarmMovement.otherLevel(player.y, entity.y)
		val teleportsPossible = SpotFarmMovement.teleportsToSpot(config.spotFarmTeleports, hasAotv)
		// The obstacle ray only decides when nothing else does: closer than the minimum, on the same level, teleports possible.
		val obstructed = teleportsPossible && !otherLevel && distance < config.spotFarmTeleportMinDistance && !lineOfSight(level, player, entity)
		return SpotFarmMovement.teleportsInArea(config.spotFarmTeleports, hasAotv, distance, config.spotFarmTeleportMinDistance, otherLevel, obstructed)
	}

	/** Whether the bot can walk straight to [entity] ([walkableLine]), checked again every scan interval. */
	private fun straightLineTo(level: ClientLevel, player: LocalPlayer, entity: LivingEntity): Boolean {
		val tick = HotbarSwapGuard.currentTick()
		if (entity.id == straightTargetId && tick - straightCheckedTick < SpotFarmScanner.SCAN_INTERVAL_TICKS) return straightLine
		straightTargetId = entity.id
		straightCheckedTick = tick
		straightLine = walkableLine(level, player, entity)
		return straightLine
	}

	/**
	 * A straight walk to [entity]: the same level, clear rays at knee and eye height (only blocks with a collision shape
	 * count), and ground under every block of the way (a step down of one block at most). Only called for close targets.
	 */
	private fun walkableLine(level: ClientLevel, player: LocalPlayer, entity: LivingEntity): Boolean {
		if (SpotFarmMovement.otherLevel(player.y, entity.y)) return false
		if (!clearRay(level, player, player.x, player.y + KNEE_HEIGHT, player.z, entity.x, entity.y + KNEE_HEIGHT, entity.z)) return false
		if (!lineOfSight(level, player, entity)) return false
		val dx = entity.x - player.x
		val dz = entity.z - player.z
		val samples = ceil(sqrt(dx * dx + dz * dz)).toInt().coerceIn(1, MAX_GROUND_SAMPLES)
		val pos = BlockPos.MutableBlockPos()
		for (i in 1..samples) {
			val t = i.toDouble() / samples
			if (!groundAt(level, pos, player.x + dx * t, player.y, player.z + dz * t)) return false
		}
		return true
	}

	/** A block to stand on below feet height [feetY] at (x, z), or one block lower. */
	private fun groundAt(level: ClientLevel, pos: BlockPos.MutableBlockPos, x: Double, feetY: Double, z: Double): Boolean {
		val below = Mth.floor(feetY - 0.5)
		for (drop in 0..1) {
			pos.set(Mth.floor(x), below - drop, Mth.floor(z))
			if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) return true
		}
		return false
	}

	/** No block between the eyes of the player and of [entity]: false means it stands behind an obstacle. */
	private fun lineOfSight(level: ClientLevel, player: LocalPlayer, entity: LivingEntity): Boolean =
		clearRay(level, player, player.x, player.eyeY, player.z, entity.x, entity.eyeY, entity.z)

	private fun clearRay(level: ClientLevel, player: LocalPlayer, x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double): Boolean =
		level.clip(ClipContext(Vec3(x1, y1, z1), Vec3(x2, y2, z2), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS

	/** Why the current target must be given up now, or null: blacklisted, taken by another player, gone from the area. */
	private fun dropReason(current: Target, now: Long, config: BridgeConfig): String? = when {
		blacklist.isBlacklisted(current.id, now) -> "blacklisted"
		config.spotFarmSkipContested && contest.isContested(current.id, now) -> "another player is fighting it"
		current.outsideSinceMs > 0L && now - current.outsideSinceMs > LEAVE_GRACE_MS -> "left the farm area"
		else -> null
	}

	private fun dropTarget(current: Target, reason: String, now: Long, blacklistIt: Boolean) {
		if (blacklistIt && blacklist.fail(current.id, now)) LOGGER.info("[SpotFarm] blacklisted {} id={} ({})", current.label, current.id, reason)
		endTravel("target dropped")
		target = null
		setState(State.SEARCH, "dropped ${current.label}: $reason")
	}

	/** The target died or vanished: a kill when our hits landed shortly before. */
	private fun finishTarget(current: Target, now: Long) {
		target = null
		endTravel("target gone")
		val ours = current.clicks > 0 && now - current.lastHitMs.coerceAtLeast(lastOurClickMs[current.id] ?: 0L) <= KILL_CREDIT_MS
		if (ours && countedKills.add(current.id)) {
			while (countedKills.size > MAX_COUNTED_KILLS) countedKills.remove(countedKills.first())
			runKills++
			lastKillMs = now
			SpotFarmStats.onKill(current.label)
			LOGGER.info(
				"[SpotFarm] KILL {} at {} after {} ms, {} hits",
				current.label, xyz(current.x, current.y, current.z), now - current.sinceMs, current.hits.coerceAtLeast(1),
			)
			val config = XclipsenIrcBridgeClient.instance?.config()
			val variation = SpotFarmOptions.variation(config?.spotFarmVariationPercent ?: 0)
			reactionUntilMs = now + HideonleafVariation.decisionPauseMs(variation, 0L, random)
			setState(State.SEARCH, "killed ${current.label}")
		} else {
			setState(State.SEARCH, "${current.label} is gone")
		}
	}

	/** A queued click is decided by the guard one tick later: count it as a hit or a dropped click. */
	private fun tickClickResult() {
		val clickTick = pendingClickTick
		if (clickTick < 0L || HotbarSwapGuard.currentTick() <= clickTick) return
		pendingClickTick = -1L
		val current = target ?: return
		val dropped = AutomationInput.lastDroppedAttackClickTick == clickTick || AutomationInput.lastDroppedUseClickTick == clickTick
		if (dropped) {
			current.droppedInRow++
			if (current.droppedInRow >= MAX_DROPPED_CLICKS) {
				current.droppedInRow = 0
				dropTarget(current, "the crosshair never reached it", System.currentTimeMillis(), blacklistIt = true)
			}
		} else {
			current.droppedInRow = 0
			current.hits++
			current.lastHitMs = System.currentTimeMillis()
		}
	}

	// ── Targets ─────────────────────────────────────────────────────

	/** The scanned farm mobs as target candidates; the current target keeps a short grace outside the chase area. */
	private fun candidates(player: LocalPlayer, now: Long): List<SpotFarmCandidate> = SpotFarmScanner.seen.mapNotNull { seen ->
		val rule = seen.rule ?: return@mapNotNull null
		val entity = seen.entity
		if (entity.isRemoved || entity.isDeadOrDying) return@mapNotNull null
		SpotFarmCandidate(
			id = entity.id,
			label = rule.label,
			priority = rule.priority,
			x = entity.x,
			y = entity.y,
			z = entity.z,
			distance = eyeDistance(player, entity),
			healthFraction = seen.facts.bestNametag?.healthFraction,
			inArea = seen.inArea,
			inChaseArea = seen.inChaseArea,
			contested = contest.isContested(entity.id, now),
		)
	}

	/** A farm mob in the area within attack range (for cutting a trip short), or null. */
	private fun inRangeCandidate(player: LocalPlayer, config: BridgeConfig, now: Long): SpotFarmCandidate? =
		candidates(player, now).firstOrNull { candidate ->
			val rule = SpotFarmScanner.find(candidate.id)?.rule
			val range = SpotFarmOptions.effectiveRange(config.spotFarmAttackRange, weaponFor(rule, config).mode)
			candidate.inArea && candidate.distance <= range && !blacklist.isBlacklisted(candidate.id, now) &&
				!(config.spotFarmSkipContested && candidate.contested)
		}

	/** Feeds [contest] with the real players near each farm mob (skipped when none is around). */
	private fun observeContests(level: ClientLevel, player: LocalPlayer, now: Long) {
		if (HotbarSwapGuard.currentTick() % SpotFarmScanner.SCAN_INTERVAL_TICKS != 0L) return
		val others = level.players().filter { it !== player && isRealPlayer(it) && !it.isSpectator }
		contest.prune(now)
		blacklist.prune(now)
		tickCrowd(others, now)
		if (others.isEmpty()) return
		for (seen in SpotFarmScanner.seen) {
			if (seen.rule == null) continue
			val mob = seen.entity
			val center = mob.boundingBox.center
			val views = others.mapNotNull { other ->
				val distance = other.distanceTo(mob).toDouble()
				if (distance > SpotFarmContest.DAMAGE_RANGE + 2.0) return@mapNotNull null
				SpotFarmContest.PlayerView(distance, facingDegrees(other, center), other.isSwinging)
			}
			if (views.isEmpty()) continue
			val since = lastOurClickMs[mob.id]?.let { now - it } ?: Long.MAX_VALUE
			contest.observe(mob.id, now, mob.hurtTime >= HURT_FRESH_TICKS, since, views)
		}
	}

	/** Lobby Hopping: hops once enough players stood in the area for long enough (refusals only log). */
	private fun tickCrowd(others: List<Player>, now: Long) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val farmArea = area
		if (!config.spotFarmLobbyHop || farmArea == null || state == State.PAUSE) {
			crowd.reset()
			return
		}
		val inside = others.count { farmArea.contains(it.x, it.y, it.z, SpotFarmScanner.AREA_TOLERANCE) }
		if (!crowd.observe(inside, now, config.spotFarmCrowdPlayers, config.spotFarmCrowdMinutes)) return
		crowd.reset()
		val reason = "$inside players in the area for ${config.spotFarmCrowdMinutes} min"
		if (!islandTravel.hopLobby(reason)) {
			LOGGER.info("[SpotFarm] lobby hop refused ({}): {}", reason, islandTravel.failure)
			return
		}
		endTravel("lobby hop")
		target = null
		islandWaitSinceMs = now
		setState(State.HOP, reason)
	}

	// ── Aim and clicks ──────────────────────────────────────────────

	private fun aimAt(player: LocalPlayer, entity: LivingEntity) {
		val box = entity.boundingBox
		val aimY = box.minY + (box.maxY - box.minY) * AIM_HEIGHT
		val rotation = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, entity.x, aimY, entity.z)
		HumanRotation.follow(player, rotation[0], rotation[1], HumanRotation.FIGHT_WATCH_SLACK)
	}

	/** Whether the view ray from the eyes meets the entity's box (a little grown) within [reach]. */
	private fun aimedAt(player: LocalPlayer, entity: LivingEntity, reach: Double): Boolean {
		val eye = player.eyePosition
		val end = eye.add(player.getViewVector(1.0f).scale(reach))
		return entity.boundingBox.inflate(AIM_TOLERANCE).let { it.contains(eye) || it.clip(eye, end).isPresent }
	}

	/**
	 * Checks the fresh crosshair right before the click is sent: a left click only on the target or another farm mob;
	 * a right click never on a player or NPC (that would interact with it) and only while still aimed at the target.
	 */
	private fun attackGuard(targetId: Int, mode: SpotFarmAttackMode, range: Double): (HitResult?) -> String? = { hit ->
		val hitEntity = (hit as? EntityHitResult)?.entity
		when (mode) {
			SpotFarmAttackMode.LEFT_CLICK -> when {
				hitEntity == null -> "the crosshair is on no entity"
				hitEntity.id == targetId || SpotFarmScanner.find(hitEntity.id)?.rule != null -> null
				else -> "the crosshair is on another entity"
			}
			SpotFarmAttackMode.RIGHT_CLICK -> {
				val player = Minecraft.getInstance().player
				val mob = Minecraft.getInstance().level?.getEntity(targetId) as? LivingEntity
				when {
					hitEntity is Player -> "the crosshair is on a player or NPC"
					player == null || mob == null -> "the target is gone"
					!aimedAt(player, mob, range + 1.0) -> "not aimed at the target"
					else -> null
				}
			}
		}
	}

	private fun idleGlance(player: LocalPlayer, config: BridgeConfig, now: Long) {
		if (now < nextGlanceAtMs) return
		val variation = SpotFarmOptions.variation(config.spotFarmVariationPercent)
		val yaw = player.yRot + ((random.nextDouble() * 2.0 - 1.0) * GLANCE_YAW_DEGREES).toFloat()
		val pitch = (GLANCE_PITCH_MIN + random.nextDouble() * (GLANCE_PITCH_MAX - GLANCE_PITCH_MIN)).toFloat()
		HumanRotation.setTarget(player, yaw, pitch, slack = HumanRotation.IDLE_SLACK, pace = 1.4f)
		nextGlanceAtMs = now + GLANCE_MIN_MS + (random.nextDouble() * GLANCE_SPREAD_MS * (0.5 + variation)).toLong()
	}

	// ── Limits, breaks, failsafes ───────────────────────────────────

	/** Max runtime and kill limit; true when the bot stopped. */
	private fun tickLimits(player: LocalPlayer, config: BridgeConfig, now: Long): Boolean {
		val limit = config.spotFarmKillLimit
		if (limit > 0 && runKills >= limit) {
			stop("kill limit reached ($limit kills)", HideonleafStopCause.END)
			return true
		}
		val minutes = config.spotFarmMaxRuntimeMinutes
		if (minutes <= 0 && !windingDown) return false
		val safe = HideonleafMaxRuntime.safeToStop(busy = state == State.ATTACK || travel.active, standingStill = player.onGround(), sneakHeld = false)
		when (HideonleafMaxRuntime.decide(now - runStartMs, minutes, safe)) {
			HideonleafMaxRuntime.Decision.RUN -> windingDown = false
			HideonleafMaxRuntime.Decision.WIND_DOWN -> windingDown = true
			HideonleafMaxRuntime.Decision.STOP, HideonleafMaxRuntime.Decision.FORCE_STOP -> {
				stop(HideonleafMaxRuntime.reason(minutes), HideonleafStopCause.END)
				return true
			}
		}
		return false
	}

	/** Random breaks: keys released, camera idle, then back to searching. True while on a break. */
	private fun tickBreak(player: LocalPlayer, config: BridgeConfig, now: Long): Boolean {
		if (state == State.PAUSE) {
			if (now < breakEndsAtMs) {
				resetPosition(player)
				return true
			}
			nextBreakAtMs = scheduleBreak(config, now)
			setState(State.SEARCH, "break over")
			return false
		}
		if (!config.spotFarmBreaksEnabled || nextBreakAtMs == 0L || now < nextBreakAtMs || state == State.ATTACK) return false
		val seconds = config.spotFarmBreakMinSeconds + random.nextInt(config.spotFarmBreakMaxSeconds - config.spotFarmBreakMinSeconds + 1)
		breakEndsAtMs = now + seconds * 1000L
		endTravel("break")
		target = null
		HumanRotation.clear()
		setState(State.PAUSE, "break for ${seconds}s")
		return true
	}

	private fun scheduleBreak(config: BridgeConfig, now: Long): Long {
		if (!config.spotFarmBreaksEnabled) return 0L
		val minutes = config.spotFarmBreakEveryMinMinutes + random.nextInt(config.spotFarmBreakEveryMaxMinutes - config.spotFarmBreakEveryMinMinutes + 1)
		return now + minutes * 60_000L - random.nextInt(60_000)
	}

	/** Per-tick failsafes; returns a stop reason. */
	private fun failsafeProblem(player: LocalPlayer, level: ClientLevel, config: BridgeConfig, now: Long, tick: Long): String? {
		teleportProblem(player, tick)?.let { return it }
		rotationProblem(player)?.let { return it }
		if (--slotCheckCountdown <= 0) {
			slotCheckCountdown = SLOT_CHECK_INTERVAL_TICKS
			hasAotv = hotbarHasAotv(player)
			weaponChange(player)?.let { return it }
			weaponProblem(player, config)?.let { return it }
		}
		if (config.spotFarmPlayerNearbyStop && tick % PLAYER_CHECK_INTERVAL_TICKS == 0L) {
			val close = level.players().any { it !== player && isRealPlayer(it) && !it.isSpectator && it.distanceTo(player) <= PLAYER_CLOSE_RADIUS }
			playerCloseSinceMs = if (close) playerCloseSinceMs.takeIf { it > 0L } ?: now else 0L
			val seconds = config.spotFarmPlayerNearbySeconds
			if (playerCloseSinceMs > 0L && now - playerCloseSinceMs >= seconds * 1000L) {
				return "a player stayed within ${PLAYER_CLOSE_RADIUS.toInt()} blocks for $seconds s"
			}
		}
		return null
	}

	/** A position jump no trip or use click of the bot explains: a server teleport (an anti-macro check, say). */
	private fun teleportProblem(player: LocalPlayer, tick: Long): String? {
		val previousX = lastX
		val previousY = lastY
		val previousZ = lastZ
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		if (previousX.isNaN() || travel.active || tick - travelEndedTick <= BOT_TELEPORT_WINDOW_TICKS) return null
		val dx = player.x - previousX
		val dy = player.y - previousY
		val dz = player.z - previousZ
		val jump = sqrt(dx * dx + dy * dy + dz * dz)
		if (jump <= UNEXPECTED_TELEPORT_DISTANCE) return null
		val sinceUse = tick - AutomationInput.lastUseClickTick
		if (AutomationInput.lastUseClickTick >= 0 && sinceUse <= BOT_TELEPORT_WINDOW_TICKS) return null
		return String.format(Locale.ROOT, "unexpected teleport (%.1f blocks) not caused by the bot", jump)
	}

	/** A camera jump while the bot's camera rests: the server turned the player (an anti-macro check). */
	private fun rotationProblem(player: LocalPlayer): String? {
		val previousYaw = lastYaw
		val previousPitch = lastPitch
		lastYaw = player.yRot
		lastPitch = player.xRot
		if (previousYaw.isNaN() || HumanRotation.isActive) return null
		val turned = kotlin.math.abs(net.minecraft.util.Mth.wrapDegrees(player.yRot - previousYaw)) + kotlin.math.abs(player.xRot - previousPitch)
		return if (turned > FORCED_ROTATION_DEGREES) String.format(Locale.ROOT, "the camera was turned by %.0f° without the bot", turned) else null
	}

	/** The weapon slots changed since the start (an item moved, dropped or swapped). */
	private fun weaponChange(player: LocalPlayer): String? {
		for ((slot, id) in slotSnapshot) {
			val now = SkyblockItemIds.orRegistryId(player.inventory.getItem(slot))
			if (now != id) return "weapon slot ${slot + 1} changed (was $id, now ${now.ifEmpty { "empty" }})"
		}
		return null
	}

	/** The global weapon slot lacks the required item. */
	private fun weaponProblem(player: LocalPlayer, config: BridgeConfig): String? {
		val required = config.spotFarmRequiredItem
		if (required.isBlank()) return null
		val slot = config.spotFarmWeaponSlot.coerceIn(1, 9) - 1
		val stack = player.inventory.getItem(slot)
		val ok = !stack.isEmpty && SpotFarmWeapon.matches(
			required, SkyblockItemIds.of(stack), BuiltInRegistries.ITEM.getKey(stack.item).toString(), ChatFormatting.stripFormatting(stack.hoverName.string).orEmpty(),
		)
		return if (ok) null else "hotbar slot ${slot + 1} does not hold the required weapon '$required'"
	}

	private fun resetFailsafes(player: LocalPlayer, config: BridgeConfig) {
		resetPosition(player)
		lastYaw = Float.NaN
		lastPitch = Float.NaN
		travelEndedTick = Long.MIN_VALUE / 2
		playerCloseSinceMs = 0L
		slotCheckCountdown = SLOT_CHECK_INTERVAL_TICKS
		hasAotv = hotbarHasAotv(player)
		val slots = buildSet {
			add(config.spotFarmWeaponSlot.coerceIn(1, 9) - 1)
			config.spotFarmRules.filter { it.enabled && it.weaponOverride }.forEach { add(it.weaponSlot.coerceIn(1, 9) - 1) }
		}
		// Empty slots are left out: a drop landing in one is no weapon change.
		slotSnapshot = slots.associateWith { SkyblockItemIds.orRegistryId(player.inventory.getItem(it)) }.filterValues { it.isNotEmpty() }
	}

	private fun resetPosition(player: LocalPlayer) {
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		lastYaw = player.yRot
		lastPitch = player.xRot
	}

	/** Ends a trip or a direct chase: keys released (the teleport failsafe still forgives the trip's last moves). */
	private fun endTravel(reason: String) {
		if (travel.status != TravelTrip.Status.IDLE) travelEndedTick = HotbarSwapGuard.currentTick()
		travel.cancel(reason)
	}

	/**
	 * The trip options follow the config: rebuilt when a save replaced the config object (an identity check per tick).
	 * The way to the spot gets the default search budget, moves inside the area the short one; teleports are priced with
	 * the swap back to the weapon.
	 */
	private fun updateTravelOptions(config: BridgeConfig) {
		if (config === optionsConfig) return
		optionsConfig = config
		val teleports = config.spotFarmTeleports
		val lookSpeed = SpotFarmOptions.lookSpeedFactor(config.spotFarmLookSpeedPercent)
		val variation = SpotFarmOptions.variation(config.spotFarmVariationPercent)
		spotOptions = TravelTrip.Options(
			allowEther = teleports, allowAotv = teleports, manaReserve = config.spotFarmManaReserve, teleportSurchargeTicks = WEAPON_SWAP_TICKS,
			routeVariation = variation, lookSpeed = lookSpeed, blocked = blockedCells,
		)
		areaOptions = TravelTrip.Options(
			allowEther = teleports, allowAotv = teleports, manaReserve = config.spotFarmManaReserve, budgetMs = TravelTrip.SHORT_BUDGET_MS,
			heuristicWeight = AREA_HEURISTIC_WEIGHT, teleportSurchargeTicks = WEAPON_SWAP_TICKS, routeVariation = variation, lookSpeed = lookSpeed,
			blocked = blockedCells,
		)
		travel.options = if (state == State.TRAVEL_TO_SPOT) spotOptions else areaOptions
		HumanRotation.speedFactor = lookSpeed
	}

	/**
	 * The cells of the mobs and players of the last scan, except the target and anyone close to the player: the routes
	 * walk around them. Rebuilt once per scan, not per tick.
	 */
	private fun refreshBlockedCells(player: LocalPlayer) {
		val seen = SpotFarmScanner.seen
		if (seen === blockedSource) return
		blockedSource = seen
		blockedCells.clear()
		val targetId = target?.id ?: -1
		var count = 0
		for (index in seen.indices) {
			val entity = seen[index].entity
			if (entity.id == targetId || entity.distanceToSqr(player) < BLOCKED_SKIP_DISTANCE_SQ) continue
			if (++count > MAX_BLOCKED_MOBS) break
			val x = Mth.floor(entity.x)
			val y = Mth.floor(entity.y)
			val z = Mth.floor(entity.z)
			blockedCells.add(BlockPos.asLong(x, y, z))
			blockedCells.add(BlockPos.asLong(x, y + 1, z))
		}
	}

	/** Whether an AOTV/AOTE lies in the hotbar. */
	private fun hotbarHasAotv(player: LocalPlayer): Boolean {
		for (slot in 0 until 9) if (AotvItems.isAotv(player.inventory.getItem(slot))) return true
		return false
	}

	// ── Helpers ─────────────────────────────────────────────────────

	private fun setState(next: State, reason: String) {
		if (state == next) return
		LOGGER.info("[SpotFarm] STATE {} -> {} ({})", state, next, reason)
		state = next
		stateSinceMs = System.currentTimeMillis()
	}

	private fun weaponFor(rule: SpotFarmMobRule?, config: BridgeConfig): SpotFarmWeapon.Choice =
		SpotFarmWeapon.choice(rule, config.spotFarmWeaponSlot, config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK)

	private fun insideArea(player: LocalPlayer, margin: Double): Boolean = area?.contains(player.x, player.y, player.z, margin) == true


	/** Blocks from the eyes to the nearest point of the entity's box. */
	private fun eyeDistance(player: LocalPlayer, entity: LivingEntity): Double {
		val eye = player.eyePosition
		val box = entity.boundingBox
		val x = eye.x.coerceIn(box.minX, box.maxX)
		val y = eye.y.coerceIn(box.minY, box.maxY)
		val z = eye.z.coerceIn(box.minZ, box.maxZ)
		return eye.distanceTo(Vec3(x, y, z))
	}

	private fun facingDegrees(viewer: Player, point: Vec3): Double {
		val toPoint = point.subtract(viewer.eyePosition)
		val length = toPoint.length()
		if (length < 1e-6) return 0.0
		val cos = (viewer.getViewVector(1.0f).dot(toPoint) / length).coerceIn(-1.0, 1.0)
		return Math.toDegrees(acos(cos))
	}

	private fun isRealPlayer(player: Player): Boolean = player.uuid.version() == 4

	/** The island the bot farms on: SkyBlock's, or the testmod's dev world. */
	private fun currentIsland(): IslandType? {
		val island = LocationTracker.currentIsland
		if (!LocationTracker.isOnHypixelSkyBlock && !devWorld()) return null
		return island.takeIf { it != IslandType.NONE && it != IslandType.UNKNOWN && it != IslandType.ANY }
	}

	private fun devWorld(): Boolean = LocationTracker.isDevOverride

	private fun islandLabel(island: IslandType): String = de.xclipsen.ircbridge.WaypointFeature.islandDisplayName(island)

	private fun xyz(x: Double, y: Double, z: Double): String = String.format(Locale.ROOT, "%.1f,%.1f,%.1f", x, y, z)

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[Spot Farming] §f$message"))
	}

	/**
	 * Stand-in for HideonleafBot's private screen classification (identical rules): loading screens, screens the server
	 * shows, and the player's own. To be replaced by the shared one once HideonleafBot.screenKind is generalized.
	 */
	private fun screenKind(screen: Screen): HideonleafScreenPolicy.Kind = when {
		screen is LevelLoadingScreen || screen is ProgressScreen || screen is GenericMessageScreen -> HideonleafScreenPolicy.Kind.LOADING
		serverScreen(screen) != null -> HideonleafScreenPolicy.Kind.SERVER
		else -> HideonleafScreenPolicy.Kind.PLAYER
	}

	private fun serverScreen(screen: Screen): String? = when (screen) {
		is InventoryScreen, is CreativeModeInventoryScreen -> null
		is AbstractContainerScreen<*> -> "a server menu"
		is BookViewScreen -> "a book"
		is AbstractSignEditScreen -> "a sign editor"
		is DialogScreen<*> -> "a server dialog"
		is DeathScreen -> "the death screen"
		is DisconnectedScreen -> "the disconnect screen"
		else -> null
	}

	// ── Status ──────────────────────────────────────────────────────

	/** One line for `/xclipsen dev spotfarm status` and the sim. */
	fun statusLine(): String {
		val now = System.currentTimeMillis()
		val current = target
		val config = XclipsenIrcBridgeClient.instance?.config()
		return buildString {
			append("running=").append(isRunning).append(", state=").append(state)
			append(", spot=").append(spot?.name ?: "none")
			append(", target=").append(current?.let { "${it.label} id=${it.id} hits=${it.hits}/${it.clicks}" } ?: "none")
			append(", kills=").append(runKills)
			append(", blacklisted=").append(blacklist.size(now))
			append(", travel=").append(travel.status).append(travel.failure.takeIf(String::isNotEmpty)?.let { " ($it)" } ?: "")
			if (travel.chasing) append(", chasing")
			if (travel.active) append(", teleports=").append(travel.teleports)
			append(", aotv=").append(if (hasAotv) "yes" else "no")
			if (isRunning) append(", runtime=").append(HideonleafMaxRuntime.remainingText(now - runStartMs))
			if (windingDown) append(", winding down")
			if (state == State.PAUSE) append(", break ends in ").append(HideonleafMaxRuntime.remainingText(breakEndsAtMs - now))
			if (config != null && config.spotFarmBreaksEnabled && nextBreakAtMs > now && isRunning) {
				append(", next break in ").append(HideonleafMaxRuntime.remainingText(nextBreakAtMs - now))
			}
			append(", last stop=").append(lastStop)
		}
	}

	/** The HUD's current-target text: the target's label, or empty. */
	fun targetLabel(): String = target?.label.orEmpty()

	/** The current target's entity id, or -1 (for the renderer: no boxing per frame). */
	fun targetEntityId(): Int = target?.id ?: -1

	/** The spot the running bot farms, or null. */
	fun runningSpot(): SpotFarmSpot? = if (isRunning) spot else null

	private const val INVENTORY_FULL_TEXT = "inventory is full"
	private const val START_AREA_MARGIN = 1.0
	private const val RETURN_AREA_MARGIN = 1.0
	private const val TRAVEL_RETRY_MS = 15_000L
	private const val APPROACH_MARGIN = 0.6
	/** Ticks a teleport costs on top of its flight: the swap away from the weapon and back. */
	private const val WEAPON_SWAP_TICKS = 5.0
	/** Moves inside the area plan with a greedier search (rough goals, short budget). */
	private const val AREA_HEURISTIC_WEIGHT = 3.0
	private const val MAX_BLOCKED_MOBS = 48
	/** Mobs this close (squared blocks) stay out of the blocked cells, so the route's start is never blocked. */
	private const val BLOCKED_SKIP_DISTANCE_SQ = 2.25
	private const val APPROACH_WAIT_MS = 6_000L
	private const val RANGE_HYSTERESIS = 0.75
	private const val LEAVE_GRACE_MS = 3_000L
	private const val KILL_CREDIT_MS = 3_000L
	private const val MAX_COUNTED_KILLS = 256
	private const val MAX_DROPPED_CLICKS = 12
	private const val AIM_HEIGHT = 0.6
	private const val AIM_TOLERANCE = 0.3
	/** The direct chase's lower ray: above a slab or carpet, below a full block's top. */
	private const val KNEE_HEIGHT = 0.6
	/** Ground checks along a direct chase (one per block, the chase is at most this long). */
	private const val MAX_GROUND_SAMPLES = 6
	private const val HURT_FRESH_TICKS = 7
	private const val GLANCE_YAW_DEGREES = 45.0
	private const val GLANCE_PITCH_MIN = -5.0
	private const val GLANCE_PITCH_MAX = 25.0
	private const val GLANCE_MIN_MS = 1_800L
	private const val GLANCE_SPREAD_MS = 4_000.0
	private const val SLOT_CHECK_INTERVAL_TICKS = 10
	private const val PLAYER_CHECK_INTERVAL_TICKS = 10L
	private const val PLAYER_CLOSE_RADIUS = 5.0
	/** One-tick position jump that counts as a teleport (terminal falling speed is about 3.9 blocks per tick). */
	private const val UNEXPECTED_TELEPORT_DISTANCE = 6.0
	private const val BOT_TELEPORT_WINDOW_TICKS = 40L
	private const val FORCED_ROTATION_DEGREES = 25.0f
	/** How long the bot waits for an unknown island (loading, limbo) before it gives up. */
	private const val ISLAND_WAIT_MS = 120_000L
	/** A warp is repeated this long after the last one when the island did not change. */
	private const val WARP_RETRY_MS = 20_000L
	/** Wait after a world change before the first warp (the server needs a moment). */
	private const val WARP_SETTLE_MS = 3_000L
	/** Wait on the spot's island after a warp or hop before farming (chunks and mobs load). */
	private const val ARRIVAL_SETTLE_MS = 2_000L
}
