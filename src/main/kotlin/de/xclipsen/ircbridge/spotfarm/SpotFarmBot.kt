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
import de.xclipsen.ircbridge.automation.island.IslandTrip
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotMaxRuntime
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.Autostep
import de.xclipsen.ircbridge.automation.travel.MovementInput
import de.xclipsen.ircbridge.automation.travel.NoGoColumns
import de.xclipsen.ircbridge.automation.travel.PlannerQueue
import de.xclipsen.ircbridge.automation.travel.PlayerMotion
import de.xclipsen.ircbridge.automation.travel.SnapshotView
import de.xclipsen.ircbridge.automation.travel.TravelPlanner
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.TravelTiming
import de.xclipsen.ircbridge.automation.travel.TravelTrip
import de.xclipsen.ircbridge.automation.travel.WalkModel
import de.xclipsen.ircbridge.automation.travel.WalkProfile
import de.xclipsen.ircbridge.automation.travel.WorldSnapshot
import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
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
 * priority picks the next target, never attacks a mob another player fights, and warps to the spot's island and hops
 * lobbies through the shared [IslandTrip]. It stops on every failsafe with the alarm sound ([BotFailsafeAlert]): the
 * shared [BotFailsafe] (an unexpected teleport, a forced camera turn, a changed weapon slot, a full inventory) and its
 * own checks (screens the server opens, a world change without Auto Warp, death, a player staying close); see
 * docs/bot-safety.md. Log lines follow docs/spot-farming.md ("[SpotFarm] STATE/TARGET/KILL/STOP").
 */
object SpotFarmBot {
	/** SLAYER: the Revenant slayer's restart holds the player still and drives Maddox's menus ([SpotFarmSlayer]). */
	enum class State { STOPPED, START, WARP, HOP, TRAVEL_TO_SPOT, SEARCH, APPROACH, ATTACK, PAUSE, SLAYER }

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
	/** Warps to the spot's island and lobby hops: sends, retries, timeouts and settling in (docs/bot-safety.md). */
	private val islandTrip = IslandTrip(
		"Spot Farming bot", LOGGER, SpotFarmTrace,
		lobbyHopping = { XclipsenIrcBridgeClient.instance?.config()?.spotFarmLobbyHop == true }, announce = ::announce,
	)
	/** Server teleport, forced camera turn, the weapon slots and a full inventory; armed by [start] ([failsafeOptions]). */
	private val failsafe = BotFailsafe("Spot Farming", LOGGER, SpotFarmTrace)
	/** The failsafe alarm: requested by [stop], played by [onTick] once the stop's world or connection change finished. */
	private val alert = BotFailsafeAlert(SpotFarmOptions::failsafeAlertSound)
	private val crowd = SpotFarmIslandPlan.Crowd()
	private val blacklist = SpotFarmBlacklist()
	private val contest = SpotFarmContest()
	private val random = Random()
	/** Our clicks until the server answered them: every kill, survival and dropped click (docs/spot-farming-one-hit.md, B). */
	private val hits = SpotFarmPendingHits()
	/** One-hit or multi-hit per mob rule (decision 17), learned from the answers to our first hits. */
	private val oneHit = SpotFarmOneHit()
	/** Zones around our hits: matching mobs dying there are Cleave kills, and never contested (decision 23). */
	private val cleave = SpotFarmCleave()
	/** Spawn and death points per spot for Patrol When Idle (decision 21); kept for the client session. */
	private val patrol = SpotFarmPatrol()
	/** The Revenant slayer (decisions 26–35): own boss and minis, dodges, boss weapon, quest restarts. */
	private val slayer = SpotFarmSlayer()
	/** An own slayer mob was fought outside the area: back to the spot afterwards, whatever Return to Spot says. */
	private var returnAfterSlayer = false
	/** The cell of a walked flight from the T5 boss's Thermonuclear ([slayerFleeRoute]); null without one. */
	private var fleeGoal: IntArray? = null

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

	/** The pending hits ask the level whether a hit mob is dead, with the same test as the fight ([isDead]). */
	private val hitMobs = SpotFarmPendingHits.Mobs { id, out ->
		val entity = Minecraft.getInstance().level?.getEntity(id) as? LivingEntity ?: return@Mobs false
		if (isDead(entity, SpotFarmScanner.find(id))) return@Mobs false
		out[0] = entity.x
		out[1] = entity.y
		out[2] = entity.z
		true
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
	private val lastOurClickMs = HashMap<Int, Long>()
	private val countedKills = LinkedHashSet<Int>()
	/** The hit window for the current ping and frame rate ([SpotFarmPendingHits.windowMs]), refreshed every scan interval. */
	private var hitWindowMs = SpotFarmPendingHits.MIN_WINDOW_MS
	/** The guard's answer to the click of [guardTick]: the mob it landed on, or -1 when it was dropped. */
	private var guardTick = -1L
	private var guardHitId = -1
	private var lastHitSentMs = 0L
	/** Whether the queued click ([pendingClickTick]) is a passing hit on another mob than the target. */
	private var pendingClickPassing = false
	private var nextPassingClickMs = 0L
	/** When each target was chosen (its KILL line counts from there). */
	private val acquiredMs = LinkedHashMap<Int, Long>()
	/** Mobs seen in the area this run (their first sighting is a spawn point of [patrol]). */
	private val spawnSeen = IntOpenHashSet()
	private var goneScan = 0L
	/** The last path-time result ([SpotFarmPathTimes]) and the request in flight; [runGeneration] drops a stale answer. */
	private var pathResult: SpotFarmPathTimes.Result? = null
	private var pathRequestTick = Long.MIN_VALUE / 2
	private var pathInFlight = false
	private var pathTicksPerBlock = 1.0
	private var pathReach = SpotFarmOptions.DEFAULT_ATTACK_RANGE
	private var runGeneration = 0
	private var plannerAtStart: PlannerQueue.Counts? = null
	// Run counters for the STOP lines (docs/spot-farming.md, "Logs") and the status.
	private var pathRequests = 0
	private var pathResults = 0
	private var chainPicks = 0
	private var hitsSent = 0
	private var hitsDropped = 0
	private var oneHitKills = 0
	private var cleaveKills = 0
	private var passingHits = 0
	private var preTurns = 0
	/** Ticks of multi-hit fights by what the crosshair did ([GATE_LABELS]), for the run's HITS line. */
	private val gateTicks = IntArray(GATE_COUNT)
	/** The multi-hit spacing's strafe side and when it changes; the world view its steps are checked against. */
	private var strafeRight = false
	private var strafeFlipTick = 0L
	/** Ticks the crosshair has missed the target the camera is aimed at ([SpotFarmSpacing.spacingDistance]), and that target. */
	private var crosshairShortTicks = 0
	private var crosshairShortId = -1
	private var spacingView: SnapshotView? = null
	private var spacingViewTick = Long.MIN_VALUE / 2
	private val spacingDirection = DoubleArray(2)
	/** Patrol When Idle: the trip options, the point walked to, and the pauses between points. */
	private var patrolOptions = TravelTrip.Options()
	private var patrolPoint: SpotFarmPatrol.Point? = null
	private var patrolling = false
	private var idleSinceMs = 0L
	private var patrolNextAtMs = 0L
	private var fidgetAtMs = 0L
	private var fidgetUntilMs = 0L
	private var fidgetKeys = 0
	/** An AOTV/AOTE in the hotbar (refreshed every [AOTV_CHECK_INTERVAL_TICKS]): without one the bot walks only. */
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
	/** Where the run settles toward during the reaction after a target ([settleMovement]), and whether the way there is straight. */
	private var settleX = 0.0
	private var settleZ = 0.0
	private var settleStraight = false

	// The bot's own guards (the others are the shared failsafe's).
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

	/** Every client tick: the failsafe alarm (also while stopped), the toggle key, then one step of the running bot. */
	fun onTick(client: Minecraft) {
		alert.tick(client)
		while (toggleKey.consumeClick()) {
			if (isRunning) stop("stopped with the toggle key", BotStopCause.USER) else start(client)?.let { announce("§cnot started: $it") }
		}
		if (!isRunning) return
		islandTrip.tick()
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			// A warp or lobby hop passes through server changes without a world (the server's configuration phase).
			if (!changingIsland()) stop("left the world", BotStopCause.FAILSAFE)
			return
		}
		// Below 20 fps several ticks pass per frame: catch the camera up so this tick's aim checks see it current.
		HumanRotation.onTick(player)
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.spotFarmEnabled) {
			stop("Spot Farming module disabled", BotStopCause.USER)
			return
		}
		val screen = client.gui.screen()
		pauseScreenOpen = screen is PauseScreen
		if (screen != null && screen !is ChatScreen) {
			val expected = slayer.acceptsScreen(screen, System.currentTimeMillis())
			val cause = BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = false, hopping = changingIsland(), expectedMenu = expected)
			if (cause != null) {
				stop(if (cause == BotStopCause.FAILSAFE) "${BotScreenPolicy.serverScreen(screen) ?: "a screen"} opened" else "a screen opened", cause)
				return
			}
		}
		if (player.isDeadOrDying) {
			stop("you died", BotStopCause.FAILSAFE)
			return
		}
		val now = System.currentTimeMillis()
		val tick = HotbarSwapGuard.currentTick()
		if (changingIsland()) {
			// Positions jump and the server sends the inventory again with every world change: the failsafe rests until
			// the bot farms again, as on the Hideonleaf bot's hops (the island trip has its own timeouts).
			failsafe.resetPosition()
			tickIsland(config, now)
			return
		}
		if (!onSpotIsland(config, now)) return
		// Trips move the player themselves: their jumps (and late server confirmations) are the bot's own.
		if (travel.active) failsafe.allowTeleports()
		(failsafe.check(player, moveGuards = true) ?: playerNearbyProblem(player, level, config, now, tick))?.let {
			stop(it, BotStopCause.FAILSAFE)
			return
		}
		if (tick % AOTV_CHECK_INTERVAL_TICKS == 0L) hasAotv = hotbarHasAotv(player)
		// Every tick while farming, also between trips: the trip fills the shared world snapshot around the player.
		updateTravelOptions(config)
		travel.tick(client, player)
		val motion = player.deltaMovement
		val standing = player.onGround() && motion.x * motion.x + motion.z * motion.z < STANDING_SPEED_SQ
		slayer.tick(client, level, player, config, tick, now, standing, ::announce)?.let {
			stop(it, BotStopCause.FAILSAFE)
			return
		}
		tickSlayerHold(player)
		if (tickLimits(player, config, now)) return
		if (tickBreak(config, now)) return
		val farmSpot = spot ?: return stop("the farm spot is gone", BotStopCause.FAILSAFE)
		SpotFarmScanner.tick(level, player, config.spotFarmRules, area, tick, override = slayer.override)
		refreshBlockedCells(player)
		observeContests(level, player, now)
		tickClickResult(player, config, now)
		tickHits(client, level, player, now, tick)
		requestPathTimes(player, config, tick)
		when (state) {
			State.START -> setState(if (insideArea(player, START_AREA_MARGIN)) State.SEARCH else State.TRAVEL_TO_SPOT, "run started")
			State.TRAVEL_TO_SPOT -> tickTravelToSpot(player, config, farmSpot, now)
			State.SEARCH -> tickSearch(client, player, config, now)
			State.APPROACH, State.ATTACK -> tickFight(client, player, level, config, now)
			State.PAUSE, State.STOPPED, State.WARP, State.HOP, State.SLAYER -> Unit
		}
	}

	/**
	 * The slayer's restart (decision 33) holds the player: no target, trip, patrol or keys while it stands to call Maddox
	 * and clicks his menus; farming goes on once it is over, as at the start: from outside the spot (a restart on the way
	 * there) the trip to the spot comes first. A running break keeps its state (the player stands anyway).
	 */
	private fun tickSlayerHold(player: LocalPlayer) {
		if (slayer.holdsPlayer()) {
			if (state == State.SLAYER || state == State.PAUSE) return
			endTravel("slayer restart")
			endPatrolState()
			target = null
			HumanRotation.clear()
			setState(State.SLAYER, "slayer restart: ${slayer.flow.detail}")
		} else if (state == State.SLAYER) {
			val next = if (insideArea(player, START_AREA_MARGIN)) State.SEARCH else State.TRAVEL_TO_SPOT
			setState(next, "slayer restart over (${slayer.flow.phase.name.lowercase(Locale.ROOT)})")
		}
	}

	/** Checks the island while farming: false when the bot left for a warp, waits for the island, or stopped. */
	private fun onSpotIsland(config: BridgeConfig, now: Long): Boolean {
		if (devWorld()) return true
		val farmSpot = spot ?: return true
		when (SpotFarmIslandPlan.decide(currentIsland(), farmSpot.islandType(), config.spotFarmAutoWarp, islandTrip.busy)) {
			SpotFarmIslandPlan.Action.FARM -> {
				islandWaitSinceMs = 0L
				return true
			}
			SpotFarmIslandPlan.Action.WAIT -> {
				failsafe.resetPosition()
				endTravel("waiting for the island")
				if (islandWaitSinceMs == 0L) islandWaitSinceMs = now
				if (now - islandWaitSinceMs > ISLAND_WAIT_MS) stop("the island is unknown for ${ISLAND_WAIT_MS / 1000} s", BotStopCause.FAILSAFE)
			}
			SpotFarmIslandPlan.Action.WARP -> enterWarp("not on ${farmSpot.islandName()}", now)
			SpotFarmIslandPlan.Action.STOP -> {
				failsafe.record("island", "on ${currentIsland()} instead of ${farmSpot.islandName()} with Auto Warp to Spot Island off", "stop")
				stop("left ${farmSpot.islandName()}", BotStopCause.FAILSAFE)
			}
		}
		return false
	}

	/** Leaves farming for a warp back to the spot's island (Auto Warp to Spot Island); [tickIsland] sends it. */
	private fun enterWarp(reason: String, now: Long) {
		endTravel("island change")
		endPatrolState()
		target = null
		islandWaitSinceMs = now
		setState(State.WARP, reason)
	}

	/** WARP and HOP: the bot changes islands or lobbies and steers nothing (no keys, no camera, no mouse lock). */
	private fun changingIsland(): Boolean = state == State.WARP || state == State.HOP

	/**
	 * WARP and HOP. While the island trip runs ([IslandTrip]: the warps, their retries and timeouts, settling in) the bot
	 * waits; a failed one stops it with the trip's cause. Then on the spot's island it farms again (a hop that Lobby
	 * Hopping called off stays in its lobby); after a world change of something else (no trip yet) it waits for the island
	 * and warps there.
	 */
	private fun tickIsland(config: BridgeConfig, now: Long) {
		val farmSpot = spot ?: return stop("the farm spot is gone", BotStopCause.FAILSAFE)
		when (islandTrip.status) {
			IslandTrip.Status.RUNNING -> {
				// The settle time on the island counts from the end of the trip.
				islandWaitSinceMs = now
				return
			}
			IslandTrip.Status.FAILED -> {
				stop(islandTrip.failure.ifEmpty { "the warp failed" }, islandTrip.failureCause ?: BotStopCause.FAILSAFE)
				return
			}
			IslandTrip.Status.IDLE, IslandTrip.Status.ARRIVED -> Unit
		}
		val spotIsland = farmSpot.islandType()
		val action = if (devWorld()) SpotFarmIslandPlan.Action.FARM else SpotFarmIslandPlan.decide(currentIsland(), spotIsland, config.spotFarmAutoWarp, islandTrip.busy)
		when (action) {
			SpotFarmIslandPlan.Action.FARM -> if (now - islandWaitSinceMs >= ARRIVAL_SETTLE_MS) {
				crowd.reset()
				islandWaitSinceMs = 0L
				setState(State.START, "on ${farmSpot.islandName()}")
			}
			SpotFarmIslandPlan.Action.WAIT -> if (now - islandWaitSinceMs > ISLAND_WAIT_MS) {
				stop("no island after ${ISLAND_WAIT_MS / 1000} s", BotStopCause.FAILSAFE)
			}
			SpotFarmIslandPlan.Action.WARP -> if (spotIsland != null) {
				if (!islandTrip.warpToIsland(spotIsland)) {
					stop("cannot warp to ${farmSpot.islandName()}: ${islandTrip.failure}", BotStopCause.FAILSAFE)
					return
				}
				LOGGER.info("[SpotFarm] warping to {}", farmSpot.islandName())
				islandWaitSinceMs = now
			}
			SpotFarmIslandPlan.Action.STOP -> stop("left ${farmSpot.islandName()}", BotStopCause.FAILSAFE)
		}
	}

	/** The bot's hold on the movement keys, the mouse lock and the camera frames while it runs ([AutomationControl]). */
	private val inputOwner = object : AutomationControl.Owner {
		override val displayName = "Spot Farming bot"

		/** User mouse turning is ignored while the bot steers the camera; a warp or lobby hop leaves it to the player. */
		override fun locksMouse(): Boolean = isRunning && !changingIsland()

		/** Every rendered frame, before mouse turning: the camera pursuit (no entity scans here). */
		override fun onFrame() {
			if (!isRunning) return
			val player = Minecraft.getInstance().player ?: return
			HumanRotation.onFrame(player)
		}

		/** KeyMapping.isDown override: 1/0 while the bot runs, -1 for vanilla. */
		override fun overrideIsDown(mapping: KeyMapping): Int = MovementInput.overrideIsDown(mapping)

		override fun yieldTo(reason: String) = stop(reason, BotStopCause.USER)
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
		val weaponSlot = config.spotFarmWeaponSlot.coerceIn(1, 9) - 1
		requiredWeaponProblem(config.spotFarmRequiredItem, player.inventory.getItem(weaponSlot))?.let { return "hotbar slot ${weaponSlot + 1} $it" }
		val minibossSlot = config.spotFarmMinibossWeaponSlot
		if (config.spotFarmSlayerEnabled && minibossSlot in 1..9 && player.inventory.getItem(minibossSlot - 1).isEmpty) {
			return "hotbar slot $minibossSlot (Miniboss Weapon) is empty"
		}
		// A new run: the lobbies of the last one are forgotten, it starts in the current server.
		islandTrip.reset()
		val spotIsland = farmSpot.islandType()
		val plan = if (devWorld()) SpotFarmIslandPlan.Action.FARM else SpotFarmIslandPlan.decide(island, spotIsland, config.spotFarmAutoWarp, islandTrip.busy)
		when (plan) {
			SpotFarmIslandPlan.Action.FARM -> Unit
			SpotFarmIslandPlan.Action.WAIT -> return "not on a SkyBlock island"
			SpotFarmIslandPlan.Action.STOP -> return "spot ${farmSpot.name} is on ${farmSpot.islandName()}; go there or turn Auto Warp to Spot Island on"
			SpotFarmIslandPlan.Action.WARP -> if (spotIsland == null || !islandTrip.warpToIsland(spotIsland)) {
				return "cannot warp to ${farmSpot.islandName()}: ${islandTrip.failure.ifEmpty { "unknown island" }}"
			}
		}

		val now = System.currentTimeMillis()
		spot = farmSpot
		area = farmArea
		isRunning = true
		state = State.STOPPED
		setState(if (plan == SpotFarmIslandPlan.Action.WARP) State.WARP else State.START, "started on ${farmSpot.name}")
		islandWaitSinceMs = now
		crowd.reset()
		runStartMs = now
		runKills = 0
		lastKillMs = 0L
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
		resetFight()
		plannerAtStart = TravelPlanner.queueCounts()
		pathRequests = 0
		pathResults = 0
		chainPicks = 0
		hitsSent = 0
		hitsDropped = 0
		oneHitKills = 0
		cleaveKills = 0
		passingHits = 0
		preTurns = 0
		gateTicks.fill(0)
		spawnSeen.clear()
		endPatrolState()
		SpotFarmScanner.reset()
		goneScan = SpotFarmScanner.scans
		playerCloseSinceMs = 0L
		hasAotv = hotbarHasAotv(player)
		failsafe.start(player, failsafeOptions(config))
		travel.reset("start")
		blockedCells.clear()
		blockedSource = null
		optionsConfig = null
		MovementInput.activate()
		AutomationControl.acquire(inputOwner)
		HumanRotation.clear()
		updateTravelOptions(config)
		AutomationInput.selectHotbar(player, weaponSlot)
		SpotFarmStats.onRunStart(farmSpot.id, farmSpot.name)
		announce("started on §e${farmSpot.name}§f (${farmSpot.islandName()}, ${rules.size} mob rule${if (rules.size == 1) "" else "s"}).")
		returnAfterSlayer = false
		fleeGoal = null
		slayer.start(config, now)?.let(::announce)
		return null
	}

	/**
	 * Stops a running bot: keys released, camera freed, a running warp or hop ended. A [cause] that alerts (a failsafe) or
	 * a [disconnect] requests the alarm, which plays once the client has settled ([BotFailsafeAlert]; a disconnect's only
	 * on the disconnect screen). `stop(reason)` is the simulation's call.
	 */
	@JvmOverloads
	fun stop(reason: String, cause: BotStopCause = BotStopCause.USER, announce: Boolean = true, disconnect: Boolean = false) {
		if (!isRunning) return
		slayer.abort(reason, System.currentTimeMillis())
		fleeGoal = null
		travel.reset(reason)
		// A trip without the bot (the simulation's) plans with the travel layer's defaults, not the last area options.
		travel.options = TravelTrip.Options()
		islandTrip.cancel()
		crowd.reset()
		MovementInput.deactivate()
		AutomationControl.release(inputOwner)
		HumanRotation.clear()
		HumanRotation.speedFactor = 1.0
		blockedCells.clear()
		blockedSource = null
		optionsConfig = null
		SpotFarmStats.onRunStop()
		logRunCounts()
		LOGGER.info("[SpotFarm] STOP {}", reason)
		setState(State.STOPPED, reason)
		isRunning = false
		target = null
		lastStop = "${cause.name.lowercase(Locale.ROOT)}: $reason"
		blacklist.clear()
		contest.clear()
		lastOurClickMs.clear()
		resetFight()
		endPatrolState()
		if (announce) announce(cause.announcement(reason))
		if (cause.alerts || disconnect) alert.request(disconnect)
	}

	/**
	 * World change or disconnect; the island trip hears of every one, also while the bot is stopped (a start right after
	 * one waits out the transfer cooldown too). A disconnect stops a running bot (a failsafe unless the player left through
	 * the pause menu). A world change of the bot's own warp or hop is expected; any other one leads back to the spot's
	 * island with Auto Warp to Spot Island and stops the bot without it.
	 */
	fun onWorldChange(disconnect: Boolean) {
		SpotFarmScanner.reset()
		goneScan = SpotFarmScanner.scans
		// New entity ids in the new world: hits, zones and the one-hit states start over (decision 17).
		resetFight()
		// The boss, minis, dodges and a running restart start over too; the quest itself is the server's (decision 35).
		slayer.abort("world changed", System.currentTimeMillis())
		fleeGoal = null
		islandTrip.onWorldChange(disconnect)
		if (isRunning || travel.active) travel.reset(if (disconnect) "disconnected" else "world changed")
		if (!isRunning) return
		failsafe.resetPosition()
		if (disconnect) {
			val own = pauseScreenOpen || Minecraft.getInstance().gui.screen() is PauseScreen
			stop("disconnected", BotScreenPolicy.disconnectCause(own), disconnect = true)
		} else if (changingIsland() || XclipsenIrcBridgeClient.instance?.config()?.spotFarmAutoWarp == true) {
			// A warp or hop of the bot, or a server restart or limbo: back to the spot's island (Auto Warp to Spot Island).
			if (!changingIsland()) enterWarp("world changed", System.currentTimeMillis())
			else islandWaitSinceMs = System.currentTimeMillis()
		} else {
			failsafe.record("world", "world change in $state without a warp or hop of the bot", "stop")
			stop("world changed", BotStopCause.FAILSAFE)
		}
	}

	fun shutdown() = stop("client stopping", BotStopCause.USER, announce = false)

	/** Chat: the failsafe's lines (Hypixel's full-inventory notice stops the bot: drops would be lost) and refused warps. */
	fun onGameMessage(message: Component, overlay: Boolean) {
		if (!isRunning || overlay) return
		val text = ChatFormatting.stripFormatting(message.string).orEmpty()
		failsafe.onChat(text)?.let {
			if (it.stops) {
				stop(it.message, BotStopCause.FAILSAFE)
				return
			}
			announce(it.message)
		}
		islandTrip.onChat(text)
		slayer.onChat(message, text, System.currentTimeMillis(), ::announce)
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
		// The short reaction after a kill: the run goes on (it coasts, or closes in on the kill's place while its coast
		// allows) instead of standing for a decision pause; a new target takes the keys over.
		if (now < reactionUntilMs) settleMovement(player, settleX, settleZ, settleStraight)
		if (!windingDown && now >= reactionUntilMs) {
			val choice = chooseTarget(player, config, now)
			if (choice != null) {
				acquire(choice, player, config, now)
				return
			}
		}
		passingHit(client, player, config, now)
		if (returnAfterSlayer && insideArea(player, RETURN_AREA_MARGIN)) returnAfterSlayer = false
		if ((config.spotFarmReturnToSpot || returnAfterSlayer) && !windingDown && now >= travelRetryAtMs && !insideArea(player, RETURN_AREA_MARGIN)) {
			endPatrol("outside the spot")
			setState(State.TRAVEL_TO_SPOT, "no target and outside the spot")
			return
		}
		if (now < reactionUntilMs) return
		if (config.spotFarmPatrolWhenIdle && !windingDown) {
			tickPatrol(player, config, now)
		} else {
			endPatrol("patrol off")
			travel.releaseChase()
		}
	}

	/** The target choice over the scanned candidates, with the chain's first mob of a fresh path-time result. */
	private fun chooseTarget(player: LocalPlayer, config: BridgeConfig, now: Long): SpotFarmTargeting.Choice? {
		val chainFirst = freshPathResult()?.chain?.first
		val choice = SpotFarmTargeting.choose(candidates(player, now), null, config.spotFarmSkipContested, { blacklist.isBlacklisted(it, now) }, chainFirst)
		if (choice != null && chainFirst != null && choice.candidate.id == chainFirst) chainPicks++
		return choice
	}

	private fun acquire(choice: SpotFarmTargeting.Choice, player: LocalPlayer, config: BridgeConfig, now: Long) {
		val candidate = choice.candidate
		val seen = SpotFarmScanner.find(candidate.id) ?: return
		val rule = seen.rule ?: return
		// A patrol walk hands its keys to the fight: the run goes on toward the target (a fidget's keys are let go).
		endPatrol("target found", handOver = true)
		idleSinceMs = 0L
		acquiredMs.remove(candidate.id)
		acquiredMs[candidate.id] = now
		while (acquiredMs.size > MAX_ACQUIRED) acquiredMs.remove(acquiredMs.keys.first())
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
		if (entity == null || isDead(entity, SpotFarmScanner.find(current.id))) {
			finishTarget(current, now)
			return
		}
		current.x = entity.x
		current.y = entity.y
		current.z = entity.z
		if (preemptForBoss(current, player, config, now)) return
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
		val dodge = slayerDodge(current, player, now)
		if (slayerFleeRoute(current, player, entity, dodge, now)) return
		if (distance > range + if (state == State.ATTACK) RANGE_HYSTERESIS else 0.0) {
			if (dodge != null) {
				// The T5 boss's TNT circle or Thermonuclear: the dodge first, the approach after it.
				if (travel.active) travel.handOver("slayer dodge")
				travel.chase(dodge)
				aimAt(player, entity)
				return
			}
			if (slayer.isSlayerRule(current.rule) && slayer.marksAhead(player, entity)) {
				// The TNT circle lies on the way: wait at its edge (the boss comes, the TNT goes off), no walk across.
				slayerHold(player, entity, "slayer: TNT circle ahead")
				return
			}
			if (!oneHit.isOneHit(current.rule.id)) gateTicks[GATE_OUT_OF_RANGE]++
			if (state == State.ATTACK) setState(State.APPROACH, "target out of range")
			approach(player, level, config, current, entity, weapon, distance, range, now)
			passingHit(client, player, config, now)
			return
		}
		// The trip hands over at speed: its keys stay down until the coast would end close to the target (no release at
		// full speed into a standstill short of it, no jolt of the camera).
		if (travel.active) travel.handOver("target in range")
		if (state != State.ATTACK) setState(State.ATTACK, "target in range")
		val oneHitFight = oneHit.isOneHit(current.rule.id)
		val tick = HotbarSwapGuard.currentTick()
		// A one-hit mob is hit in passing: the run goes on and turns to the next mob once the hit is out
		// ([tickClickResult]). A multi-hit mob is kept at the edge of the reach ([space]).
		if (current.id != crosshairShortId) {
			crosshairShortId = current.id
			crosshairShortTicks = 0
		}
		if (dodge != null) {
			travel.chase(dodge)
		} else if (oneHitFight) {
			settleMovement(player, entity.x, entity.z, straightLineTo(level, player, entity))
		} else {
			space(player, entity, range, SpotFarmSpacing.spacingDistance(distance, range, crosshairShortTicks), tick, wide = slayer.isSlayerRule(current.rule))
		}
		current.waitingSinceMs = 0L
		aimAt(player, entity)
		// After a trip (a teleport leaves the AOTV in hand) the weapon slot comes back first: no hit before it is held.
		val held = AutomationInput.selectHotbar(player, weapon.slot)
		if (!held || pendingClickTick >= 0L) return
		if (!aimedAt(player, entity, range + 1.0)) {
			if (!oneHitFight) gateTicks[GATE_NOT_AIMED]++
			return
		}
		// A left click only while the crosshair is on the target: one off it would be dropped by the guard anyway (the
		// guard checks the fresh crosshair again when the click goes out). A matching one-hit mob in the way is hit in
		// passing, which clears the line. A crosshair on nothing while aimed at the target falls short of it: the
		// spacing walks in ([SpotFarmSpacing.spacingDistance]). A held-back click on a block or a mob it may not hit
		// counts as dropped at the click rate, so a mob the crosshair never reaches is let go as before.
		val crosshair = client.hitResult
		val onTarget = (crosshair as? EntityHitResult)?.entity?.id == current.id
		val missed = crosshair == null || crosshair.type == HitResult.Type.MISS
		crosshairShortTicks = if (missed && weapon.mode == SpotFarmAttackMode.LEFT_CLICK) crosshairShortTicks + 1 else 0
		if (!oneHitFight) {
			gateTicks[
				when {
					onTarget -> GATE_ON_TARGET
					missed -> GATE_MISSED
					crosshair is EntityHitResult -> GATE_OTHER_MOB
					else -> GATE_BLOCK
				},
			]++
		}
		if (weapon.mode == SpotFarmAttackMode.LEFT_CLICK && !onTarget) {
			if (passingHit(client, player, config, now)) return
			if (now >= nextClickAtMs) {
				nextClickAtMs = now + SpotFarmClicks.intervalMs(config.spotFarmMinCps, config.spotFarmMaxCps, random)
				if (SpotFarmSpacing.heldBackCounts(missed, crosshairShortTicks)) countDropped(current, now)
			}
			return
		}
		// The first hit on a one-hit mob goes out as soon as the crosshair is on it; every other at the set CPS.
		if (!(oneHitFight && current.clicks == 0) && now < nextClickAtMs) return
		hits.click(tick, now, current.id, current.rule.id, current.rule.label)
		val guard = attackGuard(current.id, weapon.mode, range, tick)
		val clicked = if (weapon.mode == SpotFarmAttackMode.LEFT_CLICK) {
			AutomationInput.clickAttack(client, guard)
		} else {
			// A right-click weapon's ability may move the player: that jump is the bot's own.
			AutomationInput.clickUse(client, guard).also { if (it) failsafe.allowTeleports() }
		}
		if (!clicked) {
			hits.dropped(tick, "not queued")
			return
		}
		current.clicks++
		pendingClickTick = tick
		pendingClickPassing = false
		nextClickAtMs = now + SpotFarmClicks.intervalMs(config.spotFarmMinCps, config.spotFarmMaxCps, random)
	}

	/**
	 * A matching one-hit mob under the crosshair within reach that is not the target (decision 19): hit it in passing,
	 * with the weapon in hand, under the same exclusions as the target choice ([SpotFarmGuard]); the guard checks them
	 * again on the fresh crosshair. Also clears the line to a multi-hit target. True when the hit went out.
	 */
	private fun passingHit(client: Minecraft, player: LocalPlayer, config: BridgeConfig, now: Long): Boolean {
		if (pendingClickTick >= 0L || now < nextPassingClickMs) return false
		val entity = (client.hitResult as? EntityHitResult)?.entity as? LivingEntity ?: return false
		if (entity.id == target?.id || hits.pending(entity.id) || countedKills.contains(entity.id)) return false
		val seen = SpotFarmScanner.find(entity.id) ?: return false
		val rule = seen.rule ?: return false
		if (!oneHit.isOneHit(rule.id) || isDead(entity, seen)) return false
		val weapon = weaponFor(rule, config)
		if (weapon.mode != SpotFarmAttackMode.LEFT_CLICK || player.inventory.selectedSlot != weapon.slot) return false
		val range = SpotFarmOptions.effectiveRange(config.spotFarmAttackRange, weapon.mode)
		if (eyeDistance(player, entity) > range) return false
		val excluded = SpotFarmGuard.exclusion(
			isTarget = false, matched = true, inArea = seen.inArea, contested = contest.isContested(entity.id, now),
			blacklisted = blacklist.isBlacklisted(entity.id, now), skipContested = config.spotFarmSkipContested,
		)
		if (excluded != null) return false
		val tick = HotbarSwapGuard.currentTick()
		hits.click(tick, now, entity.id, rule.id, rule.label)
		if (!AutomationInput.clickAttack(client, attackGuard(target?.id ?: -1, SpotFarmAttackMode.LEFT_CLICK, range, tick))) {
			hits.dropped(tick, "not queued")
			return false
		}
		pendingClickTick = tick
		pendingClickPassing = true
		passingHits++
		nextPassingClickMs = now + PASSING_CLICK_MS
		LOGGER.info("[SpotFarm] PASSING HIT {} id={} d={}", rule.label, entity.id, String.format(Locale.ROOT, "%.1f", eyeDistance(player, entity)))
		return true
	}

	/**
	 * The multi-hit fight's spacing (decision 20): walk in out of reach, sneak backwards when the mob comes too close, and
	 * strafe in between, the side changing every few ticks; every step checked against the world snapshot
	 * ([SpotFarmSpacing.safeStep]: ground, no drop over a block, inside the area, a rise only while the step height walks
	 * it up after the last sneak).
	 */
	private fun space(player: LocalPlayer, entity: LivingEntity, range: Double, distance: Double, tick: Long, wide: Boolean = false) {
		if (!MovementInput.active) return
		if (tick >= strafeFlipTick) {
			strafeRight = !strafeRight
			strafeFlipTick = tick + SpotFarmSpacing.STRAFE_MIN_TICKS + random.nextInt(SpotFarmSpacing.STRAFE_SPREAD_TICKS + 1)
		}
		val view = spacingView(tick)
		val motion = player.deltaMovement
		val speed = sqrt(motion.x * motion.x + motion.z * motion.z)
		val keys = SpotFarmSpacing.keys(distance, range, player.yRot, entity.x - player.x, entity.z - player.z, strafeRight) { bits ->
			safeStep(view, player, bits, speed, wide)
		}
		travel.chase(SpotFarmMovement.ChaseKeys(keys))
	}

	/**
	 * Whether a step with the spacing or fidget [bits] is safe from where the player stands ([SpotFarmSpacing.safeStep]);
	 * [wide]: the fight with an own slayer mob, which may lead up to [SpotFarmSlayer.CHASE_LIMIT] blocks from the spot.
	 */
	private fun safeStep(view: SnapshotView, player: LocalPlayer, bits: Int, speed: Double, wide: Boolean = false): Boolean {
		if (!SpotFarmSpacing.direction(bits, player.yRot, spacingDirection)) return true
		val sneak = bits and SpotFarmSpacing.SNEAK != 0
		val lookahead = if (sneak) SpotFarmSpacing.MIN_LOOKAHEAD else speed * WalkModel.COAST_FACTOR + SPACING_STEP_MARGIN
		val farmArea = area
		val margin = if (wide) SpotFarmSlayer.CHASE_LIMIT else SPACING_AREA_MARGIN
		// Next to the T5 boss: no step onto its TNT circle (the dodge carries the player off it).
		if (wide && slayer.stepsOntoMarks(player, spacingDirection[0], spacingDirection[1], lookahead)) return false
		return SpotFarmSpacing.safeStep(
			view, player.x, player.y, player.z, spacingDirection[0], spacingDirection[1], lookahead, mayRise = !sneak && stepsUp(player),
			inArea = { x, y, z -> farmArea?.contains(x, y, z, margin) == true },
		)
	}

	/**
	 * The own boss comes first (decision 27): a fight with anything else gives way to it as soon as it is seen and may be
	 * chosen. True when the target changed.
	 */
	private fun preemptForBoss(current: Target, player: LocalPlayer, config: BridgeConfig, now: Long): Boolean {
		val bossId = slayer.ownBossId()
		if (bossId < 0 || current.id == bossId || blacklist.isBlacklisted(bossId, now)) return false
		val candidate = candidates(player, now).firstOrNull { it.id == bossId } ?: return false
		LOGGER.info("[SpotFarm] TARGET {} gives way to the own slayer boss", current.label)
		endTravel("own slayer boss")
		target = null
		acquire(SpotFarmTargeting.Choice(candidate, Double.MAX_VALUE, "own slayer boss first"), player, config, now)
		return true
	}

	/**
	 * The dodge keys while fighting an own slayer mob next to the T5 boss: off the TNT circle's blocks, out of the
	 * Thermonuclear blast ([SpotFarmSlayer.dodgeKeys]); forward sprints. Null without a dodge.
	 */
	private fun slayerDodge(current: Target, player: LocalPlayer, now: Long): SpotFarmMovement.ChaseKeys? {
		if (!slayer.isSlayerRule(current.rule) || !MovementInput.active) return null
		val view = spacingView(HotbarSwapGuard.currentTick())
		val motion = player.deltaMovement
		val speed = sqrt(motion.x * motion.x + motion.z * motion.z)
		val bits = slayer.dodgeKeys(player, now) { keys -> safeStep(view, player, keys, speed, wide = true) } ?: return null
		val sprint = if (bits and SpotFarmSpacing.FORWARD != 0) SpotFarmMovement.ChaseKeys.SPRINT else 0
		return SpotFarmMovement.ChaseKeys(bits or sprint)
	}

	/**
	 * The walked flight from the T5 boss's Thermonuclear where no key leads away (walls of the crypt): a trip without
	 * teleports to a standable cell past the blast radius ([SpotFarmSlayer.fleePoint]), kept until the blast is over;
	 * the travel layer owns the camera meanwhile. True while it runs.
	 */
	private fun slayerFleeRoute(current: Target, player: LocalPlayer, entity: LivingEntity, dodge: SpotFarmMovement.ChaseKeys?, now: Long): Boolean {
		if (!slayer.isSlayerRule(current.rule) || !slayer.blastPending(now)) {
			fleeGoal = null
			return false
		}
		val goal = fleeGoal
		if (!slayer.fleeing(player, now)) {
			// Out of the blast: a walked flight goes on to its cell, then the bot waits there until the blast is over (no
			// approach back in); a TNT circle under the feet is still dodged, never back into the blast.
			if (goal != null && travel.active && dodge == null) return walkFlee(player, goal)
			fleeGoal = null
			if (dodge != null) return false
			slayerHold(player, entity, "slayer: waiting out the Thermonuclear blast")
			return true
		}
		if (goal == null && dodge != null) return false
		val cell = goal ?: run {
			val view = spacingView(HotbarSwapGuard.currentTick())
			slayer.fleePoint(player, now) { x, y, z -> TravelRays.isStandable(view, x, y, z, NoGoColumns.NONE) }?.also {
				LOGGER.info("[SpotFarm] SLAYER fleeing the Thermonuclear blast to {} (no key leads away)", xyz(it[0] + 0.5, it[1].toDouble(), it[2] + 0.5))
			}
		} ?: return false
		return walkFlee(player, cell)
	}

	/** The walked flight's trip to [cell] (feet); false when it cannot run. */
	private fun walkFlee(player: LocalPlayer, cell: IntArray): Boolean {
		if (!travel.goTo(player, cell[0] + 0.5, cell[1].toDouble(), cell[2] + 0.5, FLEE_ARRIVAL, false, "slayer flee")) {
			fleeGoal = null
			return false
		}
		fleeGoal = cell
		return true
	}

	/** Stands still with the camera on [entity], the weapon ready: a T5 boss's TNT circle or blast is waited out. */
	private fun slayerHold(player: LocalPlayer, entity: LivingEntity, reason: String) {
		if (travel.active) travel.handOver(reason)
		travel.releaseChase()
		aimAt(player, entity)
		slayer.onHold()
	}

	/** A view of the shared world snapshot for the fight's step checks, renewed every scan interval. */
	private fun spacingView(tick: Long): SnapshotView {
		val current = spacingView
		if (current != null && tick - spacingViewTick < SpotFarmScanner.SCAN_INTERVAL_TICKS) return current
		spacingViewTick = tick
		return WorldSnapshot.newView().also { spacingView = it }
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
		val choice = SpotFarmMovement.approach(distance, straight, chasing = travel.chasing && !travel.active, tripRunning = travel.active)
		if (choice == SpotFarmMovement.Approach.DIRECT) {
			if (travel.active) travel.handOver("close target: direct chase")
			aimAt(player, entity)
			AutomationInput.selectHotbar(player, weapon.slot)
			val keys = SpotFarmMovement.chaseKeys(
				player.yRot, entity.x - player.x, entity.z - player.z, player.horizontalCollision, player.onGround(), stepsUp(player),
			)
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
		travel.goTo(player, entity.x, entity.y, entity.z, SpotFarmMovement.tripRadius(range), approachTeleports, "target ${current.label}")
		if (travel.active) {
			current.waitingSinceMs = 0L
			return
		}
		// An arrived trip left its keys to the bot: let them go as the coast allows.
		settleMovement(player, entity.x, entity.z, straight)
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
		// With the Autostep Talisman's step height in force a one-block rise is walked up: the knee ray goes above it.
		val knee = if (stepsUp(player)) AUTOSTEP_KNEE_HEIGHT else KNEE_HEIGHT
		if (!clearRay(level, player, player.x, player.y + knee, player.z, entity.x, entity.y + knee, entity.z)) return false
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

	/**
	 * The step height in force walks up a full block now: the Autostep Talisman, no sneak down or still at the server,
	 * and none within [Autostep.SETTLE_TICKS] (sneaking turns the talisman off; the planner waits as long).
	 */
	private fun stepsUp(player: LocalPlayer): Boolean =
		Autostep.stepsUpNow(
			player.maxUpStep().toDouble(), Autostep.AUTOSTEP_HEIGHT,
			MovementInput.sneak || player.lastSentInput.shift() || Autostep.unsneakedTicks < Autostep.SETTLE_TICKS,
		)

	/**
	 * The keys a trip or a chase left down ([SpotFarmTravel.chasing]) once the bot is in range, or reacting after a
	 * kill: forward (no sprint) stays down toward ([x], [z]) on a walkable straight line ([straight]) while the run's coast
	 * would still end [SpotFarmMovement.STAND_DISTANCE] away ([SpotFarmMovement.keepsClosing]); then every key is let go
	 * and the run coasts on. Nothing while no key is down.
	 */
	private fun settleMovement(player: LocalPlayer, x: Double, z: Double, straight: Boolean) {
		if (!travel.chasing) return
		val dx = x - player.x
		val dz = z - player.z
		val distance = sqrt(dx * dx + dz * dz)
		val motion = player.deltaMovement
		// The run's coast would carry it off an edge (more than a block down or out of the snapshot's ground): the sneak
		// holds it at the edge instead (a hand-over at speed next to a drop fell 4 blocks in the sim).
		val speed = sqrt(motion.x * motion.x + motion.z * motion.z)
		val coastSafe = !player.onGround() || speed < SETTLE_EDGE_SPEED || SpotFarmSpacing.safeStep(
			spacingView(HotbarSwapGuard.currentTick()), player.x, player.y, player.z, motion.x / speed, motion.z / speed,
			speed * WalkModel.COAST_FACTOR + SPACING_STEP_MARGIN, mayRise = false, inArea = { _, _, _ -> true },
		)
		if (!coastSafe) {
			if (!MovementInput.sneak) {
				LOGGER.info("[SpotFarm] SETTLE sneaking at an edge at {} v={}", xyz(player.x, player.y, player.z), String.format(Locale.ROOT, "%.2f", speed))
			}
			travel.chase(SpotFarmMovement.ChaseKeys(SpotFarmMovement.ChaseKeys.SNEAK))
			return
		}
		val closing = if (distance > 1.0E-6) (motion.x * dx + motion.z * dz) / distance else 0.0
		val push = WalkModel.acceleration(PlayerMotion.baseMovementSpeed(player), player.isSprinting)
		if (straight && player.onGround() && SpotFarmMovement.keepsClosing(distance, closing, push)) {
			val keys = SpotFarmMovement.chaseKeys(player.yRot, dx, dz, player.horizontalCollision, player.onGround(), stepsUp(player))
			travel.chase(SpotFarmMovement.ChaseKeys(keys.bits and SpotFarmMovement.ChaseKeys.SPRINT.inv()))
		} else {
			travel.releaseChase()
		}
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

	/**
	 * Why the current target must be given up now, or null: blacklisted, taken by another player, gone from the area. An
	 * own slayer mob is never contested and is chased up to [SpotFarmSlayer.CHASE_LIMIT] blocks from the spot instead.
	 */
	private fun dropReason(current: Target, now: Long, config: BridgeConfig): String? = when {
		blacklist.isBlacklisted(current.id, now) -> "blacklisted"
		slayer.isSlayerRule(current.rule) ->
			if (slayer.beyondChaseLimit(area, current.x, current.y, current.z)) "more than ${SpotFarmSlayer.CHASE_LIMIT.toInt()} blocks from the spot" else null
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

	/**
	 * The target died or vanished. Its kill was credited by the pending hits already ([tickHits] runs first); after one
	 * the run goes on into the reaction toward its last place while the coast allows ([tickSearch]).
	 */
	private fun finishTarget(current: Target, now: Long) {
		target = null
		if (slayer.isSlayerRule(current.rule) && !insideAreaAt(current.x, current.y, current.z)) returnAfterSlayer = true
		if (travel.active) travel.handOver("target gone")
		settleX = current.x
		settleZ = current.z
		settleStraight = current.id == straightTargetId && straightLine
		if (countedKills.contains(current.id)) {
			val config = XclipsenIrcBridgeClient.instance?.config()
			val variation = SpotFarmOptions.variation(config?.spotFarmVariationPercent ?: 0)
			reactionUntilMs = now + SpotFarmMovement.reactionMs(variation, random)
			setState(State.SEARCH, "killed ${current.label}")
		} else {
			setState(State.SEARCH, "${current.label} is gone")
		}
	}

	/**
	 * A queued click is decided by the guard one tick later: a dropped click counts against the target, a hit on it
	 * counts for it (a hit that landed on another mob is that mob's, [SpotFarmPendingHits]). Once a hit on a one-hit
	 * target is out, the bot turns to the next mob at once ([preTurn]); the pending hits answer for the kill.
	 */
	private fun tickClickResult(player: LocalPlayer, config: BridgeConfig, now: Long) {
		val clickTick = pendingClickTick
		if (clickTick < 0L || HotbarSwapGuard.currentTick() <= clickTick) return
		pendingClickTick = -1L
		// The guard never saw the click (not consumed): neither a hit nor a dropped click; the pending hits time it out.
		if (guardTick != clickTick) return
		val landedOn = guardHitId
		val current = target ?: return
		if (landedOn < 0) {
			if (!pendingClickPassing) countDropped(current, now)
			return
		}
		current.droppedInRow = 0
		if (landedOn != current.id) return
		current.hits++
		slayer.onHitLanded(current.id)
		current.lastHitMs = now
		if (oneHit.isOneHit(current.rule.id)) preTurn(current, player, config, now)
	}

	/** A click on [current] that never reached it; after [MAX_DROPPED_CLICKS] in a row the target is let go. */
	private fun countDropped(current: Target, now: Long) {
		current.droppedInRow++
		if (current.droppedInRow < MAX_DROPPED_CLICKS) return
		current.droppedInRow = 0
		dropTarget(current, "the crosshair never reached it", now, blacklistIt = true)
	}

	/**
	 * The hit on a one-hit target is out (decision 19): the camera turns to the next mob right away while the hit's
	 * answer is pending. A survivor becomes a candidate again once its window ran out (a follow-up hit).
	 */
	private fun preTurn(current: Target, player: LocalPlayer, config: BridgeConfig, now: Long) {
		target = null
		preTurns++
		val next = if (windingDown) null else chooseTarget(player, config, now)
		if (next != null) {
			acquire(next, player, config, now)
		} else {
			// Nothing else to turn to: the run goes on like after a kill while the answer comes.
			settleX = current.x
			settleZ = current.z
			settleStraight = current.id == straightTargetId && straightLine
			reactionUntilMs = now + SpotFarmMovement.reactionMs(SpotFarmOptions.variation(config.spotFarmVariationPercent), random)
			setState(State.SEARCH, "hit ${current.label}, waiting for the answer")
		}
	}

	/**
	 * Every tick: the pending hits' answers (kills, survivals for the one-hit detection), then once per scan the Cleave
	 * kills among the matching mobs that vanished since the last scan and the spawn points of [patrol].
	 */
	private fun tickHits(client: Minecraft, level: ClientLevel, player: LocalPlayer, now: Long, tick: Long) {
		if (tick % SpotFarmScanner.SCAN_INTERVAL_TICKS == 0L) {
			hitWindowMs = SpotFarmPendingHits.windowMs(
				client.connection?.getPlayerInfo(player.uuid)?.latency ?: 0,
				1_000 / client.fps.coerceAtLeast(1),
			)
		}
		for (resolution in hits.resolve(now, hitWindowMs, hitMobs)) {
			when (resolution.outcome) {
				SpotFarmPendingHits.Outcome.KILL -> {
					if (resolution.firstHitKill) {
						oneHitKills++
						recordFirstHit(resolution, oneHitKill = true)
					}
					slayer.onKill(resolution.ruleId)
					val since = acquiredMs[resolution.id] ?: resolution.firstHitMs
					credit(resolution.id, resolution.label, resolution.x, resolution.y, resolution.z, now - since, resolution.hits, viaCleave = false, now)
				}
				SpotFarmPendingHits.Outcome.FIRST_SURVIVED -> recordFirstHit(resolution, oneHitKill = false)
				SpotFarmPendingHits.Outcome.SURVIVED, SpotFarmPendingHits.Outcome.DROPPED -> Unit
			}
		}
		val scans = SpotFarmScanner.scans
		if (scans == goneScan) return
		goneScan = scans
		cleave.prune(now)
		for (last in SpotFarmScanner.gone) {
			if (countedKills.contains(last.id) || hits.knows(last.id)) continue
			// Still alive: it walked out of the scanned boxes.
			val entity = level.getEntity(last.id) as? LivingEntity
			if (entity != null && !isDead(entity, null)) continue
			if (!cleave.claims(last.id, last.x, last.y, last.z, now)) continue
			credit(last.id, last.rule.label, last.x, last.y, last.z, now - lastHitSentMs, 0, viaCleave = true, now)
		}
		recordSpawns(now)
	}

	/** One answer to a first hit for the one-hit detection; a rule that changes between one-hit and multi-hit is logged. */
	private fun recordFirstHit(resolution: SpotFarmPendingHits.Resolution, oneHitKill: Boolean) {
		if (!oneHit.record(resolution.ruleId, oneHitKill)) return
		LOGGER.info(
			"[SpotFarm] RULE {} fought as {} now ({})", resolution.label,
			if (oneHit.isOneHit(resolution.ruleId)) "one-hit" else "multi-hit", if (oneHitKill) "clean one-hit kills" else "it survived first hits",
		)
	}

	/**
	 * One kill of ours (decision 18): counted once per mob, for the kill limit, the stats, the hop backoff and the
	 * patrol's death points. [viaCleave]: a matching mob that died beside our hit (decision 23).
	 */
	private fun credit(id: Int, label: String, x: Double, y: Double, z: Double, afterMs: Long, hitCount: Int, viaCleave: Boolean, now: Long) {
		if (!countedKills.add(id)) return
		while (countedKills.size > MAX_COUNTED_KILLS) countedKills.remove(countedKills.first())
		val gap = if (lastKillMs > 0L) "; gap ${now - lastKillMs} ms" else ""
		runKills++
		lastKillMs = now
		if (viaCleave) cleaveKills++
		// Progress: the next lobby hops go out without a backoff again.
		islandTrip.resetHopStreak()
		SpotFarmStats.onKill(label)
		spot?.let { patrol.record(it.id, SpotFarmPatrol.Kind.DEATH, x, y, z, now) }
		LOGGER.info("[SpotFarm] KILL {} at {} after {} ms, {} hits{}{}", label, xyz(x, y, z), afterMs, hitCount, if (viaCleave) " (cleave)" else "", gap)
	}

	/** First sightings of matching mobs inside the area this run: the patrol's spawn points. */
	private fun recordSpawns(now: Long) {
		val farmSpot = spot ?: return
		if (spawnSeen.size > MAX_SPAWN_SEEN) spawnSeen.clear()
		for (seen in SpotFarmScanner.seen) {
			if (seen.rule == null || !seen.inArea) continue
			val entity = seen.entity
			if (spawnSeen.add(entity.id)) patrol.record(farmSpot.id, SpotFarmPatrol.Kind.SPAWN, entity.x, entity.y, entity.z, now)
		}
	}

	/** Hits, zones, one-hit states and path times start over: bot start and stop, world change. */
	private fun resetFight() {
		hits.clear()
		oneHit.clear()
		cleave.clear()
		acquiredMs.clear()
		pathResult = null
		pathInFlight = false
		runGeneration++
		guardTick = -1L
		guardHitId = -1
		pendingClickTick = -1L
		spacingView = null
	}

	/** The STOP lines of a run: the planner queue's counts since the start and the fight's counters. */
	private fun logRunCounts() {
		val now = TravelPlanner.queueCounts()
		val start = plannerAtStart ?: now
		LOGGER.info(
			"[SpotFarm] PLANNER routes={} superseded={} displacedByPathTime={} pathTimes={} skipped={} pathSuperseded={} pathRun={} requests={} results={} chainPicks={}",
			now.routes - start.routes, now.routesSuperseded - start.routesSuperseded, now.routesDisplacedByPathTime - start.routesDisplacedByPathTime,
			now.pathTimes - start.pathTimes, now.pathTimesSkipped - start.pathTimesSkipped, now.pathTimesSuperseded - start.pathTimesSuperseded,
			now.pathTimesRun - start.pathTimesRun, pathRequests, pathResults, chainPicks,
		)
		LOGGER.info(
			"[SpotFarm] HITS sent={} dropped={} oneHitKills={} cleaveKills={} passing={} preTurns={} multiHitTicks: {}",
			hitsSent, hitsDropped, oneHitKills, cleaveKills, passingHits, preTurns,
			GATE_LABELS.indices.joinToString(" ") { "${GATE_LABELS[it]}=${gateTicks[it]}" },
		)
	}

	// ── Targets ─────────────────────────────────────────────────────

	/**
	 * The scanned farm mobs as target candidates; the current target keeps a short grace outside the chase area. With a
	 * fresh path-time result each carries its walk to reach (the straight line beyond reach for one the result lacks),
	 * its Cleave neighbours and whether a hit of ours on it is pending.
	 */
	private fun candidates(player: LocalPlayer, now: Long): List<SpotFarmCandidate> {
		val paths = freshPathResult()
		val seenList = SpotFarmScanner.seen
		return seenList.mapNotNull { seen ->
			val rule = seen.rule ?: return@mapNotNull null
			val entity = seen.entity
			if (entity.isRemoved || entity.isDeadOrDying) return@mapNotNull null
			val distance = eyeDistance(player, entity)
			SpotFarmCandidate(
				id = entity.id,
				label = rule.label,
				priority = rule.priority,
				x = entity.x,
				y = entity.y,
				z = entity.z,
				distance = distance,
				healthFraction = seen.facts.bestNametag?.healthFraction,
				inArea = seen.inArea,
				inChaseArea = seen.inChaseArea,
				contested = !slayer.isSlayerRule(rule) && contest.isContested(entity.id, now),
				travelBlocks = paths?.let { (it.ticksTo(entity.id)?.div(pathTicksPerBlock)) ?: (distance - pathReach).coerceAtLeast(0.0) },
				cleaveNeighbours = cleaveNeighbours(seenList, seen),
				pendingHit = hits.pending(entity.id),
			)
		}
	}

	/** Matching mobs within [SpotFarmCleave.BONUS_RADIUS] of [of] (the Cleave bonus), from the last scan. */
	private fun cleaveNeighbours(seenList: List<SpotFarmScanner.Seen>, of: SpotFarmScanner.Seen): Int {
		var count = 0
		val entity = of.entity
		for (other in seenList) {
			if (other === of || other.rule == null || !other.inArea) continue
			if (other.entity.distanceToSqr(entity) <= SpotFarmCleave.BONUS_RADIUS * SpotFarmCleave.BONUS_RADIUS) count++
			if (count >= SpotFarmCleave.MAX_BONUS_NEIGHBOURS) break
		}
		return count
	}

	/** The last path-time result while it is fresh ([SpotFarmPathTimes.FRESH_SCANS] scan intervals), else null. */
	private fun freshPathResult(): SpotFarmPathTimes.Result? {
		val result = pathResult ?: return null
		val age = HotbarSwapGuard.currentTick() - result.scanTick
		return result.takeIf { age <= SpotFarmPathTimes.FRESH_SCANS * SpotFarmScanner.SCAN_INTERVAL_TICKS }
	}

	/**
	 * Once per scan interval while farming inside the area: a path-time request (decision 22) for the eligible
	 * candidates, run on the travel planner's thread. The planner skips it while a route request waits or runs (routes
	 * are never displaced); the last result then ages out and the straight line stands in.
	 */
	private fun requestPathTimes(player: LocalPlayer, config: BridgeConfig, tick: Long) {
		if (tick % SpotFarmScanner.SCAN_INTERVAL_TICKS != 0L) return
		if (state != State.SEARCH && state != State.APPROACH && state != State.ATTACK) return
		val farmArea = area ?: return
		if (!insideArea(player, PATH_AREA_MARGIN)) return
		if (pathInFlight && tick - pathRequestTick < PATH_REQUEST_TIMEOUT_TICKS) return
		val now = System.currentTimeMillis()
		val eligible = candidates(player, now).filter {
			SpotFarmTargeting.exclusion(it, target?.id, blacklist.isBlacklisted(it.id, now), config.spotFarmSkipContested) == null
		}
		if (eligible.isEmpty()) return
		val weapon = weaponFor(null, config)
		val reach = SpotFarmOptions.effectiveRange(config.spotFarmAttackRange, weapon.mode)
		val blocksPerTick = TravelTiming.sprintBlocksPerTick(PlayerMotion.baseMovementSpeed(player)).coerceAtLeast(MIN_BLOCKS_PER_TICK)
		val ticksPerBlock = 1.0 / blocksPerTick
		val mobs = eligible
			.sortedWith(compareByDescending<SpotFarmCandidate> { it.priority }.thenBy { it.distance })
			.take(MAX_PATH_MOBS)
			.map {
				val health = it.healthFraction
				val lowHealth = if (health == null) 0.0 else ((0.5 - health) / 0.5).coerceIn(0.0, 1.0) * SpotFarmTargeting.LOW_HEALTH_BONUS
				SpotFarmPathTimes.Mob(it.id, it.priority, it.x, it.y, it.z, (lowHealth + SpotFarmCleave.bonus(it.cleaveNeighbours)) * ticksPerBlock)
			}
		val request = SpotFarmPathTimes.Request(
			tick, player.x, player.y, player.z, player.yRot, mobs,
			SpotFarmPathTimes.bounds(farmArea, Mth.floor(player.x), Mth.floor(player.y + 0.5), Mth.floor(player.z)),
			ticksPerBlock, reach, Autostep.available,
		)
		val view = WorldSnapshot.newView()
		val generation = runGeneration
		val queued = TravelPlanner.submitPathTimes({ SpotFarmPathTimes.compute(request, view) }) { result ->
			if (generation != runGeneration) return@submitPathTimes
			pathInFlight = false
			pathResult = result
			pathResults++
		}
		if (!queued) return
		pathInFlight = true
		pathRequestTick = tick
		pathTicksPerBlock = ticksPerBlock
		pathReach = reach
		pathRequests++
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
			// Within the Cleave zone of our hit its damage is ours: never contested for it (decision 23).
			val ours = cleave.claims(mob.id, mob.x, mob.y, mob.z, now)
			contest.observe(mob.id, now, mob.hurtTime >= HURT_FRESH_TICKS, since, views, ours)
		}
	}

	/** Lobby Hop When Crowded: hops once enough players stood in the area for long enough (refusals only log). */
	private fun tickCrowd(others: List<Player>, now: Long) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val farmArea = area
		if (!config.spotFarmLobbyHop || farmArea == null || state == State.PAUSE) {
			crowd.reset()
			return
		}
		val inside = others.count { farmArea.contains(it.x, it.y, it.z, SpotFarmScanner.AREA_TOLERANCE) }
		if (!crowd.observe(inside, now, config.spotFarmCrowdPlayers, config.spotFarmCrowdMinutes)) return
		// Decision 35: the hop waits while the own boss lives or the slayer's restart runs.
		if (slayer.busy()) return
		crowd.reset()
		val reason = "$inside players in the area for ${config.spotFarmCrowdMinutes} min"
		if (!islandTrip.hopLobby(reason)) {
			LOGGER.info("[SpotFarm] lobby hop refused ({}): {}", reason, islandTrip.failure)
			return
		}
		endTravel("lobby hop")
		endPatrolState()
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
	 * Checks the fresh crosshair right before the click of [clickTick] is sent: a left click only on the target, or on
	 * another matching mob the target choice could choose too ([SpotFarmGuard]: not blacklisted, not contested, inside
	 * the area); a right click never on a player or NPC (that would interact with it) and only while still aimed at the
	 * target. Its answer goes into the pending hits: sent with the mob actually under the crosshair, or dropped.
	 */
	private fun attackGuard(targetId: Int, mode: SpotFarmAttackMode, range: Double, clickTick: Long): (HitResult?) -> String? = { hit ->
		val hitEntity = (hit as? EntityHitResult)?.entity
		val now = System.currentTimeMillis()
		val reason = when (mode) {
			SpotFarmAttackMode.LEFT_CLICK -> if (hitEntity == null) {
				"the crosshair is on no entity"
			} else {
				val seen = SpotFarmScanner.find(hitEntity.id)
				SpotFarmGuard.exclusion(
					isTarget = hitEntity.id == targetId, matched = seen?.rule != null, inArea = seen?.inArea == true,
					contested = !slayer.isSlayerRule(seen?.rule) && contest.isContested(hitEntity.id, now), blacklisted = blacklist.isBlacklisted(hitEntity.id, now),
					skipContested = XclipsenIrcBridgeClient.instance?.config()?.spotFarmSkipContested != false,
				)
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
		guardTick = clickTick
		if (reason != null) {
			guardHitId = -1
			hitsDropped++
			hits.dropped(clickTick, reason)
		} else {
			// A left click lands on the mob under the crosshair; a right-click ability on the target it is aimed at.
			val landed = (if (mode == SpotFarmAttackMode.LEFT_CLICK) hitEntity else null)
				?: Minecraft.getInstance().level?.getEntity(targetId)
			val landedId = landed?.id ?: targetId
			val rule = SpotFarmScanner.find(landedId)?.rule ?: target?.takeIf { it.id == landedId }?.rule
			guardHitId = landedId
			hitsSent++
			lastHitSentMs = now
			lastOurClickMs[landedId] = now
			if (landed != null && rule != null) {
				hits.sent(clickTick, now, landedId, rule.id, rule.label, landed.x, landed.y, landed.z)
				cleave.onHit(landedId, landed.x, landed.y, landed.z, now, hitWindowMs + SpotFarmCleave.SCAN_SLACK_MS)
			} else {
				hits.dropped(clickTick, "landed on an unknown mob")
			}
		}
		reason
	}

	/** Dead or dying: removed, no health left, or a health label of 0 (Hypixel's mobs). */
	private fun isDead(entity: LivingEntity, seen: SpotFarmScanner.Seen?): Boolean =
		entity.isRemoved || entity.isDeadOrDying || entity.health <= 0.0f || seen?.facts?.bestNametag?.health == 0.0

	/**
	 * Patrol When Idle (decision 21): after a short wait without a target, walk (the follow profile, no teleports) to a
	 * point where the spot's mobs recently spawned or died ([SpotFarmPatrol]); between walks stand a few seconds, look
	 * around and now and then sneak or strafe briefly, only while standing (sneaking turns the Autostep Talisman off).
	 */
	private fun tickPatrol(player: LocalPlayer, config: BridgeConfig, now: Long) {
		val farmSpot = spot ?: return
		if (idleSinceMs == 0L) {
			idleSinceMs = now
			patrolNextAtMs = now + PATROL_START_MS + random.nextInt(PATROL_START_SPREAD_MS)
		}
		if (patrolling) {
			when (travel.status) {
				TravelTrip.Status.RUNNING -> return
				TravelTrip.Status.ARRIVED -> endPatrol("arrived")
				TravelTrip.Status.FAILED -> endPatrol("failed: ${travel.failure.ifEmpty { "no route" }}")
				TravelTrip.Status.IDLE -> endPatrol("ended")
			}
			patrolNextAtMs = now + PATROL_DWELL_MS + random.nextInt(PATROL_DWELL_SPREAD_MS)
			fidgetAtMs = now + FIDGET_MIN_MS + random.nextInt(FIDGET_SPREAD_MS)
		}
		if (tickFidget(player, now)) return
		travel.releaseChase()
		idleGlance(player, config, now)
		if (now < patrolNextAtMs) return
		val point = patrol.next(farmSpot.id, player.x, player.z, now, random, avoid = patrolPoint)
		if (point == null) {
			patrolNextAtMs = now + PATROL_DWELL_MS
			return
		}
		travel.options = patrolOptions
		if (!travel.goTo(player, point.x, point.y, point.z, PATROL_RADIUS, false, "patrol")) {
			patrolNextAtMs = now + PATROL_DWELL_MS
			return
		}
		patrolPoint = point
		patrolling = true
		LOGGER.info("[SpotFarm] PATROL to {} ({} point, seen {}x)", xyz(point.x, point.y, point.z), point.kind.name.lowercase(Locale.ROOT), point.count)
	}

	/**
	 * Standing between patrol walks: now and then a short sneak or a strafe of a few ticks (a strafe only where the step is
	 * safe). True while one runs (it holds the keys).
	 */
	private fun tickFidget(player: LocalPlayer, now: Long): Boolean {
		if (fidgetKeys != 0) {
			if (now < fidgetUntilMs) {
				travel.chase(SpotFarmMovement.ChaseKeys(fidgetKeys))
				return true
			}
			fidgetKeys = 0
			travel.releaseChase()
			fidgetAtMs = now + FIDGET_MIN_MS + random.nextInt(FIDGET_SPREAD_MS)
			return false
		}
		if (now < fidgetAtMs || fidgetAtMs == 0L) return false
		val motion = player.deltaMovement
		if (!player.onGround() || motion.x * motion.x + motion.z * motion.z > STANDING_SPEED_SQ) return false
		val keys = when (random.nextInt(3)) {
			0 -> SpotFarmSpacing.SNEAK
			1 -> SpotFarmSpacing.LEFT
			else -> SpotFarmSpacing.RIGHT
		}
		val tick = HotbarSwapGuard.currentTick()
		if (keys != SpotFarmSpacing.SNEAK && !safeStep(spacingView(tick), player, keys, 0.0)) {
			fidgetAtMs = now + FIDGET_MIN_MS
			return false
		}
		fidgetKeys = keys
		fidgetUntilMs = now + FIDGET_HOLD_MIN_MS + random.nextInt(FIDGET_HOLD_SPREAD_MS)
		travel.chase(SpotFarmMovement.ChaseKeys(keys))
		return true
	}

	/** Ends a patrol walk; [handOver] leaves its keys down for the fight that takes over. */
	private fun endPatrol(reason: String, handOver: Boolean = false) {
		if (fidgetKeys != 0) {
			fidgetKeys = 0
			travel.releaseChase()
		}
		if (!patrolling) return
		patrolling = false
		if (handOver) travel.handOver("patrol: $reason") else endTravel("patrol: $reason")
	}

	/** Forgets the patrol walk and the pauses (start, stop, breaks): the next idle time starts over. */
	private fun endPatrolState() {
		patrolling = false
		patrolPoint = null
		idleSinceMs = 0L
		patrolNextAtMs = 0L
		fidgetAtMs = 0L
		fidgetKeys = 0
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
		// Decision 35: the limits wait while the own boss lives or the slayer's restart runs.
		val slayerBusy = slayer.busy()
		if (limit > 0 && runKills >= limit && !slayerBusy) {
			stop("kill limit reached ($limit kills)", BotStopCause.END)
			return true
		}
		val minutes = config.spotFarmMaxRuntimeMinutes
		if (minutes <= 0 && !windingDown) return false
		val safe = BotMaxRuntime.safeToStop(busy = state == State.ATTACK || travel.active || slayerBusy, standingStill = player.onGround(), sneakHeld = false)
		when (BotMaxRuntime.decide(now - runStartMs, minutes, safe)) {
			BotMaxRuntime.Decision.RUN -> windingDown = false
			BotMaxRuntime.Decision.WIND_DOWN -> windingDown = true
			BotMaxRuntime.Decision.STOP, BotMaxRuntime.Decision.FORCE_STOP -> {
				stop(BotMaxRuntime.reason(minutes), BotStopCause.END)
				return true
			}
		}
		return false
	}

	/** Random breaks: keys released, camera idle, then back to searching. True while on a break. */
	private fun tickBreak(config: BridgeConfig, now: Long): Boolean {
		if (state == State.PAUSE) {
			if (now < breakEndsAtMs) return true
			nextBreakAtMs = scheduleBreak(config, now)
			setState(State.SEARCH, "break over")
			return false
		}
		if (!config.spotFarmBreaksEnabled || nextBreakAtMs == 0L || now < nextBreakAtMs || state == State.ATTACK || slayer.busy()) return false
		val seconds = config.spotFarmBreakMinSeconds + random.nextInt(config.spotFarmBreakMaxSeconds - config.spotFarmBreakMinSeconds + 1)
		breakEndsAtMs = now + seconds * 1000L
		endTravel("break")
		endPatrolState()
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

	/**
	 * The shared failsafe's guards for a run (docs/bot-safety.md): the weapon slots keep their items (an item landing in
	 * an empty one is no change), the weapon slot holds the Required Item, and a server teleport, a forced camera turn or
	 * Hypixel's full-inventory notice stop the bot (drops would be lost). Decision 8 of docs/spot-farming.md names server
	 * teleports, forced rotations, items gone and death: no low-health and no foreign-damage guard.
	 */
	private fun failsafeOptions(config: BridgeConfig): BotFailsafe.Options {
		val required = config.spotFarmRequiredItem
		return BotFailsafe.Options(
			watchedSlots = SpotFarmWeapon.slots(config.spotFarmRules, config.spotFarmWeaponSlot, if (config.spotFarmSlayerEnabled) config.spotFarmMinibossWeaponSlot else 0),
			watchEmptySlots = false,
			weaponSlot = config.spotFarmWeaponSlot.coerceIn(1, 9) - 1,
			weaponProblem = if (required.isBlank()) null else { stack -> requiredWeaponProblem(required, stack) },
			lowHealthFraction = 0.0,
			damage = null,
			forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
			chatTriggers = listOf(BotFailsafe.ChatTrigger.inventoryFull(stops = true, message = "your inventory is full")),
		)
	}

	/** Why [stack] cannot serve as the weapon while Required Item is [required], or null; reads after "hotbar slot N". */
	private fun requiredWeaponProblem(required: String, stack: ItemStack): String? {
		if (required.isBlank()) return null
		val fits = !stack.isEmpty && SpotFarmWeapon.matches(
			required, SkyblockItemIds.of(stack), BuiltInRegistries.ITEM.getKey(stack.item).toString(), ChatFormatting.stripFormatting(stack.hoverName.string).orEmpty(),
		)
		return if (fits) null else "does not hold the required weapon '$required'"
	}

	/**
	 * Stop on Nearby Player, the bot's own guard: a real player within [PLAYER_CLOSE_RADIUS] blocks for the set time
	 * (checked every [PLAYER_CHECK_INTERVAL_TICKS]). Recorded in the failsafe's status and trace like its own guards.
	 */
	private fun playerNearbyProblem(player: LocalPlayer, level: ClientLevel, config: BridgeConfig, now: Long, tick: Long): String? {
		if (!config.spotFarmPlayerNearbyStop || tick % PLAYER_CHECK_INTERVAL_TICKS != 0L) return null
		val close = level.players().firstOrNull { it !== player && isRealPlayer(it) && !it.isSpectator && it.distanceTo(player) <= PLAYER_CLOSE_RADIUS }
		if (close == null) {
			playerCloseSinceMs = 0L
			return null
		}
		if (playerCloseSinceMs == 0L) playerCloseSinceMs = now
		val seconds = config.spotFarmPlayerNearbySeconds
		if (now - playerCloseSinceMs < seconds * 1000L) return null
		val radius = PLAYER_CLOSE_RADIUS.toInt()
		failsafe.record("player", "${close.plainTextName} stayed within $radius blocks for $seconds s", "stop")
		return "a player stayed within $radius blocks for $seconds s"
	}

	/** Ends a trip or a direct chase: keys released (the failsafe still forgives the trip's last moves, [onTick]). */
	private fun endTravel(reason: String) {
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
		// Every farm trip walks the follow profile (docs/spot-farming-one-hit.md, part A); moves toward a mob follow it.
		spotOptions = TravelTrip.Options(
			allowEther = teleports, allowAotv = teleports, manaReserve = config.spotFarmManaReserve, teleportSurchargeTicks = WEAPON_SWAP_TICKS,
			routeVariation = variation, lookSpeed = lookSpeed, blocked = blockedCells, walkProfile = WalkProfile.FOLLOW,
		)
		areaOptions = TravelTrip.Options(
			allowEther = teleports, allowAotv = teleports, manaReserve = config.spotFarmManaReserve, budgetMs = TravelTrip.SHORT_BUDGET_MS,
			heuristicWeight = AREA_HEURISTIC_WEIGHT, teleportSurchargeTicks = WEAPON_SWAP_TICKS, routeVariation = variation, lookSpeed = lookSpeed,
			blocked = blockedCells, walkProfile = WalkProfile.FOLLOW, followsMob = true,
		)
		// Patrol walks: the follow profile without teleports, braking into the point (not a mob it follows).
		patrolOptions = TravelTrip.Options(
			allowEther = false, allowAotv = false, manaReserve = config.spotFarmManaReserve, budgetMs = TravelTrip.SHORT_BUDGET_MS,
			heuristicWeight = AREA_HEURISTIC_WEIGHT, routeVariation = variation, lookSpeed = lookSpeed, blocked = blockedCells,
			walkProfile = WalkProfile.FOLLOW,
		)
		travel.options = when {
			state == State.TRAVEL_TO_SPOT -> spotOptions
			patrolling -> patrolOptions
			else -> areaOptions
		}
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

	private fun weaponFor(rule: SpotFarmMobRule?, config: BridgeConfig): SpotFarmWeapon.Choice {
		val mode = config.spotFarmAttackMode ?: SpotFarmAttackMode.LEFT_CLICK
		return if (rule != null && slayer.isSlayerRule(rule)) slayer.weapon(rule, config, mode) else SpotFarmWeapon.choice(rule, config.spotFarmWeaponSlot, mode)
	}

	private fun insideArea(player: LocalPlayer, margin: Double): Boolean = area?.contains(player.x, player.y, player.z, margin) == true

	private fun insideAreaAt(x: Double, y: Double, z: Double): Boolean = area?.contains(x, y, z, RETURN_AREA_MARGIN) == true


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
			if (isRunning) append(", runtime=").append(BotMaxRuntime.remainingText(now - runStartMs))
			if (windingDown) append(", winding down")
			if (state == State.PAUSE) append(", break ends in ").append(BotMaxRuntime.remainingText(breakEndsAtMs - now))
			if (config != null && config.spotFarmBreaksEnabled && nextBreakAtMs > now && isRunning) {
				append(", next break in ").append(BotMaxRuntime.remainingText(nextBreakAtMs - now))
			}
			append(", last stop=").append(lastStop)
		}
	}

	/**
	 * The fight for `/xclipsen dev spotfarm status`: one-hit state per rule, the look-ahead chain, the pending hits, the
	 * patrol target, the path times and the planner queue.
	 */
	fun fightStatusLine(): String {
		val now = System.currentTimeMillis()
		val config = XclipsenIrcBridgeClient.instance?.config()
		val labels = config?.spotFarmRules.orEmpty().associate { it.id to it.label }
		val paths = freshPathResult()
		return buildString {
			append("rules=").append(oneHit.statusText { labels[it] ?: it })
			append(", chain=").append(paths?.chain?.text { id -> SpotFarmScanner.find(id)?.label?.let { "$it id=$id" } ?: "id=$id" } ?: "none (straight lines)")
			append(", pending hits=").append(hits.statusText(now))
			append(", hit window=").append(hitWindowMs).append(" ms")
			append(", cleave zones=").append(cleave.size)
			append(", patrol=").append(
				when {
					patrolling -> patrolPoint?.let { "walking to ${xyz(it.x, it.y, it.z)} (${it.kind.name.lowercase(Locale.ROOT)})" } ?: "walking"
					config?.spotFarmPatrolWhenIdle == false -> "off"
					else -> "${spot?.let { patrol.points(it.id).size } ?: 0} points"
				},
			)
			append(", path times=").append(pathResults).append('/').append(pathRequests)
			pathResult?.let {
				append(String.format(Locale.ROOT, " (last %d us, %d cells%s, %d straight)", it.micros, it.expanded, if (it.truncated) " truncated" else "", it.fallbacks))
			}
			append(", planner=").append(TravelPlanner.queueCounts().text())
			append(", kills: ").append(oneHitKills).append(" one-hit, ").append(cleaveKills).append(" cleave, ")
			append(passingHits).append(" passing hits, ").append(preTurns).append(" pre-turns")
		}
	}

	/** The Revenant slayer for `/xclipsen dev spotfarm slayer status`. */
	fun slayerStatusLine(): String = slayer.statusLine(System.currentTimeMillis())

	/** The island trip for `/xclipsen dev spotfarm status`: warp or hop phase, lobbies, hops, last failure. */
	fun islandStatusLine(): String = islandTrip.statusLine()

	/** The failsafe for `/xclipsen dev spotfarm status`: the shared guards, the bot's own ones and the last trigger. */
	fun failsafeStatusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val nearby = if (config?.spotFarmPlayerNearbyStop == true) {
			"player within ${PLAYER_CLOSE_RADIUS.toInt()} blocks for ${config.spotFarmPlayerNearbySeconds} s"
		} else {
			"player nearby off"
		}
		val alarm = if (config?.spotFarmFailsafeAlertEnabled == true) "on" else "off"
		return failsafe.statusLine(
			running = isRunning,
			hopping = changingIsland(),
			botGuards = listOf("screen (server screens alert)", "death", "world change without Auto Warp", "off the spot's island", nearby, "disconnect"),
			extra = "alert=$alarm${if (alert.pending) " (pending)" else ""}",
		)
	}

	/** The HUD's current-target text: the target's label, or empty. */
	fun targetLabel(): String = target?.label.orEmpty()

	/** The current target's entity id, or -1 (for the renderer: no boxing per frame). */
	fun targetEntityId(): Int = target?.id ?: -1

	/** The spot the running bot farms, or null. */
	fun runningSpot(): SpotFarmSpot? = if (isRunning) spot else null

	private const val START_AREA_MARGIN = 1.0
	private const val RETURN_AREA_MARGIN = 1.0
	private const val TRAVEL_RETRY_MS = 15_000L
	/** Ticks a teleport costs on top of its flight: the swap away from the weapon and back. */
	private const val WEAPON_SWAP_TICKS = 5.0
	/** Moves inside the area plan with a greedier search (rough goals, short budget). */
	private const val AREA_HEURISTIC_WEIGHT = 3.0
	private const val MAX_BLOCKED_MOBS = 48
	/** Mobs this close (squared blocks) stay out of the blocked cells, so the route's start is never blocked. */
	private const val BLOCKED_SKIP_DISTANCE_SQ = 2.25
	private const val APPROACH_WAIT_MS = 6_000L
	private const val RANGE_HYSTERESIS = 0.75
	/** A walked flight from the Thermonuclear blast arrives this close to its cell. */
	private const val FLEE_ARRIVAL = 1.5
	private const val LEAVE_GRACE_MS = 3_000L
	private const val MAX_COUNTED_KILLS = 256
	private const val MAX_ACQUIRED = 64
	private const val MAX_SPAWN_SEEN = 4_096
	/** Passing hits on mobs other than the target: at most one per this many ms. */
	private const val PASSING_CLICK_MS = 150L
	/** The spacing checks a walked step this much beyond its coast. */
	private const val SPACING_STEP_MARGIN = 0.4
	/** Below this speed (blocks per tick) a settling run's coast is not checked for edges. */
	private const val SETTLE_EDGE_SPEED = 0.1
	/** The spacing and fidget steps stay within the area grown by this much. */
	private const val SPACING_AREA_MARGIN = 0.5
	/** Path-time requests while the player stands within the area grown by this much. */
	private const val PATH_AREA_MARGIN = 6.0
	/** A request without an answer for this long is given up (the planner skipped or dropped it). */
	private const val PATH_REQUEST_TIMEOUT_TICKS = 40L
	private const val MAX_PATH_MOBS = 8
	/** Walking speed floor for the path times (a slowed player still gets finite times). */
	private const val MIN_BLOCKS_PER_TICK = 0.05
	/** Patrol When Idle: the first walk after this idle time plus a spread, then pauses of [PATROL_DWELL_MS] and more. */
	private const val PATROL_START_MS = 1_500L
	private const val PATROL_START_SPREAD_MS = 1_500
	private const val PATROL_DWELL_MS = 2_000L
	private const val PATROL_DWELL_SPREAD_MS = 3_000
	private const val PATROL_RADIUS = 1.5
	/** Fidgets while standing: one every [FIDGET_MIN_MS] plus a spread, held a few ticks. */
	private const val FIDGET_MIN_MS = 3_000L
	private const val FIDGET_SPREAD_MS = 4_000
	private const val FIDGET_HOLD_MIN_MS = 150L
	private const val FIDGET_HOLD_SPREAD_MS = 250
	/** Standing: slower than this (squared blocks per tick). */
	private const val STANDING_SPEED_SQ = 0.0025
	private const val MAX_DROPPED_CLICKS = 12
	private const val AIM_HEIGHT = 0.6
	/** The run's HITS line: multi-hit fight ticks out of range, not aimed, and by what the crosshair was on. */
	private val GATE_LABELS = arrayOf("outOfRange", "notAimed", "onTarget", "missed", "block", "otherMob")
	private const val GATE_OUT_OF_RANGE = 0
	private const val GATE_NOT_AIMED = 1
	private const val GATE_ON_TARGET = 2
	private const val GATE_MISSED = 3
	private const val GATE_BLOCK = 4
	private const val GATE_OTHER_MOB = 5
	private const val GATE_COUNT = 6
	private const val AIM_TOLERANCE = 0.3
	/** The direct chase's lower ray: above a slab or carpet, below a full block's top. */
	private const val KNEE_HEIGHT = 0.6
	/** The knee ray's height while the Autostep Talisman walks up a full block: just above it. */
	private const val AUTOSTEP_KNEE_HEIGHT = 1.1
	/** Ground checks along a direct chase (one per block, the chase is at most this long). */
	private const val MAX_GROUND_SAMPLES = 6
	private const val HURT_FRESH_TICKS = 7
	private const val GLANCE_YAW_DEGREES = 45.0
	private const val GLANCE_PITCH_MIN = -5.0
	private const val GLANCE_PITCH_MAX = 25.0
	private const val GLANCE_MIN_MS = 1_800L
	private const val GLANCE_SPREAD_MS = 4_000.0
	/** How often the hotbar is searched for an AOTV (it decides whether trips may teleport). */
	private const val AOTV_CHECK_INTERVAL_TICKS = 10L
	private const val PLAYER_CHECK_INTERVAL_TICKS = 10L
	private const val PLAYER_CLOSE_RADIUS = 5.0
	/** How long the bot waits for an unknown island (loading, limbo) before it gives up; not while a warp or hop runs. */
	private const val ISLAND_WAIT_MS = 120_000L
	/** Wait on the spot's island after a warp or hop before farming (chunks and mobs load). */
	private const val ARRIVAL_SETTLE_MS = 2_000L
}
