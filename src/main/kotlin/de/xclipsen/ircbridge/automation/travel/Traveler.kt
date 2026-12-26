package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Brings the player to a goal on foot and by warps (client thread), one per module. The module names the goal ([goTo], cheap
 * to repeat), calls [tick] every client tick and reads the [Status]; docs/travel.md shows the few lines it takes. [pause]
 * lets go while the player moves themselves or something else is to be done first, the goal again goes on; [stop] releases
 * everything. A module that picks its goal by the way there asks for a [survey] of the cells around the feet and hands it
 * to [goTo], so nothing is searched twice; until it decided, [hold] keeps the feet safe. What the module needs to know
 * beyond the status comes as an [Event] to [listener]; the rules of a trip are in [TravelState].
 *
 * - Planning: a grid search ([WalkSearch], in slices of [SEARCH_SLICE] nodes per tick) from the feet to the goal, the keys
 *   up meanwhile. A goal outside the loaded world, or one no way leads to exactly, is walked leg by leg: as near to it as
 *   the search came, then again from there as the chunks load.
 * - WALKING: [WalkFollower] steers along the smoothed path; the camera looks at a point 4 to 6 blocks ahead on it through
 *   [HumanRotation] (loose, tracked), the feet move with the nearest of the eight WASD directions from where the camera
 *   turns to ([WalkSteering]) through [WalkKeys]; sprint while the way ahead is clear, stairs and slopes up and down
 *   included, jump only at rises the body does not step up, release in time to coast into the end. Sneak goes down where the
 *   slide would leave the way.
 * - Ice: Glacite is packed ice, and so are many tunnel floors (friction 0.98: a run glides on for blocks). The follower
 *   gets the friction under the feet (slower runs, earlier release, no sprint there), the search prices floors of ice
 *   ([SLIPPERY_FLOOR_COST]) so paths keep to stone where it is no detour, and the path check allows more drift there.
 * - WARPING: long ways are shortened by etherwarps and instant transmissions onto path cells further along, when
 *   [TravelOptions.warps] is on and the hotbar has an AOTV and the mana ([currentGear]). While the feet run on, [HopScan]
 *   looks for the launch point ahead that brings the walk furthest; shortly before it the warp is prepared on the run
 *   ([EtherwarpStep.beginRunning]: AOTV in hand, camera on the target, sneak only right before an etherwarp's click) and
 *   clicked as soon as it hits. The feet stay on the path all the while. In flight the next hop is planned from the
 *   landing cell and the camera already turns to it ([Next]), so chained warps follow each other within ticks. Landed, the
 *   rest of the path is the way; turned down (blocks in the way, no mana, no teleport), the walk goes on and leaves that
 *   target alone for the trip; a warp that lands elsewhere along its own ray plans on from there; a foreign teleport ends
 *   the trip ([Failure.FOREIGN_TELEPORT]).
 * - MOVING: a part of the way that is no walk; a [MoveDrive] has the keys and the camera until the feet stand at its other
 *   end. A ladder or vines ([WalkClimb], [ClimbDrive]) are walked up to like the end of a way, and an etherwarp to beyond them
 *   is tried first (most are taken on the run before, as the climb counts as a long way). A jump up or over a gap ([WalkLeap],
 *   [LeapDrive]) is taken from the run when the feet come along its line. One that fails is left out of the next plan.
 * - Trouble: no progress along the path is a stall ([WalkRescue.stands]). Within [CLOSE_ENOUGH] of the end it is an
 *   arrival. Otherwise [WalkRescue] says what comes next: a step back, one aside, a warp, a jump, and then the goal is given
 *   up ([Failure.STUCK]). Leaving the path (pushed, fell, slid) replans once the feet stand on a walkable cell; a trip far
 *   over its planned time replans too. A fall deeper than any planned drop ([falls]) goes to [listener] as FALL with a full
 *   report and the walk goes on from its landing, unless it is a bad one ([Failure.FALL], [WalkFalls.stopReason]).
 * - Other players count only when they are in the way: a stall against one plans the way around them ([PlayerCells]; event
 *   PLAYER), straight on when there is no way around.
 *
 * No packets of its own: vanilla moves the player from the key states.
 */
internal class Traveler(
	/** Whether [tick] steps [HumanRotation] itself; false when the caller (the mining engine) already does every tick. */
	private val stepsRotation: Boolean = true,
	private val log: (String) -> Unit = {},
) {
	enum class Status { IDLE, RUNNING, ARRIVED, FAILED }

	enum class Failure { NO_WAY, STUCK, FOREIGN_TELEPORT, FALL }

	enum class Phase(val status: Status) {
		IDLE(Status.IDLE),
		PAUSED(Status.IDLE),
		HOLDING(Status.RUNNING),
		SURVEYING(Status.RUNNING),
		REPLANNING(Status.RUNNING),
		WALKING(Status.RUNNING),
		/** Freeing itself from a stall ([WalkRescue]): back, aside, a jump, or onto the next walkable cell. */
		RESCUING(Status.RUNNING),
		WARPING(Status.RUNNING),
		/** Over a part of the way that is no walk: a ladder, vines, a jump ([MoveDrive]). */
		MOVING(Status.RUNNING),
		ARRIVED(Status.ARRIVED),
		FAILED(Status.FAILED),
	}

	/** One way to a goal, with what happened on it (filled while it runs). */
	class Trip(
		val id: Int,
		val startTick: Long,
		val from: Long,
		/** The goal cell it heads for (the nearest one of several). */
		val spot: Long,
		val label: String,
		/** Planned leg by leg towards the goal, not on a known way to it. */
		val inLegs: Boolean,
		var path: WalkPath,
	) {
		var endTick = -1L
		var stalls = 0
		/** Steps on the feet out of a stall. */
		var backOffs = 0
		var replans = 0
		var falls = 0
		var offPaths = 0
		var walked = 0.0
		/** How it ended ("arrived", "here", "gave up", "stuck", "new goal", …), empty while it runs. */
		var outcome = ""
		/** Etherwarps and transmissions that landed, and ones the server turned down or that failed before the click. */
		var warps = 0
		var warpFails = 0
		/** Of [warps], the instant transmissions. */
		var transmissions = 0
		/** Path blocks the landed warps saved. */
		var warpSaved = 0.0
		var legs = 0
		/** Ticks it waited for the caller ([hold], [survey]): no travel time. */
		var heldTicks = 0L
		/** Planned polyline length of the first plan, and the search cost of it. */
		val plannedLength = path.length
		val plannedCost = path.cost
		/** The feet cell the way under the feet ends on. */
		val end: Long get() = path.cells.last()
	}

	class Event(val kind: String, val trip: Trip?, val detail: String)

	var options = TravelOptions()
	var listener: ((Event) -> Unit)? = null

	private val state = TravelState { listener?.invoke(it) }
	val status: Status get() = state.status
	val phase: Phase get() = state.phase
	val trip: Trip? get() = state.trip
	val failure: Failure? get() = state.failure
	/** Why the goal was given up, for the player. */
	val failureText: String get() = state.failureText

	/** Tick ([HotbarSwapGuard]) of the last warp click, for the caller's own-move window; -1 before. */
	val lastWarpClickTick: Long get() = step.clickTick
	private var lastWarpLandTick = Long.MIN_VALUE / 2
	/** The warp click whose teleport already came (or never will), so it explains no further one. */
	private var landedClickTick = -1L

	/**
	 * A position jump at [tick] ([HotbarSwapGuard]) is the traveler's own warp: clicked and not landed yet, also when the
	 * walk gave the warp up meanwhile (a refusal line, a pause) and its teleport comes late ([TravelState.lateWarp]), or
	 * landed at most [TravelState.OWN_TELEPORT_GRACE_TICKS] ago. Any other jump stays the caller's failsafe's business.
	 */
	fun ownTeleport(tick: Long): Boolean =
		(phase == Phase.WARPING && step.isLanding) || tick - lastWarpLandTick <= TravelState.OWN_TELEPORT_GRACE_TICKS ||
			(step.teleportsSinceClick <= 1 && TravelState.lateWarp(tick, step.clickTick, landedClickTick))

	private fun warpLanded(tick: Long) {
		lastWarpLandTick = tick
		landedClickTick = step.clickTick
	}

	private var tick = 0L
	private var cells: WarpCells = UNKNOWN_CELLS
	private val liveCells = WarpCells { x, y, z -> cells.info(x, y, z) }

	/** The survey asked for: its search once it runs, its bounds, and who gets it. */
	private var survey: WalkSearch? = null
	private var surveyBlocks = 0.0
	private var surveyNodes = 0
	private var onSurvey: ((WalkSearch) -> Unit)? = null
	/** A finished survey the next trip's way comes from ([goTo]). */
	private var known: WalkSearch? = null

	private var follower: WalkFollower? = null
	private var replanner: WalkSearch? = null
	private var replanReason = ""
	private var replanWaitUntil = 0L
	private var groundWaits = 0

	/** The Autostep talisman through the walk's sneaks ([Autostep.Tracker]): plans keep its full-block step. */
	private val autostep = Autostep.Tracker()

	/**
	 * The player's step, jump and fall attributes the walk plans with, read every tick ([refreshPhysics]): the Autostep
	 * talisman's step height, the Gravity Talisman's gravity. A change of the moves they allow plans the way again.
	 */
	var physics: WalkPhysics = WalkPhysics.VANILLA
		private set

	/** The keys over the ladder or vines the feet are on. */
	private var drive: MoveDrive? = null
	/** The leap at the end of the walk, looked at while the feet still run up to it. */
	private var leapAhead: LeapDrive? = null
	/** The way out of a stall, and its last step but the alarm. */
	private val rescue = WalkRescue(state.banned)
	/** The step on the feet out of a stall is over; the body coasts out for this many ticks. */
	private var rescueCoast = 0
	/** Planning or surveying, which goes on once the feet are off the odd block it could not start from ([waitForGround]). */
	private var beganFrom: Phase? = null
	/** Out of the last stall no way went on, so the feet went back onto the one they came on ([WalkRescue.toWay]). */
	private var backOnWay = false
	private var lastHealth = 0f
	private var lastX = Double.NaN
	private var lastZ = Double.NaN
	private var aimYaw = Float.NaN
	private var legStartTick = 0L
	/** The cells other players' bodies cover, as walls in [cellsAroundPlayers] ([lookForPlayers]). */
	private val playerCells = PlayerCells()
	private val cellsAroundPlayers = playerCells.over(liveCells)
	/** What the walk is planned on: [cellsAroundPlayers] once a player held it up, until the next [hold]. */
	private var planCells: WarpCells = liveCells

	/** The keys, and sneak at an edge the path does not drop off ([edgeSneak]: held beside the warp step's own). */
	private val steering = WalkSteering(liveCells)
	private val body = WalkSteering.Body()
	private val idle = WalkFollower.Steer()
	private var edgeSneak = false
	/** How deep the feet fall now; the leaving of the ground is remembered for [fallReport]. */
	private val falls = WalkFalls()
	private var leftSegment = 0
	private var leftYaw = 0.0f
	private var leftAim = Float.NaN
	private var leftSpeed = 0.0

	private val step = EtherwarpStep { line -> log("WARP $line") }
	/** The warp being prepared or in flight, the search for the next one along the path, and the way after the landing. */
	private var launch: HopScan.Launch? = null
	/** [launch] is the way out of a stall: aimed and clicked standing. */
	private var hopsOut = false
	private var scan: HopScan? = null
	private var next: Next? = null
	/** Targets turned down in this trip, and the tick the next hop search may run. */
	private val badWarpTargets = LongOpenHashSet()
	private var nextHopCheck = 0L
	private var gear: WarpGear? = null
	private var gearTick = Long.MIN_VALUE / 2
	/** What the walk may teleport with, or why it goes on foot. */
	var gearNote = ""
		private set
	/** Measured ticks from a warp's click to its landing (smoothed): what a warp costs. */
	private var flightTicks = ASSUMED_FLIGHT_TICKS
	private var movesChanged = false
	/** Drawn per walk: how far ahead the walk looks, and how high over the ground there. */
	private var lookAhead = WalkFollower.LOOK_AHEAD
	private var lookHeight = 0.7
	private val random = java.util.Random()
	private val point = DoubleArray(3)

	/** What comes after the warp in flight: the rest of the path from its landing cell, and the hop onto that. */
	private class Next(val rest: WalkPath, val scan: HopScan, val follower: WalkFollower) {
		var launch: HopScan.Launch? = null
		var aim: DoubleArray? = null
	}

	// ── Control ─────────────────────────────────────────────────────────

	/**
	 * The goal to travel to: new, moved, or the same again (cheap to call every tick; [TravelState.goTo]). [label] names it in
	 * messages. With a [survey] that found it, its way is taken and nothing is searched again.
	 */
	fun goTo(goal: TravelGoal, label: String, survey: WalkSearch? = null) {
		val known = survey?.takeIf { goal.wayIn(it) != null }
		val travelling = isTravelling
		if (!state.goTo(goal, label, tick, newWay = known != null)) return
		letGo(travelling)
		this.known = known
		planCells = liveCells
		groundWaits = 0
		replanWaitUntil = 0L
	}

	/**
	 * Asks for the walking costs from the feet to every cell within [maxBlocks] of way (at most [maxNodes] cells); [done]
	 * gets them in a later [tick] and usually calls [goTo] with the cell it picked. The feet are held meanwhile ([hold]).
	 */
	fun survey(maxBlocks: Double, maxNodes: Int = WalkSearch.DEFAULT_MAX_NODES, done: (WalkSearch) -> Unit) {
		hold()
		surveyBlocks = maxBlocks
		surveyNodes = maxNodes
		onSurvey = done
		groundWaits = 0
		state.phase = Phase.SURVEYING
	}

	/**
	 * The keys are up while the caller decides where to go: a run slides out, held at an edge. A trip under way waits:
	 * [goTo] with its goal goes on with it, another goal ends it.
	 */
	fun hold() {
		letGo()
		planCells = liveCells
		state.hold(tick)
	}

	/** Lets go of keys and camera and ends the trip (the player's own movement, something else to do first); [goTo] goes on. */
	fun pause(reason: String, outcome: String = "paused") {
		if (status != Status.RUNNING) return
		letGo()
		rest()
		state.pause(tick, outcome)
		log("PAUSED ($reason)")
	}

	fun stop() {
		letGo()
		rest()
		state.stop(tick)
		autostep.reset()
		physics = WalkPhysics.VANILLA
	}

	/** Keys, edge sneak, camera and a warp not yet clicked are let go, and what was being planned is dropped. */
	private fun letGo(travelling: Boolean = isTravelling) {
		if (travelling) HumanRotation.clear()
		dropHop()
		drive = null
		leapAhead = null
		holdEdge(false)
		WalkKeys.deactivate()
		survey = null
		onSurvey = null
		known = null
		replanner = null
		beganFrom = null
	}

	/** No trip runs on: what was measured from tick to tick starts over with the next one. */
	private fun rest() {
		follower = null
		falls.reset()
		lastX = Double.NaN
	}

	val isWalking: Boolean get() = phase == Phase.WALKING || phase == Phase.RESCUING || phase == Phase.REPLANNING || phase == Phase.MOVING

	/** On the way: walking or in a warp (prepared on the run, or in flight). */
	private val isTravelling: Boolean get() = isWalking || phase == Phase.WARPING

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

	fun tick(client: Minecraft): Status {
		val player = client.player ?: return status
		val level = client.level ?: return status
		tick++
		if (status != Status.RUNNING) return status
		cells = EtherwarpRays.levelCells(level)
		if (trackFall(player)) return status
		if (refreshPhysics(player)) onMovesChanged(player)
		if (isTravelling && stepsRotation) HumanRotation.onTick(player)
		if (!lastX.isNaN() && isTravelling && !step.isLanding) {
			val moved = sqrt((player.x - lastX) * (player.x - lastX) + (player.z - lastZ) * (player.z - lastZ))
			// A jump that is no warp's: the server put the feet back.
			if (moved < TELEPORT_STEP) trip?.let { it.walked += moved } else rescue.landed()
		}
		lastX = player.x
		lastZ = player.z
		if (needsPlan) plan(player, level)
		when (phase) {
			Phase.HOLDING -> coast(player)
			Phase.SURVEYING -> {
				coast(player)
				tickSurvey(player, level)
			}
			Phase.WALKING, Phase.WARPING -> {
				tickTravel(client, player)
				// The way ended under the run: held at an edge from this very tick on, it may have been about to run off a planned one.
				if (phase == Phase.REPLANNING || phase == Phase.RESCUING) coast(player)
			}
			Phase.RESCUING -> tickRescue(player)
			Phase.MOVING -> tickMove(client, player)
			Phase.REPLANNING -> {
				coast(player)
				tickReplan(player, level)
			}
			else -> Unit
		}
		// The survey's answer or the end of a leg: the next way is planned from here on.
		if (needsPlan) plan(player, level)
		return status
	}

	/**
	 * A fall deeper than any planned drop goes to the listener once it landed. True when it ends the trip: a very deep one
	 * (still in the air), one into something harmful, or a second one soon after ([WalkFalls.stopReason]).
	 */
	private fun trackFall(player: LocalPlayer): Boolean {
		if (player.onGround()) {
			leftSegment = follower?.segment ?: 0
			leftYaw = player.yRot
			leftAim = aimYaw
			leftSpeed = player.deltaMovement.horizontalDistance()
		}
		// A ladder or vines slow every fall down.
		if (onRung(player)) falls.reset()
		// Over the steps of a slope and onto it again is no fall.
		val landed = falls.update(player.x, player.y, player.z, player.onGround(), physics.maxFall) && follower?.onWay(player.x, player.y, player.z) != true
		val harmful = (landed || falls.depth > physics.maxDrop) && inHarm(player)
		val reason = falls.stopReason(landed, harmful, physics.maxDrop, HotbarSwapGuard.currentTick())
		if (landed || reason != null) {
			val report = fallReport(player)
			log("FALL $report")
			listener?.invoke(Event("FALL", trip, report))
		}
		if (reason != null) fail(Failure.FALL, reason)
		return reason != null
	}

	/** The feet landed in, or are falling into, something harmful. */
	private fun inHarm(player: LocalPlayer): Boolean {
		if (player.isInLava || player.isOnFire) return true
		val feet = TravelRays.feetCell(liveCells, player.x, player.y, player.z)
		return (liveCells.flags(BlockPos.getX(feet), BlockPos.getY(feet), BlockPos.getZ(feet)) or
			liveCells.flags(BlockPos.getX(feet), BlockPos.getY(feet) - 1, BlockPos.getZ(feet))) and WarpBlocks.HARMFUL != 0
	}

	/** Where a fall began, on which part of which path, and where it ended: one log line explains it without a trace. */
	private fun fallReport(player: LocalPlayer): String {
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
		val stepNow = player.maxUpStep().toDouble()
		autostep.sample(stepNow, player.lastSentInput.shift())
		val old = physics
		val now = WalkPhysics.read(player, autostep.planned(stepNow))
		if (now.sameAs(old)) return false
		physics = now
		log("ATTRIBUTES ${physics.statusText()} autostep=${autostep.available}")
		return physics.movesDiffer(old)
	}

	/** The attributes allow other moves than the way was planned with: survey or plan it again with them. */
	private fun onMovesChanged(player: LocalPlayer) {
		when (phase) {
			Phase.SURVEYING -> survey = null
			Phase.WALKING -> replan(player, "attributes changed")
			Phase.REPLANNING -> if (replanner != null) replan(player, "attributes changed")
			Phase.WARPING, Phase.MOVING -> movesChanged = true
			else -> Unit
		}
	}

	// ── Plan ────────────────────────────────────────────────────────────

	private fun tickSurvey(player: LocalPlayer, level: ClientLevel) {
		val search = survey ?: run {
			val start = standingCell(player) ?: return waitForGround(player)
			WalkSearch(liveCells, start, maxNodes = surveyNodes, maxBlocks = surveyBlocks, bannedEdges = state.banned, floorCost = floorCost(level), physics = physics, climbs = climbs(liveCells), leaps = leaps(liveCells))
				.also { survey = it }
		}
		if (search.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return
		val done = onSurvey
		survey = null
		onSurvey = null
		state.phase = Phase.HOLDING
		done?.invoke(search)
	}

	/**
	 * Nothing starts without a walkable cell under the feet: sliding or in the air they come to one; from an odd block (in an
	 * open trapdoor, at the foot of a ladder) they go to the nearest one, and then it starts.
	 */
	private fun waitForGround(player: LocalPlayer) {
		if (++groundWaits > GROUND_WAIT_TICKS) return fail(Failure.NO_WAY, "not standing on a walkable cell")
		if (groundWaits % ODD_BLOCK_WAITS != 0 || !player.onGround() || !rescue.toKnownCell(liveCells, player.x, player.y, player.z, physics.maxDrop)) return
		log("PLAN: not on a walkable cell, to the nearest one")
		beganFrom = phase
		WalkKeys.activate()
		rescueCoast = 0
		state.phase = Phase.RESCUING
	}

	/** A goal without a way: a new one, or the next leg of a trip. */
	private val needsPlan: Boolean get() = phase == Phase.REPLANNING && replanner == null && tick >= replanWaitUntil

	private fun plan(player: LocalPlayer, level: ClientLevel) {
		if (state.hasOpenTrip) return replan(player, "next leg", leg = true)
		val goal = state.goal ?: return
		val survey = known
		known = null
		val start = survey?.start ?: standingCell(player) ?: return waitForGround(player)
		val way = survey?.let(goal::wayIn)
		val path = way?.let { WalkPath.smooth(liveCells, it) } ?: standing(start)
		val spot = if (way != null) path.cells.last() else goal.nearest(player.x, player.y, player.z)
		val distance = goal.distance(player.x, player.y, player.z)
		badWarpTargets.clear()
		movesChanged = false
		rescue.reset()
		if (state.begin(tick, start, spot, path, inLegs = way == null, distance)) {
			// Sliding here it may have held sneak at an edge ([coast]).
			letGo()
			return arrive("already there")
		}
		log("GOAL ${state.label}: ${short(start)} -> ${short(spot)}, ${fmt(distance)} blocks away")
		if (way != null) beginWalk(path) else replan(player, "start", leg = true)
	}

	/** The way of feet that stay on [cell]. */
	private fun standing(cell: Long): WalkPath =
		WalkPath.smooth(liveCells, WalkPath.Raw(longArrayOf(cell), byteArrayOf(WalkCells.WALK.toByte()), 0.0, physics.stepHeight))

	/** The feet reached the end of the way: arrived, or the next leg is planned from here ([TravelState.endOfWay]). */
	private fun endOfWay(player: LocalPlayer, how: String) {
		letGo()
		planCells = liveCells
		state.endOfWay(tick, state.goal?.distance(player.x, player.y, player.z) ?: 0.0)
		if (status == Status.ARRIVED) arrive(how)
		if (status == Status.FAILED) failed()
	}

	private fun lookForPlayers(player: LocalPlayer, level: ClientLevel) {
		playerCells.set(level.players().filter { it !== player && !it.isSpectator }.map { it.boundingBox }, player.boundingBox)
	}

	/** Another player stands right in front of the feet on the way to the steering point. */
	private fun playerAhead(player: LocalPlayer, level: ClientLevel, steer: WalkFollower.Steer): Boolean {
		val dx = steer.targetX - player.x
		val dz = steer.targetZ - player.z
		val share = PLAYER_AHEAD / sqrt(dx * dx + dz * dz).coerceAtLeast(PLAYER_AHEAD)
		val way = player.boundingBox.expandTowards(dx * share, 0.0, dz * share)
		return level.players().any { it !== player && !it.isSpectator && it.boundingBox.intersects(way) }
	}

	// ── Walk ────────────────────────────────────────────────────────────

	/** Starts along [path], or goes on with the [prepared] follower the camera already looks along ([planNext]). */
	private fun beginWalk(path: WalkPath, prepared: WalkFollower? = null) {
		follower = prepared ?: follow(path)
		remaining = path.length
		rescue.begin()
		aimYaw = Float.NaN
		WalkKeys.activate()
		state.phase = Phase.WALKING
		// A new path: look for a hop right away.
		nextHopCheck = minOf(nextHopCheck, tick + HOP_REFUSED_PAUSE_TICKS)
		scan = null
		log("WALK ${path.cells.size} cells, ${path.waypoints.size - 1} segments, ${fmt(path.length)} blocks (grid ${fmt(path.gridLength)}), jumps=${path.jumps} drops=${path.drops}")
	}

	/** A follower along [path], with how far ahead and how high the camera looks drawn anew. */
	private fun follow(path: WalkPath): WalkFollower {
		lookAhead = WalkFollower.MIN_AHEAD + random.nextDouble() * (WalkFollower.MAX_AHEAD - WalkFollower.MIN_AHEAD)
		lookHeight = LOOK_POINT_MIN_HEIGHT + random.nextDouble() * LOOK_POINT_HEIGHTS
		return WalkFollower(planCells, path.walked(), lookAhead, physics)
	}

	/** One tick along the path, on foot and through a warp's preparation and flight. */
	private fun tickTravel(client: Minecraft, player: LocalPlayer) {
		val trip = trip ?: return
		val follower = follower ?: return
		val motion = player.deltaMovement
		val friction = frictionUnder(player)
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction)
		remaining = trip.path.length - steer.progress
		if (step.isLanding) return tickFlight(client, player, trip, steer, friction)
		if (movesChanged) {
			movesChanged = false
			return replan(player, "attributes changed")
		}
		if (!onTheWay(player, trip, follower, steer, friction)) return
		if (falls.depth > physics.maxDrop && steering.lost) {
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
			if (trip.path.ownAt < trip.path.cells.size) return atMove(player, trip, steer)
			cancelHop("arrived")
			endOfWay(player, "arrived")
			return false
		}
		if (joinLeap(player, trip, follower, steer, friction)) return false
		val expectedFeet = follower.path.lowestGround(follower.segment)
		if (tick >= replanWaitUntil) {
			if (player.onGround() && player.y < expectedFeet - FALL_DEPTH) {
				trip.falls++
				replan(player, "fell to ${fmt(player.y)} (path ${fmt(expectedFeet)})")
				return false
			}
			val offLimit = when {
				steer.clear -> OFF_PATH_CLEAR
				friction > WalkFollower.NORMAL_FRICTION + 0.01 -> OFF_PATH_SLIPPERY
				else -> OFF_PATH
			}
			if (steer.offPath > offLimit && player.onGround()) {
				trip.offPaths++
				replan(player, "off the path by ${fmt(steer.offPath)}")
				return false
			}
		}
		val held = WalkRescue.held(liveCells, player.x, player.y, player.z)
		val turns = !aimYaw.isNaN() && abs(Mth.wrapDegrees(aimYaw - player.yRot)) > TURNING || steering.waits
		val stands = rescue.stands(steer.progress, player.y, held, standsForHop || falls.depth > physics.maxDrop, WalkKeys.anyMovement, turns)
		val hurt = player.health < lastHealth && rescue.hurts(tick) && rescue.standing > BUMP_JUMP_TICKS
		lastHealth = player.health
		if (stands || hurt) {
			cancelHop("stalled")
			stalled(player, steer, hurt)
			return false
		}
		val planned = trip.path.length * ticksPerBlock() * 2.5 + TRIP_SLACK_TICKS
		val since = if (trip.inLegs) tick - legStartTick else tick - trip.startTick - trip.heldTicks
		if (since > planned + (trip.replans + trip.warps + trip.warpFails) * TRIP_SLACK_TICKS) {
			replan(player, "trip over its time (${since}t)")
			return false
		}
		return true
	}

	// ── Climbs and leaps ────────────────────────────────────────────────

	private fun climbs(cells: WarpCells): WalkClimb? = if (options.climbs) WalkClimb(cells, physics) else null

	private fun leaps(cells: WarpCells): WalkLeap? = if (options.leaps) WalkLeap(cells, physics) else null

	private fun onRung(player: LocalPlayer): Boolean = WalkClimb.climbs(liveCells, Mth.floor(player.x), Mth.floor(player.y), Mth.floor(player.z))

	/** The feet stand where a climb or leap begins: false once they are on it (or plan again), true while a warp past a climb is tried. */
	private fun atMove(player: LocalPlayer, trip: Trip, steer: WalkFollower.Steer): Boolean {
		val leap = isLeap(trip)
		if (launch != null || (!leap && tick >= nextHopCheck && hopPast(player, steer.progress, "past a climb"))) return true
		beginMove(player, trip, if (leap) leapDrive(trip) else climbDrive(trip))
		return false
	}

	private fun isLeap(trip: Trip): Boolean = trip.path.kindAt(trip.path.ownAt) == WalkLeap.LEAP

	private fun climbDrive(trip: Trip): ClimbDrive? {
		val to = trip.path.ownAt
		return climbs(liveCells)?.between(trip.path.cells[to - 1], trip.path.cells[to])?.let { ClimbDrive(liveCells, it, random) }
	}

	private fun leapDrive(trip: Trip): LeapDrive? {
		val to = trip.path.ownAt
		val leaps = leaps(liveCells) ?: return null
		val leap = leaps.between(trip.path.cells[to - 1], trip.path.cells[to]) ?: return null
		return if (leaps.flies(leap) { it in trip.path.cells }) LeapDrive(liveCells, leap, physics, random) else null
	}

	/** Near the end of the walk to a leap the feet go over into it as they run ([LeapDrive.joins]). */
	private fun joinLeap(player: LocalPlayer, trip: Trip, follower: WalkFollower, steer: WalkFollower.Steer, friction: Double): Boolean {
		if (launch != null || trip.path.ownAt == trip.path.cells.size || !isLeap(trip)) return false
		if (follower.path.length - steer.progress > LEAP_AHEAD || !player.onGround()) return false
		val leap = leapAhead ?: leapDrive(trip)?.also { leapAhead = it } ?: return false
		val motion = player.deltaMovement
		if (!leap.joins(player.x, player.y, player.z, motion.x, motion.y, motion.z, player.yRot, true, friction)) return false
		beginMove(player, trip, leap)
		return true
	}

	/** From this tick on [next] has the keys; null: the blocks are not as planned. */
	private fun beginMove(player: LocalPlayer, trip: Trip, next: MoveDrive?) {
		val to = trip.path.ownAt
		val name = moveName(trip)
		if (next == null) {
			state.banned.add(WalkSearch.edgeKey(trip.path.cells[to - 1], trip.path.cells[to]))
			return replan(player, "the $name at ${short(trip.path.cells[to - 1])} is not as planned")
		}
		drive = next
		leapAhead = null
		state.phase = Phase.MOVING
		log("${name.uppercase()} ${short(trip.path.cells[to - 1])} -> ${short(trip.path.cells[to])}")
		listener?.invoke(Event(name.uppercase(), trip, "start ${short(trip.path.cells[to])}"))
		pressMove(player, next)
	}

	private fun moveName(trip: Trip): String = if (isLeap(trip)) "leap" else "climb"

	private fun pressMove(player: LocalPlayer, drive: MoveDrive) {
		val motion = player.deltaMovement
		drive.press(player.x, player.y, player.z, motion.x, motion.y, motion.z, player.yRot, player.onGround(), frictionUnder(player))
		WalkKeys.forward = drive.forward > 0
		WalkKeys.back = drive.forward < 0
		WalkKeys.left = drive.left > 0
		WalkKeys.right = drive.left < 0
		WalkKeys.sprint = drive.sprint
		WalkKeys.jump = drive.jump
		holdEdge(drive.sneak)
		HumanRotation.setTarget(player, drive.yaw, drive.pitch, pace = WALK_PACE)
	}

	private fun tickMove(client: Minecraft, player: LocalPlayer) {
		val trip = trip ?: return
		val current = drive ?: return
		pressMove(player, current)
		if (!current.isDone && !current.hasFailed) return
		drive = null
		val to = trip.path.ownAt
		val name = moveName(trip)
		if (current.isDone) {
			listener?.invoke(Event(name.uppercase(), trip, "done"))
			trip.path = trip.path.tail(liveCells, to)
			if (trip.path.cells.size == 1) return endOfWay(player, "a $name onto the spot")
			beginWalk(trip.path)
			// The run goes on with this tick.
			return tickTravel(client, player)
		}
		trip.stalls++
		listener?.invoke(Event(name.uppercase(), trip, "failed ${current.failure}"))
		state.banned.add(WalkSearch.edgeKey(trip.path.cells[to - 1], trip.path.cells[to]))
		// Off the rungs it may take a while until the feet stand and the plan can start.
		state.phase = Phase.REPLANNING
		replan(player, "the $name failed: ${current.failure}")
	}

	// ── Warp ────────────────────────────────────────────────────────────

	/**
	 * What the walk may teleport with, read from the hotbar and the action bar every [GEAR_TICKS] at most: the Aspect of the
	 * Void or End ([AotvItems.findAotv], one with Etherwarp first) for an etherwarp when it has Etherwarp and there is mana
	 * for one, and for an instant transmission when there is mana for that (unknown mana tries, a refusal then pauses the
	 * warps). Null: the walk goes on on foot.
	 */
	private fun currentGear(): WarpGear? {
		if (tick - gearTick >= GEAR_TICKS || tick < gearTick) {
			gearTick = tick
			gear = readGear()
		}
		return gear
	}

	private fun readGear(): WarpGear? {
		if (!options.warps) return noGear("warps are off: walking")
		val aotv = Minecraft.getInstance().player?.let(AotvItems::findAotv) ?: return noGear("no Aspect of the Void or End in the hotbar: walking")
		val mana = AotvMana.currentMana()
		val etherwarp = aotv.etherwarp && mana !in 0 until aotv.etherwarpManaCost
		if (mana in 0 until aotv.transmissionManaCost && !etherwarp) {
			return noGear("$mana mana is not enough for a transmission (${aotv.transmissionManaCost}): walking")
		}
		noteGear(
			when {
				etherwarp -> "etherwarps and transmissions"
				aotv.etherwarp -> "$mana mana: transmissions only until an etherwarp's ${aotv.etherwarpManaCost}"
				else -> "no Etherwarp on the Aspect: transmissions only"
			},
		)
		val transmission = mana !in 0 until aotv.transmissionManaCost
		return WarpGear(if (etherwarp) aotv.slot else -1, aotv.etherwarpRange, if (transmission) aotv.slot else -1, aotv.transmissionRange)
	}

	private fun noGear(note: String): WarpGear? {
		noteGear(note)
		return null
	}

	/** Logs what the walk may teleport with (or why it goes on foot) once per change. */
	private fun noteGear(note: String) {
		if (note == gearNote) return
		gearNote = note
		log("WARP GEAR $note")
	}

	private fun pace(): HopScan.Pace = HopScan.Pace(ticksPerBlock(), flightTicks + ETHERWARP_OVERHEAD_TICKS, flightTicks + TRANSMISSION_OVERHEAD_TICKS)

	/** On the run: one more look ahead for a warp, and its preparation once the feet are close enough to its launch point. */
	private fun planHop(player: LocalPlayer, steer: WalkFollower.Steer) {
		if (tick < nextHopCheck || !player.onGround()) return
		val gear = currentGear() ?: return
		val path = trip?.path ?: return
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
		// With a target beside or behind the way the feet run up to its launch point and slide to a stop there while the view turns.
		val prepare = if (aside(path, best.arc, rotation[0])) SLIDE_TICKS else HopScan.prepareTicks(held, HopScan.turn(player.yRot, player.xRot, rotation[0], rotation[1]), !best.hop.isTransmission)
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
		val ticks = if (aside(path, launch.arc, rotation[0])) 0.0 else HopScan.prepareTicks(held, HopScan.turn(player.yRot, player.xRot, rotation[0], rotation[1]), etherwarp = false)
		return launch.arc - progress >= ticks * speed - LATE_BLOCKS
	}

	/** From arc length [arc] of [path] a view of [yaw] is so far off the way that nobody runs on along it ([WalkSteering]). */
	private fun aside(path: WalkPath, arc: Double, yaw: Float): Boolean {
		val from = (arc - APPROACH_BLOCKS).coerceAtLeast(0.0)
		path.pointAt(from, point)
		val x = point[0]
		val z = point[2]
		path.pointAt(from + APPROACH_BLOCKS, point)
		return abs(Mth.wrapDegrees(yaw - EtherwarpRays.yawOf(point[0] - x, point[2] - z))) > WalkSteering.BESIDE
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
		val path = trip?.path ?: return
		launch = found
		val slot = if (hop.isTransmission) gear.transmissionSlot else gear.slot
		val range = if (hop.isTransmission) gear.transmissionRange else gear.range
		step.beginRunning(slot, hop.target, hop.landing, range, aim, hop.isTransmission, TURN_PACE_MIN + random.nextFloat() * TURN_PACE_SPREAD) { cell ->
			landingIndex(path, cell)?.let { path.cellArc(it) - rescue.progress >= MIN_LANDING_GAIN } == true
		}
		beganHop(found, note)
	}

	private fun beganHop(found: HopScan.Launch, note: String) {
		val hop = found.hop
		val path = trip?.path ?: return
		state.phase = Phase.WARPING
		val kind = if (hop.isTransmission) "TRANSMISSION" else "HOP"
		log(
			"$kind onto ${short(hop.target)} landing ${short(hop.landing)} (path cell ${hop.pathIndex}/${path.cells.size - 1}) saves ${fmt(hop.saved)} blocks, " +
				"${fmt(hop.distance)} away, from ${fmt(found.arc)} at ${fmt(rescue.progress)}, $note",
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

	/** The feet stand for the warp: it is clicked standing, or the creep did not get it into sight. */
	private val standsForHop: Boolean get() = hopsOut || step.wantsStand

	/** The warp before its click ([EtherwarpStep] turns and clicks); passed its launch point without one, it is dropped. */
	private fun prepareHop(client: Minecraft, player: LocalPlayer, trip: Trip, steer: WalkFollower.Steer) {
		val current = launch ?: return
		if (steer.progress > current.arc + if (current.hop.isTransmission) TRANSMISSION_MISSED_BLOCKS else MISSED_BLOCKS) {
			// Never in sight on the way: another target next time. A transmission only came too late for this one.
			if (!current.hop.isTransmission) badWarpTargets.add(current.hop.target)
			return cancelHop("missed ${fmt(steer.progress - current.arc)} blocks past its launch point (${step.statusLine()})")
		}
		if (step.misses > NO_HIT_TICKS) {
			badWarpTargets.add(current.hop.target)
			// The feet go on first, or they would stand here for one target after the other.
			nextHopCheck = tick + HOP_FAILED_PAUSE_TICKS
			return cancelHop("no hit from where the feet stand (${step.statusLine()})")
		}
		step.atLaunch = steer.progress > current.arc - LAUNCH_SLOWDOWN || steering.waits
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
			Next(rest, HopScan(liveCells, rest), follow(rest)).also { next = it }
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
		val x = point[0]
		val y = point[1]
		val z = point[2]
		if (aim != null) {
			val eyeHeight = if (next.launch?.hop?.isTransmission == false) EtherwarpRays.SNEAK_EYE_HEIGHT else EtherwarpRays.STAND_EYE_HEIGHT
			val rotation = EtherwarpRays.rotationTo(x, y + eyeHeight, z, aim[0], aim[1], aim[2])
			HumanRotation.setTarget(player, rotation[0], rotation[1], pace = TURN_PACE_MIN)
		} else {
			// Where the walk from the landing cell looks: it goes on at once then.
			steerCamera(player, next.follower.update(x, y, z, 0.0, 0.0, onGround = true), x, z)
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
		hopsOut = false
		next = null
		// The mana or the item may be gone since the next warp was planned: then it is on foot, without its sneak.
		val gear = gear?.takeIf { follow != null && (if (follow.hop.isTransmission) it.transmissionSlot else it.slot) >= 0 }
		val chained = follow != null && aim != null && gear != null && rest.cells.size > 1
		step.finish(keepCamera = true, keepSneak = chained && !follow.hop.isTransmission)
		if (rest.cells.size == 1) {
			return endOfWay(player, "warped onto the spot")
		}
		beginWalk(rest, after?.follower)
		rescue.landed()
		scan = after?.scan
		if (chained) startHop(follow, aim, gear, "chained")
	}

	private fun failed(player: LocalPlayer, trip: Trip, current: HopScan.Launch, result: EtherwarpStep.Result.Failed) {
		dropHop(keepCamera = true)
		state.phase = Phase.WALKING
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
		if (result.surprise) return fail(Failure.FOREIGN_TELEPORT, result.reason, "teleported")
		if (result.elsewhere) {
			// The warp went a little off its cell: the walk plans on from where it landed.
			warpLanded(HotbarSwapGuard.currentTick())
			falls.reset()
			replan(player, "the warp landed off its cell")
			return
		}
		// On foot along the same path (leaving it replans as usual).
		rescue.begin()
		nextHopCheck = tick + if (result.refused) HOP_REFUSED_PAUSE_TICKS else HOP_FAILED_PAUSE_TICKS
	}

	/** Gives a warp up before its click (another plan, an arrival, never in sight); one in flight stays. */
	private fun cancelHop(reason: String) {
		val current = launch ?: return
		if (step.isLanding) return
		dropHop(keepCamera = true)
		state.phase = Phase.WALKING
		log("HOP cancelled: $reason")
		listener?.invoke(Event(warpEvent(current.hop), trip, "cancelled $reason"))
	}

	private fun dropHop(keepCamera: Boolean = false) {
		step.finish(keepCamera)
		// The step lets go of its own sneak; one that holds the feet at an edge stays.
		if (edgeSneak) AutomationInput.sneak = true
		launch = null
		hopsOut = false
		next = null
	}

	/** The camera at the point ahead on the path the feet at ([x], [z]) head for, looking slightly down at the ground beyond it. */
	private fun steerCamera(player: LocalPlayer, steer: WalkFollower.Steer, x: Double = player.x, z: Double = player.z) {
		val dx = steer.lookX - x
		val dz = steer.lookZ - z
		// Close to the end the direction to it means nothing any more: the camera keeps the last one.
		val yaw = if (sqrt(dx * dx + dz * dz) > MIN_LOOK_DISTANCE || aimYaw.isNaN()) EtherwarpRays.yawOf(dx, dz) else aimYaw
		val down = steer.groundY + WalkCells.EYE_HEIGHT - (steer.lookY + lookHeight)
		aimCamera(player, yaw, Math.toDegrees(atan2(down, steer.lookDistance)).toFloat())
	}

	private fun aimCamera(player: LocalPlayer, yaw: Float, pitch: Float) {
		aimYaw = yaw
		// The feet wait for a turn onto another way ([WalkSteering]): it is a quick one.
		val turn = abs(Mth.wrapDegrees(yaw - player.yRot))
		val pace = if (turn > QUICK_TURN) QUICK_PACE + random.nextFloat() * QUICK_PACE_SPREAD else WALK_PACE
		HumanRotation.setTarget(player, yaw, pitch.coerceIn(MIN_WALK_PITCH, MAX_WALK_PITCH), track = true, slack = HumanRotation.WALK_SLACK, pace = pace)
	}

	private fun readBody(player: LocalPlayer, friction: Double) {
		body.read(player, physics, friction, falls.depth, HumanRotation.yawSpeed, if (HumanRotation.isActive) HumanRotation.targetYaw else Float.NaN)
	}

	private fun steerKeys(player: LocalPlayer, steer: WalkFollower.Steer, friction: Double = frictionUnder(player), release: Boolean = standsForHop) {
		readBody(player, friction)
		steering.update(steer, body, release, aims = launch != null)
		WalkKeys.forward = steering.forward > 0
		WalkKeys.back = steering.forward < 0
		WalkKeys.left = steering.left > 0
		WalkKeys.right = steering.left < 0
		WalkKeys.sprint = steering.sprint
		// Jump at a planned step, or once when the feet push against an unplanned lip for a few ticks and nothing else gets over it.
		val bump = !release && !steering.sneak && !steering.waits && player.horizontalCollision && player.onGround() && rescue.standing in BUMP_JUMP_TICKS + 1..BUMP_JUMP_TICKS + 2 &&
			!body.waitsForAutostep &&
			WalkRescue.onlyJumps(liveCells, player.x, player.y, player.z, steer.targetX - player.x, steer.targetZ - player.z, physics.stepHeight, physics.jumpReach)
		WalkKeys.jump = steering.jump || bump
		holdEdge(steering.sneak)
	}

	/** Keys up while the way is planned: the run slides on, held at an edge as on the walk. */
	private fun coast(player: LocalPlayer) {
		WalkKeys.release()
		val speed = player.deltaMovement.horizontalDistance()
		if (speed < STILL_SPEED) {
			// Feet that sneak at an edge hold it to the very end of the slide: its last hundredth of a block may lead over it.
			if (speed < AT_REST_SPEED) holdEdge(false)
			return
		}
		steerKeys(player, idle, release = true)
	}

	/** Sneak at an edge, beside the warp step's own ([EtherwarpStep.holdsSneak]). */
	private fun holdEdge(hold: Boolean) {
		if (!hold && !edgeSneak) return
		edgeSneak = hold
		AutomationInput.sneak = hold || step.holdsSneak
	}

	/** The feet get no further ([WalkRescue.stands]), or something here [hurts] them: there already, a player in the way, or stuck. */
	private fun stalled(player: LocalPlayer, steer: WalkFollower.Steer, hurts: Boolean) {
		val trip = trip ?: return
		val path = follower?.path
		if (path != null && steer.segment == path.waypoints.size - 1 && path.segmentKind(steer.segment) == WalkCells.WALK) {
			val dx = path.pointX(steer.segment) - player.x
			val dz = path.pointZ(steer.segment) - player.z
			if (sqrt(dx * dx + dz * dz) < CLOSE_ENOUGH && abs(player.y - path.pointFeet(steer.segment)) < 0.6 && player.onGround()) {
				if (trip.path.ownAt == trip.path.cells.size) return endOfWay(player, "close enough, ${fmt(sqrt(dx * dx + dz * dz))} from the spot")
				if (standingCell(player) == path.end) {
					atMove(player, trip, steer)
					return
				}
			}
		}
		val at = "at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)} towards segment ${steer.segment}"
		val level = Minecraft.getInstance().level
		if (level != null && playerAhead(player, level, steer)) {
			listener?.invoke(Event("PLAYER", trip, at))
			lookForPlayers(player, level)
			planCells = cellsAroundPlayers
			// The way around them once; when the feet still press against them, out of there like out of any other stall.
			if (state.heldUp(player.x, player.z)) {
				trip.stalls++
				replan(player, "a player in the way $at")
				return
			}
		}
		free(player, at, steer, hurts = hurts)
	}

	/**
	 * The next step out of here ([WalkRescue.next]): on the feet ([tickRescue]), by a warp along the way, by `/warp`, or the
	 * alarm. The next plans avoid what the feet stalled on. [hurts]: something here does, a warp comes first. [onlyWarps]: the
	 * feet get nowhere from here.
	 */
	private fun free(player: LocalPlayer, at: String, steer: WalkFollower.Steer?, hurts: Boolean = false, onlyWarps: Boolean = false) {
		val trip = trip ?: return
		val stalls = state.stalled(at)
		val left = if (trip.inLegs) state.goal?.distance(player.x, player.y, player.z) ?: 0.0 else remaining
		// Along the way, not to the steering point: that one jumps to and fro when the feet stutter.
		val path = follower?.path?.takeIf { steer != null }
		path?.pointAt((steer?.progress ?: 0.0) + STALL_LOOK, point)
		val dx = if (path != null) point[0] - player.x else 0.0
		val dz = if (path != null) point[2] - player.z else 0.0
		WalkKeys.release()
		backOnWay = false
		val way = rescue.next(liveCells, tick, player.x, player.y, player.z, dx, dz, left, { steer != null && hopPast(player, steer.progress, "out of a stall") }, ::warpOut, hurts, onlyWarps)
		if (steer != null) follower?.let { rescue.ban(it.path, steer.segment, player.x, player.z, standingCell(player)) }
		log("STALL $stalls $at: $way")
		when (way) {
			WalkRescue.Step.BACK_OFF, WalkRescue.Step.STEP_ASIDE, WalkRescue.Step.JUMP -> {
				trip.backOffs++
				rescueCoast = 0
				state.phase = Phase.RESCUING
			}
			WalkRescue.Step.HOP, WalkRescue.Step.WARP -> Unit
			WalkRescue.Step.ALARM -> fail(Failure.STUCK, "stalled $stalls times, last $at", "stuck")
		}
	}

	/** The keys of the step out of a stall, then a coast held at an edge, then the way is planned again from where the feet are. */
	private fun tickRescue(player: LocalPlayer) {
		readBody(player, frictionUnder(player))
		if (rescueCoast == 0 && rescue.tick(liveCells, body)) {
			WalkKeys.forward = rescue.forward > 0
			WalkKeys.back = rescue.forward < 0
			WalkKeys.left = rescue.left > 0
			WalkKeys.right = rescue.left < 0
			WalkKeys.sprint = false
			WalkKeys.jump = rescue.jump
			return holdEdge(rescue.sneak)
		}
		coast(player)
		if (!player.onGround() && ++rescueCoast < RESCUE_COAST_TICKS) return
		rescueCoast = 0
		beganFrom?.let {
			beganFrom = null
			WalkKeys.release()
			state.phase = it
			return
		}
		// Without a way yet (the trip began beside any walkable cell) it is still to be planned.
		state.phase = if (follower != null) Phase.WALKING else Phase.REPLANNING
		replan(player, AFTER_STALL, leg = follower == null, rescued = true)
	}

	/** Past a stall or a climb by the AOTV: standing, onto the furthest cell of the way it reaches from here. */
	private fun hopPast(player: LocalPlayer, progress: Double, note: String): Boolean {
		val path = trip?.path?.takeIf { follower != null } ?: return false
		val gear = currentGear() ?: return false
		val from = path.cellAt(progress)
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val skip = badWarpTargets::contains
		val hop = (if (gear.slot >= 0) EtherwarpHops.find(liveCells, player.x, eyeY, player.z, path, from, gear.range, HOP_OUT_BLOCKS, skip = skip) else null)
			?: (if (gear.transmissionSlot >= 0) EtherwarpHops.findTransmission(liveCells, player.x, player.y, player.z, path, from, gear.transmissionRange, HOP_OUT_BLOCKS, skip = skip) else null)
			?: return false
		val found = HopScan.Launch(hop, progress, path.cellArc(hop.pathIndex))
		launch = found
		hopsOut = true
		step.begin(
			if (hop.isTransmission) gear.transmissionSlot else gear.slot, hop.target, hop.landing, if (hop.isTransmission) gear.transmissionRange else gear.range, hop.aimPoint,
		)
		beganHop(found, note)
		return true
	}

	/**
	 * The place of the `/warp` on the same island as the last way out ([TripWarp.stuck], [WalkRescue.warpedOut] once it came):
	 * true when one was sent. There is none yet, so [WalkRescue] goes through its steps a second time and then gives up.
	 */
	private fun warpOut(): Boolean = false

	/**
	 * Plans again from the feet to the goal, or the next [leg] towards it; the search runs in slices over the next ticks
	 * ([tickReplan]) with the keys released. [rescued]: after a step out of a stall, which has its own end.
	 */
	private fun replan(player: LocalPlayer, reason: String, leg: Boolean = false, rescued: Boolean = false) {
		cancelHop(reason)
		val start = standingCell(player) ?: return offTheMap(player, reason)
		if (leg) {
			state.leg(reason)
		} else if (!state.replan(reason, tick, rescued)) {
			return failed()
		}
		val level = Minecraft.getInstance().level ?: return
		replanner = planner(start, player, level)
		replanReason = reason
		WalkKeys.release()
	}

	/**
	 * No plan can start here. In the air the walk goes on a little until the feet stand; on an odd block (a fence, a head, in a
	 * cauldron) they go straight to the nearest walkable cell. When neither helps only a warp does.
	 */
	private fun offTheMap(player: LocalPlayer, reason: String) {
		if ((player.onGround() || !onRung(player)) && !state.waitForGround()) return free(player, "off any walkable cell ($reason)", null, onlyWarps = true)
		if (player.onGround() && rescue.toKnownCell(liveCells, player.x, player.y, player.z, physics.maxDrop)) {
			log("REPLAN ($reason): not on a walkable cell, to the nearest one")
			WalkKeys.activate()
			rescueCoast = 0
			state.phase = Phase.RESCUING
			return
		}
		replanWaitUntil = tick + REPLAN_WAIT_TICKS
		log("REPLAN ($reason): not on a walkable cell, waiting")
	}

	private fun planner(start: Long, player: LocalPlayer, level: ClientLevel): WalkSearch = WalkSearch(
		planCells, start, maxNodes = REPLAN_NODES, bannedEdges = state.banned, floorCost = floorCost(level), physics = physics, goals = state.goal?.cells ?: LongSets.EMPTY_SET,
		climbs = climbs(planCells), leaps = leaps(planCells),
	)

	private fun tickReplan(player: LocalPlayer, level: ClientLevel) {
		val trip = trip ?: return
		val planner = replanner ?: return
		if (planner.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return
		replanner = null
		// In legs it goes as far as the loaded world lets it: the partial path towards the goal is the next leg.
		var raw = if (planner.found || trip.inLegs) planner.partialPath()?.takeIf { it.cells.size > 1 || planner.found } else null
		if (raw == null && planCells === cellsAroundPlayers) {
			// No way around the player: straight on, they may move.
			planCells = liveCells
			replanner = planner(planner.start, player, level)
			return
		}
		// Around what the feet stalled on leads no way, or only one that gets no nearer: through it once more, at a price.
		if (!planner.found && (raw == null || !getsNearer(planner.start, raw.cells.last())) && rescue.giveIn()) {
			replanner = planner(planner.start, player, level)
			return
		}
		if (raw == null && replanReason == AFTER_STALL && !backOnWay &&
			follower?.let { rescue.toWay(liveCells, it.path, rescue.progress, planner.start, player.x, player.y, player.z, physics.maxDrop) } == true
		) {
			log("REPLAN ($replanReason): no way begins at ${short(planner.start)}, back onto the last one")
			backOnWay = true
			rescueCoast = 0
			WalkKeys.activate()
			state.phase = Phase.RESCUING
			return
		}
		if (raw == null) return fail(Failure.NO_WAY, "no way to ${state.label} from ${short(planner.start)} ($replanReason)")
		// The feet stand and coast at the end of a leg while the next one is planned: not in or beside fire or lava.
		if (!planner.found && state.goal?.contains(raw.cells.last()) != true) {
			raw = raw.endAwayFromHarm(planCells) ?: run {
				// Only here it is safe: a leg that got nowhere.
				log("REPLAN ($replanReason): fire or lava all along the way, staying")
				trip.path = standing(planner.start)
				return endOfWay(player, "already there")
			}
		}
		val path = WalkPath.smooth(planCells, raw)
		trip.path = path
		log("REPLAN ($replanReason): ${path.cells.size} cells, ${fmt(path.length)} blocks${if (planner.found) "" else " (a leg towards the goal)"}")
		legStartTick = tick
		beginWalk(path)
	}

	/** Gives the goal up; the caller decides what happens next. */
	private fun fail(failure: Failure, text: String, outcome: String = "gave up") {
		state.fail(failure, text, tick, outcome)
		failed()
	}

	private fun failed() {
		letGo(travelling = true)
		rest()
		log("${if (failure == Failure.NO_WAY || failure == Failure.STUCK) "GIVE UP" else "STOP"}: $failureText")
	}

	private fun arrive(reason: String) {
		rest()
		log("ARRIVED ($reason)")
	}

	/** Friction of the block vanilla takes the ground friction from (0.6 for most blocks, 0.98 for ice). */
	private fun frictionUnder(player: LocalPlayer): Double =
		player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble()

	/**
	 * Search price of a floor of ice (feet cell above it): a slide is harder to steer, so stone wins at a similar length; and
	 * of a cell the feet stalled at ([WalkRescue.price]).
	 */
	private fun floorCost(level: ClientLevel): (Int, Int, Int) -> Double {
		val mutable = BlockPos.MutableBlockPos()
		val blocksPerTick = 1.0 / ticksPerBlock()
		return { x, y, z ->
			val ice = level.getBlockState(mutable.set(x, y - 1, z)).block.friction > WalkFollower.NORMAL_FRICTION + 0.01
			(if (ice) SLIPPERY_FLOOR_COST else 0.0) + rescue.price(x, y, z) * blocksPerTick
		}
	}

	/** A leg between these feet cells brings the goal nearer, as [TravelState.endOfWay] wants it. */
	private fun getsNearer(from: Long, to: Long): Boolean {
		val goal = state.goal ?: return false
		fun left(cell: Long): Double = goal.distance(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5)
		return left(to) <= left(from) - TravelState.LEG_PROGRESS
	}

	private fun standingCell(player: LocalPlayer): Long? = WalkCells.standingCell(liveCells, player.x, player.y, player.z)

	private var runSpeed = WalkPhysics.VANILLA.runSpeed

	/** Walking ticks per block: sprinting speed from the movement-speed attribute, with some slack for turns. */
	fun ticksPerBlock(): Double {
		Minecraft.getInstance().player?.let { runSpeed = WalkPhysics.read(it).runSpeed }
		return WALK_SLACK_FACTOR / runSpeed.coerceAtLeast(0.05)
	}

	fun statusLine(): String {
		val trip = trip
		return "phase=$phase trips=${state.tripCount} trip=${trip?.let { "#${it.id} ${short(it.from)}->${short(it.spot)} ${it.outcome.ifEmpty { "running" }} stalls=${it.stalls} replans=${it.replans}${if (it.inLegs) " legs=${it.legs}" else ""}" } ?: "none"} " +
			"banned=${state.banned.size} autostep=${if (autostep.available) "on" else "off"} planning(${physics.statusText()})"
	}

	companion object {
		const val WALK_SLACK_FACTOR = 1.15

		const val SEARCH_SLICE = 3_000
		/** Waited this long for a walkable cell under the feet before a survey or a trip begins. */
		const val GROUND_WAIT_TICKS = 70
		/** So many of them until the feet stand on an odd block for sure. */
		private const val ODD_BLOCK_WAITS = 20

		const val BUMP_JUMP_TICKS = 6
		private const val AFTER_STALL = "after a stall"
		/** After a step out of a stall the feet land and slide at most this long before the next plan. */
		private const val RESCUE_COAST_TICKS = 12
		/** A warp out of a stall is worth it from this many blocks of way on. */
		private const val HOP_OUT_BLOCKS = 4.0
		/** The run may go over into a leap this many blocks before its start. */
		private const val LEAP_AHEAD = 6.0
		/** Where the way goes from a stall: its point this far on. */
		private const val STALL_LOOK = 1.5
		const val OFF_PATH = 1.6
		const val OFF_PATH_SLIPPERY = 2.6
		/** With a straight walkable line onto the path ahead (a cut corner, a landing beside it). */
		const val OFF_PATH_CLEAR = 4.0
		const val CLOSE_ENOUGH = 1.3
		/** A stall with another player's hitbox this close ahead (blocks) is theirs. */
		const val PLAYER_AHEAD = 0.8
		const val SLIPPERY_FLOOR_COST = 0.4
		const val REPLAN_WAIT_TICKS = 10L
		const val FALL_DEPTH = 1.5
		const val TRIP_SLACK_TICKS = 100.0
		const val REPLAN_NODES = 40_000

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
		/** Before a launch with the target beside the way: the run until the view has left the way, and its slide. */
		private const val SLIDE_TICKS = 4.5
		/** The way before a launch point that says where the feet come from. */
		private const val APPROACH_BLOCKS = 2.5
		/** After this many [EtherwarpStep.misses] a warp will not hit from where the feet stand. */
		private const val NO_HIT_TICKS = 10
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
		private const val TURN_PACE_MIN = 1.1f
		private const val TURN_PACE_SPREAD = 0.35f
		private const val WALK_PACE = 2.0f
		/** A turn beyond this (degrees) goes at a pace of its own, drawn from [QUICK_PACE] on. */
		private const val QUICK_TURN = 60.0f
		private const val QUICK_PACE = 1.5f
		private const val QUICK_PACE_SPREAD = 0.3f
		/** A move beyond this in one tick is a teleport, not walked. */
		private const val TELEPORT_STEP = 3.0
		/** Slower than this (blocks per tick) released feet stand. */
		private const val STILL_SPEED = 0.01
		/** And slower than this they do not move at all any more (vanilla drops a motion below 0.003). */
		private const val AT_REST_SPEED = 0.001
		/** After a warp that failed before its click, the next search waits this long. */
		private const val HOP_FAILED_PAUSE_TICKS = 5L
		/** After a refused warp (no mana, blocks in the way) no new one for a while. */
		const val HOP_REFUSED_PAUSE_TICKS = 100L
		/** The camera looks at a point this high over the ground ahead (drawn per walk), at least this far down. */
		private const val LOOK_POINT_MIN_HEIGHT = 0.4
		private const val LOOK_POINT_HEIGHTS = 0.5
		private const val MIN_WALK_PITCH = 4.0f
		private const val MAX_WALK_PITCH = 50.0f
		private const val MIN_LOOK_DISTANCE = 1.2
		/** With more than this (degrees) left to turn the feet may stand for the camera. */
		private const val TURNING = 20.0f

		private val UNKNOWN_CELLS = WarpCells { _, _, _ -> WarpBlocks.UNKNOWN_INFO }

		fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)
	}
}
