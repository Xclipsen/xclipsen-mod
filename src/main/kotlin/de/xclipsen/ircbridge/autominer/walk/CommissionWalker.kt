package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.EtherwarpStep
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WalkKeys
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.HideonleafAutostep
import de.xclipsen.ircbridge.hideonleaf.HideonleafIntercept
import de.xclipsen.ircbridge.hideonleaf.HideonleafRays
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
import kotlin.math.floor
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
 * - WALKING: [WalkFollower] steers along the smoothed path; the camera looks ahead along it through [HumanRotation]
 *   (loose, tracked), the feet move with the nearest of the eight WASD directions from where the camera turns to
 *   ([HideonleafWalkLook.keyYaw], [HideonleafIntercept.keyAxes]) through [WalkKeys]; sprint on straight stretches, jump
 *   at steps, release in time to coast into the end.
 * - Ice: Glacite is packed ice, and so are many tunnel floors (friction 0.98: a run glides on for blocks). The follower
 *   gets the friction under the feet (slower runs, earlier release, no sprint there), the search prices floors of ice
 *   ([SLIPPERY_FLOOR_COST]) so paths keep to stone where it is no detour, and the path check allows more drift there.
 * - WARPING: a long way ([HOP_MIN_BLOCKS] and more of path left) is shortened by an etherwarp onto the cell furthest
 *   along the path that a robust etherwarp from the eye reaches ([EtherwarpHops]), when [warpGear] offers an Etherwarp
 *   AOTV (in the hotbar, enough mana). [EtherwarpStep] makes the warp with vanilla inputs; landed, the walk plans on
 *   from there; turned down (blocks in the way, no mana, no teleport), it walks on and leaves that target alone for the
 *   trip; a teleport somewhere else sets [failure] (the caller stops). Walking stays the way for short trips.
 * - Trouble: no progress along the path for [STALL_TICKS] is a stall. Within [CLOSE_ENOUGH] of the end it is an arrival
 *   (the spot was chosen with a reach to spare). Otherwise the first backs off and replans, the second replans with the
 *   stalled step banned, the third excludes the spot ([EXCLUDE_TICKS]) and searches again. Leaving the path (pushed,
 *   fell, slid) replans once the feet stand on a walkable cell; a trip far over its planned time replans too.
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

	/**
	 * What the walker may teleport with right now: the Etherwarp AOTV's hotbar [slot] and its etherwarp [range] (-1 and
	 * 0 without one or without the mana for an etherwarp), and the AOTV/AOTE for an instant transmission
	 * ([transmissionSlot], [transmissionRange]; -1 without one or its mana). The caller answers null when neither works
	 * (the walk goes on on foot).
	 */
	class WarpGear(val slot: Int, val range: Double, val transmissionSlot: Int = -1, val transmissionRange: Double = 0.0)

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

	/** The Autostep talisman through the walk's sneaks ([HideonleafAutostep.Tracker]): plans keep its full-block step. */
	private val autostep = HideonleafAutostep.Tracker()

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
	private var aimPitch = Float.NaN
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

	private val step = EtherwarpStep { line -> log("WARP $line") }
	private var hop: EtherwarpHops.Hop? = null
	/** Targets turned down in this trip, and the tick the next hop search may run. */
	private val badWarpTargets = LongOpenHashSet()
	private var nextHopCheck = 0L
	private var hopPath: WalkPath? = null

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
		step.finish()
		hop = null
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

	/** On the way: walking or in a warp (the AOTV in hand, sneaking, the camera on the target). */
	val isTravelling: Boolean get() = isWalking || phase == Phase.WARPING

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
		if (refreshPhysics(player)) onMovesChanged(player)
		if (isTravelling && stepsRotation) HumanRotation.onTick(player)
		index.tick(level, Mth.floor(player.x), Mth.floor(player.y), Mth.floor(player.z), tick, if (phase == Phase.SEARCHING) SEARCH_SCAN_BUDGET else SCAN_BUDGET)
		if (!lastX.isNaN() && isWalking) {
			val moved = sqrt((player.x - lastX) * (player.x - lastX) + (player.z - lastZ) * (player.z - lastZ))
			trip?.let { it.walked += moved }
		}
		lastX = player.x
		lastZ = player.z
		when (phase) {
			Phase.SEARCHING -> tickSearch(player, level)
			Phase.WALKING -> tickWalk(player)
			Phase.BACKING_OFF -> tickBackOff(player)
			Phase.REPLANNING -> tickReplan(level)
			Phase.WARPING -> tickWarp(client, player)
			Phase.NO_SPOT -> if (tick - noSpotSince >= NO_SPOT_RETRY_TICKS) beginSearch("retry")
			else -> Unit
		}
	}

	/** Reads the attributes into [physics]; true when the moves they allow changed ([WalkPhysics.movesDiffer]). */
	private fun refreshPhysics(player: LocalPlayer): Boolean {
		stepNow = player.maxUpStep().toDouble()
		sneakSent = player.lastSentInput.shift()
		autostep.sample(stepNow, sneakSent)
		val step = if (autostep.available) max(stepNow, HideonleafAutostep.AUTOSTEP_HEIGHT) else stepNow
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
			else -> Unit
		}
	}

	// ── Search ──────────────────────────────────────────────────────────

	private fun beginSearch(reason: String) {
		WalkKeys.deactivate()
		if (isTravelling) HumanRotation.clear()
		step.finish()
		hop = null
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
		val path = WalkPath.smooth(liveCells, WalkPath.Raw(longArrayOf(start), byteArrayOf(WalkCells.WALK.toByte()), 0.0))
		val trip = Trip(++tripCount, tick, start, spot.cell, null, path)
		this.trip = trip
		badWarpTargets.clear()
		replanWaits = 0
		replanWaitUntil = 0L
		search = null
		farBest = farDistance(player, spot.cell)
		farStuck = 0
		log("FAR SPOT ${short(spot.cell)} ores=${spot.ores} ${fmt(farBest)} blocks away (listed): on the way in legs")
		listener?.invoke(Event("TRIP", trip, "start"))
		listener?.invoke(Event("FAR", trip, "${short(spot.cell)} ores=${spot.ores} ${fmt(farBest)} blocks"))
		replan(player, "far spot", banEdge = false, leg = true)
		return true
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
		follower = WalkFollower(planCells, path)
		bestProgress = 0.0
		stallTicks = 0
		tripStalls = 0
		aimYaw = Float.NaN
		aimPitch = Float.NaN
		WalkKeys.activate()
		phase = Phase.WALKING
		// A new path: look for a hop right away.
		nextHopCheck = tick
		hopPath = null
		log("WALK ${path.cells.size} cells, ${path.waypoints.size - 1} segments, ${fmt(path.length)} blocks (grid ${fmt(path.gridLength)}), jumps=${path.jumps} drops=${path.drops}")
	}

	private fun tickWalk(player: LocalPlayer) {
		val trip = trip ?: return
		val follower = follower ?: return
		val motion = player.deltaMovement
		val friction = frictionUnder(player)
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction, stepNow, sneakSent)
		if (steer.arrived) {
			if (trip.isFar) return nextLeg(player, trip)
			finishTrip("arrived")
			arrive("arrived")
			return
		}
		val expectedFeet = follower.path.pointFeet(follower.segment - 1).coerceAtMost(follower.path.pointFeet(follower.segment))
		if (tick >= replanWaitUntil) {
			if (player.onGround() && player.y < expectedFeet - FALL_DEPTH) {
				trip.falls++
				replan(player, "fell to ${fmt(player.y)} (path ${fmt(expectedFeet)})", banEdge = false)
				return
			}
			val offLimit = if (friction > WalkFollower.NORMAL_FRICTION + 0.01) OFF_PATH_SLIPPERY else OFF_PATH
			if (steer.offPath > offLimit && player.onGround()) {
				trip.offPaths++
				replan(player, "off the path by ${fmt(steer.offPath)}", banEdge = false)
				return
			}
		}
		if (steer.progress > bestProgress + PROGRESS_STEP) {
			bestProgress = steer.progress
			stallTicks = 0
		} else if (++stallTicks > STALL_TICKS) {
			stalled(player, steer)
			return
		}
		if (tryHop(player, follower, friction)) return
		val planned = trip.path.length * ticksPerBlock() * 2.5 + TRIP_SLACK_TICKS
		val since = if (trip.isFar) tick - legStartTick else tick - trip.startTick
		if (since > planned + (trip.replans + trip.warps + trip.warpFails) * TRIP_SLACK_TICKS) {
			replan(player, "trip over its time (${tick - trip.startTick}t)", banEdge = false)
			return
		}
		steerCamera(player, steer)
		steerKeys(player, steer)
	}

	// ── Warp ────────────────────────────────────────────────────────────

	/**
	 * Every [HOP_CHECK_TICKS] on the ground (at once on a new path): an etherwarp onto the furthest path cell in reach
	 * that saves at least [HOP_MIN_BLOCKS] of walking ([EtherwarpHops]); a moving player must stop first, so a hop then
	 * has to save more ([HOP_MOVING_EXTRA], [HOP_SLIDE_EXTRA] on ice). True when the warp began.
	 */
	private fun tryHop(player: LocalPlayer, follower: WalkFollower, friction: Double): Boolean {
		if (tick < nextHopCheck || !player.onGround()) return false
		nextHopCheck = tick + HOP_CHECK_TICKS
		val gear = warpGear?.invoke() ?: return false
		val path = follower.path
		if (path.waypoints.size < 2) return false
		val segment = follower.segment.coerceIn(1, path.waypoints.size - 1)
		// Not on a jump or drop: the feet are between two cells there.
		if (path.segmentKind(segment) != WalkCells.WALK) return false
		val from = EtherwarpHops.nearestIndex(path, player.x, player.z, path.waypoints[segment - 1], path.waypoints[segment])
		val speed = player.deltaMovement.horizontalDistance()
		val minSaved = when {
			speed < HOP_STILL_SPEED -> HOP_MIN_BLOCKS
			friction > WalkFollower.NORMAL_FRICTION + 0.01 -> HOP_MIN_BLOCKS + HOP_SLIDE_EXTRA
			else -> HOP_MIN_BLOCKS + HOP_MOVING_EXTRA
		}
		val skip = { target: Long -> badWarpTargets.contains(target) }
		val etherwarp = if (gear.slot >= 0) {
			EtherwarpHops.find(liveCells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, path, from, gear.range, minSaved, skip = skip)
		} else {
			null
		}
		// Too short for an etherwarp, or none in sight: a straight stretch may still take a transmission.
		val found = etherwarp ?: if (gear.transmissionSlot >= 0) {
			EtherwarpHops.findTransmission(
				liveCells, player.x, player.y, player.z, path, from, gear.transmissionRange,
				minSaved - HOP_MIN_BLOCKS + TRANSMISSION_MIN_BLOCKS, skip = skip,
			)
		} else {
			null
		}
		if (found == null) return false
		hop = found
		WalkKeys.release()
		HumanRotation.clear()
		if (found.isTransmission) {
			step.begin(gear.transmissionSlot, found.target, found.landing, gear.transmissionRange, found.aimPoint)
		} else {
			step.begin(gear.slot, found.target, found.landing, gear.range)
		}
		phase = Phase.WARPING
		val kind = if (found.isTransmission) "TRANSMISSION" else "HOP"
		log(
			"$kind onto ${short(found.target)} landing ${short(found.landing)} (path cell ${found.pathIndex}/${path.cells.size - 1}) " +
				"saves ${fmt(found.saved)} blocks, ${fmt(found.distance)} away, speed ${fmt(speed)}",
		)
		listener?.invoke(Event(warpEvent(found), trip, "start ${short(found.landing)} saves ${fmt(found.saved)}"))
		return true
	}

	/** Walker event kind of a hop: WARP for an etherwarp, AOTV for a transmission. */
	private fun warpEvent(hop: EtherwarpHops.Hop): String = if (hop.isTransmission) "AOTV" else "WARP"

	/** The warp runs ([EtherwarpStep]); landed, the walk plans on from there; turned down, it walks on along the path. */
	private fun tickWarp(client: Minecraft, player: LocalPlayer) {
		val trip = trip ?: return
		val current = hop ?: return
		WalkKeys.release()
		when (val result = step.tick(client)) {
			EtherwarpStep.Result.Running -> Unit
			is EtherwarpStep.Result.Landed -> {
				step.finish()
				hop = null
				warpLanded(HotbarSwapGuard.currentTick())
				trip.warps++
				if (current.isTransmission) trip.transmissions++
				trip.warpSaved += current.saved
				log("HOP landed after ${result.ticks}t at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}")
				listener?.invoke(Event(warpEvent(current), trip, "landed ${result.ticks}t saved ${fmt(current.saved)}"))
				// The rest of the path from the landing cell on is still the way (part of the planned one).
				val rest = trip.path.tail(liveCells, current.pathIndex)
				trip.path = rest
				if (rest.cells.size == 1) {
					if (trip.isFar) return nextLeg(player, trip)
					finishTrip("arrived")
					arrive("warped onto the spot")
					return
				}
				beginWalkKeepingTrip(rest)
			}
			is EtherwarpStep.Result.Failed -> {
				hop = null
				trip.warpFails++
				badWarpTargets.add(current.target)
				val outcome = when {
					result.refused -> "refused"
					result.elsewhere -> "elsewhere"
					else -> "failed"
				}
				listener?.invoke(Event(warpEvent(current), trip, "$outcome ${result.reason}"))
				if (result.surprise) {
					failure = result.reason
					halt("teleported")
					phase = Phase.PAUSED
					return
				}
				// Without the mana for it no teleport follows.
				if (result.noMana) landedClickTick = step.clickTick
				if (result.elsewhere) {
					// The warp went a little off its cell: the walk plans on from where it landed.
					warpLanded(HotbarSwapGuard.currentTick())
					phase = Phase.WALKING
					replan(player, "the warp landed off its cell", banEdge = false)
					return
				}
				// On foot along the same path from wherever the feet stopped (leaving it replans as usual).
				phase = Phase.WALKING
				stallTicks = 0
				nextHopCheck = tick + if (result.refused) HOP_REFUSED_PAUSE_TICKS else HOP_CHECK_TICKS
			}
		}
	}

	private fun steerCamera(player: LocalPlayer, steer: WalkFollower.Steer) {
		val dx = steer.lookX - player.x
		val dz = steer.lookZ - player.z
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < 0.5) return
		val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
		val eyeY = player.y + player.eyeHeight
		val pitch = Math.toDegrees(atan2(eyeY - (steer.lookY + LOOK_POINT_HEIGHT), horizontal)).toFloat()
			.coerceIn(HideonleafWalkLook.MIN_PITCH, HideonleafWalkLook.MAX_PITCH)
		if (aimYaw.isNaN() || abs(Mth.wrapDegrees(yaw - aimYaw)) > REAIM_DEGREES || abs(pitch - aimPitch) > REAIM_DEGREES || !HumanRotation.isActive) {
			aimYaw = yaw
			aimPitch = pitch
			HumanRotation.setTarget(player, yaw, pitch, track = true, slack = HumanRotation.WALK_SLACK)
		}
	}

	private fun steerKeys(player: LocalPlayer, steer: WalkFollower.Steer) {
		val dx = steer.targetX - player.x
		val dz = steer.targetZ - player.z
		val distance = sqrt(dx * dx + dz * dz)
		WalkKeys.release()
		if (steer.brake || distance < 0.05) {
			WalkKeys.jump = steer.jump
			return
		}
		val keyYaw = HideonleafWalkLook.keyYaw(player.yRot, HumanRotation.yawSpeed, aimYaw)
		val keys = HideonleafIntercept.keyAxes(keyYaw, dx, dz, distance * HideonleafWalkLook.KEY_DEADZONE)
		WalkKeys.forward = keys[0] > 0
		WalkKeys.back = keys[0] < 0
		WalkKeys.left = keys[1] > 0
		WalkKeys.right = keys[1] < 0
		WalkKeys.sprint = steer.sprint && WalkKeys.forward
		// Jump at a planned step, or when the feet push against something for a few ticks (an unplanned lip).
		WalkKeys.jump = steer.jump || (player.horizontalCollision && player.onGround() && stallTicks > BUMP_JUMP_TICKS)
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
		WalkKeys.release()
		if (backOffTicks <= BACK_OFF_TICKS) {
			val dx = player.x - steer.targetX
			val dz = player.z - steer.targetZ
			val distance = sqrt(dx * dx + dz * dz)
			if (distance > 0.05) {
				val keys = HideonleafIntercept.keyAxes(player.yRot, dx, dz, distance * HideonleafWalkLook.KEY_DEADZONE)
				WalkKeys.forward = keys[0] > 0
				WalkKeys.back = keys[0] < 0
				WalkKeys.left = keys[1] > 0
				WalkKeys.right = keys[1] < 0
			}
			return
		}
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
		WalkKeys.release()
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

	/** The standing cell under the feet; on an edge, the standable column the body overlaps nearest the feet. */
	private fun standingCell(player: LocalPlayer): Long? {
		val feet = HideonleafRays.feetCell(liveCells, player.x, player.y, player.z)
		if (WalkCells.standable(liveCells, feet)) return feet
		val y = BlockPos.getY(feet)
		var best: Long? = null
		var bestDistance = Double.MAX_VALUE
		for (cx in floor(player.x - WalkCells.BODY_HALF_WIDTH).toInt()..floor(player.x + WalkCells.BODY_HALF_WIDTH).toInt()) {
			for (cz in floor(player.z - WalkCells.BODY_HALF_WIDTH).toInt()..floor(player.z + WalkCells.BODY_HALF_WIDTH).toInt()) {
				for (cy in y - 1..y) {
					if (!WalkCells.standable(liveCells, cx, cy, cz)) continue
					val distance = (cx + 0.5 - player.x) * (cx + 0.5 - player.x) + (cz + 0.5 - player.z) * (cz + 0.5 - player.z)
					if (distance < bestDistance) {
						bestDistance = distance
						best = BlockPos.asLong(cx, cy, cz)
					}
				}
			}
		}
		return best
	}

	private var speedSample = 0.13

	/** Walking ticks per block: sprinting speed from the movement-speed attribute, with some slack for turns. */
	fun ticksPerBlock(): Double {
		val player = Minecraft.getInstance().player
		if (player != null) {
			val attribute = player.getAttributeValue(Attributes.MOVEMENT_SPEED)
			speedSample = attribute / (if (player.isSprinting) SPRINT_FACTOR else 1.0) * SPRINT_FACTOR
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
		const val SPRINT_FACTOR = 1.3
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

		/** Path blocks a warp must save at least when the feet stand (la: roughly over 15 blocks; tuned by the sim). */
		const val HOP_MIN_BLOCKS = 15.0
		/**
		 * Path blocks an instant transmission must save when the feet stand (the AOTV's plain right click: no sneak and a
		 * short turn, so less than an etherwarp; tuned by the sim). The moving and ice extras apply to it as well.
		 */
		const val TRANSMISSION_MIN_BLOCKS = 7.0
		/** More when the feet move and must stop first, more still on ice, where they slide on. */
		const val HOP_MOVING_EXTRA = 5.0
		const val HOP_SLIDE_EXTRA = 12.0
		const val HOP_STILL_SPEED = 0.03
		const val HOP_CHECK_TICKS = 10L
		/** After a refused warp (no mana, blocks in the way) no new one for a while. */
		const val HOP_REFUSED_PAUSE_TICKS = 100L
		/** Ticks after a landing in which a position jump still counts as the warp's (a late correction packet). */
		const val OWN_TELEPORT_GRACE_TICKS = 2L
		/** A given-up warp click's teleport may still come this long after the click (ticks). */
		const val LATE_WARP_TICKS = 30L

		/** At [tick] the teleport of the warp click at [clickTick] may still come: none did yet ([landedClickTick]). */
		internal fun lateWarp(tick: Long, clickTick: Long, landedClickTick: Long): Boolean =
			clickTick >= 0L && clickTick != landedClickTick && tick - clickTick in 0L..LATE_WARP_TICKS

		const val REAIM_DEGREES = 2.5f
		const val LOOK_POINT_HEIGHT = 0.1

		private val UNKNOWN_CELLS = WarpCells { _, _, _ -> de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN_INFO }

		fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)
	}
}
