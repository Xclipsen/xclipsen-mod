package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Autostep
import de.xclipsen.ircbridge.automation.travel.EtherwarpHops
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import de.xclipsen.ircbridge.automation.travel.HopScan
import de.xclipsen.ircbridge.automation.travel.PlayerCells
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFalls
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WalkPath
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import de.xclipsen.ircbridge.automation.travel.WarpGear
import de.xclipsen.ircbridge.hideonleaf.HideonleafWalkLook
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Walks to the next mining spot of a goal ore family (client thread): Walk to Ore of the mining modules ([MinerWalk]: the
 * Commission Macro in the Glacite Tunnels, the Auto Miner around its start) and the sim harness use it. The caller
 * [start]s it with [Settings], calls [tick] every client tick, mines once [phase] is [Phase.ARRIVED] and calls
 * [requestSpot] when nothing of the goal is left in reach; [pause] lets go while the player moves themselves or ore came
 * into reach ([resume] searches again), [retarget] takes a new goal, [stop] releases everything.
 *
 * - SEARCHING: the [OreIndex] fills around the player, then a bounded Dijkstra ([WalkSearch], in slices of
 *   [SEARCH_SLICE] nodes per tick) settles the cells within [Settings.searchCost] and [OreSpots] picks the best spot by
 *   goal rate (walk cost, not straight distance). Nothing there: once more with the wide search; then, with
 *   [Settings.farSpots], a far trip to the best listed spot of the goal ([GlaciteSpots]): an A* towards it to the edge
 *   of the loaded world, walked (and warped) leg by leg as the chunks load; else [Phase.NO_SPOT] (retried after
 *   [NO_SPOT_RETRY_TICKS]). Spots near another player and excluded spots are skipped.
 * - WALKING: [WalkFollower] steers along the smoothed path; the camera looks at a point 4 to 6 blocks ahead on it through
 *   [HumanRotation] (loose, tracked), the feet move with the nearest of the eight WASD directions from where the camera
 *   turns to ([WalkSteering]) through [WalkKeys]; sprint while the way ahead is clear, jump at steps, release in time to
 *   coast into the end. Sneak goes down while the next move would leave the ground where the path does not drop.
 * - Ice: Glacite is packed ice, and so are many tunnel floors (friction 0.98: a run glides on for blocks). The follower
 *   gets the friction under the feet (slower runs, earlier release, no sprint there), the search prices floors of ice
 *   ([SLIPPERY_FLOOR_COST]) so paths keep to stone where it is no detour, and the path check allows more drift there.
 * - WARPING: long ways are shortened by etherwarps and instant transmissions onto path cells further along, when
 *   [warpGear] offers an AOTV and the mana. While the feet run on, [HopScan] looks for the launch point ahead that brings
 *   the walk furthest; shortly before it the warp is prepared on the run ([EtherwarpStep.beginRunning]: AOTV in hand,
 *   camera on the target, sneak only right before an etherwarp's click) and clicked as soon as it hits. The feet stay on
 *   the path all the while. In flight the next hop is planned from the landing cell and the camera already turns to it
 *   ([Next]), so chained warps follow each other within ticks. Landed, the rest of the path is the way; turned down
 *   (blocks in the way, no mana, no teleport), the walk goes on and leaves that target alone for the trip; a warp that
 *   lands elsewhere along its own ray plans on from there; a foreign teleport sets [failure] (the caller stops).
 * - Trouble: no progress along the path for [STALL_TICKS] is a stall. Within [CLOSE_ENOUGH] of the end it is an arrival
 *   (the spot was chosen with a reach to spare). Otherwise the first backs off and replans, the second replans with the
 *   stalled step banned, the third excludes the spot ([EXCLUDE_TICKS]) and searches again. Leaving the path (pushed,
 *   fell, slid) replans once the feet stand on a walkable cell; a trip far over its planned time replans too. A fall
 *   deeper than any planned drop ([falls]) goes to [listener] as FALL with a full report; the caller decides whether the
 *   run goes on.
 * - Other players count only when they are in the way: a spot must see its ore past them, and a stall against one plans
 *   the way around them ([PlayerCells]; event PLAYER), straight on when there is no way around.
 *
 * Every trip and incident goes to [listener] (the sim harness measures with it). No packets of its own: vanilla moves the
 * player from the key states.
 */
internal class CommissionWalker(
	private val familyOf: (BlockState) -> String?,
	/** Whether [tick] steps [HumanRotation] itself; false when the caller (the Auto Miner) already does every tick. */
	private val stepsRotation: Boolean = true,
	private val log: (String) -> Unit = {},
) {
	enum class Phase { IDLE, SEARCHING, WALKING, BACKING_OFF, REPLANNING, WARPING, ARRIVED, NO_SPOT, PAUSED }

	class Settings(
		/** Goal ore families ([de.xclipsen.ircbridge.HypixelOres.family] names). */
		val families: Set<String>,
		/** Mining ticks per goal ore, including the turn to the next one. */
		val ticksPerOre: Double,
		val reach: Double = OreSpots.DEFAULT_REACH,
		/** Spots this close (blocks) to another player are skipped. */
		val playerRadius: Double = 8.0,
		val searchNodes: Int = 12_000,
		val searchCost: Double = 90.0,
		val wideSearchNodes: Int = 60_000,
		val wideSearchCost: Double = 400.0,
		/**
		 * Spots (standing cells, also the listed far ones) the walker may choose; null allows all. The Commission Macro
		 * keeps to the Glacite Tunnels, the Auto Miner to its area around the start.
		 */
		val spotAllowed: ((Long) -> Boolean)? = null,
		/**
		 * Ores a spot may count; null counts every goal ore in reach of it. The Commission Macro counts only the Glacite
		 * Tunnels' (ore in front of them never draws a spot to their edge).
		 */
		val oreAllowed: ((Long) -> Boolean)? = null,
		/** No spot in the loaded area: travel to the best listed Glacite Tunnels spot of the goal ([GlaciteSpots]). */
		val farSpots: Boolean = false,
	)

	/** One walk to a spot, with what happened on the way (filled while it runs). */
	class Trip(val id: Int, val startTick: Long, val from: Long, val spot: Long, val choice: OreSpots.Choice?, var path: WalkPath) {
		var endTick = -1L
		var stalls = 0
		var backOffs = 0
		var replans = 0
		var falls = 0
		var offPaths = 0
		var walked = 0.0
		var outcome = ""
		/** Etherwarps and transmissions that landed, and ones the server turned down or that failed before the click. */
		var warps = 0
		var warpFails = 0
		/** Of [warps], the instant transmissions. */
		var transmissions = 0
		/** Path blocks the landed warps saved. */
		var warpSaved = 0.0
		/** Legs of a far trip ([isFar]): each walks to the edge of the loaded world towards the listed spot. */
		var legs = 0
		/** A far trip: to a listed spot ([GlaciteSpots]) beyond the loaded area, with no ore choice of its own. */
		val isFar: Boolean get() = choice == null
		/** Planned polyline length of the first plan, and the search cost of it. */
		val plannedLength = path.length
		val plannedCost = path.cost
	}

	class Event(val kind: String, val trip: Trip?, val detail: String)

	var listener: ((Event) -> Unit)? = null

	/** Asked before each hop; null (or no answer) walks. See [WarpGear]. */
	var warpGear: (() -> WarpGear?)? = null

	/** A teleport after the walker's own warp landed somewhere else: the caller stops (a failsafe). Cleared by [start]. */
	var failure: String? = null
		private set

	/** Tick ([HotbarSwapGuard]) of the last warp click, for the caller's own-move window; -1 before. */
	val lastWarpClickTick: Long get() = step.clickTick
	private var lastWarpLandTick = Long.MIN_VALUE / 2
	/** The warp click whose teleport already came (or never will), so it explains no further one. */
	private var landedClickTick = -1L

	/**
	 * A position jump at [tick] ([HotbarSwapGuard]) is the walker's own warp: clicked and not landed yet, also when the
	 * walk gave the warp up meanwhile (a refusal line, a pause) and its teleport comes late ([lateWarp]), or landed at most
	 * [OWN_TELEPORT_GRACE_TICKS] ago. Any other jump stays the caller's failsafe's business.
	 */
	fun ownTeleport(tick: Long): Boolean =
		(phase == Phase.WARPING && step.isLanding) || tick - lastWarpLandTick <= OWN_TELEPORT_GRACE_TICKS ||
			(step.teleportsSinceClick <= 1 && lateWarp(tick, step.clickTick, landedClickTick))

	private fun warpLanded(tick: Long) {
		lastWarpLandTick = tick
		landedClickTick = step.clickTick
	}

	var phase = Phase.IDLE
		private set
	var settings: Settings? = null
		private set
	val index = OreIndex(familyOf)

	/** The last trip (running or finished), null before the first. */
	var trip: Trip? = null
		private set

	private var tick = 0L
	private var cells: WarpCells = UNKNOWN_CELLS
	private val liveCells = WarpCells { x, y, z -> cells.info(x, y, z) }
	private var wanted: Set<Int> = emptySet()

	private var search: WalkSearch? = null
	private var searchStart = 0L
	private var wide = false
	private var searchWait = 0
	private var noSpotSince = 0L
	private val excluded = Long2LongOpenHashMap()
	/** Listed spots a far trip reached, until when ([FAR_REVISIT_TICKS]): two mined-out ones never send it to and fro. */
	private val farVisited = Long2LongOpenHashMap()
	private val banned = LongOpenHashSet()

	private var follower: WalkFollower? = null
	private var replanner: WalkSearch? = null
	private var replanReason = ""
	private var replanWaitUntil = 0L

	/** The Autostep talisman through the walk's sneaks ([Autostep.Tracker]): plans keep its full-block step. */
	private val autostep = Autostep.Tracker()

	/**
	 * The player's step, jump and fall attributes the walk plans with, read every tick ([refreshPhysics]): the Autostep
	 * talisman's step height, the Gravity Talisman's gravity. A change of the moves they allow plans the way again.
	 */
	var physics: WalkPhysics = WalkPhysics.VANILLA
		private set

	/** The step height in force this tick and the sneak the server has: the follower jumps what they do not step up. */
	private var stepNow = WalkPhysics.VANILLA_STEP_HEIGHT
	private var sneakSent = false
	private var replanWaits = 0
	private var bestProgress = 0.0
	private var stallTicks = 0
	private var tripStalls = 0
	private var backOffTicks = 0
	private var lastX = Double.NaN
	private var lastZ = Double.NaN
	private var aimYaw = Float.NaN
	private var tripCount = 0
	/** A far trip's closest straight distance to its spot so far, legs in a row without getting closer, leg start. */
	private var farBest = 0.0
	private var farStuck = 0
	private var legStartTick = 0L
	/** A far trip between two legs: the spot search runs ([nextLeg]); nothing found, its next leg plans. */
	private var farLeg: Trip? = null
	private var others: List<DoubleArray> = emptyList()
	/** The cells other players' bodies cover, as walls in [cellsAroundPlayers]; taken with [others] ([lookForPlayers]). */
	private val playerCells = PlayerCells()
	private val cellsAroundPlayers = playerCells.over(liveCells)
	/** What the walk is planned on: [cellsAroundPlayers] once a player held it up, until the next spot search. */
	private var planCells: WarpCells = liveCells

	/** The keys, and sneak at an edge the path does not drop off ([edgeSneak]: held beside the warp step's own). */
	private val steering = WalkSteering()
	private val body = WalkSteering.Body()
	private val idle = WalkFollower.Steer()
	private var edgeSneak = false
	/** How deep the feet fall now; the leaving of the ground is remembered for [fallReport]. */
	val falls = WalkFalls()
	private var leftSegment = 0
	private var leftYaw = 0.0f
	private var leftAim = Float.NaN
	private var leftSpeed = 0.0

	private val step = EtherwarpStep { line -> log("WARP $line") }
	/** The warp being prepared or in flight, the search for the next one along the path, and the way after the landing. */
	private var launch: HopScan.Launch? = null
	private var scan: HopScan? = null
	private var next: Next? = null
	/** Targets turned down in this trip, and the tick the next hop search may run. */
	private val badWarpTargets = LongOpenHashSet()
	private var nextHopCheck = 0L
	private var gear: WarpGear? = null
	private var gearTick = Long.MIN_VALUE / 2
	/** Measured ticks from a warp's click to its landing (smoothed): what a warp costs. */
	private var flightTicks = ASSUMED_FLIGHT_TICKS
	private var movesChanged = false
	/** Drawn per walk: how far ahead the walk looks, and how high over the ground there. */
	private var lookAhead = WalkFollower.LOOK_AHEAD
	private var lookHeight = 0.7
	private val random = java.util.Random()
	private val point = DoubleArray(3)

	/** What comes after the warp in flight: the rest of the path from its landing cell, and the hop onto that. */
	private class Next(val rest: WalkPath, val scan: HopScan) {
		var launch: HopScan.Launch? = null
		var aim: DoubleArray? = null
	}

	// ── Control ─────────────────────────────────────────────────────────

	fun start(settings: Settings) {
		stop()
		failure = null
		this.settings = settings
		wanted = settings.families.map(index::familyId).toSet()
		excluded.clear()
		farVisited.clear()
		banned.clear()
		tripCount = 0
		autostep.reset()
		physics = WalkPhysics.VANILLA
		beginSearch("start")
	}

	fun stop() {
		halt("stopped")
		phase = Phase.IDLE
	}

	/**
	 * The player took over (their own movement keys) or the caller mines something else for now: the keys and camera are
	 * let go and the trip ends; exclusions stay. [resume] searches again from wherever the player is then.
	 */
	fun pause(reason: String) {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		halt("paused")
		phase = Phase.PAUSED
		log("PAUSED ($reason)")
	}

	fun resume() {
		if (phase == Phase.PAUSED) beginSearch("resumed")
	}

	/** A new goal (another commission's ore): searches again with [settings], keeping the exclusions. */
	fun retarget(settings: Settings) {
		if (phase == Phase.IDLE) return start(settings)
		halt("new goal")
		this.settings = settings
		wanted = settings.families.map(index::familyId).toSet()
		beginSearch("new goal ${settings.families.sorted()}")
	}

	private fun halt(outcome: String) {
		if (isTravelling || farLeg != null) {
			farLeg = null
			finishTrip(outcome)
			HumanRotation.clear()
		}
		dropHop()
		holdEdge(false)
		WalkKeys.deactivate()
		search = null
		replanner = null
		follower = null
	}

	/** The miner found nothing more of the goal in reach here: this spot is done for a while; find the next. */
	fun requestSpot() {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		trip?.spot?.let { exclude(it, DONE_SPOT_TICKS) }
		beginSearch("spot done")
	}

	val isWalking: Boolean get() = phase == Phase.WALKING || phase == Phase.BACKING_OFF || phase == Phase.REPLANNING

	/** On the way: walking or in a warp (prepared on the run, or in flight). */
	val isTravelling: Boolean get() = isWalking || phase == Phase.WARPING

	/** The AOTV stays in hand: a warp is under way, or the way is long enough for another one soon. */
	val keepsAotv: Boolean
		get() = phase == Phase.WARPING || (phase == Phase.WALKING && gear != null && tick >= nextHopCheck && remaining > KEEP_AOTV_BLOCKS)
	private var remaining = 0.0

	/** A chat or action-bar line: Hypixel's refusal of the warp ends its wait early ([EtherwarpStep.onMessage]). */
	fun onMessage(text: String) {
		if (phase == Phase.WARPING) step.onMessage(text)
	}

	/** Per rendered frame (smooth camera); without it [tick] steps the camera at tick rate. */
	fun onFrame(player: LocalPlayer) {
		if (isTravelling) HumanRotation.onFrame(player)
	}

	// ── Tick ────────────────────────────────────────────────────────────

	fun tick(client: Minecraft) {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		val player = client.player ?: return
		val level = client.level ?: return
		tick++
		cells = EtherwarpRays.levelCells(level)
		trackFall(player)
		if (refreshPhysics(player)) onMovesChanged(player)
		if (isTravelling && stepsRotation) HumanRotation.onTick(player)
		index.tick(level, Mth.floor(player.x), Mth.floor(player.y), Mth.floor(player.z), tick, if (phase == Phase.SEARCHING) SEARCH_SCAN_BUDGET else SCAN_BUDGET)
		if (!lastX.isNaN() && isTravelling && !step.isLanding) {
			val moved = sqrt((player.x - lastX) * (player.x - lastX) + (player.z - lastZ) * (player.z - lastZ))
			if (moved < TELEPORT_STEP) trip?.let { it.walked += moved }
		}
		lastX = player.x
		lastZ = player.z
		when (phase) {
			Phase.SEARCHING -> {
				coast(player)
				tickSearch(player, level)
			}
			Phase.WALKING, Phase.WARPING -> tickTravel(client, player)
			Phase.BACKING_OFF -> tickBackOff(player)
			Phase.REPLANNING -> {
				coast(player)
				tickReplan(level)
			}
			Phase.NO_SPOT -> if (tick - noSpotSince >= NO_SPOT_RETRY_TICKS) beginSearch("retry")
			else -> Unit
		}
	}

	/** A fall deeper than any planned drop goes to the listener once it landed. */
	private fun trackFall(player: LocalPlayer) {
		if (!isTravelling && phase != Phase.SEARCHING) return falls.reset()
		if (player.onGround()) {
			leftSegment = follower?.segment ?: 0
			leftYaw = player.yRot
			leftAim = aimYaw
			leftSpeed = player.deltaMovement.horizontalDistance()
		}
		if (!falls.update(player.x, player.y, player.z, player.onGround(), physics.maxFall)) return
		val report = fallReport(player)
		log("FALL $report")
		listener?.invoke(Event("FALL", trip, report))
	}

	/** The feet landed in, or are falling into, something harmful. */
	fun inHarm(player: LocalPlayer): Boolean {
		if (player.isInLava || player.isOnFire) return true
		val feet = TravelRays.feetCell(liveCells, player.x, player.y, player.z)
		return (liveCells.flags(BlockPos.getX(feet), BlockPos.getY(feet), BlockPos.getZ(feet)) or
			liveCells.flags(BlockPos.getX(feet), BlockPos.getY(feet) - 1, BlockPos.getZ(feet))) and WarpBlocks.HARMFUL != 0
	}

	/** Where a fall began, on which part of which path, and where it ended: one log line explains it without a trace. */
	fun fallReport(player: LocalPlayer): String {
		val path = follower?.path ?: trip?.path
		val segment = path?.takeIf { leftSegment in 1 until it.waypoints.size }?.let {
			val kind = when (it.segmentKind(leftSegment)) {
				WalkCells.JUMP -> "jump"
				WalkCells.DROP -> "drop"
				else -> "walk"
			}
			"$kind segment $leftSegment/${it.waypoints.size - 1} ${short(it.cells[it.waypoints[leftSegment - 1]])}->${short(it.cells[it.waypoints[leftSegment]])}"
		} ?: "no segment"
		val landing = if (player.onGround()) standingCell(player)?.let { "landed on ${short(it)}" } ?: "landed beside any cell" else "still falling"
		return "${fmt(falls.depth)} blocks from ${fmt(falls.fromX)},${fmt(falls.fromY)},${fmt(falls.fromZ)} to ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}, " +
			"$landing; path start ${path?.let { short(it.cells[0]) } ?: "none"}, $segment, left the ground at speed ${fmt(leftSpeed)}, " +
			"yaw ${leftYaw.toInt()} turning to ${if (leftAim.isNaN()) "nothing" else leftAim.toInt().toString()}, phase $phase"
	}

	/** Reads the attributes into [physics]; true when the moves they allow changed ([WalkPhysics.movesDiffer]). */
	private fun refreshPhysics(player: LocalPlayer): Boolean {
		stepNow = player.maxUpStep().toDouble()
		sneakSent = player.lastSentInput.shift()
		autostep.sample(stepNow, sneakSent)
		val step = if (autostep.available) max(stepNow, Autostep.AUTOSTEP_HEIGHT) else stepNow
		val gravity = player.getAttributeValue(Attributes.GRAVITY)
		val jump = player.getAttributeValue(Attributes.JUMP_STRENGTH)
		val safeFall = player.getAttributeValue(Attributes.SAFE_FALL_DISTANCE)
		val fallDamage = player.getAttributeValue(Attributes.FALL_DAMAGE_MULTIPLIER)
		val old = physics
		if (step == old.stepHeight && gravity == old.gravity && jump == old.jumpStrength &&
			safeFall == old.safeFallDistance && fallDamage == old.fallDamageMultiplier
		) {
			return false
		}
		physics = WalkPhysics(step, gravity, jump, safeFall, fallDamage)
		log("ATTRIBUTES ${physics.statusText()} autostep=${autostep.available}")
		return physics.movesDiffer(old)
	}

	/** The attributes allow other moves than the way was planned with: search or plan it again with them. */
	private fun onMovesChanged(player: LocalPlayer) {
		when (phase) {
			Phase.SEARCHING -> if (search != null) beginSearch("attributes changed")
			Phase.WALKING -> replan(player, "attributes changed", banEdge = false)
			Phase.REPLANNING -> replan(player, "attributes changed", banEdge = false)
			Phase.WARPING -> movesChanged = true
			else -> Unit
		}
	}

	// ── Search ──────────────────────────────────────────────────────────

	private fun beginSearch(reason: String) {
		holdEdge(false)
		WalkKeys.deactivate()
		if (isTravelling) HumanRotation.clear()
		dropHop()
		phase = Phase.SEARCHING
		planCells = liveCells
		search = null
		replanner = null
		wide = false
		searchWait = 0
		log("SEARCH ($reason)")
	}

	private fun tickSearch(player: LocalPlayer, level: ClientLevel) {
		val settings = settings ?: return
		val x = Mth.floor(player.x)
		val y = Mth.floor(player.y)
		val z = Mth.floor(player.z)
		// The index fills first (about a second); never wait longer than that.
		if (search == null && !index.covered(level, x, y, z) && searchWait++ < INDEX_WAIT_TICKS) return
		var current = search
		if (current == null) {
			val start = standingCell(player) ?: run {
				if (searchWait++ > INDEX_WAIT_TICKS + 40) noSpot("not standing on a walkable cell")
				return
			}
			lookForPlayers(player, level)
			current = WalkSearch(
				liveCells, start,
				maxNodes = if (wide) settings.wideSearchNodes else settings.searchNodes,
				maxCost = if (wide) settings.wideSearchCost else settings.searchCost,
				bannedEdges = banned,
				floorCost = floorCost(level),
				physics = physics,
			)
			search = current
			searchStart = tick
		}
		if (current.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return
		val choice = choose(level, current, settings)
		val far = farLeg
		farLeg = null
		if (choice == null && far != null && far === trip) {
			search = null
			replan(player, "next leg", banEdge = false, leg = true)
			return
		}
		if (choice == null) {
			if (!wide) {
				wide = true
				search = null
				log("SEARCH nothing within ${settings.searchCost} blocks (${current.settled} cells), widening")
				return
			}
			if (settings.farSpots && startFarTrip(player, current.start, settings)) return
			noSpot("no ${settings.families.joinToString("/")} in reach of ${current.settled} cells")
			return
		}
		log(
			"SPOT ${short(choice.cell)} ores=${choice.ores} walk=${fmt(choice.walkTicks)}t rate=${fmt(choice.rate * 1200)}/min " +
				"evaluated=${choice.evaluated}/${choice.ranked} cells=${current.settled} ticks=${tick - searchStart}${if (wide) " wide" else ""}",
		)
		if (far != null) {
			log("FAR TRIP ends: ore on the way")
			finishTrip("ore on the way")
		}
		val raw = current.pathTo(choice.cell) ?: return noSpot("no path to the chosen spot")
		val path = WalkPath.smooth(liveCells, raw)
		val trip = Trip(++tripCount, tick, current.start, choice.cell, choice, path)
		this.trip = trip
		badWarpTargets.clear()
		replanWaits = 0
		replanWaitUntil = 0L
		search = null
		if (path.cells.size == 1) {
			trip.endTick = tick
			trip.outcome = "here"
			arrive("already there")
			listener?.invoke(Event("TRIP", trip, "here"))
			return
		}
		listener?.invoke(Event("TRIP", trip, "start"))
		beginWalk(path)
	}

	/**
	 * Nothing of the goal in the loaded area: a trip to the best listed spot of it ([GlaciteSpots.best], further than the
	 * ore index reaches, not excluded, not by another player). It plans as a replan towards the spot; true when it began.
	 */
	private fun startFarTrip(player: LocalPlayer, start: Long, settings: Settings): Boolean {
		val spot = GlaciteSpots.best(
			settings.families, player.x, player.y, player.z, ticksPerBlock(), settings.ticksPerOre, FAR_MIN_DISTANCE,
		) { cell ->
			farVisited.get(cell) > tick || isExcluded(cell) || nearOther(cell, settings.playerRadius) || settings.spotAllowed?.invoke(cell) == false
		} ?: return false
		beginFarTrip(player, start, spot.cell, "ores=${spot.ores}")
		return true
	}

	/** Travels to the feet cell [spot] like a far trip, without an ore choice (the sim's travel measurements). */
	fun walkTo(client: Minecraft, spot: Long): Boolean {
		val player = client.player ?: return false
		if (phase == Phase.IDLE) return false
		halt("new goal")
		cells = EtherwarpRays.levelCells(client.level ?: return false)
		beginFarTrip(player, standingCell(player) ?: return false, spot, "given")
		return true
	}

	private fun beginFarTrip(player: LocalPlayer, start: Long, spot: Long, note: String) {
		val path = WalkPath.smooth(liveCells, WalkPath.Raw(longArrayOf(start), byteArrayOf(WalkCells.WALK.toByte()), 0.0))
		val trip = Trip(++tripCount, tick, start, spot, null, path)
		this.trip = trip
		badWarpTargets.clear()
		replanWaits = 0
		replanWaitUntil = 0L
		search = null
		farBest = farDistance(player, spot)
		farStuck = 0
		log("FAR SPOT ${short(spot)} $note ${fmt(farBest)} blocks away: on the way in legs")
		listener?.invoke(Event("TRIP", trip, "start"))
		listener?.invoke(Event("FAR", trip, "${short(spot)} $note ${fmt(farBest)} blocks"))
		replan(player, "far spot", banEdge = false, leg = true)
	}

	/** Straight distance from the feet to [cell]'s middle. */
	private fun farDistance(player: LocalPlayer, cell: Long): Double {
		val dx = BlockPos.getX(cell) + 0.5 - player.x
		val dy = BlockPos.getY(cell) - player.y
		val dz = BlockPos.getZ(cell) + 0.5 - player.z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	/**
	 * A far trip's leg ended: at the spot it arrives; else a spot search runs here first (ore of the goal may have come
	 * into the loaded area on the way: then that trip replaces the far one) and the next leg plans from here when it finds
	 * nothing ([farLeg]). A leg that brought the feet less than [FAR_LEG_PROGRESS] closer twice, or more than
	 * [MAX_FAR_LEGS] legs, give the spot up.
	 */
	private fun nextLeg(player: LocalPlayer, trip: Trip) {
		val distance = farDistance(player, trip.spot)
		if (distance <= FAR_ARRIVED) {
			farVisited.put(trip.spot, tick + FAR_REVISIT_TICKS)
			finishTrip("arrived")
			arrive("at the listed spot")
			return
		}
		if (distance > farBest - FAR_LEG_PROGRESS) farStuck++ else farStuck = 0
		farBest = minOf(farBest, distance)
		if (farStuck >= FAR_MAX_STUCK || trip.legs >= MAX_FAR_LEGS) return giveUp(trip, "the listed spot ${short(trip.spot)} stays ${fmt(distance)} blocks away")
		beginSearch("far leg ${trip.legs} done, ${fmt(distance)} blocks to go")
		farLeg = trip
	}

	private fun choose(level: ClientLevel, search: WalkSearch, settings: Settings): OreSpots.Choice? {
		var minX = Int.MAX_VALUE
		var minY = Int.MAX_VALUE
		var minZ = Int.MAX_VALUE
		var maxX = Int.MIN_VALUE
		var maxY = Int.MIN_VALUE
		var maxZ = Int.MIN_VALUE
		search.forEachSettled { cell, _ ->
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			if (x < minX) minX = x
			if (y < minY) minY = y
			if (z < minZ) minZ = z
			if (x > maxX) maxX = x
			if (y > maxY) maxY = y
			if (z > maxZ) maxZ = z
		}
		if (minX > maxX) return null
		val ores = index.ores(
			level, wanted,
			minX - OreSpots.HORIZONTAL_BOX, minY - OreSpots.BELOW_BOX, minZ - OreSpots.HORIZONTAL_BOX,
			maxX + OreSpots.HORIZONTAL_BOX, maxY + OreSpots.ABOVE_BOX, maxZ + OreSpots.HORIZONTAL_BOX,
		) { pos -> exposed(pos) && settings.oreAllowed?.invoke(pos) != false }
		return OreSpots.choose(
			OreSpots.Request(
				cellsAroundPlayers, search, ores, settings.ticksPerOre, ticksPerBlock(), TRIP_OVERHEAD_TICKS, settings.reach,
				excluded = { cell -> isExcluded(cell) || nearOther(cell, settings.playerRadius) || settings.spotAllowed?.invoke(cell) == false },
			),
		)
	}

	private fun exposed(pos: Long): Boolean {
		val x = BlockPos.getX(pos)
		val y = BlockPos.getY(pos)
		val z = BlockPos.getZ(pos)
		return WalkCells.passable(liveCells.flags(x + 1, y, z)) || WalkCells.passable(liveCells.flags(x - 1, y, z)) ||
			WalkCells.passable(liveCells.flags(x, y + 1, z)) || WalkCells.passable(liveCells.flags(x, y - 1, z)) ||
			WalkCells.passable(liveCells.flags(x, y, z + 1)) || WalkCells.passable(liveCells.flags(x, y, z - 1))
	}

	private fun lookForPlayers(player: LocalPlayer, level: ClientLevel) {
		val found = level.players().filter { it !== player && !it.isSpectator }
		others = found.map { doubleArrayOf(it.x, it.y, it.z) }
		playerCells.set(found.map { it.boundingBox }, player.boundingBox)
	}

	/** Another player stands right in front of the feet on the way to the steering point. */
	private fun playerAhead(player: LocalPlayer, level: ClientLevel, steer: WalkFollower.Steer): Boolean {
		val dx = steer.targetX - player.x
		val dz = steer.targetZ - player.z
		val share = PLAYER_AHEAD / sqrt(dx * dx + dz * dz).coerceAtLeast(PLAYER_AHEAD)
		val way = player.boundingBox.expandTowards(dx * share, 0.0, dz * share)
		return level.players().any { it !== player && !it.isSpectator && it.boundingBox.intersects(way) }
	}

	private fun nearOther(cell: Long, radius: Double): Boolean {
		val x = BlockPos.getX(cell) + 0.5
		val y = BlockPos.getY(cell).toDouble()
		val z = BlockPos.getZ(cell) + 0.5
		return others.any { (it[0] - x) * (it[0] - x) + (it[1] - y) * (it[1] - y) + (it[2] - z) * (it[2] - z) < radius * radius }
	}

	private fun noSpot(reason: String) {
		farLeg = null
		phase = Phase.NO_SPOT
		noSpotSince = tick
		search = null
		log("NO SPOT: $reason")
		listener?.invoke(Event("NO_SPOT", trip, reason))
	}

	// ── Walk ────────────────────────────────────────────────────────────

	private fun beginWalk(path: WalkPath) {
		lookAhead = WalkFollower.MIN_AHEAD + random.nextDouble() * (WalkFollower.MAX_AHEAD - WalkFollower.MIN_AHEAD)
		lookHeight = LOOK_POINT_MIN_HEIGHT + random.nextDouble() * LOOK_POINT_HEIGHTS
		follower = WalkFollower(planCells, path, lookAhead, ::slipperyFloor, physics)
		remaining = path.length
		bestProgress = 0.0
		stallTicks = 0
		tripStalls = 0
		aimYaw = Float.NaN
		WalkKeys.activate()
		phase = Phase.WALKING
		// A new path: look for a hop right away.
		nextHopCheck = minOf(nextHopCheck, tick + HOP_REFUSED_PAUSE_TICKS)
		scan = null
		log("WALK ${path.cells.size} cells, ${path.waypoints.size - 1} segments, ${fmt(path.length)} blocks (grid ${fmt(path.gridLength)}), jumps=${path.jumps} drops=${path.drops}")
	}

	/** One tick along the path, on foot and through a warp's preparation and flight. */
	private fun tickTravel(client: Minecraft, player: LocalPlayer) {
		val trip = trip ?: return
		val follower = follower ?: return
		val motion = player.deltaMovement
		val friction = frictionUnder(player)
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction, stepNow, sneakSent)
		remaining = steer.remaining
		if (step.isLanding) return tickFlight(client, player, trip, steer, friction)
		if (movesChanged) {
			movesChanged = false
			return replan(player, "attributes changed", banEdge = false)
		}
		if (!onTheWay(player, trip, follower, steer, friction)) return
		if (falls.depth > physics.maxDrop) {
			// Falling where the path does not: keys up until the feet land (then [onTheWay] plans again).
			cancelHop("falling")
			WalkKeys.release()
			return steerCamera(player, steer)
		}
		if (launch == null) planHop(player, steer)
		if (launch != null) prepareHop(client, player, trip, steer) else steerCamera(player, steer)
		if (phase == Phase.WALKING || phase == Phase.WARPING) steerKeys(player, steer, friction)
	}

	/** Arrival, falls, leaving the path, stalls and overtime; false when the walk ended or plans again (a prepared warp is dropped). */
	private fun onTheWay(player: LocalPlayer, trip: Trip, follower: WalkFollower, steer: WalkFollower.Steer, friction: Double): Boolean {
		if (steer.arrived) {
			cancelHop("arrived")
			if (trip.isFar) {
				nextLeg(player, trip)
			} else {
				finishTrip("arrived")
				arrive("arrived")
			}
			return false
		}
		val expectedFeet = follower.path.pointFeet(follower.segment - 1).coerceAtMost(follower.path.pointFeet(follower.segment))
		if (tick >= replanWaitUntil) {
			if (player.onGround() && player.y < expectedFeet - FALL_DEPTH) {
				trip.falls++
				replan(player, "fell to ${fmt(player.y)} (path ${fmt(expectedFeet)})", banEdge = false)
				return false
			}
			val offLimit = when {
				steer.clear -> OFF_PATH_CLEAR
				friction > WalkFollower.NORMAL_FRICTION + 0.01 -> OFF_PATH_SLIPPERY
				else -> OFF_PATH
			}
			if (steer.offPath > offLimit && player.onGround()) {
				trip.offPaths++
				replan(player, "off the path by ${fmt(steer.offPath)}", banEdge = false)
				return false
			}
		}
		if (steer.progress > bestProgress + PROGRESS_STEP || step.wantsStand || falls.depth > physics.maxDrop) {
			bestProgress = maxOf(bestProgress, steer.progress)
			stallTicks = 0
		} else if (++stallTicks > STALL_TICKS) {
			cancelHop("stalled")
			stalled(player, steer)
			return false
		}
		val planned = trip.path.length * ticksPerBlock() * 2.5 + TRIP_SLACK_TICKS
		val since = if (trip.isFar) tick - legStartTick else tick - trip.startTick
		if (since > planned + (trip.replans + trip.warps + trip.warpFails) * TRIP_SLACK_TICKS) {
			replan(player, "trip over its time (${tick - trip.startTick}t)", banEdge = false)
			return false
		}
		return true
	}

	// ── Warp ────────────────────────────────────────────────────────────

	/** [warpGear], asked every [GEAR_TICKS] at most (it reads the hotbar's items). */
	private fun currentGear(): WarpGear? {
		if (tick - gearTick >= GEAR_TICKS || tick < gearTick) {
			gearTick = tick
			gear = warpGear?.invoke()
		}
		return gear
	}

	private fun pace(): HopScan.Pace = HopScan.Pace(ticksPerBlock(), flightTicks + ETHERWARP_OVERHEAD_TICKS, flightTicks + TRANSMISSION_OVERHEAD_TICKS)

	/** On the run: one more look ahead for a warp, and its preparation once the feet are close enough to its launch point. */
	private fun planHop(player: LocalPlayer, steer: WalkFollower.Steer) {
		if (tick < nextHopCheck || !player.onGround()) return
		val gear = currentGear() ?: return
		val path = follower?.path ?: return
		if (path.waypoints.size < 2) return
		val pace = pace()
		val scan = scan ?: HopScan(liveCells, path).also { scan = it }
		val speed = player.deltaMovement.horizontalDistance()
		scan.step(steer.progress, 1.0 + speed * SCAN_LEAD_TICKS, gear, pace, badWarpTargets::contains)
		if (!scan.isReady) return
		val best = scan.best(steer.progress, pace) { inTime(it, path, player, gear, steer.progress, speed) } ?: return
		path.pointAt(best.arc, point)
		val aim = aimPoint(best.hop, path, best.arc) ?: run {
			badWarpTargets.add(best.hop.target)
			return
		}
		val rotation = EtherwarpRays.rotationTo(point[0], point[1] + EtherwarpRays.STAND_EYE_HEIGHT, point[2], aim[0], aim[1], aim[2])
		val held = player.inventory.selectedSlot == (if (best.hop.isTransmission) gear.transmissionSlot else gear.slot)
		val prepare = HopScan.prepareTicks(held, HopScan.turn(player.yRot, player.xRot, rotation[0], rotation[1]), !best.hop.isTransmission)
		if (best.arc - steer.progress > prepare * maxOf(speed, MIN_PREPARE_SPEED)) return
		startHop(best, aim, gear, "speed ${fmt(speed)}")
	}

	/**
	 * The camera gets onto the target of [launch] about when the feet pass its launch point: a transmission goes a fixed
	 * way, so clicked much later it flies past its cell. An etherwarp's target stays; the feet creep towards it.
	 */
	private fun inTime(launch: HopScan.Launch, path: WalkPath, player: LocalPlayer, gear: WarpGear, progress: Double, speed: Double): Boolean {
		val aim = launch.hop.aimPoint ?: return true
		path.pointAt(launch.arc, point)
		val rotation = EtherwarpRays.rotationTo(point[0], point[1] + EtherwarpRays.STAND_EYE_HEIGHT, point[2], aim[0], aim[1], aim[2])
		val held = player.inventory.selectedSlot == gear.transmissionSlot
		val ticks = HopScan.prepareTicks(held, HopScan.turn(player.yRot, player.xRot, rotation[0], rotation[1]), etherwarp = false)
		return launch.arc - progress >= ticks * speed - LATE_BLOCKS
	}

	/** The point a hop from arc length [arc] of [path] aims at: a transmission's own, a random robust one of an etherwarp's target. */
	private fun aimPoint(hop: EtherwarpHops.Hop, path: WalkPath, arc: Double): DoubleArray? = hop.aimPoint ?: run {
		path.pointAt(arc, point)
		EtherwarpRays.bestAimPoint(
			liveCells, point[0], point[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, point[2], hop.target, gear?.range ?: 0.0, random.nextLong() or 1L,
		)
	}

	private fun startHop(found: HopScan.Launch, aim: DoubleArray, gear: WarpGear, note: String) {
		val hop = found.hop
		val path = follower?.path ?: return
		launch = found
		val slot = if (hop.isTransmission) gear.transmissionSlot else gear.slot
		val range = if (hop.isTransmission) gear.transmissionRange else gear.range
		step.beginRunning(slot, hop.target, hop.landing, range, aim, hop.isTransmission, TURN_PACE_MIN + random.nextFloat() * TURN_PACE_SPREAD) { cell ->
			landingIndex(path, cell)?.let { path.cellArc(it) - bestProgress >= MIN_LANDING_GAIN } == true
		}
		phase = Phase.WARPING
		val kind = if (hop.isTransmission) "TRANSMISSION" else "HOP"
		log(
			"$kind onto ${short(hop.target)} landing ${short(hop.landing)} (path cell ${hop.pathIndex}/${path.cells.size - 1}) saves ${fmt(hop.saved)} blocks, " +
				"${fmt(hop.distance)} away, from ${fmt(found.arc)} at ${fmt(bestProgress)}, $note",
		)
		listener?.invoke(Event(warpEvent(hop), trip, "start ${short(hop.landing)} saves ${fmt(hop.saved)}"))
	}

	/**
	 * The path cell a landing on [cell] goes on from: the cell itself, or the furthest one next to it at its height that a
	 * straight step reaches (a transmission often lands a block beside the path).
	 */
	private fun landingIndex(path: WalkPath, cell: Long): Int? {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		var beside: Int? = null
		// A ray that ends a little over the floor drops the feet onto it.
		if (!WalkCells.standable(liveCells, cell)) {
			val below = (1..MAX_LANDING_DROP).firstOrNull { WalkCells.standable(liveCells, x, y - it, z) } ?: return null
			return landingIndex(path, BlockPos.asLong(x, y - below, z))
		}
		for (index in path.cells.size - 1 downTo 0) {
			val other = path.cells[index]
			if (other == cell) return index
			if (beside != null || BlockPos.getY(other) != y || abs(BlockPos.getX(other) - x) > 1 || abs(BlockPos.getZ(other) - z) > 1) continue
			if (WalkCells.lineWalkable(liveCells, x + 0.5, z + 0.5, BlockPos.getX(other) + 0.5, BlockPos.getZ(other) + 0.5, y, WalkCells.feetY(liveCells, cell), y)) beside = index
		}
		return beside
	}

	/** Walker event kind of a hop: WARP for an etherwarp, AOTV for a transmission. */
	private fun warpEvent(hop: EtherwarpHops.Hop): String = if (hop.isTransmission) "AOTV" else "WARP"

	/** The warp before its click ([EtherwarpStep] turns and clicks); passed its launch point without one, it is dropped. */
	private fun prepareHop(client: Minecraft, player: LocalPlayer, trip: Trip, steer: WalkFollower.Steer) {
		val current = launch ?: return
		if (steer.progress > current.arc + if (current.hop.isTransmission) TRANSMISSION_MISSED_BLOCKS else MISSED_BLOCKS) {
			// Never in sight on the way: another target next time. A transmission only came too late for this one.
			if (!current.hop.isTransmission) badWarpTargets.add(current.hop.target)
			return cancelHop("missed ${fmt(steer.progress - current.arc)} blocks past its launch point (${step.statusLine()})")
		}
		step.atLaunch = steer.progress > current.arc - LAUNCH_SLOWDOWN
		when (val result = step.tick(client)) {
			is EtherwarpStep.Result.Failed -> failed(player, trip, current, result)
			else -> Unit
		}
	}

	/** Click sent or on its way: the feet run on along the old path, the camera goes to what comes after the landing. */
	private fun tickFlight(client: Minecraft, player: LocalPlayer, trip: Trip, steer: WalkFollower.Steer, friction: Double) {
		val current = launch ?: return
		val flight = step.flightTicks + 1
		when (val result = step.tick(client)) {
			EtherwarpStep.Result.Running -> {
				if (step.isLanding && step.isClickSent) planNext(player, trip)
				if (steer.arrived) coast(player) else steerKeys(player, steer, friction)
			}
			is EtherwarpStep.Result.Landed -> {
				flightTicks += (flight - flightTicks) * FLIGHT_SMOOTHING
				landed(player, trip, current, result.ticks)
			}
			is EtherwarpStep.Result.Failed -> failed(player, trip, current, result)
		}
	}

	/**
	 * In flight: the rest of the path from the landing cell, the hop from there, and the camera on its way to that hop's
	 * target or along the rest of the way.
	 */
	private fun planNext(player: LocalPlayer, trip: Trip) {
		val next = next ?: run {
			val index = landingIndex(trip.path, step.landingCell) ?: launch?.hop?.pathIndex ?: return
			val rest = trip.path.tail(liveCells, index)
			Next(rest, HopScan(liveCells, rest)).also { next = it }
		}
		val rest = next.rest
		if (rest.cells.size < 2) return
		val gear = currentGear()
		if (next.launch == null && gear != null && tick >= nextHopCheck) {
			val pace = pace()
			// Two looks per tick: the camera is to turn on well before the landing.
			repeat(2) { next.scan.step(0.0, 0.0, gear, pace, badWarpTargets::contains) }
			val best = if (next.scan.isReady) next.scan.best(0.0, pace) else null
			if (best != null && best.arc <= CHAIN_ARC) {
				next.aim = aimPoint(best.hop, rest, best.arc)
				if (next.aim != null) next.launch = best else badWarpTargets.add(best.hop.target)
			}
		}
		step.staySneaking = next.launch?.let { !it.hop.isTransmission } ?: !next.scan.isReady
		val aim = next.aim
		rest.pointAt(next.launch?.arc ?: 0.0, point)
		val eyeY = point[1] + if (next.launch?.hop?.isTransmission == false) EtherwarpRays.SNEAK_EYE_HEIGHT else EtherwarpRays.STAND_EYE_HEIGHT
		val eyeX = point[0]
		val eyeZ = point[2]
		if (aim != null) {
			val rotation = EtherwarpRays.rotationTo(eyeX, eyeY, eyeZ, aim[0], aim[1], aim[2])
			HumanRotation.setTarget(player, rotation[0], rotation[1], pace = TURN_PACE_MIN)
		} else {
			rest.pointAt(lookAhead, point)
			val rotation = EtherwarpRays.rotationTo(eyeX, eyeY, eyeZ, point[0], point[1] + lookHeight, point[2])
			aimCamera(player, rotation[0], rotation[1])
		}
	}

	private fun landed(player: LocalPlayer, trip: Trip, current: HopScan.Launch, ticks: Int) {
		warpLanded(HotbarSwapGuard.currentTick())
		falls.reset()
		trip.warps++
		if (current.hop.isTransmission) trip.transmissions++
		trip.warpSaved += current.hop.saved
		log("HOP landed after ${ticks}t at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}")
		listener?.invoke(Event(warpEvent(current.hop), trip, "landed ${ticks}t saved ${fmt(current.hop.saved)}"))
		// The rest of the path from the landing cell on is still the way (part of the planned one).
		val after = next
		val rest = after?.rest ?: trip.path.tail(liveCells, landingIndex(trip.path, step.landingCell) ?: current.hop.pathIndex)
		trip.path = rest
		val follow = after?.launch
		val aim = after?.aim
		launch = null
		next = null
		// The mana or the item may be gone since the next warp was planned: then it is on foot, without its sneak.
		val gear = gear?.takeIf { follow != null && (if (follow.hop.isTransmission) it.transmissionSlot else it.slot) >= 0 }
		val chained = follow != null && aim != null && gear != null && rest.cells.size > 1
		step.finish(keepCamera = true, keepSneak = chained && !follow.hop.isTransmission)
		if (rest.cells.size == 1) {
			if (trip.isFar) return nextLeg(player, trip)
			finishTrip("arrived")
			arrive("warped onto the spot")
			return
		}
		beginWalkKeepingTrip(rest)
		scan = after?.scan
		if (chained) startHop(follow, aim, gear, "chained")
	}

	private fun failed(player: LocalPlayer, trip: Trip, current: HopScan.Launch, result: EtherwarpStep.Result.Failed) {
		dropHop(keepCamera = true)
		phase = Phase.WALKING
		// Without the mana for it no teleport follows.
		if (result.noMana) landedClickTick = step.clickTick
		trip.warpFails++
		badWarpTargets.add(current.hop.target)
		val outcome = when {
			result.refused -> "refused"
			result.elsewhere -> "elsewhere"
			else -> "failed"
		}
		listener?.invoke(Event(warpEvent(current.hop), trip, "$outcome ${result.reason}"))
		if (result.surprise) {
			failure = result.reason
			halt("teleported")
			phase = Phase.PAUSED
			return
		}
		if (result.elsewhere) {
			// The warp went a little off its cell: the walk plans on from where it landed.
			warpLanded(HotbarSwapGuard.currentTick())
			falls.reset()
			replan(player, "the warp landed off its cell", banEdge = false)
			return
		}
		// On foot along the same path (leaving it replans as usual).
		stallTicks = 0
		nextHopCheck = tick + if (result.refused) HOP_REFUSED_PAUSE_TICKS else HOP_FAILED_PAUSE_TICKS
	}

	/** Gives a warp up before its click (another plan, an arrival, never in sight); one in flight stays. */
	private fun cancelHop(reason: String) {
		val current = launch ?: return
		if (step.isLanding) return
		dropHop(keepCamera = true)
		phase = Phase.WALKING
		log("HOP cancelled: $reason")
		listener?.invoke(Event(warpEvent(current.hop), trip, "cancelled $reason"))
	}

	private fun dropHop(keepCamera: Boolean = false) {
		step.finish(keepCamera)
		// The step lets go of its own sneak; one that holds the feet at an edge stays.
		if (edgeSneak) AutomationInput.sneak = true
		launch = null
		next = null
	}

	/** The camera at the point ahead on the path the feet head for, looking slightly down at the ground beyond it. */
	private fun steerCamera(player: LocalPlayer, steer: WalkFollower.Steer) {
		val dx = steer.lookX - player.x
		val dz = steer.lookZ - player.z
		// Close to the end the direction to it means nothing any more: the camera keeps the last one.
		val yaw = if (sqrt(dx * dx + dz * dz) > MIN_LOOK_DISTANCE || aimYaw.isNaN()) EtherwarpRays.yawOf(dx, dz) else aimYaw
		val down = player.y + WalkCells.EYE_HEIGHT - (steer.lookY + lookHeight)
		aimCamera(player, yaw, Math.toDegrees(atan2(down, steer.lookDistance)).toFloat())
	}

	private fun aimCamera(player: LocalPlayer, yaw: Float, pitch: Float) {
		aimYaw = yaw
		HumanRotation.setTarget(
			player, yaw, pitch.coerceIn(MIN_WALK_PITCH, HideonleafWalkLook.MAX_PITCH), track = true, slack = HumanRotation.WALK_SLACK, pace = WALK_PACE,
		)
	}

	private fun steerKeys(player: LocalPlayer, steer: WalkFollower.Steer, friction: Double = frictionUnder(player), release: Boolean = step.wantsStand) {
		val motion = player.deltaMovement
		body.x = player.x
		body.y = player.y
		body.z = player.z
		body.vx = motion.x
		body.vz = motion.z
		body.onGround = player.onGround()
		body.friction = friction
		body.speed = player.getAttributeValue(Attributes.MOVEMENT_SPEED) / (if (player.isSprinting) WalkSteering.SPRINT_FACTOR else 1.0)
		body.gravity = physics.gravity
		body.maxFall = physics.maxDrop.toDouble()
		body.yaw = player.yRot
		body.yawSpeed = HumanRotation.yawSpeed
		body.targetYaw = if (HumanRotation.isActive) HumanRotation.targetYaw else Float.NaN
		steering.update(liveCells, steer, body, release)
		WalkKeys.forward = steering.forward > 0
		WalkKeys.back = steering.forward < 0
		WalkKeys.left = steering.left > 0
		WalkKeys.right = steering.left < 0
		WalkKeys.sprint = steering.sprint
		// Jump at a planned step, or when the feet push against something for a few ticks (an unplanned lip).
		WalkKeys.jump = steering.jump || (!release && !steering.sneak && player.horizontalCollision && player.onGround() && stallTicks > BUMP_JUMP_TICKS)
		holdEdge(steering.sneak)
	}

	/** Keys up while the way is planned: the run slides on, held at an edge as on the walk. */
	private fun coast(player: LocalPlayer) {
		WalkKeys.release()
		if (player.deltaMovement.horizontalDistance() < STILL_SPEED) return holdEdge(false)
		steerKeys(player, idle, release = true)
	}

	/** Sneak at an edge, beside the warp step's own ([EtherwarpStep.holdsSneak]). */
	private fun holdEdge(hold: Boolean) {
		if (!hold && !edgeSneak) return
		edgeSneak = hold
		AutomationInput.sneak = hold || step.holdsSneak
	}

	private fun stalled(player: LocalPlayer, steer: WalkFollower.Steer) {
		val trip = trip ?: return
		val path = follower?.path
		if (path != null && steer.segment == path.waypoints.size - 1 && path.segmentKind(steer.segment) == WalkCells.WALK) {
			val dx = path.pointX(steer.segment) - player.x
			val dz = path.pointZ(steer.segment) - player.z
			if (sqrt(dx * dx + dz * dz) < CLOSE_ENOUGH && abs(player.y - path.pointFeet(steer.segment)) < 0.6 && player.onGround()) {
				if (trip.isFar) return nextLeg(player, trip)
				finishTrip("arrived")
				arrive("close enough, ${fmt(sqrt(dx * dx + dz * dz))} from the spot")
				return
			}
		}
		trip.stalls++
		val at = "at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)} towards segment ${steer.segment}"
		val level = Minecraft.getInstance().level
		if (level != null && playerAhead(player, level, steer)) {
			listener?.invoke(Event("PLAYER", trip, at))
			lookForPlayers(player, level)
			planCells = cellsAroundPlayers
			replan(player, "a player in the way $at", banEdge = false)
			return
		}
		tripStalls++
		listener?.invoke(Event("STALL", trip, "$tripStalls $at"))
		when (tripStalls) {
			1 -> {
				trip.backOffs++
				log("STALL 1 $at: backing off")
				phase = Phase.BACKING_OFF
				backOffTicks = 0
			}
			2 -> replan(player, "stalled again $at", banEdge = true)
			else -> {
				exclude(trip.spot, EXCLUDE_TICKS)
				finishTrip("stuck")
				log("STALL $tripStalls $at: spot ${short(trip.spot)} excluded")
				listener?.invoke(Event("EXCLUDE", trip, short(trip.spot)))
				beginSearch("stuck")
			}
		}
	}

	/** Back off for a few ticks (away from where the feet were heading), then plan again from where they end up. */
	private fun tickBackOff(player: LocalPlayer) {
		val follower = follower ?: return
		val motion = player.deltaMovement
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), frictionUnder(player), stepNow, sneakSent)
		backOffTicks++
		if (backOffTicks <= BACK_OFF_TICKS) {
			idle.targetX = 2.0 * player.x - steer.targetX
			idle.targetZ = 2.0 * player.z - steer.targetZ
			return steerKeys(player, idle, release = false)
		}
		coast(player)
		if (!player.onGround() && backOffTicks < BACK_OFF_TICKS * 3) return
		phase = Phase.WALKING
		replan(player, "after backing off", banEdge = false)
	}

	/**
	 * Plans again from the feet to the trip's spot ([banEdge] bans the step the walk stalled on first); the search runs
	 * in slices over the next ticks ([tickReplan]) with the keys released.
	 */
	private fun replan(player: LocalPlayer, reason: String, banEdge: Boolean, leg: Boolean = false) {
		val trip = trip ?: return
		cancelHop(reason)
		val follower = follower
		val start = standingCell(player)
		if (start == null) {
			// Sliding, in the air or on an odd block: keep following a little until the feet stand on a walkable cell.
			replanWaitUntil = tick + REPLAN_WAIT_TICKS
			if (++replanWaits > MAX_REPLAN_WAITS) return giveUp(trip, "no walkable cell under the feet ($reason)")
			log("REPLAN ($reason): not on a walkable cell, waiting")
			return
		}
		if (leg) {
			trip.legs++
			listener?.invoke(Event("LEG", trip, reason))
		} else {
			trip.replans++
			if (banEdge && follower != null) banStalledStep(player, follower.path, follower.segment)
			listener?.invoke(Event("REPLAN", trip, reason))
			if (trip.replans > MAX_REPLANS) return giveUp(trip, "too many replans ($reason)")
		}
		val level = Minecraft.getInstance().level ?: return
		replanner = planner(start, trip, level)
		replanReason = reason
		WalkKeys.release()
		phase = Phase.REPLANNING
	}

	private fun planner(start: Long, trip: Trip, level: ClientLevel): WalkSearch =
		WalkSearch(planCells, start, trip.spot, maxNodes = REPLAN_NODES, bannedEdges = banned, floorCost = floorCost(level), physics = physics)

	private fun tickReplan(level: ClientLevel) {
		val trip = trip ?: return
		val planner = replanner ?: return
		if (planner.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return
		replanner = null
		// A far trip goes as far as the loaded world lets it: the partial path towards the spot is its next leg.
		val raw = if (planner.found || trip.isFar) planner.partialPath()?.takeIf { it.cells.size > 1 || planner.found } else null
		if (raw == null && planCells === cellsAroundPlayers) {
			// No way around the player: straight on, they may move.
			planCells = liveCells
			replanner = planner(planner.start, trip, level)
			return
		}
		if (raw == null) return giveUp(trip, "no path from ${short(planner.start)} ($replanReason)")
		val path = WalkPath.smooth(planCells, raw)
		trip.path = path
		log("REPLAN ($replanReason): ${path.cells.size} cells, ${fmt(path.length)} blocks${if (trip.isFar && !planner.found) " (towards the listed spot)" else ""}")
		legStartTick = tick
		beginWalkKeepingTrip(path)
	}

	/**
	 * Bans the grid step the feet stalled on: from the path cell of the stalled segment nearest the feet to the one
	 * after it (and from the feet's own cell into that one), so the next plan goes around it.
	 */
	private fun banStalledStep(player: LocalPlayer, path: WalkPath, segment: Int) {
		val from = path.waypoints[(segment - 1).coerceAtLeast(0)]
		val to = path.waypoints[segment.coerceAtMost(path.waypoints.size - 1)]
		var nearest = from
		var nearestDistance = Double.MAX_VALUE
		for (i in from..to) {
			val cell = path.cells[i]
			val dx = BlockPos.getX(cell) + 0.5 - player.x
			val dz = BlockPos.getZ(cell) + 0.5 - player.z
			val distance = dx * dx + dz * dz
			if (distance < nearestDistance) {
				nearestDistance = distance
				nearest = i
			}
		}
		val next = (nearest + 1).coerceAtMost(path.cells.size - 1)
		if (next == nearest) return
		banned.add(WalkSearch.edgeKey(path.cells[nearest], path.cells[next]))
		val feet = standingCell(player)
		if (feet != null && feet != path.cells[next]) banned.add(WalkSearch.edgeKey(feet, path.cells[next]))
	}

	private fun beginWalkKeepingTrip(path: WalkPath) {
		val stalls = tripStalls
		beginWalk(path)
		tripStalls = stalls
	}

	private fun giveUp(trip: Trip, reason: String) {
		exclude(trip.spot, EXCLUDE_TICKS)
		finishTrip("gave up")
		log("GIVE UP: $reason")
		listener?.invoke(Event("EXCLUDE", trip, reason))
		beginSearch("gave up")
	}

	private fun arrive(reason: String) {
		holdEdge(false)
		WalkKeys.deactivate()
		HumanRotation.clear()
		follower = null
		phase = Phase.ARRIVED
		log("ARRIVED ($reason)")
	}

	private fun finishTrip(outcome: String) {
		val trip = trip ?: return
		if (trip.endTick >= 0) return
		trip.endTick = tick
		trip.outcome = outcome
		listener?.invoke(Event("TRIP", trip, "end"))
	}

	private fun exclude(cell: Long, ticks: Long) {
		excluded.put(cell, tick + ticks)
	}

	private fun isExcluded(cell: Long): Boolean {
		for (dx in -1..1) for (dz in -1..1) {
			val until = excluded.get(BlockPos.offset(cell, dx, 0, dz))
			if (until > tick) return true
		}
		return false
	}

	/** The floor under standing cell [cell] is ice (or as slippery). */
	private fun slipperyFloor(cell: Long): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		return level.getBlockState(BlockPos.of(cell).below()).block.friction > WalkFollower.NORMAL_FRICTION + 0.01
	}

	/** Friction of the block vanilla takes the ground friction from (0.6 for most blocks, 0.98 for ice). */
	private fun frictionUnder(player: LocalPlayer): Double =
		player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble()

	/** Search price of a floor of ice (feet cell above it): a slide is harder to steer, so stone wins at a similar length. */
	private fun floorCost(level: ClientLevel): (Int, Int, Int) -> Double {
		val mutable = BlockPos.MutableBlockPos()
		return { x, y, z ->
			if (level.getBlockState(mutable.set(x, y - 1, z)).block.friction > WalkFollower.NORMAL_FRICTION + 0.01) SLIPPERY_FLOOR_COST else 0.0
		}
	}

	private fun standingCell(player: LocalPlayer): Long? = WalkCells.standingCell(liveCells, player.x, player.y, player.z)

	private var speedSample = 0.13

	/** Walking ticks per block: sprinting speed from the movement-speed attribute, with some slack for turns. */
	fun ticksPerBlock(): Double {
		val player = Minecraft.getInstance().player
		if (player != null) {
			val attribute = player.getAttributeValue(Attributes.MOVEMENT_SPEED)
			speedSample = attribute / (if (player.isSprinting) WalkSteering.SPRINT_FACTOR else 1.0) * WalkSteering.SPRINT_FACTOR
		}
		return WALK_SLACK_FACTOR / (speedSample * GROUND_BLOCKS_PER_SPEED).coerceAtLeast(0.05)
	}

	fun statusLine(): String {
		val trip = trip
		return "phase=$phase trips=$tripCount trip=${trip?.let { "#${it.id} ${short(it.from)}->${short(it.spot)} ${it.outcome.ifEmpty { "running" }} stalls=${it.stalls} replans=${it.replans}${if (it.isFar) " far legs=${it.legs}" else ""}" } ?: "none"} " +
			"excluded=${excluded.values.count { it > tick }} banned=${banned.size} autostep=${if (autostep.available) "on" else "off"} " +
			"planning(${physics.statusText()}) index(${index.statusText()})"
	}

	companion object {
		/** Steady ground speed (blocks per tick) per point of the movement-speed attribute (vanilla walk 0.1 → 0.216). */
		const val GROUND_BLOCKS_PER_SPEED = 2.16
		const val WALK_SLACK_FACTOR = 1.15

		const val SEARCH_SLICE = 3_000
		const val SCAN_BUDGET = 2
		const val SEARCH_SCAN_BUDGET = 12
		const val INDEX_WAIT_TICKS = 30
		const val NO_SPOT_RETRY_TICKS = 100L
		/** Listed spots nearer than this lie in the ore index's reach (4 chunks): the search already judged them. */
		const val FAR_MIN_DISTANCE = 48.0
		/** A far trip is there within this straight distance of its spot; the spot search takes over. */
		const val FAR_ARRIVED = 3.0
		const val FAR_LEG_PROGRESS = 4.0
		const val FAR_MAX_STUCK = 2
		const val MAX_FAR_LEGS = 24
		const val FAR_REVISIT_TICKS = 6_000L
		const val TRIP_OVERHEAD_TICKS = 20.0

		const val STALL_TICKS = 25
		const val PROGRESS_STEP = 0.15
		const val BUMP_JUMP_TICKS = 6
		const val BACK_OFF_TICKS = 6
		const val OFF_PATH = 1.6
		const val OFF_PATH_SLIPPERY = 2.6
		/** With a straight walkable line onto the path ahead (a cut corner, a landing beside it). */
		const val OFF_PATH_CLEAR = 4.0
		const val CLOSE_ENOUGH = 1.3
		/** A stall with another player's hitbox this close ahead (blocks) is theirs. */
		const val PLAYER_AHEAD = 0.8
		const val SLIPPERY_FLOOR_COST = 0.4
		const val REPLAN_WAIT_TICKS = 10L
		const val MAX_REPLAN_WAITS = 8
		const val FALL_DEPTH = 1.5
		const val TRIP_SLACK_TICKS = 100.0
		const val MAX_REPLANS = 6
		const val REPLAN_NODES = 40_000

		/** A spot the walker got stuck on, and one the miner finished, are skipped this long. */
		const val EXCLUDE_TICKS = 2_400L
		const val DONE_SPOT_TICKS = 600L

		/** Ticks from a warp's click to its landing until measured, and the weight of each new measurement. */
		private const val ASSUMED_FLIGHT_TICKS = 6.0
		private const val FLIGHT_SMOOTHING = 0.3
		/** What a warp costs beside its flight: slowing down to a sneak and running up again, the click's delay. */
		private const val ETHERWARP_OVERHEAD_TICKS = 6.0
		private const val TRANSMISSION_OVERHEAD_TICKS = 1.5
		/** A transmission is clicked while its landing still brings the walk this many blocks further. */
		private const val MIN_LANDING_GAIN = 5.0
		private const val MAX_LANDING_DROP = 2
		/** The hop search starts this many ticks of running ahead of the feet. */
		private const val SCAN_LEAD_TICKS = 4.0
		/** Running up from standing covers the way to a launch point at about this speed. */
		private const val MIN_PREPARE_SPEED = 0.3
		/** An etherwarp slows down this close to its launch point, and is dropped this far past it. */
		private const val LAUNCH_SLOWDOWN = 1.0
		private const val MISSED_BLOCKS = 4.0
		private const val TRANSMISSION_MISSED_BLOCKS = 2.5
		/** A transmission may come this much later than its launch point. */
		private const val LATE_BLOCKS = 0.8
		/** In flight the next hop is taken up when it launches from this close to the landing. */
		private const val CHAIN_ARC = 1.0
		private const val GEAR_TICKS = 5L
		/** With less way than this left the tool may come back in hand. */
		private const val KEEP_AOTV_BLOCKS = 12.0
		/** Turns to a warp's target run this much slower than a deliberate flick, drawn per warp. */
		private const val TURN_PACE_MIN = 1.0f
		private const val TURN_PACE_SPREAD = 0.35f
		private const val WALK_PACE = 2.0f
		/** A move beyond this in one tick is a teleport, not walked. */
		private const val TELEPORT_STEP = 3.0
		/** Slower than this (blocks per tick) released feet stand. */
		private const val STILL_SPEED = 0.01
		/** After a warp that failed before its click, the next search waits this long. */
		private const val HOP_FAILED_PAUSE_TICKS = 5L
		/** After a refused warp (no mana, blocks in the way) no new one for a while. */
		const val HOP_REFUSED_PAUSE_TICKS = 100L
		/** Ticks after a landing in which a position jump still counts as the warp's (a late correction packet). */
		const val OWN_TELEPORT_GRACE_TICKS = 2L
		/** A given-up warp click's teleport may still come this long after the click (ticks). */
		const val LATE_WARP_TICKS = 30L

		/** At [tick] the teleport of the warp click at [clickTick] may still come: none did yet ([landedClickTick]). */
		internal fun lateWarp(tick: Long, clickTick: Long, landedClickTick: Long): Boolean =
			clickTick >= 0L && clickTick != landedClickTick && tick - clickTick in 0L..LATE_WARP_TICKS

		/** The camera looks at a point this high over the ground ahead (drawn per walk), at least this far down. */
		private const val LOOK_POINT_MIN_HEIGHT = 0.4
		private const val LOOK_POINT_HEIGHTS = 0.5
		private const val MIN_WALK_PITCH = 4.0f
		private const val MIN_LOOK_DISTANCE = 1.2

		private val UNKNOWN_CELLS = WarpCells { _, _, _ -> de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN_INFO }

		fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)
	}
}
