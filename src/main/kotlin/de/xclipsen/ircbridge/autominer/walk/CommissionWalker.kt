package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WalkKeys
import de.xclipsen.ircbridge.automation.WarpCells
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
import kotlin.math.sqrt

/**
 * Walks to the next mining spot of a goal ore family (client thread): the Auto Miner's Walk to Ore (Commissions preset,
 * Glacite Tunnels) and the sim harness use it. The caller [start]s it with [Settings], calls [tick] every client tick,
 * mines once [phase] is [Phase.ARRIVED] and calls [requestSpot] when nothing of the goal is left in reach; [pause] lets
 * go while the player moves themselves or ore came into reach ([resume] searches again), [retarget] takes a new goal,
 * [stop] releases everything.
 *
 * - SEARCHING: the [OreIndex] fills around the player, then a bounded Dijkstra ([WalkSearch], in slices of
 *   [SEARCH_SLICE] nodes per tick) settles the cells within [Settings.searchCost] and [OreSpots] picks the best spot by
 *   goal rate (walk cost, not straight distance). Nothing there: once more with the wide search, then [Phase.NO_SPOT]
 *   (retried after [NO_SPOT_RETRY_TICKS]). Spots near another player and excluded spots are skipped.
 * - WALKING: [WalkFollower] steers along the smoothed path; the camera looks ahead along it through [HumanRotation]
 *   (loose, tracked), the feet move with the nearest of the eight WASD directions from where the camera turns to
 *   ([HideonleafWalkLook.keyYaw], [HideonleafIntercept.keyAxes]) through [WalkKeys]; sprint on straight stretches, jump
 *   at steps, release in time to coast into the end.
 * - Ice: Glacite is packed ice, and so are many tunnel floors (friction 0.98: a run glides on for blocks). The follower
 *   gets the friction under the feet (slower runs, earlier release, no sprint there), the search prices floors of ice
 *   ([SLIPPERY_FLOOR_COST]) so paths keep to stone where it is no detour, and the path check allows more drift there.
 * - Trouble: no progress along the path for [STALL_TICKS] is a stall. Within [CLOSE_ENOUGH] of the end it is an arrival
 *   (the spot was chosen with a reach to spare). Otherwise the first backs off and replans, the second replans with the
 *   stalled step banned, the third excludes the spot ([EXCLUDE_TICKS]) and searches again. Leaving the path (pushed,
 *   fell, slid) replans once the feet stand on a walkable cell; a trip far over its planned time replans too.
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
	enum class Phase { IDLE, SEARCHING, WALKING, BACKING_OFF, REPLANNING, ARRIVED, NO_SPOT, PAUSED }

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
		 * Cells the walker may use, both the spots (standing cells) and the ores they count; null allows all (the Auto
		 * Miner keeps to the Glacite Tunnels, so ore in front of them never draws a spot to their edge).
		 */
		val allowed: ((Long) -> Boolean)? = null,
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
		/** Planned polyline length of the first plan, and the search cost of it. */
		val plannedLength = path.length
		val plannedCost = path.cost
	}

	class Event(val kind: String, val trip: Trip?, val detail: String)

	var listener: ((Event) -> Unit)? = null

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
	private val banned = LongOpenHashSet()

	private var follower: WalkFollower? = null
	private var replanner: WalkSearch? = null
	private var replanReason = ""
	private var replanWaitUntil = 0L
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
	private var others: List<DoubleArray> = emptyList()

	// ── Control ─────────────────────────────────────────────────────────

	fun start(settings: Settings) {
		stop()
		this.settings = settings
		wanted = settings.families.map(index::familyId).toSet()
		excluded.clear()
		banned.clear()
		tripCount = 0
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
		if (isWalking) {
			finishTrip(outcome)
			HumanRotation.clear()
		}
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

	/** Per rendered frame (smooth camera); without it [tick] steps the camera at tick rate. */
	fun onFrame(player: LocalPlayer) {
		if (isWalking) HumanRotation.onFrame(player)
	}

	// ── Tick ────────────────────────────────────────────────────────────

	fun tick(client: Minecraft) {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		val player = client.player ?: return
		val level = client.level ?: return
		tick++
		cells = EtherwarpRays.levelCells(level)
		if (isWalking && stepsRotation) HumanRotation.onTick(player)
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
			Phase.REPLANNING -> tickReplan()
			Phase.NO_SPOT -> if (tick - noSpotSince >= NO_SPOT_RETRY_TICKS) beginSearch("retry")
			else -> Unit
		}
	}

	// ── Search ──────────────────────────────────────────────────────────

	private fun beginSearch(reason: String) {
		WalkKeys.deactivate()
		if (isWalking) HumanRotation.clear()
		phase = Phase.SEARCHING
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
			others = level.players().filter { it !== player && !it.isSpectator }.map { doubleArrayOf(it.x, it.y, it.z) }
			current = WalkSearch(
				liveCells, start,
				maxNodes = if (wide) settings.wideSearchNodes else settings.searchNodes,
				maxCost = if (wide) settings.wideSearchCost else settings.searchCost,
				bannedEdges = banned,
				floorCost = floorCost(level),
			)
			search = current
			searchStart = tick
		}
		if (current.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return
		val choice = choose(level, current, settings)
		if (choice == null) {
			if (!wide) {
				wide = true
				search = null
				log("SEARCH nothing within ${settings.searchCost} blocks (${current.settled} cells), widening")
				return
			}
			noSpot("no ${settings.families.joinToString("/")} in reach of ${current.settled} cells")
			return
		}
		log(
			"SPOT ${short(choice.cell)} ores=${choice.ores} walk=${fmt(choice.walkTicks)}t rate=${fmt(choice.rate * 1200)}/min " +
				"evaluated=${choice.evaluated}/${choice.ranked} cells=${current.settled} ticks=${tick - searchStart}${if (wide) " wide" else ""}",
		)
		val raw = current.pathTo(choice.cell) ?: return noSpot("no path to the chosen spot")
		val path = WalkPath.smooth(liveCells, raw)
		val trip = Trip(++tripCount, tick, current.start, choice.cell, choice, path)
		this.trip = trip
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
		) { pos -> exposed(pos) && settings.allowed?.invoke(pos) != false }
		return OreSpots.choose(
			OreSpots.Request(
				liveCells, search, ores, settings.ticksPerOre, ticksPerBlock(), TRIP_OVERHEAD_TICKS, settings.reach,
				excluded = { cell -> isExcluded(cell) || nearOther(cell, settings.playerRadius) || settings.allowed?.invoke(cell) == false },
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

	private fun nearOther(cell: Long, radius: Double): Boolean {
		val x = BlockPos.getX(cell) + 0.5
		val y = BlockPos.getY(cell).toDouble()
		val z = BlockPos.getZ(cell) + 0.5
		return others.any { (it[0] - x) * (it[0] - x) + (it[1] - y) * (it[1] - y) + (it[2] - z) * (it[2] - z) < radius * radius }
	}

	private fun noSpot(reason: String) {
		phase = Phase.NO_SPOT
		noSpotSince = tick
		search = null
		log("NO SPOT: $reason")
		listener?.invoke(Event("NO_SPOT", trip, reason))
	}

	// ── Walk ────────────────────────────────────────────────────────────

	private fun beginWalk(path: WalkPath) {
		follower = WalkFollower(liveCells, path)
		bestProgress = 0.0
		stallTicks = 0
		tripStalls = 0
		aimYaw = Float.NaN
		aimPitch = Float.NaN
		WalkKeys.activate()
		phase = Phase.WALKING
		log("WALK ${path.cells.size} cells, ${path.waypoints.size - 1} segments, ${fmt(path.length)} blocks (grid ${fmt(path.gridLength)}), jumps=${path.jumps} drops=${path.drops}")
	}

	private fun tickWalk(player: LocalPlayer) {
		val trip = trip ?: return
		val follower = follower ?: return
		val motion = player.deltaMovement
		val friction = frictionUnder(player)
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction)
		if (steer.arrived) {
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
		val planned = trip.path.length * ticksPerBlock() * 2.5 + TRIP_SLACK_TICKS
		if (tick - trip.startTick > planned + trip.replans * TRIP_SLACK_TICKS) {
			replan(player, "trip over its time (${tick - trip.startTick}t)", banEdge = false)
			return
		}
		steerCamera(player, steer)
		steerKeys(player, steer)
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
				finishTrip("arrived")
				arrive("close enough, ${fmt(sqrt(dx * dx + dz * dz))} from the spot")
				return
			}
		}
		trip.stalls++
		tripStalls++
		val at = "at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)} towards segment ${steer.segment}"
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
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), frictionUnder(player))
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
	private fun replan(player: LocalPlayer, reason: String, banEdge: Boolean) {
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
		trip.replans++
		if (banEdge && follower != null) banStalledStep(player, follower.path, follower.segment)
		listener?.invoke(Event("REPLAN", trip, reason))
		if (trip.replans > MAX_REPLANS) return giveUp(trip, "too many replans ($reason)")
		val level = Minecraft.getInstance().level ?: return
		replanner = WalkSearch(liveCells, start, trip.spot, maxNodes = REPLAN_NODES, bannedEdges = banned, floorCost = floorCost(level))
		replanReason = reason
		WalkKeys.release()
		phase = Phase.REPLANNING
	}

	private fun tickReplan() {
		val trip = trip ?: return
		val planner = replanner ?: return
		WalkKeys.release()
		if (planner.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return
		replanner = null
		val raw = if (planner.found) planner.partialPath() else null
		if (raw == null) return giveUp(trip, "no path from ${short(planner.start)} ($replanReason)")
		val path = WalkPath.smooth(liveCells, raw)
		trip.path = path
		log("REPLAN ($replanReason): ${path.cells.size} cells, ${fmt(path.length)} blocks")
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
	private fun ticksPerBlock(): Double {
		val player = Minecraft.getInstance().player
		if (player != null) {
			val attribute = player.getAttributeValue(Attributes.MOVEMENT_SPEED)
			speedSample = attribute / (if (player.isSprinting) SPRINT_FACTOR else 1.0) * SPRINT_FACTOR
		}
		return WALK_SLACK_FACTOR / (speedSample * GROUND_BLOCKS_PER_SPEED).coerceAtLeast(0.05)
	}

	fun statusLine(): String {
		val trip = trip
		return "phase=$phase trips=$tripCount trip=${trip?.let { "#${it.id} ${short(it.from)}->${short(it.spot)} ${it.outcome.ifEmpty { "running" }} stalls=${it.stalls} replans=${it.replans}" } ?: "none"} " +
			"excluded=${excluded.values.count { it > tick }} banned=${banned.size} index(${index.statusText()})"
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
		const val TRIP_OVERHEAD_TICKS = 20.0

		const val STALL_TICKS = 25
		const val PROGRESS_STEP = 0.15
		const val BUMP_JUMP_TICKS = 6
		const val BACK_OFF_TICKS = 6
		const val OFF_PATH = 1.6
		const val OFF_PATH_SLIPPERY = 2.6
		const val CLOSE_ENOUGH = 1.3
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

		const val REAIM_DEGREES = 2.5f
		const val LOOK_POINT_HEIGHT = 0.1

		private val UNKNOWN_CELLS = WarpCells { _, _, _ -> de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN_INFO }

		fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)
	}
}
