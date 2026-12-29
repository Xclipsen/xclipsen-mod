package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.tags.FluidTags
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Brings the player to a goal on foot and by warps (client thread), one per module. The module names the goal ([goTo], cheap
 * to repeat), calls [tick] every client tick and reads the [Status]; docs/travel.md shows the few lines it takes. [pause]
 * lets go while the player moves themselves or something else is to be done first, the goal again goes on; [stop] releases
 * everything. A module that picks its goal by the way there asks for a [survey] of the cells around the feet and hands it
 * to [goTo], so nothing is searched twice; until it decided, [hold] keeps the feet safe. What the module needs to know
 * beyond the status comes as an [Event] to [listener]; the rules of a trip are in [TravelState].
 *
 * - Planning: a grid search ([WalkSearch]) on a thread of its own ([TravelPlanner]), there within a few ticks. Only a trip
 *   that begins at rest waits for it. A goal outside the loaded world, or one no way leads to exactly, is walked leg by leg,
 *   as near to it as the search came; well before the end of a leg the way beyond it is searched from a cell ahead of the
 *   feet ([planNextLeg]) and joined to the old one there, so neither feet nor view notice ([goOn]). A new goal and a new
 *   plan on the run are taken up the same way.
 * - WALKING: [WalkFollower] steers along the smoothed path; the camera looks at a point 4 to 6 blocks ahead on it through
 *   [HumanRotation] (loose, tracked), the feet move with the nearest of the eight WASD directions from where the camera
 *   turns to ([WalkSteering]) through [WalkKeys]; sprint while the way ahead is clear, stairs and slopes up and down
 *   included, jump only at rises the body does not step up, release in time to coast into the end. Sneak goes down where the
 *   slide would leave the way.
 * - Ice: Glacite is packed ice, and so are many tunnel floors (friction 0.98: a run glides on for blocks). The follower
 *   gets the friction under the feet (slower runs, earlier release, no sprint there), the search prices floors of ice
 *   ([SLIPPERY_FLOOR_COST]) so paths keep to stone where it is no detour, and the path check allows more drift there.
 * - Water: a way leads through it where that is quicker than around it or than a warp over it ([WaterWay]), out of it when the
 *   feet fell in. [WaterSteering] has the keys while the body is [afloat][WaterSteering.afloat], which counts like standing.
 * - DIVING: to a goal on the ground under water the way goes over the surface to the spot above it; there the body sinks, and
 *   [Dive] stands it on the cell. [Status.ARRIVED] then lasts as long as the air ([airLeft], event AIR shortly before): the
 *   traveler goes up for more by itself and down again, RUNNING meanwhile. A push off the cell brings it back the same way.
 * - SURFACING: a goal given up with the head under water is FAILED only once the head is out of it, or as soon as the air
 *   does not last for that. A failsafe ([Failure.isFailsafe]) waits for nothing.
 * - WARPING: long ways are shortened by etherwarps and instant transmissions onto path cells further along, when
 *   [TravelOptions.warps] is on and the hotbar has an AOTV (in the Rift: an Aspect of the Leech, for detours only) and the
 *   mana ([currentGear]). While the feet run on, [HopScan]
 *   looks for the launch point ahead that brings the walk furthest; shortly before it the warp is prepared on the run
 *   ([EtherwarpStep.beginRunning]: AOTV in hand, camera on the target, sneak only right before an etherwarp's click) and
 *   clicked as soon as it hits. The feet stay on the path all the while. In flight the next hop is planned from the
 *   landing cell and the camera already turns to it ([Next]), so chained warps follow each other within ticks. Landed, the
 *   rest of the path is the way; turned down (blocks in the way, no mana, no teleport), the walk goes on and leaves that
 *   target alone for the trip; a warp that lands elsewhere along its own ray plans on from there; a foreign teleport ends
 *   the trip ([Failure.FOREIGN_TELEPORT]).
 * - Launch pads, portals and slime in no list ([PadGuard]) are walls for every search and every warp; near one the feet get
 *   their keys last from it ([press]), so no slide ends on it.
 * - `/warp` ([TripWarp], [TravelOptions.scrolls]): chosen when the trip's first way is there, sent while the feet are on it; landed,
 *   the same trip is planned anew. When nothing works any more, another one may be the way out ([scrollOut]).
 * - MOVING: a part of the way that is no walk; a [MoveDrive] has the keys and the camera until the feet stand at its other
 *   end. A ladder or vines ([WalkClimb], [ClimbDrive]) are walked up to like the end of a way, and an etherwarp to beyond them
 *   is tried first (most are taken on the run before, as the climb counts as a long way). A jump up or over a gap ([WalkLeap],
 *   [LeapDrive]) is taken from the run when the feet come along its line. One that fails is left out of the next plan. In the Rift
 *   the way itself may lead over one warp ([WalkWarp]), clicked standing where it begins or on the run before.
 * - Trouble: no progress along the path is a stall ([WalkRescue.stands]). Within [CLOSE_ENOUGH] of the end it is an
 *   arrival. Otherwise [WalkRescue] says what comes next: a step back, one aside, a warp, a jump, the `/warp` out, and then the goal is given
 *   up ([Failure.STUCK]). Feet that left the path (pushed, fell, slid) go back onto it, or on a new one when it is too far
 *   ([searchWay]); a trip far over its planned time replans too. A fall that no drop of the way planned ([falls]) goes to [listener] as FALL with a full
 *   report and the walk goes on from its landing, unless it is a bad one ([Failure.FALL], [WalkFalls.stopReason]).
 * - Other players count only when they are in the way: a stall against one plans the way around them ([PlayerCells]; event
 *   PLAYER), straight on when there is no way around.
 *
 * No packets of its own: vanilla moves the player from the key states.
 */
internal class Traveler(
	/** Whether [tick] steps [HumanRotation] itself; false when the caller (the mining engine) already does every tick. */
	private val stepsRotation: Boolean = true,
	/** Where the `/warp` of a trip goes out. */
	scrolls: WarpWorld = ClientWarpWorld,
	private val log: (String) -> Unit = {},
) {
	enum class Status { IDLE, RUNNING, ARRIVED, FAILED }

	/** Why a goal was given up; [isFailsafe]: a reason for a bot to stop with its alarm, not only to try another goal. */
	enum class Failure(val isFailsafe: Boolean = false) { NO_WAY, STUCK, FOREIGN_TELEPORT(true), FALL(true), LAVA(true) }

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
		/** Out of lava ([LavaEscape]), or standing right after that until nothing hurts any more. */
		LAVA(Status.RUNNING),
		/** Over the goal in the water: down to the ground, or up for air ([Dive]). */
		DIVING(Status.RUNNING),
		/** The goal is given up, but the head is under water: up to the air first. */
		SURFACING(Status.RUNNING),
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
		/** Planned leg by leg towards the goal, not on a known way to it (or no more: a new one only led to the border of the loaded world). */
		var inLegs: Boolean,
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
		/** `/warp`s taken on it ([TravelOptions.scrolls]). */
		var scrolls = 0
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
	/** False while the caller needs the feet on the ground soon: no sprint jump begins ([WalkPhysics.sprintJumps]). The way stays the same. */
	var sprintJumps = true
	var listener: ((Event) -> Unit)? = null

	private val state = TravelState({ goal, cell -> reaches(liveCells, goal, cell) }) { listener?.invoke(it) }
	val status: Status get() = state.status
	val phase: Phase get() = state.phase
	val trip: Trip? get() = state.trip
	val failure: Failure? get() = state.failure
	/** Why the goal was given up, for the player. */
	val failureText: String get() = state.failureText
	/** Given up with [Failure.NO_WAY] as nothing leads to the goal from anywhere around ([WalkSearch.pocket]), not only from where the feet are. */
	var isShutOff = false
		get() = field && failure == Failure.NO_WAY
		private set
	/** Given up with [Failure.NO_WAY] as the feet are shut in: all they get to is known, and it is little ([SHUT_IN_CELLS]). */
	var isShutIn = false
		get() = field && failure == Failure.NO_WAY
		private set

	/** Tick ([HotbarSwapGuard]) of the last warp click, for the caller's own-move window; -1 before. */
	val lastWarpClickTick: Long get() = step.clickTick
	private var lastWarpLandTick = Long.MIN_VALUE / 2
	/** The warp click whose teleport already came (or never will), so it explains no further one. */
	private var landedClickTick = -1L
	/** When the last warp landed, for the mana the action bar shows ([AotvMana.isBehind]). */
	private var landedMs = 0L

	/**
	 * A position jump at [tick] ([HotbarSwapGuard]) is the traveler's own warp: clicked and not landed yet, also when the
	 * walk gave the warp up meanwhile (a refusal line, a pause) and its teleport comes late ([TravelState.lateWarp]), or
	 * landed at most [TravelState.OWN_TELEPORT_GRACE_TICKS] ago. Any other jump stays the caller's failsafe's business.
	 */
	fun ownTeleport(tick: Long): Boolean =
		((phase == Phase.WARPING || phase == Phase.LAVA || phase == Phase.MOVING) && step.isLanding) || tick - lastWarpLandTick <= TravelState.OWN_TELEPORT_GRACE_TICKS ||
			(step.teleportsSinceClick <= 1 && TravelState.lateWarp(tick, step.clickTick, landedClickTick)) ||
			Minecraft.getInstance().player?.let { tripWarp.ownTeleport(it.x, it.y, it.z) } == true

	private fun warpLanded(tick: Long) {
		lastWarpLandTick = tick
		landedClickTick = step.clickTick
		landedMs = System.currentTimeMillis()
		if (countsMana) gearTick = Long.MIN_VALUE / 2
	}

	private var tick = 0L
	private var cells: WarpCells = UNKNOWN_CELLS
	private val liveCells = WarpCells { x, y, z -> cells.info(x, y, z) }

	/** The way and the survey being searched ([TravelPlanner]). */
	private var plan: Plan? = null
	private var survey: Survey? = null
	/** [goTo] named a goal nothing is planned to yet, and the finished survey its way comes from. */
	private var newGoal = false
	private var known: WalkSearch? = null
	/** Not before this tick the next leg is searched again ([planNextLeg]). */
	private var nextLegCheck = 0L

	private var follower: WalkFollower? = null
	private var replanWaitUntil = 0L
	private var groundWaits = 0
	private var riseTicks = 0
	/** Blocks per tick the feet get on at of late: up stairs less than on level ground. A new start or a landing counts on a full run. */
	private var recent = 1.0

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
	/** The transmissions along that, by the yaw the feet push with. */
	private var climbWarps: ClimbWarps? = null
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
	private var aimPitch = 0.0f
	private var legStartTick = 0L
	/** When the last climb or leap was over: the way from there on has its own time. */
	private var movedTick = 0L
	/** How far from the trip's goal the last way planned to it ends, NaN before the first, and on which cell ([turnsAgain]). */
	private var legEnd = Double.NaN
	private var legEndCell = 0L
	/** The cells other players' bodies cover, as walls in [cellsAroundPlayers] ([lookForPlayers]). */
	private val playerCells = PlayerCells()
	private val cellsAroundPlayers = playerCells.over(liveCells)
	/** The walk is planned around other players, once one held it up, until the next [hold]. */
	private var aroundPlayers = false

	/** The pads and portals of the world the feet are in, for the client's thread ([Sight] has its own), and that world with them as walls. */
	private var pads = PadGuard(null)
	private var offPads: WarpCells = liveCells
	private var padsLevel: ClientLevel? = null
	private var padsIsland = IslandType.NONE

	/** The keys, and sneak at an edge the path does not drop off ([edgeSneak]: held beside the warp step's own). */
	private val steering = WalkSteering(liveCells)
	private val body = WalkSteering.Body()
	private val idle = WalkFollower.Steer()
	private val swimming = WaterSteering(liveCells)
	/** How fast the player gets through water, read with [physics]. */
	private var water = LiquidPhysics(WalkPhysics.VANILLA_SPEED)
	private var wetSince = -1L
	private val air = AirGauge()
	/** The stay on the ground under water, from the surface over it on until something else is to be done. */
	private var dive: Dive? = null
	private var divePitch = 0.0f
	private var warned = false
	/** Ticks until the body on the ground under water goes up for air; null when it stands nowhere like that or has all the time. */
	val airLeft: Int? get() = dive?.takeIf { status == Status.ARRIVED && it.spare < Int.MAX_VALUE }?.spare?.toInt()
	private var edgeSneak = false
	/** How deep the feet fall now; the leaving of the ground is remembered for [fallReport]. */
	private val falls = WalkFalls()
	private var leftSegment = 0
	private var leftYaw = 0.0f
	private var leftAim = Float.NaN
	private var leftSpeed = 0.0

	/** The `/warp` of the trip ([TravelOptions.scrolls]), and whether its shortcut is still to be chosen. */
	private val tripWarp = TripWarp(scrolls, log = log)
	private var choosesScroll = false
	/** What the way out of being stuck was taken for. */
	private var trouble = ""

	/** A `/warp` is on its way: the teleport, maybe to another server of the island, is the traveler's own. */
	val isScrolling: Boolean get() = tripWarp.isSent

	private val step = EtherwarpStep { line -> log("WARP $line") }

	/** The way out of lava, since when it is on (-1 on dry ground), what it interrupted, and whether the trip goes on after it. */
	private val escape = LavaEscape({ x, y, z -> offPads.info(x, y, z) }, step, {
		warpLanded(HotbarSwapGuard.currentTick())
		readAotv() != null
	}, log)
	private var lavaTick = -1L
	private var interrupted: Phase? = null
	private val lavaGuard = LavaGuard()

	/** The warp being prepared or in flight, the search for the next one along the path, and the way after the landing. */
	private var launch: HopScan.Launch? = null
	/** [launch] is the way out of a stall: aimed and clicked standing. */
	private var hopsOut = false
	private var scan: HopScan? = null
	private var next: Next? = null
	/** Targets turned down in this trip, and the tick the next hop search may run. */
	private val badWarpTargets = LongOpenHashSet()
	private val safeWarpTargets = LongOpenHashSet()
	private var nextHopCheck = 0L
	private var gear: WarpGear? = null
	private var gearTick = Long.MIN_VALUE / 2
	/** There is none only because the mana is short right now, or not shown yet. */
	private var lacksMana = false
	/** What the walk may teleport with, or why it goes on foot. */
	var gearNote = ""
		private set
	/** Measured ticks from a warp's click to its landing (smoothed): what a warp costs. */
	private var flightTicks = ASSUMED_FLIGHT_TICKS
	private var movesChanged = false
	/** The next search is one for etherwarps ([looksForWarps]), and how many of these the trip had. */
	private var stranded: Stranded? = null
	private var warpLooks = 0
	/** Ticks the feet have stood at the start of a warp of the way ([waitsForWarp]). */
	private var warpWaits = 0
	/** The feet landed off the way ([trackFall]): it goes on from there with a new one. */
	private var fellBeside = false
	/** Drawn per walk: how far ahead the walk looks, and how high over the ground there. */
	private var lookAhead = WalkFollower.LOOK_AHEAD
	private var lookHeight = 0.7
	private val random = java.util.Random()
	private val point = DoubleArray(3)

	/** A way being searched from the cell [start]: the one under the feet, or one further on along their way ([ahead]). */
	private class Plan(
		val job: TravelPlanner.Job<Way>,
		val reason: String,
		val start: Long,
		val ahead: Boolean,
		/** The way under the feet does not do any more; false: this one only makes it longer. */
		val required: Boolean,
		val goal: TravelGoal,
		val aroundPlayers: Boolean,
		val since: Long,
		/** Blocks of the trip that lie behind the feet once they are at [start]. */
		val behind: Double,
		/** The way under the feet will do, and it is only taken up if it is clearly better ([lookForBetter]). */
		val isExtra: Boolean = false,
		/** It is a way by etherwarps, as none on foot leads on ([searchWarps]). */
		val stranded: Stranded? = null,
	)

	/** No way on foot leads on, as [text] says; [room]: the cells the feet are shut in ([Way.room]). Etherwarps go [range] blocks. [replans]: without one a way on foot is looked for again before the trip ends. */
	private class Stranded(val text: String, val room: LongSet?, val pocket: LongSet?, val range: Double, val replans: Boolean)

	/** What a search for a way found. */
	private class Way(
		/** To the goal, or as near to it as it goes; null when there is none, or when only its start is safe from harm ([stays]). */
		val path: WalkPath?,
		val found: Boolean,
		/** It ends where the loaded world does, and may go on there. */
		val leadsOn: Boolean,
		val stays: Boolean,
		val settled: Int,
		/** What it costs with the rest up to the goal when it [leadsOn] out of the loaded world ([WalkSearch.promise]). */
		val promise: Double? = null,
		/** Everything that can be reached is loaded, and the goal is not among it. */
		val nowhere: Boolean = false,
		/** All of that when it is so little that the feet are shut in ([SHUT_IN_CELLS]). */
		val room: LongSet? = null,
		/** What it costs from one of its cells on, when it was found in a hurry ([WalkSearch.isHurried]). */
		val rest: ((cell: Long) -> Double)? = null,
		/** No way leads to the goal but from these few cells around it ([WalkSearch.pocket]). */
		val pocket: LongSet? = null,
	)

	private class Survey(val maxBlocks: Double, val maxNodes: Int, val start: Long?, val isEnough: ((WalkSearch) -> Boolean)?, val look: (WalkSearch, WarpCells) -> Unit, val done: (WalkSearch?) -> Unit) {
		var job: TravelPlanner.Job<WalkSearch>? = null
	}

	/** Where a new plan begins, and what the feet do until it is there. */
	private enum class From {
		/** Under the feet, which stop: the old way is none any more. */
		FEET,

		/** Under the feet, which head on along the old way meanwhile. */
		RUN,

		/** A little ahead on the old way, which is right up to there. */
		AHEAD,
	}

	/** What comes after the warp in flight: the rest of the path from its landing cell, and the hop onto that. */
	private class Next(val rest: WalkPath, val scan: HopScan, val follower: WalkFollower) {
		var launch: HopScan.Launch? = null
		var aim: DoubleArray? = null
		/** The keys of the flight would take the feet off the ground there: they stay up until the landing. */
		var lets = false
	}

	// ── Control ─────────────────────────────────────────────────────────

	/**
	 * The goal to travel to: new, moved, or the same again (cheap to call every tick; [TravelState.goTo]). [label] names it in
	 * messages. With a [survey] that found it, its way is taken and nothing is searched again. Feet on a way go on along it
	 * until the way to the new goal is there.
	 */
	fun goTo(goal: TravelGoal, label: String, survey: WalkSearch? = null) {
		val known = survey?.takeIf { goal.wayIn(it) != null }
		val travelling = turnsCamera
		val moving = onWay
		if (!state.goTo(goal, label, tick, newWay = known != null, moving)) return
		if (moving) {
			// Only the end of the old way would have come of it. One the feet need is taken first, then the new goal's.
			if (plan?.required == false) dropPlan()
		} else {
			letGo(travelling)
			dropSearches()
		}
		tripWarp.cancel()
		newGoal = true
		isShutIn = false
		this.known = known
		groundWaits = 0
		replanWaitUntil = 0L
	}

	/**
	 * Asks for the walking costs from the feet to every cell within [maxBlocks] of way (at most [maxNodes] cells); [done]
	 * gets them in a later [tick] and usually calls [goTo] with the cell it picked. Feet on a way go on along it, and the costs
	 * count from a little ahead of them; else they are held meanwhile ([hold]). A search that failed ends the goal of held feet;
	 * on a trip [done] gets null and the trip goes on. What takes longer to work out from the costs, [look] does with them and
	 * the world they were searched in, on the planner's thread before [done]. From held feet the costs count from the walkable
	 * cell [start] when there is one: the caller runs there meanwhile, with keys pressed after each [tick], so that they do not stand.
	 * The search goes outwards; it ends early once [isEnough], which is asked every few hundred cells on the planner's thread.
	 */
	fun survey(
		maxBlocks: Double, maxNodes: Int = WalkSearch.DEFAULT_MAX_NODES, start: Long? = null, isEnough: ((WalkSearch) -> Boolean)? = null,
		look: (WalkSearch, WarpCells) -> Unit = { _, _ -> }, done: (WalkSearch?) -> Unit,
	) {
		if (!onWay) {
			hold()
			state.phase = Phase.SURVEYING
		}
		survey?.job?.cancel()
		survey = Survey(maxBlocks, maxNodes, start, isEnough, look, done)
		groundWaits = 0
	}

	/**
	 * The keys are up while the caller decides where to go: a run slides out, held at an edge. A trip under way waits:
	 * [goTo] with its goal goes on with it, another goal ends it.
	 */
	fun hold() {
		letGo()
		dropSearches()
		tripWarp.cancel()
		aroundPlayers = false
		state.hold(tick)
	}

	/** Lets go of keys and camera and ends the trip (the player's own movement, something else to do first); [goTo] goes on. */
	fun pause(reason: String, outcome: String = "paused") {
		dive = null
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

	/** Keys, edge sneak, camera and a warp not yet clicked are let go. */
	private fun letGo(travelling: Boolean = turnsCamera) {
		if (travelling) HumanRotation.clear()
		dropHop()
		drive = null
		leapAhead = null
		dive = null
		holdEdge(false)
		WalkKeys.deactivate()
	}

	/** Nothing that is searched is wanted any more. */
	private fun dropSearches() {
		survey?.job?.cancel()
		survey = null
		known = null
		beganFrom = null
		newGoal = false
		dropPlan()
	}

	private fun dropPlan() {
		plan?.job?.cancel()
		plan = null
		stranded = null
	}

	/** No trip runs on: what was measured from tick to tick starts over with the next one. */
	private fun rest() {
		dropSearches()
		tripWarp.cancel()
		riseTicks = 0
		follower = null
		falls.reset()
		lastX = Double.NaN
		lavaTick = -1L
	}

	/** The feet are on a way that is good for the next blocks, whatever is planned meanwhile. */
	private val onWay: Boolean get() = follower != null && (phase == Phase.WALKING || phase == Phase.WARPING || phase == Phase.MOVING)

	val isWalking: Boolean get() = phase == Phase.WALKING || phase == Phase.RESCUING || phase == Phase.REPLANNING || phase == Phase.MOVING

	/** On the way: walking or in a warp (prepared on the run, or in flight). */
	private val isTravelling: Boolean get() = isWalking || phase == Phase.WARPING || phase == Phase.LAVA || phase == Phase.DIVING

	/** A [survey] is under way; [hold], and [goTo] on held feet, end it without its answer. */
	val isSurveying: Boolean get() = survey != null

	/** The camera is the traveler's: on the way, or on the one up from under water. */
	private val turnsCamera: Boolean get() = isTravelling || riseTicks > 0

	/** The AOTV stays in hand: a warp is under way, or the way is long enough for another one soon. */
	val keepsAotv: Boolean
		get() = phase == Phase.WARPING || phase == Phase.LAVA || step.isActive || (phase == Phase.WALKING && gear?.isRare == false && tick >= nextHopCheck && remaining > KEEP_AOTV_BLOCKS)
	private var remaining = 0.0

	/** A chat or action-bar line: Hypixel's refusal of the warp ends its wait early ([EtherwarpStep.onMessage]), and what it says to a `/warp`. */
	fun onMessage(text: String) {
		if (phase == Phase.WARPING || phase == Phase.LAVA || phase == Phase.MOVING) step.onMessage(text)
		tripWarp.onMessage(text)
	}

	/** Per rendered frame (smooth camera); without it [tick] steps the camera at tick rate. */
	fun onFrame(player: LocalPlayer) {
		if (turnsCamera) HumanRotation.onFrame(player)
	}

	// ── Tick ────────────────────────────────────────────────────────────

	fun tick(client: Minecraft): Status {
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			if (isScrolling && status == Status.RUNNING) tickScroll(null)
			return status
		}
		tick++
		lookAround(player, level)
		air.sample(player.airSupply, player.isEyeInFluid(FluidTags.WATER))
		if (status == Status.ARRIVED) {
			tickDive(player)
			// A current took it off its goal, or it fell in.
			if (dive == null && air.ticks < AIR_LOW && player.isEyeInFluid(FluidTags.WATER)) backToGoal()
		} else if (status == Status.RUNNING) travel(client, player, level)
		return status
	}

	private fun travel(client: Minecraft, player: LocalPlayer, level: ClientLevel) {
		cells = EtherwarpRays.levelCells(level)
		refreshPads(level)
		trackWater(player)
		if (meetsLava(player)) beginEscape(player)
		if (!tickScroll(player)) return
		if (!escapes && trackFall(player)) return
		if (refreshPhysics(player)) onMovesChanged(player)
		if (turnsCamera && stepsRotation) HumanRotation.onTick(player)
		if (phase == Phase.SURFACING) return tickSurfacing(player)
		if (!lastX.isNaN() && isTravelling && !step.isLanding) {
			val moved = sqrt((player.x - lastX) * (player.x - lastX) + (player.z - lastZ) * (player.z - lastZ))
			if (moved < TELEPORT_STEP) {
				trip?.let { it.walked += moved }
				recent += (moved - recent) * RECENT_SHARE
			} else {
				// A jump that is no warp's: the server put the feet back.
				rescue.landed()
			}
		}
		lastX = player.x
		lastZ = player.z
		if (escapes || phase == Phase.LAVA) {
			return tickEscape(client, player)
		}
		// Nothing is planned on the way up from under something in the water: no way begins there.
		if (rises(player)) return
		takeSurvey(player, level)
		takePlan(player)
		if (needsPlan) plan(player)
		when (phase) {
			// While the way is searched the view rests: nobody knows yet where it begins, often not towards the goal.
			Phase.HOLDING, Phase.SURVEYING, Phase.REPLANNING -> coast(player)
			Phase.WALKING, Phase.WARPING, Phase.MOVING -> {
				if (phase == Phase.MOVING) tickMove(client, player) else tickTravel(client, player)
				// The way ended under the run: held at an edge from this very tick on, it may have been about to run off a planned one.
				if (phase == Phase.REPLANNING || phase == Phase.RESCUING) coast(player)
			}
			Phase.RESCUING -> tickRescue(player)
			Phase.DIVING -> tickDive(player)
			else -> Unit
		}
		// The end of a leg: the next way is planned from here on.
		if (needsPlan) plan(player)
	}

	/** The chunks around are looked up for the next plans ([StandCache]), by the body as it is right now: the first trip begins before [physics] is read. */
	private fun lookAround(player: LocalPlayer, level: ClientLevel) {
		IslandMemory.use(player)
		StandCache.lookUp(player.blockX shr 4, player.blockZ shr 4, WalkPhysics.read(player, autostep.planned(player.maxUpStep().toDouble()))) {
			ChunkCells.around(level, player.blockX, player.blockZ)
		}
	}

	/** The trip's `/warp` ([TripWarp]): false while the feet stand for it, or when it ended the trip. */
	private fun tickScroll(player: LocalPlayer?): Boolean {
		if (choosesScroll && onWay && !newGoal && plan?.required != true) beginScroll(if (endsShort) null else remaining + swims())
		when (tripWarp.tick(hopping = isInTheAir || escapes && step.isActive)) {
			TripWarp.Step.WALK -> return true
			TripWarp.Step.STAND -> if (player != null) {
				cancelHop("a /warp")
				HumanRotation.clear()
				falls.reset()
				lastX = Double.NaN
				coast(player)
				if (escapes && player.isInLava) floatInLava()
			}
			TripWarp.Step.LANDED -> if (player != null) scrolled(player)
			TripWarp.Step.FAILED -> fail(if (escapes) Failure.LAVA else Failure.STUCK, listOf(trouble, tripWarp.failure).filter { it.isNotEmpty() }.joinToString(", and "), "stuck")
		}
		return false
	}

	/** The trip begins for [tripWarp], with [way] blocks of way before it if that leads to the goal: it may choose a shortcut. */
	private fun beginScroll(way: Double?) {
		val goal = state.goal ?: return
		choosesScroll = false
		val pace = (1.0 / physics.runSpeed.coerceAtLeast(0.05) + BENDS_TICKS) * if (currentGear()?.isRare == false) WARPED_PACE else 1.0
		tripWarp.begin(goal, pace, way?.let { it * pace })
	}

	/** What the water on the way takes longer than land, in blocks of running, where no warp leads over it. */
	private fun swims(): Double {
		val path = way ?: return 0.0
		return if (currentGear()?.isRare == false) 0.0 else WaterWay(water).extra(liveCells, path, ticksPerBlock())?.first() ?: 0.0
	}

	/** A `/warp` set the feet down elsewhere: whatever was searched and seen before counts no more, and the trip goes on from here. */
	private fun scrolled(player: LocalPlayer) {
		if (escapes) {
			// It burns on: first it stands, as after any way out of lava.
			interrupt()
			leaveLava(player)
		}
		letGo()
		dropPlan()
		survey?.let {
			it.job?.cancel()
			it.job = null
		}
		known = null
		follower = null
		riseTicks = 0
		falls.reset()
		swimming.reset()
		lastX = Double.NaN
		legEnd = Double.NaN
		replanWaitUntil = 0L
		// Out of trouble there is only one: stuck again, the net goes through its steps once.
		if (trouble.isEmpty()) rescue.reset() else rescue.warpedOut()
		trouble = ""
		beganFrom?.let { state.phase = it }
		beganFrom = null
		state.warped(goalDistance(player), otherServer = tripWarp.lobbyChanged)
		log("SCROLL landed at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}, ${fmt(goalDistance(player))} blocks to go")
	}

	/** Nothing works from here any more: the trip takes a `/warp` out of it ([scrollOut]), or is given up. */
	private fun giveUp(failure: Failure, text: String, isShutOff: Boolean = false, leadsOut: (WarpPlace) -> Boolean = { true }) {
		if (!scrollOut(text, strictly = isShutOff, leadsOut = leadsOut)) fail(failure, text, isShutOff = isShutOff)
	}

	/**
	 * The one `/warp` out of [trouble], to a landing that [leadsOut] of it, [strictly] or not, or [urgent] ([TripWarp.stuck]): the feet
	 * stand until it lands. False when there is none.
	 */
	private fun scrollOut(trouble: String, urgent: Boolean = false, strictly: Boolean = false, leadsOut: (WarpPlace) -> Boolean = { true }): Boolean {
		if (choosesScroll) beginScroll(null)
		if (!options.scrolls || !tripWarp.stuck(urgent = urgent, strictly = strictly, leadsOut = leadsOut)) return false
		log("STUCK: $trouble")
		this.trouble = trouble
		letGo()
		dropPlan()
		// Nothing is planned until it landed.
		replanWaitUntil = Long.MAX_VALUE
		if (!escapes) state.phase = Phase.REPLANNING
		return true
	}

	/** Whether the water carries the body now ([WaterSteering.afloat]); the caller's log has each time it got in and out. */
	private fun trackWater(player: LocalPlayer) {
		readBody(player, frictionUnder(player))
		val afloat = swimming.look(body)
		if (afloat == wetSince >= 0L) return
		val at = "${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}"
		listener?.invoke(if (afloat) Event("WATER_IN", trip, at) else Event("WATER_OUT", trip, "$at after ${tick - wetSince}t"))
		wetSince = if (afloat) tick else -1L
	}

	/** The feet wait for the camera, or for the body to come up in the water. */
	private val waits: Boolean get() = if (swimming.afloat) swimming.waits else steering.waits

	/** The body stands, or floats: a way can begin here. */
	private fun carried(player: LocalPlayer): Boolean = player.onGround() || swimming.afloat

	/**
	 * A fall that no drop of the way planned goes to the listener once it landed. True when it ends the trip: one that hurts
	 * badly (still in the air), one into something harmful, or a second one with damage soon after ([WalkFalls.stopReason]).
	 */
	private fun trackFall(player: LocalPlayer): Boolean {
		val wet = player.isInWater
		if (player.onGround() || wet) {
			leftSegment = follower?.segment ?: 0
			leftYaw = player.yRot
			leftAim = aimYaw
			leftSpeed = player.deltaMovement.horizontalDistance()
		}
		// A ladder or vines slow every fall down.
		if (onRung(player)) falls.reset()
		// Off a planned drop, and over the steps of a slope and onto it again, is no fall.
		val landed = falls.update(player.x, player.y, player.z, player.onGround() || wet, WalkPhysics.MAX_FALL) && !wet &&
			follower?.onWay(player.x, player.y, player.z, falls.fromY) != true
		// Into water, planned or not, hurts nobody; onto its rim it does.
		if (falls.depth > WalkFalls.DEEP && (wet || !player.onGround() && LiquidCells.below(liveCells, player.x, player.y, player.z))) return false
		val harmful = (landed || falls.depth > WalkFalls.DEEP) && inHarm(player)
		val reason = falls.stopReason(landed, harmful, physics, HotbarSwapGuard.currentTick())
		if (landed) fellBeside = true
		if (landed || reason != null) {
			val report = fallReport(player)
			log("FALL $report")
			listener?.invoke(Event("FALL", trip, report))
		}
		if (reason != null) fail(Failure.FALL, reason)
		return reason != null
	}

	/** The feet landed in, or are falling into, something harmful; lava has its own way out ([LavaEscape]), and the fire after it burns on for a while. */
	private fun inHarm(player: LocalPlayer): Boolean {
		val feet = TravelRays.feetCell(liveCells, player.x, player.y, player.z)
		return (liveCells.flags(BlockPos.getX(feet), BlockPos.getY(feet), BlockPos.getZ(feet)) or
			liveCells.flags(BlockPos.getX(feet), BlockPos.getY(feet) - 1, BlockPos.getZ(feet))) and (WarpBlocks.HARMFUL or WarpBlocks.LAVA) == WarpBlocks.HARMFUL
	}

	/** Where a fall began, on which part of which path, and where it ended: one log line explains it without a trace. */
	private fun fallReport(player: LocalPlayer): String {
		val path = follower?.path ?: trip?.path
		val segment = path?.takeIf { leftSegment in 1 until it.waypoints.size }?.let {
			val kind = when (it.segmentKind(leftSegment)) {
				WalkCells.JUMP -> "jump"
				WalkCells.DROP -> "drop"
				WalkCells.CORNER -> "corner"
				else -> "walk"
			}
			"$kind segment $leftSegment/${it.waypoints.size - 1} ${short(it.cells[it.waypoints[leftSegment - 1]])}->${short(it.cells[it.waypoints[leftSegment]])}"
		} ?: "no segment"
		val landing = if (player.onGround()) standingCell(player)?.let { "landed on ${short(it)}" } ?: "landed beside any cell" else "still falling"
		return "${fmt(falls.depth)} blocks from ${fmt(falls.fromX)},${fmt(falls.fromY)},${fmt(falls.fromZ)} to ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}, " +
			"$landing; path start ${path?.let { short(it.cells[0]) } ?: "none"}, $segment, left the ground at speed ${fmt(leftSpeed)}, " +
			"yaw ${leftYaw.toInt()} turning to ${if (leftAim.isNaN()) "nothing" else leftAim.toInt().toString()}, phase $phase"
	}

	/** Reads the attributes into [physics]; true when the plan or the way ahead needs others ([WalkPhysics.movesDiffer]). */
	private fun refreshPhysics(player: LocalPlayer): Boolean {
		val stepNow = player.maxUpStep().toDouble()
		autostep.sample(stepNow, player.lastSentInput.shift())
		val old = physics
		val now = WalkPhysics.read(player, autostep.planned(stepNow))
		water = LiquidPhysics.read(player, now.speed)
		if (now.sameAs(old)) return false
		physics = now
		log("ATTRIBUTES ${physics.statusText()} autostep=${autostep.available}")
		// The better way is one for the body as it was.
		if (plan?.isExtra == true && physics.movesDiffer(old)) dropPlan()
		val ahead = follower?.takeIf { onWay && plan == null } ?: return physics.movesDiffer(old)
		return physics.movesDiffer(old, ahead.path.whole.deepestDrop(ahead.segment))
	}

	/** The attributes allow other moves than the way was planned with: survey or plan it again with them. */
	private fun onMovesChanged(player: LocalPlayer) {
		when (phase) {
			Phase.SURVEYING -> survey?.let {
				it.job?.cancel()
				it.job = null
			}
			Phase.WALKING -> replan(player, "attributes changed", From.AHEAD)
			Phase.REPLANNING -> if (plan != null) replan(player, "attributes changed", From.FEET)
			Phase.WARPING, Phase.MOVING -> movesChanged = true
			else -> Unit
		}
	}

	// ── Plan ────────────────────────────────────────────────────────────

	/** Starts the survey asked for, and hands it over once it is there. */
	private fun takeSurvey(player: LocalPlayer, level: ClientLevel) {
		val survey = survey ?: return
		val job = survey.job
		if (job == null) {
			if (phase == Phase.RESCUING) return
			val way = way?.takeIf { onWay }
			val start = if (way != null) way.cells[cellAhead(AHEAD_TICKS)] else survey.start ?: standingCell(player) ?: return waitForGround(player)
			val sight = Sight(player, level)
			val water = water
			val steps = physics.withDrops(WalkPhysics.SHORT_DROP)
			survey.job = TravelPlanner.submit { search(sight.search(start, survey.maxNodes, survey.maxBlocks, WaterWay(water), physics = steps), survey.isEnough).also { survey.look(it, it.cells) } }
			return
		}
		if (!job.isDone) return
		this.survey = null
		if (phase == Phase.SURVEYING) {
			if (job.result == null) return fail(Failure.NO_WAY, "the search failed")
			state.phase = Phase.HOLDING
		}
		survey.done(job.result)
	}

	/**
	 * Nothing starts without a walkable cell under the feet: sliding or in the air they come to one; from an odd block (in an
	 * open trapdoor, at the foot of a ladder) they go to the nearest one, and then it starts.
	 */
	private fun waitForGround(player: LocalPlayer) {
		// Down a ladder the feet slide until they stand, however long that is.
		if (!player.onGround() && onRung(player)) return
		if (++groundWaits > GROUND_WAIT_TICKS) return fail(Failure.NO_WAY, "not standing on a walkable cell")
		val rests = player.onGround() || WalkRescue.held(liveCells, player.x, player.y, player.z)
		if (groundWaits % ODD_BLOCK_WAITS != 0 || !rests || !rescue.toKnownCell(liveCells, player.x, player.y, player.z, physics.rescueDrop)) return
		log("PLAN: not on a walkable cell, off it first")
		beganFrom = phase
		WalkKeys.activate()
		rescueCoast = 0
		state.phase = Phase.RESCUING
	}

	/** A goal without a way: a new one (in flight it waits for the landing, which goes on along the old way), or the next leg of a trip. */
	private val needsPlan: Boolean
		get() = tick >= replanWaitUntil && (plan == null || plan?.isExtra == true) && if (onWay) newGoal && !isInTheAir else phase == Phase.REPLANNING

	private fun plan(player: LocalPlayer) {
		val goal = state.goal ?: return
		if (state.hasOpenTrip) {
			newGoal = false
			return replan(player, "next leg", From.FEET, leg = true)
		}
		// Players that were in the way to another goal.
		aroundPlayers = false
		val survey = known
		var way = survey?.let(goal::wayIn)
		val old = this.way?.takeIf { onWay }
		if (old != null) return turnTo(player, goal, old, way)
		var start = standingCell(player)
		if (way != null && survey != null) {
			// The feet slid on a little since the survey began under them; one from further on does not fit any more.
			if (distanceTo(player, survey.start) <= SURVEY_SLIDE) start = survey.start else way = null
		}
		if (start == null) return waitForGround(player)
		newGoal = false
		known = null
		val path = way?.let { WalkPath.smooth(along(it.cells), it) } ?: standing(start)
		if (beginTrip(player, goal, start, path, inLegs = way == null)) return
		if (way != null) beginWalk(path) else replan(player, "start", From.FEET, leg = true)
	}

	/** A new goal while the feet are on the [old] way: they go on along it, and the way ([raw]) or the search for one begins ahead of them. */
	private fun turnTo(player: LocalPlayer, goal: TravelGoal, old: WalkPath, raw: WalkPath.Raw?) {
		newGoal = false
		known = null
		cancelHop("new goal")
		val here = old.cells[old.cellAt(progress)]
		val way = raw?.let { WalkPath.smooth(along(it.cells), it) }
		val turn = way?.let(::turnOff)
		if (way != null && turn != null) {
			val path = WalkPath.joined(along(old.cells, way.cells), old, turn, way, cellAhead(1.0))
			if (!beginTrip(player, goal, here, path, inLegs = false)) goOn(path, turn)
			return
		}
		if (beginTrip(player, goal, here, old, inLegs = true)) return
		replan(player, "new goal", From.AHEAD, leg = true)
	}

	/** The trip to [goal] begins; true when the feet are there already. */
	private fun beginTrip(player: LocalPlayer, goal: TravelGoal, start: Long, path: WalkPath, inLegs: Boolean): Boolean {
		val spot = if (inLegs) goal.nearest(player.x, player.y, player.z) else path.cells.last()
		val distance = goal.distance(player.x, player.y, player.z)
		badWarpTargets.clear()
		safeWarpTargets.clear()
		stranded = null
		warpLooks = 0
		movesChanged = false
		rescue.reset()
		legEnd = Double.NaN
		trouble = ""
		choosesScroll = options.scrolls
		val ground = ground(liveCells, goal, start)
		if (state.begin(tick, start, spot, path, inLegs, distance, sinks = ground != null)) {
			// Sliding here it may have held sneak at an edge ([coast]).
			letGo()
			arrive("already there")
			return true
		}
		log("GOAL ${state.label}: ${short(start)} -> ${short(spot)}, ${fmt(distance)} blocks away")
		if (ground == null) return false
		letGo()
		sinkTo(ground)
		return true
	}

	/** The way of feet that stay on a cell, or go on to the one beside it. */
	private fun standing(vararg cells: Long): WalkPath =
		WalkPath.smooth(liveCells, WalkPath.Raw(cells, ByteArray(cells.size) { WalkCells.WALK.toByte() }, 0.0, physics.stepHeight))

	/** The feet reached the end of the way: arrived, or the next leg is planned from here ([TravelState.endOfWay]). */
	private fun endOfWay(player: LocalPlayer, how: String) {
		letGo()
		aroundPlayers = false
		if (newGoal || (plan != null && endsShort)) {
			// The next piece is being searched: the feet were quicker.
			state.phase = Phase.REPLANNING
			return
		}
		val end = trip?.end
		val ground = end?.let { ground(liveCells, state.goal ?: return, it) }
		if (ground != null) return sinkTo(ground)
		state.endOfWay(tick, goalDistance(player))
		if (status == Status.ARRIVED) arrive(how)
		if (status == Status.FAILED) failed()
	}

	private fun goalDistance(player: LocalPlayer): Double = state.goal?.distance(player.x, player.y, player.z) ?: 0.0

	private fun distanceTo(player: LocalPlayer, cell: Long): Double {
		val dx = BlockPos.getX(cell) + 0.5 - player.x
		val dy = BlockPos.getY(cell) - player.y
		val dz = BlockPos.getZ(cell) + 0.5 - player.z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	// ── Search ──────────────────────────────────────────────────────────

	/** Everything a search needs from the client as it is now, for the planner's thread ([TravelPlanner]); with a [goal] whether the trip knows what lies around that. */
	private inner class Sight(player: LocalPlayer, level: ClientLevel, goal: TravelGoal? = null, gear: WarpGear? = null, private val lacksWarps: Boolean = false) {
		private val world = ChunkCells.around(level, player.blockX, player.blockZ)
		val cells = if (aroundPlayers) playerCells.copy().over(world) else world
		private val island = LocationTracker.currentIsland
		private val pads by lazy(LazyThreadSafetyMode.NONE) { TravelPads.guard(island, world) }
		private val banned = LongOpenHashSet(state.banned)
		private val missed = state.missed.copy()
		private val seen = LongOpenHashSet(state.seen)
		private val physics = this@Traveler.physics
		private val options = this@Traveler.options
		private val floorCost = floorCost(world)
		private val ladderGear = gear?.let(::climbGear)
		/** The one warp a way may lead over when the mana is scarce. */
		private val warp: ((WarpCells) -> WalkWarp)? = gear?.takeIf { it.isRare }?.let {
			val price = pace().let { pace -> (pace.transmissionTicks + STAND_WARP_TICKS) / pace.ticksPerBlock }
			val refused = LongOpenHashSet(badWarpTargets);
			{ cells -> WalkWarp(cells, it.transmissionRange, price) { target -> refused.contains(target) || landsBadly(target) } }
		}
		/** What the walk to a goal is guided by: the pads are ground to it, so it says at most too little. */
		private val stands = goal?.let { StandCache.source(world, physics, ladderGear) }
		private val lava = LavaEdges(cells)
		val knowsGoal: Boolean
		private val beyondPrice: Double

		init {
			if (goal != null && goal.cells.any { world.flags(BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) and WarpBlocks.UNKNOWN == 0 }) state.seesGoal()
			knowsGoal = state.knowsGoal
			beyondPrice = if (!knowsGoal) WalkSearch.BEYOND_COST else if (state.looked) Double.POSITIVE_INFINITY else WalkSearch.AROUND_COST
		}

		/** A search from [start] with the prices of [water], to be made on the planner's thread; it reads the pads as walls ([PadGuard.plan]). Not over what is [known] already ([WarpGround]). */
		fun search(
			start: Long, maxNodes: Int, maxBlocks: Double, water: WaterWay, goals: LongSet = LongSets.EMPTY_SET, goal: TravelGoal? = null,
			physics: WalkPhysics = this.physics, isUrgent: Boolean = true, limit: Double = Double.MAX_VALUE, leaps: Boolean = options.leaps, known: ((cell: Long) -> Boolean)? = null,
		): WalkSearch {
			val strict = KeptCells(pads.plan(this.cells, start, *goals.toLongArray()))
			// Only the trip itself may squeeze past a pad, and not with a leap.
			val past = goal?.let { pads.past(this.cells, start, *goals.toLongArray()) }
			val cells = past?.let(::KeptCells) ?: strict
			return WalkSearch(
				cells, start, maxNodes = maxNodes, maxBlocks = maxBlocks, bannedEdges = banned, physics = physics,
				floorCost = if (known != null) { x, y, z -> if (known(BlockPos.asLong(x, y, z))) Double.POSITIVE_INFINITY else floorCost(x, y, z) } else if (past == null) floorCost else { x, y, z -> floorCost(x, y, z) + past.price(x, y, z) },
				goals = goals, instead = goal?.let { it::detour }, insteadWithin = goal?.reach ?: 0, seen = seen, water = water, stands = if (goal != null) stands else null,
				climbs = if (options.climbs) WalkClimb(cells, physics, ladderGear) else null, leaps = if (leaps) WalkLeap(strict, physics, missed) else null,
				warps = if (goal != null) warp?.invoke(cells) else null,
				moveCost = if (water.warping) WARPED_MOVES else 1.0, climbCost = if (!water.warping) 1.0 else if (ladderGear != null) WARPED_CLIMBS else WARPED_MOVES,
				beyondPrice = beyondPrice, passing = past?.let { it::passing }, isUrgent = isUrgent, limit = limit, lacksWarps = lacksWarps,
			)
		}

		/** No warp to [target] ([noWarpTarget]). */
		fun landsBadly(target: Long): Boolean = landsBadly(cells, pads, lava, target)

		/** For the ways by etherwarps from [start], where the [feet] stand, that lead to no [refused] target, on the planner's thread by [job]. */
		fun warpWays(job: TravelPlanner.Job<*>, start: Long, feet: DoubleArray, gear: EtherwarpWay.Gear, water: WaterWay, refused: LongSet): EtherwarpWay {
			val map = checkNotNull(stands).map
			return EtherwarpWay(
				cells, start, map, gear,
				field = { leaps -> GoalField(map, physics, water.least(physics.runSpeed), if (options.climbs) 1.0 else null, if (options.leaps && leaps) 1.0 else null) },
				walk = { from, to, leaps -> search(from, PLAN_NODES, Double.MAX_VALUE, water, to.cells, to, isUrgent = false, leaps = leaps) },
				flood = { from, known -> search(from, PLAN_NODES, FLOOD_BLOCKS, water, leaps = false, known = known) },
				leaps = if (options.leaps) WalkLeap(pads.plan(cells, start), physics, missed) else null,
				run = { search, isEnough -> job.search(search, isEnough) },
				skip = { refused.contains(it) || landsBadly(it) }, banned, feet, pause = job::pause,
			)
		}

		fun smooth(way: WalkPath.Raw): WalkPath = WalkPath.smooth(pads.along(cells, way.cells), way)
	}

	/** The pads and portals of [level], read anew in another world and once the island is known. */
	private fun refreshPads(level: ClientLevel) {
		val island = LocationTracker.currentIsland
		if (level === padsLevel && island == padsIsland) return pads.refresh()
		padsLevel = level
		padsIsland = island
		pads = TravelPads.guard(island, PadBlocks.of(level))
		offPads = pads.along(liveCells)
	}

	/** The world for feet on [ways], and for pulling those taut: pads are walls, and players once they held the walk up. */
	private fun along(vararg ways: LongArray): WarpCells = pads.along(if (aroundPlayers) cellsAroundPlayers else liveCells, *ways)

	/** Searches the way to the goal from [start]; with [back] first only the few blocks to the old way, from that cell of it on. */
	private fun searchWay(player: LocalPlayer, start: Long, reason: String, ahead: Boolean, required: Boolean, back: Int? = null, limit: Double = Double.MAX_VALUE) {
		val level = Minecraft.getInstance().level ?: return
		val goal = state.goal ?: return
		val stranded = stranded
		dropPlan()
		if (stranded != null) return searchWarps(player, level, start, goal, stranded)
		// After a refused warp none is tried for a while; the few ticks after any other are over when the way is there.
		val isPaused = nextHopCheck - tick > HOP_FAILED_PAUSE_TICKS
		val any = if (isPaused) null else currentGear()
		val sight = Sight(player, level, goal, any, lacksWarps = any == null && (isPaused || lacksMana))
		val gear = any?.takeUnless { it.isRare }
		val old = way
		val rest = if (back == null || old == null) null else LongOpenHashSet(old.cells, back, old.cells.size - back)
		val water = water
		val pace = pace()
		val knowsGoal = state.knowsGoal
		val refused = LongOpenHashSet(badWarpTargets)
		val isExtra = limit < Double.MAX_VALUE
		val job = TravelPlanner.submit(isExtra) {
			val short = rest?.let { search(sight.search(start, PLAN_NODES, BACK_BLOCKS, WaterWay(water), it)) }?.takeIf { it.found }
			if (short != null && old != null) {
				val way = WalkPath.smooth(short.cells, checkNotNull(short.partialPath()))
				val found = reaches(sight.cells, goal, old.cells.last())
				return@submit Way(WalkPath.joined(short.cells, way, way.cells.size - 1, old), found, leadsOn = !found, stays = false, short.settled)
			}
			val prices = WaterWay(water, gear?.let { WaterWay.Warps(it, pace) { cell -> refused.contains(cell) || sight.landsBadly(cell) } })
			while (true) {
				val search = search(sight.search(start, PLAN_NODES, Double.MAX_VALUE, prices, goal.cells, goal, isUrgent = !ahead, limit = limit))
				val isCut = sight.knowsGoal && search.isCut
				if (isCut) search.endOpen()
				val raw = search.partialPath()?.takeIf { search.found || it.cells.size > 1 }
				if (isExtra && (raw == null || !search.found || raw.cost >= limit)) return@submit Way(null, found = false, leadsOn = false, stays = false, search.settled)
				// The feet stand and coast at the end of a leg if the next one is late: not in or beside fire or lava.
				val end = if (search.found) raw else raw?.endAwayFromHarm(search.cells)
				val way = end?.let { WalkPath.smooth(((search.cells as? KeptCells)?.cells as? PadGuard.Past)?.along(it.cells) ?: search.cells, it) }
				if (way != null && prices.again(sight.cells, way, endsShort = !search.found)) continue
				val rest: ((Long) -> Double)? = if (search.isHurried) search::rest else null
				return@submit Way(way, search.found, search.leadsOn, stays = raw != null && way == null, search.settled, if (isCut) null else search.promise, search.nowhere, roomOf(search), rest, search.pocket)
			}
			error("unreachable")
		}
		val until = if (ahead) old?.cells?.indexOf(start) ?: -1 else -1
		val behind = wayBehind() + if (old != null && until >= 0) old.cellArc(until) - progress else 0.0
		plan = Plan(job, reason, start, ahead, required, goal, aroundPlayers, tick, behind, isExtra)
	}

	private fun roomOf(search: WalkSearch): LongSet? {
		if (!search.sawAll || search.settled >= SHUT_IN_CELLS) return null
		return LongOpenHashSet().also { cells -> search.forEachSettled { cell, _ -> cells.add(cell) } }
	}

	/** The whole way under the feet, with its climbs and leaps; [follower] only walks up to the next of these. */
	private val way: WalkPath? get() = follower?.path?.whole

	/** Blocks of the [way] under the feet that lie behind them. */
	private val progress: Double get() = (way?.length ?: 0.0) - remaining

	/** In a warp's flight, or on a climb or leap: another way is only taken up after it. */
	private val isInTheAir: Boolean get() = step.isLanding || phase == Phase.MOVING

	/**
	 * The first cell of the way under the feet that they reach [ticks] ticks from now at the earliest, or [least] blocks from
	 * now; never before the end of a climb or leap, nor the landing of a warp that is prepared or in flight, unless it is [onFoot].
	 */
	private fun cellAhead(ticks: Double, least: Double = 0.0, onFoot: Boolean = false): Int {
		val path = way ?: return 0
		var index = path.cellAt(progress + maxOf(ticks / ticksPerBlock(), least)) + 1
		if (phase == Phase.MOVING) index = maxOf(index, path.ownAt)
		if (onFoot) return minOf(index, path.cells.size - 1)
		launch?.let { index = maxOf(index, it.hop.pathIndex) }
		next?.let { next -> next.launch?.let { index = maxOf(index, path.cells.size - next.rest.cells.size + it.hop.pathIndex) } }
		return minOf(index, path.cells.size - 1)
	}

	/** The first cell of the way under the feet, still ahead of them, that [other] passes too: there it can take over. */
	private fun turnOff(other: WalkPath): Int? = way?.let { WalkPath.meeting(it, cellAhead(1.0), other) }

	/**
	 * On a leg: the way beyond its end is searched while there is still a good stretch of it left, from a cell well ahead, but
	 * none behind a drop without a way back up: with more of the world loaded the way may not go down there any more. As the
	 * world loads the way grows on like this and the feet never see its end.
	 */
	private fun planNextLeg(player: LocalPlayer) {
		if (plan != null || newGoal || tick < nextLegCheck || remaining > NEXT_LEG_BLOCKS || !endsShort) return
		val path = way ?: return
		nextLegCheck = tick + NEXT_LEG_TICKS
		// Players that were in the way are behind.
		aroundPlayers = false
		val first = cellAhead(AHEAD_TICKS)
		// From before a warp of the way nothing else leads on: that is what it is for.
		if (options.warpWays && (first + 1 until path.cells.size).any { path.kindAt(it) == WalkWarp.WARP }) return
		val start = minOf(cellAhead(AHEAD_TICKS, NEXT_LEG_LEAD), path.returnsUntil(first))
		searchWay(player, path.cells[start], "next leg", ahead = true, required = false)
	}

	/** The feet set off on a way found in a hurry, of which it says what the [rest] costs: meanwhile the best one is looked for, from a little ahead of them. */
	private fun lookForBetter(player: LocalPlayer, rest: (cell: Long) -> Double) {
		val way = way ?: return
		val start = way.cells[cellAhead(AHEAD_TICKS)]
		val limit = rest(start) - BETTER_TICKS / ticksPerBlock()
		if (limit > 0.0) searchWay(player, start, "better way", ahead = true, required = false, limit = limit)
	}

	/** The way under the feet does not lead to the goal yet. */
	private val endsShort: Boolean get() = trip?.let { trip -> trip.inLegs && state.goal?.let { !reaches(liveCells, it, trip.end) } == true } == true

	/** Takes up a way that was found: on the run where one goes on, else from the feet. */
	private fun takePlan(player: LocalPlayer) {
		val plan = plan ?: return
		// Something else was to be searched ([TravelPlanner.submit]).
		if (plan.isExtra && plan.job.isCancelled) return dropPlan()
		// In flight the camera already turns to what comes next on the old way: the new one waits for the landing.
		if (!plan.job.isDone || (onWay && isInTheAir)) return
		this.plan = null
		if (!onWay && phase != Phase.REPLANNING) return
		val found = plan.job.result
		if (found != null) {
			log(
				"PLAN (${plan.reason}) from ${short(plan.start)}: ${if (found.found) "to the goal" else if (found.leadsOn) "on into the unknown" else "as near as it goes"}, " +
					"${found.path?.cells?.size ?: 0} cells, ${found.settled} settled in ${fmt(plan.job.millis)} ms, ${tick - plan.since}t",
			)
		}
		val trip = trip ?: return
		if (plan.isExtra) {
			if (onWay && plan.goal == state.goal && found?.path != null) takeAhead(player, plan, found, found.path)
			return
		}
		if (plan.stranded != null) return takeWarps(player, plan, plan.stranded, found)
		if (plan.aroundPlayers && (found == null || (found.path == null || found.nowhere || !trip.inLegs) && !found.found)) {
			// No way around the player: straight on, they may move.
			aroundPlayers = false
			return searchWay(player, plan.start, plan.reason, plan.ahead, plan.required)
		}
		// Around what the feet stalled on leads no way, or only one that gets no nearer: through it once more, at a price.
		if (found != null && !found.found && !getsNearer(plan, found.path) && (state.missed.giveIn() || rescue.giveIn())) {
			return searchWay(player, plan.start, plan.reason, plan.ahead, plan.required)
		}
		if (found?.pocket != null && !newGoal) {
			// From where the plan begins none leads there, but from here one may: past a drop there is no way back.
			if (plan.ahead && distanceTo(player, plan.start) > SURVEY_SLIDE) return replan(player, plan.reason, From.FEET, leg = true)
			return noWay(player, "no way leads to ${state.label} from anywhere around", found.room, found.pocket)
		}
		if (found != null && !newGoal && state.knowsGoal) {
			// What was seen of the way out there did not keep what it promised: is there a known one?
			if (found.leadsOn && found.promise != null && !state.looksOn(plan.behind + found.promise)) return searchWay(player, plan.start, plan.reason, plan.ahead, plan.required)
			if (found.nowhere && trip.inLegs) {
				// The way under the feet leads to a dead end, past a drop perhaps: from where they are there may be another.
				if (plan.ahead && distanceTo(player, plan.start) > SURVEY_SLIDE) return replan(player, plan.reason, From.FEET, leg = true)
				// It does not help to go and stand as near to the goal as it goes.
				if (plan.reason != AFTER_STALL || !backOntoWay(player, plan.start)) nowhereToGo(player, found)
				return
			}
		}
		if (found?.leadsOn == true) trip.inLegs = true
		val way = found?.path?.takeIf { found.found || trip.inLegs }
		// None to the old goal: the new one is planned to at once.
		if (way == null && newGoal) return
		if (onWay && plan.ahead) return takeAhead(player, plan, found, way)
		if (plan.ahead && distanceTo(player, plan.start) > SURVEY_SLIDE) return replan(player, plan.reason, From.FEET, leg = true)
		if (way == null) {
			if (plan.reason == AFTER_STALL && backOntoWay(player, plan.start)) return
			if (!trip.inLegs || found == null) return noWay(player, "no way to ${state.label} from ${short(plan.start)} (${plan.reason})")
			if (found.stays) log("PLAN (${plan.reason}): fire or lava all along the way, staying")
			return nowhereToGo(player, found)
		}
		if (isLost(player, found, way, plan.goal)) return
		if (onWay) goOn(way, seam = null) else {
			trip.path = way
			legStartTick = tick
			beginWalk(way)
		}
		if (!newGoal) found.rest?.let { lookForBetter(player, it) }
	}

	/** Nothing leads on from under the feet, as the search [found]: they stand, and look again once more of the world may be loaded. */
	private fun nowhereToGo(player: LocalPlayer, found: Way) {
		letGo()
		state.phase = Phase.REPLANNING
		val text = "no way leads closer than ${fmt(goalDistance(player))} blocks to ${state.label}"
		if (found.room != null && looksForWarps(player, text, found.room)) return
		if (state.nowhereToGo(wayBehind())) replanWaitUntil = tick + LOAD_WAIT_TICKS
		else noWay(player, text, found.room)
	}

	private fun wayBehind(): Double = trip?.let { it.walked + it.warpSaved } ?: 0.0

	/**
	 * No way leads to the goal from this part of the island; one may from a place nearer to it, or from any out of the [room] the feet are shut in.
	 * With a [pocket] one only does from in there.
	 */
	private fun noWay(player: LocalPlayer, text: String, room: LongSet? = null, pocket: LongSet? = null, looked: Boolean = false) {
		if (!looked && looksForWarps(player, text, room, pocket)) return
		val goal = state.goal
		val far = goalDistance(player)
		giveUp(Failure.NO_WAY, text, isShutOff = pocket != null) {
			val cell = BlockPos.containing(it.x, it.y, it.z).asLong()
			// On a slab the feet are in the block under their cell.
			if (pocket != null) pocket.contains(cell) || pocket.contains(BlockPos.offset(cell, 0, 1, 0)) else if (room != null) !room.contains(cell) else goal != null && goal.distance(it.x, it.y, it.z) < far
		}
		// Not when a `/warp` leads out.
		isShutIn = room != null && status == Status.FAILED
	}

	// ── Etherwarps where no way on foot leads on ────────────────────────

	/** The trip would end with [text]: true when it looks for etherwarps instead ([TravelOptions.warpWays]), from where the feet come to rest. */
	private fun looksForWarps(player: LocalPlayer, text: String, room: LongSet?, pocket: LongSet? = null, replans: Boolean = false): Boolean {
		if (!options.warpWays || newGoal || warpLooks >= MAX_WARP_LOOKS) return false
		val wait = etherwarpWait(player)?.takeIf { it <= MANA_WAIT_TICKS } ?: return false
		val range = AotvItems.findAotv(player)?.etherwarpRange ?: return false
		warpLooks++
		log("NO WAY: $text, looks for an etherwarp${if (wait > 0) " once there is mana for it (${wait}t)" else ""}")
		letGo()
		dropPlan()
		aroundPlayers = false
		stranded = Stranded(text, room, pocket, range, replans)
		state.phase = Phase.REPLANNING
		replanWaitUntil = tick + wait
		return true
	}

	/** Ticks until there is mana for an etherwarp, null when the walk has none. */
	private fun etherwarpWait(player: LocalPlayer): Long? {
		if (!options.warps || LocationTracker.currentIsland == IslandType.THE_RIFT) return null
		val gear = currentGear(0)
		if (gear != null && gear.slot >= 0) return 0L
		// The action bar does not show yet what the last one left.
		if (AotvMana.isBehind(landedMs)) return 1L
		val aotv = AotvItems.findAotv(player)?.takeIf { it.etherwarp } ?: return null
		val missing = aotv.etherwarpManaCost + options.manaReserve - AotvMana.currentMana()
		// There is some, and still no warp: not in this place.
		return if (missing <= 0) null else ceil(AotvMana.refillTicks(missing)).toLong()
	}

	/** Searches a way by etherwarps from [start], where the feet stand: to the [goal], else to anywhere a way leads on. */
	private fun searchWarps(player: LocalPlayer, level: ClientLevel, start: Long, goal: TravelGoal, stranded: Stranded) {
		val sight = Sight(player, level, goal)
		val gear = pace().let { EtherwarpWay.Gear(stranded.range, (it.etherwarpTicks + STAND_WARP_TICKS) / it.ticksPerBlock, MAX_WARPS_IN_A_ROW) }
		val water = WaterWay(water)
		val refused = LongOpenHashSet(badWarpTargets)
		val feet = doubleArrayOf(player.x, player.z)
		val job = TravelPlanner.submit {
			val ways = sight.warpWays(this, start, feet, gear, water, refused)
			val way = ways.to(goal)
			val out = if (way == null) ways.out(goal) else null
			Way((way ?: out)?.let(sight::smooth), found = way != null, leadsOn = out != null, stays = false, settled = ways.spent)
		}
		plan = Plan(job, "etherwarps", start, ahead = false, required = true, goal, aroundPlayers = false, tick, wayBehind(), stranded = stranded)
	}

	/** Takes up the way by etherwarps, or ends the trip as it would have without. */
	private fun takeWarps(player: LocalPlayer, plan: Plan, stranded: Stranded, found: Way?) {
		val way = found?.path ?: return if (stranded.replans) replan(player, stranded.text, From.FEET) else noWay(player, stranded.text, stranded.room, stranded.pocket, looked = true)
		if (distanceTo(player, plan.start) > SURVEY_SLIDE && warpLooks < MAX_WARP_LOOKS) {
			// It slid on: once more from here.
			warpLooks++
			this.stranded = stranded
			return
		}
		state.warpsOn(goalDistance(player), wayBehind(), found.found)
		trip?.path = way
		legStartTick = tick
		beginWalk(way)
	}

	/** At the start of a warp of the way: true while the feet wait for its mana, or for the pause after another one that failed. */
	private fun waitsForWarp(player: LocalPlayer, trip: Trip): Boolean {
		if (!options.warpWays) return false
		val waits = tick < nextHopCheck && !badWarpTargets.contains(EtherwarpHops.floorTarget(liveCells, trip.path.cells[trip.path.ownAt])) || (etherwarpWait(player) ?: 0L) > 0L
		if (!waits || ++warpWaits > MANA_WAIT_TICKS) {
			warpWaits = 0
			return false
		}
		coast(player)
		return true
	}

	/** With the [way] now [found] the trip only goes round in circles ([TravelState.isLost], [turnsAgain]) and is given up. */
	private fun isLost(player: LocalPlayer, found: Way, way: WalkPath, goal: TravelGoal): Boolean {
		if (trip?.inLegs != true || newGoal) return false
		val far = state.isLost(goalDistance(player), wayBehind(), found.found)
		if (!turnsAgain(player, way, goal) && !far) return false
		noWay(player, "went round in circles, ${state.label} stays ${fmt(goalDistance(player))} blocks away")
		return true
	}

	/**
	 * The [way] found begins on a cell of the one under the feet, ahead of them: from where the two meet first it is theirs. That
	 * is this cell, one before it when the new way leads back, or one behind it when a warp was quicker than the search.
	 */
	private fun takeAhead(player: LocalPlayer, plan: Plan, found: Way?, way: WalkPath?) {
		val old = this.way ?: return
		if (way == null || found == null) {
			// In legs the feet go on to the end of this one and look again from there: more of the world may be loaded then.
			if (plan.required && trip?.inLegs != true) noWay(player, "no way to ${state.label} from ${short(plan.start)} (${plan.reason})")
			return
		}
		// A warp that would go past where the way to the goal turns off, perhaps to where none leads back, is given up.
		val turn = turnOff(way) ?: (if (found.found && !plan.isExtra) WalkPath.meeting(old, cellAhead(1.0, onFoot = true), way)?.also { cancelHop("new way") } else null) ?: run {
			// From further on once more; a leg gets its next look anyway.
			if (plan.required) searchWay(player, old.cells[cellAhead(AHEAD_TICKS * 2)], plan.reason, ahead = true, required = true)
			return
		}
		if (!plan.required) {
			val better = when {
				found.found -> true
				found.leadsOn -> way.cells.last() != old.cells.last()
				else -> cellDistance(plan.goal, way.cells.last()) < cellDistance(plan.goal, old.cells.last()) - TravelState.LEG_PROGRESS
			}
			if (!better) return
		}
		if (!plan.isExtra && isLost(player, found, way, plan.goal)) return
		if (plan.isExtra) listener?.invoke(Event("BETTER", trip, "from ${short(way.cells.first())}")) else if (!plan.required) state.leg("on the way")
		goOn(WalkPath.joined(along(old.cells, way.cells), old, turn, way, cellAhead(1.0)), turn)
	}

	/**
	 * A leg that ends further from the goal than the one before it turns back: nothing led on there. The trip remembers the
	 * world it saw then ([TravelState.seen]), else it would head for the same dead end again once that is unloaded. True when it
	 * did all the same ([TravelState.turnsAgain]).
	 */
	private fun turnsAgain(player: LocalPlayer, way: WalkPath, goal: TravelGoal): Boolean {
		val before = legEnd
		val end = legEndCell
		legEndCell = way.cells.last()
		legEnd = cellDistance(goal, legEndCell)
		if (before.isNaN() || legEnd <= before) return false
		Minecraft.getInstance().level?.let { ChunkCells.around(it, player.blockX, player.blockZ).addKnown(state.seen) }
		return state.turnsAgain(end)
	}

	/** A leg that ends where [way] does is worth walking. */
	private fun getsNearer(plan: Plan, way: WalkPath?): Boolean =
		way != null && cellDistance(plan.goal, way.cells.last()) <= cellDistance(plan.goal, plan.start) - TravelState.LEG_PROGRESS

	private fun cellDistance(goal: TravelGoal, cell: Long): Double =
		goal.distance(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5)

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

	// ── Under water ─────────────────────────────────────────────────────

	private fun sinkTo(ground: Long) {
		dive = Dive(liveCells, ground)
		divePitch = DIVE_PITCH_MIN + random.nextFloat() * DIVE_PITCH_SPREAD
		state.phase = Phase.DIVING
		log("DIVE to ${short(ground)}")
	}

	/** On the way down to the ground under water and up from it, and while the caller has arrived and stands there. */
	private fun tickDive(player: LocalPlayer) {
		val dive = dive ?: return
		readBody(player, frictionUnder(player))
		val before = dive.state
		val now = dive.update(body, water, air.ticks)
		if (now != before) listener?.invoke(Event("DIVE", trip, "${now.name.lowercase()} at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}"))
		when (now) {
			Dive.State.STANDS -> return standUnderWater(player, dive)
			Dive.State.STUCK -> return fail(Failure.STUCK, "does not get down to the ground under water at ${short(dive.cell)}")
			Dive.State.OFF -> return backToGoal()
			else -> Unit
		}
		state.phase = Phase.DIVING
		warned = false
		if (!WalkKeys.active) WalkKeys.activate()
		WalkKeys.release()
		WalkKeys.forward = dive.forward > 0
		WalkKeys.back = dive.forward < 0
		WalkKeys.left = dive.left > 0
		WalkKeys.right = dive.left < 0
		WalkKeys.jump = dive.jump
		holdEdge(dive.sneak)
		if (now == Dive.State.SINKS) aimCamera(player, player.yRot, divePitch)
	}

	/** A goal that is given up once the head is out of the water, at the latest at tick [until]. */
	private class GivenUp(val failure: Failure, val text: String, val outcome: String, val until: Long)
	private var givenUp: GivenUp? = null

	/** Ticks until the head is out of the water; null when it is, or when the air does not last for that. */
	private fun ticksToAir(): Double? = if (body.eyesUnder) LiquidCells.ticksUp(liveCells, body.x, body.y, body.z, water.wade)?.takeIf { it < air.ticks } else null

	private fun tickSurfacing(player: LocalPlayer) {
		val end = givenUp ?: return
		if (tick < end.until && ticksToAir() != null) {
			if (!rises(player)) swimKeys(null)
			return
		}
		state.fail(end.failure, end.text, tick, end.outcome)
		failed()
	}

	/** Over the surface, on the trip under way or on one of its own. */
	private fun backToGoal() {
		letGo()
		state.phase = Phase.REPLANNING
	}

	private fun standUnderWater(player: LocalPlayer, dive: Dive) {
		if (phase == Phase.DIVING) {
			letGo()
			if (state.hasOpenTrip) state.endOfWay(tick, goalDistance(player)) else state.phase = Phase.ARRIVED
			arrive("on the ground under water")
			this.dive = dive
		}
		if (warned || dive.spare > AIR_WARNING_TICKS) return
		warned = true
		listener?.invoke(Event("AIR", trip, "goes up in ${dive.spare.toInt()}t"))
	}

	// ── Lava ────────────────────────────────────────────────────────────

	private val escapes: Boolean get() = lavaTick >= 0L

	/** In lava, or off the way and falling with nothing but lava below. A warp that is about to land comes first. */
	private fun meetsLava(player: LocalPlayer): Boolean {
		if (escapes || step.isLanding && step.flightTicks <= LavaEscape.ANSWER_TICKS) return false
		return player.isInLava || !player.onGround() && falls.depthAt(player.y) > WalkCells.SLOPE_STEP &&
			LiquidCells.overLava(liveCells, player.blockX, player.blockY, player.blockZ) &&
			follower?.let { steering.landsBelow || it.onWay(player.x, player.y, player.z, falls.fromY) } != true
	}

	/** Everything else is dropped. The AOTV gets the body out of here also where the way is on foot ([TravelOptions.warps]). */
	private fun beginEscape(player: LocalPlayer) {
		dropHop(keepCamera = true)
		dropPlan()
		drive = null
		leapAhead = null
		holdEdge(false)
		lavaTick = tick
		// No click into a `/warp` that is on its way.
		escape.begin(player, if (isScrolling) null else readAotv())
		listener?.invoke(Event("LAVA_IN", trip, "${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}"))
	}

	/** Out of the lava, then a moment on dry ground, and on with what it interrupted: also a goal or a hold the caller asked for meanwhile. */
	private fun tickEscape(client: Minecraft, player: LocalPlayer) {
		interrupt()
		if (!WalkKeys.active) WalkKeys.activate()
		val now = HotbarSwapGuard.currentTick()
		if (escapes) {
			when (escape.tick(client, player, physics)) {
				LavaEscape.State.IN -> return lavaGuard.inLava(now)
				LavaEscape.State.LOST -> {
					val lost = "in lava with no way out"
					if (!scrollOut(lost, urgent = true)) fail(Failure.LAVA, lost)
					return
				}
				LavaEscape.State.ELSEWHERE -> return fail(Failure.FOREIGN_TELEPORT, "a teleport out of the lava went somewhere else", "teleported")
				LavaEscape.State.OUT -> Unit
			}
			leaveLava(player)
			releaseKeys()
		}
		val health = player.health / player.maxHealth.toDouble()
		when (lavaGuard.stands(now, health)) {
			LavaGuard.Verdict.WAIT -> coast(player)
			LavaGuard.Verdict.STOP -> fail(
				Failure.LAVA,
				if (health < LavaGuard.LOW_HEALTH) "fell into lava and has ${(health * 100).toInt()} % health left" else "fell into lava twice within ${LavaGuard.AGAIN_TICKS / 1200} minutes",
			)
			LavaGuard.Verdict.GO_ON -> {
				state.phase = interrupted ?: Phase.REPLANNING
				if (interrupted == null && state.hasOpenTrip) replan(player, "out of the lava", From.FEET, back = true)
			}
		}
	}

	private fun interrupt() {
		if (phase == Phase.LAVA) return
		interrupted = beganFrom ?: phase.takeIf { it == Phase.HOLDING || it == Phase.SURVEYING }
		beganFrom = null
		state.phase = Phase.LAVA
	}

	private fun leaveLava(player: LocalPlayer) {
		listener?.invoke(Event("LAVA_OUT", trip, "${fmt(player.x)},${fmt(player.y)},${fmt(player.z)} after ${tick - lavaTick}t"))
		lavaTick = -1L
		falls.reset()
		swimming.reset()
	}

	/** Nothing but the jump key until the `/warp` out of here comes: the body stays at the surface. */
	private fun floatInLava() {
		if (step.isActive && !step.isLanding) step.finish()
		if (!WalkKeys.active) WalkKeys.activate()
		WalkKeys.jump = true
	}

	// ── Walk ────────────────────────────────────────────────────────────

	/**
	 * The feet go on along [path] without a new start. With a [seam] it is the old way up to that cell, beyond the feet: keys,
	 * camera and a warp being prepared notice nothing. Without one it begins about here, and the feet find onto it.
	 */
	private fun goOn(path: WalkPath, seam: Int?) {
		val old = follower ?: return beginWalk(path)
		if (seam == null || launch?.let { it.hop.pathIndex > seam } == true) cancelHop("new way")
		val behind = progress
		scan = if (seam != null) scan?.goOn(path, seam) else null
		follower = old.goOn(along(path.cells), path.walked(), physics, shared = seam != null)
		leapAhead = null
		trip?.path = path
		legStartTick = tick
		if (seam == null) {
			rescue.begin()
			remaining = path.length
		} else {
			remaining = path.length - behind
		}
		log("ON ${fmt(remaining)} blocks${if (seam == null) "" else ", new from ${fmt(path.cellArc(seam) - behind)} ahead"}, jumps=${path.jumps} drops=${path.drops}")
	}

	/** Starts along [path], or goes on with the [prepared] follower the camera already looks along ([planNext]). */
	private fun beginWalk(path: WalkPath, prepared: WalkFollower? = null) {
		follower = prepared ?: follow(path)
		leapAhead = null
		remaining = path.length
		fellBeside = false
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
		return WalkFollower(along(path.cells), path.walked(), lookAhead, physics)
	}

	/** One tick along the path, on foot and through a warp's preparation and flight. */
	private fun tickTravel(client: Minecraft, player: LocalPlayer) {
		val trip = trip ?: return
		val follower = follower ?: return
		val motion = player.deltaMovement
		val friction = frictionUnder(player)
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction)
		remaining = follower.path.whole.length - steer.progress
		planNextLeg(player)
		if (step.isLanding) return tickFlight(client, player, trip, steer, friction)
		if (movesChanged) {
			movesChanged = false
			replan(player, "attributes changed", From.AHEAD)
			if (!onWay) return
		}
		if (!onTheWay(player, trip, follower, steer, friction)) return
		if (falls.depth > WalkFalls.DEEP && steering.lost) {
			// Falling where the path does not: keys up until the feet land (then [onTheWay] plans again).
			cancelHop("falling")
			releaseKeys()
			return steerCamera(player, steer)
		}
		val waits = plan?.required == true
		val late = waits && tick - (plan?.since ?: tick) > SLOW_AFTER_TICKS
		// Off the old way and the new one begins where the feet were: on from here they would only have to come back.
		if (late && plan?.ahead == false) {
			rescue.waits()
			return coast(player)
		}
		// A way that is not known to go on is not run or warped to its end.
		val ends = endsShort && remaining < HopScan.LEG_END_BLOCKS
		if (ends || late) steer.sprint = false
		if (isScrolling) cancelHop("a /warp") else if (launch == null && !waits && !ends) planHop(player, steer)
		if (launch != null) prepareHop(client, player, trip, steer) else if (!aimLeap(player, follower, steer)) steerCamera(player, steer)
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
		if (joinLeap(player, trip, follower, steer, friction) || !onWay) return false
		val expectedFeet = follower.path.lowestGround(follower.segment)
		if (tick >= replanWaitUntil && plan?.required != true) {
			if (player.onGround() && !swimming.afloat && (fellBeside || player.y < expectedFeet - FALL_DEPTH)) {
				trip.falls++
				replan(player, "fell to ${fmt(player.y)} (path ${fmt(expectedFeet)})", From.FEET, back = true)
				return false
			}
			if (swimming.afloat && player.isInWater && steer.water <= 0.0 && !follower.throughWater(player.x, player.y, player.z)) {
				replan(player, "in the water at ${fmt(player.y)} (path ${fmt(expectedFeet)})", From.FEET, back = true)
				replanWaitUntil = tick + REPLAN_WAIT_TICKS
				return false
			}
			val offLimit = when {
				steer.clear -> OFF_PATH_CLEAR
				friction > WalkFollower.NORMAL_FRICTION + 0.01 -> OFF_PATH_SLIPPERY
				else -> WalkFollower.OFF_PATH
			}
			if (steer.offPath > offLimit && carried(player)) {
				trip.offPaths++
				// Again around here: from a stand, and then not over the step that threw the feet off.
				val times = state.replansHere
				replan(player, "off the path by ${fmt(steer.offPath)}", if (times > 0) From.FEET else From.RUN, banEdge = times > 1, back = true)
				return onWay
			}
		}
		val held = WalkRescue.held(liveCells, player.x, player.y, player.z)
		val turns = !aimYaw.isNaN() && abs(Mth.wrapDegrees(aimYaw - player.yRot)) > TURNING || waits
		// The jump key keeps a swimmer up: only the forward key says that it goes on.
		val goes = if (swimming.afloat) !swimming.waits else WalkKeys.anyMovement
		val stands = rescue.stands(
			steer.progress, player.y, held, standsForHop || falls.depth > WalkCells.SLOPE_STEP, goes, turns, steering.sneak, swimming.afloat,
		)
		val hurt = player.health < lastHealth && rescue.hurts(tick) && rescue.standing > BUMP_JUMP_TICKS
		lastHealth = player.health
		if (stands || hurt) {
			cancelHop("stalled")
			stalled(player, steer, hurt)
			return false
		}
		// The cost has the time in the water.
		val planned = maxOf(trip.path.length, trip.path.cost) * ticksPerBlock() * 2.5 + TRIP_SLACK_TICKS
		val since = minOf(if (trip.inLegs) tick - legStartTick else tick - trip.startTick - trip.heldTicks, tick - movedTick)
		if (plan?.required != true && since > planned + (trip.replans + trip.warps + trip.warpFails) * TRIP_SLACK_TICKS) {
			replan(player, "trip over its time (${since}t)", From.AHEAD)
			return onWay
		}
		return true
	}

	// ── Climbs and leaps ────────────────────────────────────────────────

	private fun climbs(cells: WarpCells): WalkClimb? = if (options.climbs) WalkClimb(cells, physics, if (tick < nextHopCheck) null else currentGear()?.let(::climbGear)) else null

	private fun onRung(player: LocalPlayer): Boolean = WalkClimb.climbs(liveCells, Mth.floor(player.x), Mth.floor(player.y), Mth.floor(player.z))

	/** The feet stand where a climb or leap begins: false once they are on it (or plan again), true while a warp past a climb is tried. */
	private fun atMove(player: LocalPlayer, trip: Trip, steer: WalkFollower.Steer): Boolean {
		val leap = isLeap(trip)
		// The leap is off, a way without it is being searched.
		if (isBarred(trip) && plan?.required == true) return true
		if (launch != null) return true
		val warp = isWarp(trip)
		if (warp && waitsForWarp(player, trip)) return false
		if (!leap && tick >= nextHopCheck &&
			if (warp) hopPast(player, steer.progress, "as planned", if (options.warpWays) PLANNED_WARP_BLOCKS else HOP_OUT_BLOCKS) else hopPast(player, steer.progress, "past a climb", leastGain(HOP_OUT_BLOCKS))
		) return true
		// A warp without the mana for it by now, or with something in between: another way is planned.
		beginMove(player, trip, if (warp) null else if (leap) leapAhead ?: leapDrive(trip) else climbDrive(trip))
		return false
	}

	private fun isLeap(trip: Trip): Boolean = trip.path.kindAt(trip.path.ownAt) == WalkLeap.LEAP

	private fun isWarp(trip: Trip): Boolean = trip.path.kindAt(trip.path.ownAt) == WalkWarp.WARP

	private fun climbDrive(trip: Trip): ClimbDrive? {
		val to = trip.path.ownAt
		return climbs(liveCells)?.between(trip.path.cells[to - 1], trip.path.cells[to])?.let { ClimbDrive(liveCells, it, physics, random) }
	}

	private fun climbGear(gear: WarpGear): ClimbWarps.Gear? {
		if (gear.transmissionSlot < 0 || gear.isRare) return null
		val mana = AotvMana.currentMana()
		val cost = Minecraft.getInstance().player?.let(AotvItems::findAotv)?.transmissionManaCost ?: return null
		return ClimbWarps.Gear(gear.transmissionRange, flightTicks + CLIMB_WARP_TICKS, if (mana < 0) UNKNOWN_MANA_WARPS else (mana - options.manaReserve) / cost.coerceAtLeast(1))
	}

	/** On from rung to rung by transmission while [drive] keeps its keys down; true while the camera is theirs. */
	private fun warpAlong(client: Minecraft, player: LocalPlayer, trip: Trip, drive: ClimbDrive): Boolean {
		if (step.isActive) {
			// By hand it got to where it leaves the column.
			if (!step.isLanding && !drive.onColumn && !drive.isBefore && !drive.isOver) step.finish(keepCamera = true) else when (val result = step.tick(client)) {
				EtherwarpStep.Result.Running -> return true
				is EtherwarpStep.Result.Landed -> {
					warpLanded(HotbarSwapGuard.currentTick())
					falls.reset()
					drive.warped()
					trip.warps++
					trip.transmissions++
					step.finish(keepCamera = true)
					listener?.invoke(Event("AOTV", trip, "landed ${result.ticks}t on the climb at ${fmt(player.y)}"))
				}
				is EtherwarpStep.Result.Failed -> {
					trip.warpFails++
					if (result.noMana) landedClickTick = step.clickTick
					if (result.elsewhere) {
						warpLanded(HotbarSwapGuard.currentTick())
						falls.reset()
						drive.warped()
					}
					listener?.invoke(Event("AOTV", trip, "${if (result.refused) "refused" else "failed"} on the climb: ${result.reason}"))
					nextHopCheck = tick + if (result.refused) HOP_REFUSED_PAUSE_TICKS else HOP_FAILED_PAUSE_TICKS
					if (result.surprise) fail(Failure.FOREIGN_TELEPORT, result.reason, "teleported")
					return false
				}
			}
		}
		val gear = currentGear()?.takeIf { it.transmissionSlot >= 0 && !it.isRare && tick >= nextHopCheck }
		if (gear == null) {
			drive.upright = Float.NaN
			return false
		}
		val range = gear.transmissionRange
		val yaw = drive.yaw
		val warps = climbWarps ?: ClimbWarps(along(trip.path.cells), drive.climb, pads::closed).also {
			climbWarps = it
			drive.upright = it.first(yaw, range)?.pitch ?: Float.NaN
		}
		if (!drive.onColumn && !drive.isOver && !(drive.isBefore && player.onGround())) return false
		val find: (Double, Double, Double) -> EtherwarpHops.Hop? =
			if (drive.isBefore) { x, y, z -> warps.findFrom(x, y, z, yaw, range) } else { x, y, z -> warps.find(x, y, z, yaw, range) }
		val hop = find(player.x, player.y, player.z)?.takeIf { !drive.onColumn || warps.isWorth(it, player.xRot) }
		val aim = hop?.aimPoint
		if (aim == null) {
			if (!drive.isBefore) drive.upright = Float.NaN
			return false
		}
		step.beginRunning(
			gear.transmissionSlot, hop.target, hop.landing, range, aim, true, aimPace(turn(player, hop.yaw, hop.pitch), random.nextFloat()),
			find, floatArrayOf(hop.yaw, hop.pitch), warps::takes,
		)
		step.atLaunch = true
		listener?.invoke(Event("AOTV", trip, "start ${short(hop.landing)} on the climb"))
		return step.tick(client) == EtherwarpStep.Result.Running
	}

	private fun leapDrive(trip: Trip): LeapDrive? {
		val to = trip.path.ownAt
		if (!options.leaps || isBarred(trip)) return null
		return WalkLeap(liveCells, physics).planned(trip.path.cells[to - 1], trip.path.cells[to])?.let { LeapDrive(liveCells, it, physics, random) }
	}

	/** Near the end of the walk to a leap the feet go over into it as they run ([LeapDrive.joins]). */
	private fun joinLeap(player: LocalPlayer, trip: Trip, follower: WalkFollower, steer: WalkFollower.Steer, friction: Double): Boolean {
		if (launch != null || trip.path.ownAt == trip.path.cells.size || !isLeap(trip) || isBarred(trip)) return false
		if (follower.path.length - steer.progress > LEAP_AHEAD || !player.onGround()) return false
		val leap = leapAhead ?: leapDrive(trip)?.also { leapAhead = it }
		if (leap == null) {
			// The feet run on meanwhile.
			notAsPlanned(player, trip, From.RUN)
			return false
		}
		val motion = player.deltaMovement
		readBody(player, leap)
		if (!leap.joins(player.x, player.y, player.z, motion.x, motion.y, motion.z, player.yRot, true, friction)) return false
		beginMove(player, trip, leap)
		return true
	}

	private fun readBody(player: LocalPlayer, leap: LeapDrive) {
		leap.stepHeight = player.maxUpStep().toDouble()
		leap.isBlocked = player.horizontalCollision && !player.minorHorizontalCollision
	}

	/**
	 * Up to a leap the camera turns to its landing before the feet stand at its start ([LeapDrive.aim]); false further off, and as
	 * long as there is a corner before it that the feet have to get around first.
	 */
	private fun aimLeap(player: LocalPlayer, follower: WalkFollower, steer: WalkFollower.Steer): Boolean {
		val leap = leapAhead ?: return false
		val left = follower.path.length - steer.progress
		if (swimming.afloat || !leap.isAimed && left > LEAP_LOOK &&
			(left > player.deltaMovement.horizontalDistance() * LEAP_LOOK_TICKS + LEAP_LOOK || !leap.startsAt(steer.targetX, steer.targetZ))
		) return false
		val dx = steer.targetX - player.x
		val dz = steer.targetZ - player.z
		leap.aim(player.x, player.y, player.z, EtherwarpRays.yawOf(dx, dz), brakes = steer.brake || steer.arrived || sqrt(dx * dx + dz * dz) < WalkFollower.MIN_HEADING)
		aimCamera(player, leap.yaw, leap.pitch)
		return true
	}

	/** The climb or leap ahead failed or is not as planned: this trip goes without it, and without its like over the same gap. */
	private fun bar(trip: Trip) {
		val from = trip.path.cells[trip.path.ownAt - 1]
		val to = trip.path.cells[trip.path.ownAt]
		state.banned.add(WalkSearch.edgeKey(from, to))
		if (isLeap(trip)) state.missed.add(from, to)
	}

	private fun isBarred(trip: Trip): Boolean = state.banned.contains(WalkSearch.edgeKey(trip.path.cells[trip.path.ownAt - 1], trip.path.cells[trip.path.ownAt]))

	private fun notAsPlanned(player: LocalPlayer, trip: Trip, from: From) {
		bar(trip)
		val text = "the ${moveName(trip)} at ${short(trip.path.cells[trip.path.ownAt - 1])} is not as planned"
		// Right from where the feet stand now another one may go.
		if (isWarp(trip) && looksForWarps(player, text, room = null, replans = true)) return
		replan(player, text, from)
	}

	/** From this tick on [next] has the keys; null: the blocks are not as planned. */
	private fun beginMove(player: LocalPlayer, trip: Trip, next: MoveDrive?) {
		val to = trip.path.ownAt
		val name = moveName(trip)
		if (next == null) return notAsPlanned(player, trip, From.FEET)
		drive = next
		leapAhead = null
		climbWarps = null
		state.phase = Phase.MOVING
		log("${name.uppercase()} ${short(trip.path.cells[to - 1])} -> ${short(trip.path.cells[to])}")
		listener?.invoke(Event(name.uppercase(), trip, "start ${short(trip.path.cells[to])}"))
		pressMove(player, next)
	}

	private fun moveName(trip: Trip): String = if (isLeap(trip)) "leap" else if (isWarp(trip)) "warp" else "climb"

	private fun pressMove(player: LocalPlayer, drive: MoveDrive, looks: Boolean = true) {
		val motion = player.deltaMovement
		if (drive is LeapDrive) readBody(player, drive)
		drive.press(player.x, player.y, player.z, motion.x, motion.y, motion.z, player.yRot, player.onGround(), frictionUnder(player))
		WalkKeys.forward = drive.forward > 0
		WalkKeys.back = drive.forward < 0
		WalkKeys.left = drive.left > 0
		WalkKeys.right = drive.left < 0
		WalkKeys.sprint = drive.sprint
		WalkKeys.jump = drive.jump
		steering.takeOver(drive.forward, drive.left, drive.sprint)
		holdEdge(drive.sneak)
		if (looks) HumanRotation.setTarget(player, drive.yaw, drive.pitch, pace = WALK_PACE)
	}

	private fun tickMove(client: Minecraft, player: LocalPlayer) {
		val trip = trip ?: return
		val current = drive ?: return
		val warps = current is ClimbDrive && warpAlong(client, player, trip, current)
		if (phase != Phase.MOVING) return
		// In front of the column and at its edge the feet wait for it.
		if (warps && (current as ClimbDrive).let { it.isBefore || it.isOver }) {
			holdEdge(false)
			return releaseKeys()
		}
		pressMove(player, current, looks = !warps)
		if (!current.isDone && !current.hasFailed) return
		if (step.isActive) step.finish(keepCamera = true)
		drive = null
		val to = trip.path.ownAt
		val name = moveName(trip)
		if (current.isDone) {
			listener?.invoke(Event(name.uppercase(), trip, "done"))
			trip.path = trip.path.tail(liveCells, to)
			movedTick = tick
			if (trip.path.cells.size == 1) return endOfWay(player, "a $name onto the spot")
			beginWalk(trip.path)
			// The run goes on with this tick.
			return tickTravel(client, player)
		}
		trip.stalls++
		listener?.invoke(Event(name.uppercase(), trip, "failed ${current.failure}"))
		bar(trip)
		// Off the rungs it may take a while until the feet stand and the plan can start.
		state.phase = Phase.REPLANNING
		replan(player, "the $name failed: ${current.failure}", From.FEET)
	}

	// ── Warp ────────────────────────────────────────────────────────────

	/**
	 * What the walk may teleport with, read from the hotbar and the action bar every [GEAR_TICKS] at most: the Aspect of the
	 * Void or End ([AotvItems.findAotv], one with Etherwarp first) for an etherwarp when it has Etherwarp and there is mana
	 * for one, and for an instant transmission when there is mana for that (unknown mana tries, a refusal then pauses the
	 * warps); in the Rift the Aspect of the Leech ([AotvItems.findLeech]) for a short one. Null: the walk goes on on foot.
	 */
	private fun currentGear(every: Long = GEAR_TICKS): WarpGear? {
		if (tick - gearTick >= every || tick < gearTick) {
			gearTick = tick
			gear = readGear()
		}
		return gear
	}

	private fun readGear(): WarpGear? = if (options.warps) readAotv() else noGear("warps are off: walking")

	private fun readAotv(): WarpGear? {
		val client = Minecraft.getInstance()
		// The one Aspect that works in the Rift, and only there.
		val leech = if (LocationTracker.currentIsland == IslandType.THE_RIFT) client.player?.let(AotvItems::findLeech) else null
		val aotv = leech ?: client.player?.let(AotvItems::findAotv) ?: return noGear("no Aspect of the Void or End in the hotbar: walking")
		if (leech == null) TravelPads.noAbilities(
			LocationTracker.currentIsland,
			place = { LocationTracker.sidebarLines(client).firstNotNullOfOrNull(LocationTracker::zoneFromSidebarLine) },
			menuItem = { client.player?.let { SkyBlockItemIds.of(it.inventory.getItem(MENU_SLOT)) } },
		)?.let { return noGear("no abilities here ($it): walking") }
		val mana = AotvMana.currentMana()
		val reserve = options.manaReserve
		if ((leech != null || reserve > 0) && AotvMana.isBehind(landedMs)) return noGear("the mana left after a warp is not shown yet: walking", lacksMana = true)
		val etherwarp = aotv.etherwarp && AotvMana.affords(aotv.etherwarpManaCost, reserve)
		val transmission = AotvMana.affords(aotv.transmissionManaCost, reserve)
		if (!transmission && !etherwarp) {
			// Without the number where it is short most of the time: a line in the log for every one of them.
			return noGear("${if (leech == null) "$mana" else "the"} mana is not enough for a transmission (${aotv.transmissionManaCost}${if (reserve > 0) " and $reserve to keep" else ""}): walking", lacksMana = true)
		}
		noteGear(
			when {
				leech != null -> "the Aspect of the Leech: ${aotv.transmissionRange.toInt()} blocks for ${aotv.transmissionManaCost} mana"
				etherwarp -> "etherwarps and transmissions"
				aotv.etherwarp -> "$mana mana: transmissions only until an etherwarp's ${aotv.etherwarpManaCost}"
				else -> "no Etherwarp on the Aspect: transmissions only"
			},
		)
		return WarpGear(
			if (etherwarp) aotv.slot else -1, aotv.etherwarpRange, if (transmission) aotv.slot else -1, aotv.transmissionRange,
			if (leech != null) AotvMana.refillTicks(aotv.transmissionManaCost) * MANA_SHARE else 0.0,
		)
	}

	/** With little mana, or some to keep, no warp is planned before the action bar shows what the last one left. */
	private val countsMana: Boolean get() = options.manaReserve > 0 || gear?.isRare == true

	/** [least] blocks for a warp of the AOTV; one that is rare ([WarpGear.isRare]) is worth its mana, by the time of its click still about that. */
	private fun leastGain(least: Double): Double {
		if (currentGear()?.isRare != true) return least
		val pace = pace()
		return maxOf(least, pace.minSaved(pace.transmissionTicks, least) - HopScan.SPACING)
	}

	private fun noGear(note: String, lacksMana: Boolean = false): WarpGear? {
		this.lacksMana = lacksMana
		noteGear(note)
		return null
	}

	/** Logs what the walk may teleport with (or why it goes on foot) once per change. */
	private fun noteGear(note: String) {
		if (note == gearNote) return
		gearNote = note
		log("WARP GEAR $note")
	}

	private fun pace(): HopScan.Pace =
		HopScan.Pace(ticksPerBlock(), flightTicks + ETHERWARP_OVERHEAD_TICKS, flightTicks + TRANSMISSION_OVERHEAD_TICKS + (gear?.manaTicks ?: 0.0), water, physics)

	/** On the run: one more look ahead for a warp, and its preparation once the feet are close enough to its launch point. */
	private fun planHop(player: LocalPlayer, steer: WalkFollower.Steer) {
		if (tick < nextHopCheck || !carried(player) || swimming.afloat && swimming.deep) return
		val gear = currentGear() ?: return
		val path = trip?.path ?: return
		if (path.waypoints.size < 2) return
		val pace = pace()
		val scan = scan ?: HopScan(liveCells, path).also { scan = it }
		val stride = stride(player)
		scan.step(steer.progress, stride.slide, gear, pace) { noWarpTarget(it, scan.lava) }
		if (!scan.isReady) return
		val best = scan.best(steer.progress, pace, gear) { if (scan.leadsOn(it, endsShort)) standing(it, path, player, gear, steer.progress, stride) else null } ?: return
		// One from below a drop waits until the feet are over the edge: the fall takes its time, and they need the view until then.
		if (steer.progress + runsOn(best, untilClick(best, player, gear), stride) < best.arc || path.returnsUntil(path.cellAt(steer.progress)) < path.cellAt(best.arc)) return
		path.pointAt(best.arc, point)
		val aim = aimPoint(best.hop, path, best.arc) ?: run {
			badWarpTargets.add(best.hop.target)
			return
		}
		startHop(player, best, aim, gear, "${fmt(stride.now)} blocks a tick")
	}

	/** How the feet move now: blocks of the last tick, those of one at full speed, and the share of a tick's way kept as motion. */
	private class Stride(val now: Double, private val full: Double, private val keep: Double) {
		/** The blocks they cover in the next [ticks], in the last [slow] of them at [creep] of the full speed. */
		fun covers(ticks: Double, slow: Double = 0.0, creep: Double = 0.0): Double = HopScan.covers(ticks, now, full, keep, slow, creep)

		/** So many ticks of their speed they slide on once the keys are up, and so many blocks. */
		val slideTicks: Double get() = keep / (1.0 - keep)
		val slide: Double get() = now * slideTicks

		/** Blocks until they stand when the keys go up after one more tick. */
		val stop: Double get() = covers(1.0 + SLIDE_TICKS, slow = SLIDE_TICKS)
		val ticksPerBlock: Double get() = 1.0 / maxOf(now, full)
	}

	private fun stride(player: LocalPlayer): Stride {
		val friction = frictionUnder(player)
		val keep = if (swimming.afloat) LiquidPhysics.WATER_KEEP else friction * WalkFollower.GROUND_KEEP
		val now = player.deltaMovement.horizontalDistance() / keep
		return Stride(now, if (swimming.afloat || friction > WalkFollower.NORMAL_FRICTION + 0.01) now else minOf(recent, physics.runSpeed), keep)
	}

	/** Ticks until the click of [launch] begun now: the camera is on its target then and the item in hand. */
	private fun untilClick(launch: HopScan.Launch, player: LocalPlayer, gear: WarpGear): Double {
		val hop = launch.hop
		val turn = turn(player, hop.yaw, hop.pitch)
		val turning = HumanRotation.ticksFor(turn, aimPace(turn, 0.5f))
		return HopScan.prepareTicks(player.inventory.selectedSlot == gear.slotFor(hop), turning)
	}

	/** Blocks the feet run on during a turn of [ticks] to [launch]; they sneak at its end for an etherwarp. */
	private fun runsOn(launch: HopScan.Launch, ticks: Double, stride: Stride): Double =
		if (launch.hop.isTransmission) stride.covers(ticks) else stride.covers(ticks, slow = SNEAK_TICKS, creep = SNEAK_SHARE)

	/** Blocks the feet run on while the view, [off] degrees off the way, turns so far that the keys go up, and slide after that. */
	private fun slidesOn(off: Double, stride: Stride): Double {
		val ticks = VIEW_LEAVES_TICKS * (1.0 - off / WalkSteering.AIMS_BESIDE).coerceIn(0.0, 1.0)
		return stride.covers(ticks + SLIDE_TICKS, slow = SLIDE_TICKS)
	}

	/**
	 * Ticks the feet stand before the click of [launch] because the camera is not on its target before they lose sight of it, or
	 * because the target lies beside or behind the way. Null when they would run past it all the same: a transmission to the front
	 * is only clicked on the run.
	 */
	private fun standing(launch: HopScan.Launch, path: WalkPath, player: LocalPlayer, gear: WarpGear, progress: Double, stride: Stride): Double? {
		val ticks = untilClick(launch, player, gear)
		val transmission = launch.hop.isTransmission
		// The feet stop for an etherwarp's target, for a transmission only where the view leaves the way.
		if (!transmission && progress + stride.slide > launch.last) return null
		if (aside(path, launch.arc, launch.hop.yaw)) {
			return if (transmission && progress + slidesOn(0.0, stride) > launch.last) null else maxOf(0.0, ticks - VIEW_LEAVES_TICKS) + SLOW_START_TICKS
		}
		val past = progress + runsOn(launch, ticks, stride) - launch.last
		return if (past <= 0.0) 0.0 else if (transmission) null else past * stride.ticksPerBlock + SLOW_START_TICKS
	}

	/** From arc length [arc] of [path] a view of [yaw] is so far off the way that nobody runs on along it ([WalkSteering]). */
	private fun aside(path: WalkPath, arc: Double, yaw: Float): Boolean {
		val from = (arc - APPROACH_BLOCKS).coerceAtLeast(0.0)
		path.pointAt(from, point)
		val x = point[0]
		val z = point[2]
		path.pointAt(from + APPROACH_BLOCKS, point)
		return abs(Mth.wrapDegrees(yaw - EtherwarpRays.yawOf(point[0] - x, point[2] - z))) > WalkSteering.AIMS_BESIDE
	}

	/** The point a hop from arc length [arc] of [path] aims at: a transmission's own, a random robust one of an etherwarp's target. */
	private fun aimPoint(hop: EtherwarpHops.Hop, path: WalkPath, arc: Double): DoubleArray? = hop.aimPoint ?: run {
		path.pointAt(arc, point)
		EtherwarpRays.bestAimPoint(
			LadderRays.of(liveCells), point[0], point[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, point[2], hop.target, gear?.range ?: 0.0, random.nextLong() or 1L,
		)
	}

	private fun startHop(player: LocalPlayer, found: HopScan.Launch, aim: DoubleArray, gear: WarpGear, note: String) {
		val hop = found.hop
		launch = found
		val range = if (hop.isTransmission) gear.transmissionRange else gear.range
		val lava = LavaEdges(liveCells)
		step.beginRunning(
			gear.slotFor(hop), hop.target, hop.landing, range, aim, hop.isTransmission, aimPace(turn(player, hop.yaw, hop.pitch), random.nextFloat()),
			{ x, y, z -> insteadOfHop(x, y, z, lava) },
		) { cell ->
			// The way as it is by then: a new piece may have taken over since.
			val path = trip?.path
			path != null && !lava.harms(cell) && landingIndex(path, cell)?.let { path.cellArc(it) - rescue.progress >= leastGain(HopScan.MIN_LANDING_GAIN) } == true
		}
		beganHop(found, note)
	}

	/** What the walk warps to from the feet at ([x], [y], [z]), which do not get [launch] from there: the camera is about there already. */
	private fun insteadOfHop(x: Double, y: Double, z: Double, lava: LavaEdges): EtherwarpHops.Hop? {
		val current = launch ?: return null
		val path = trip?.path ?: return null
		val gear = currentGear() ?: return null
		val progress = rescue.progress
		val from = path.cellAt(progress)
		val hop = if (current.hop.isTransmission) {
			EtherwarpHops.findTransmission(liveCells, x, y, z, path, from, gear.transmissionRange, leastGain(HopScan.MIN_TRANSMISSION_BLOCKS), skip = { noWarpTarget(it, lava) })
		} else {
			badWarpTargets.add(current.hop.target)
			EtherwarpHops.find(liveCells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, path, from, gear.range, HopScan.MIN_ETHERWARP_BLOCKS, skip = { noWarpTarget(it, lava) })
				?.takeIf { HopScan.turn(current.hop.yaw, current.hop.pitch, it.yaw, it.pitch) < INSTEAD_TURN }
		}
		// One over water has to get over it.
		if (hop == null || gear.slotFor(hop) < 0 || (current.extra > 0.0 && hop.pathIndex < current.hop.pathIndex)) return null
		launch = HopScan.Launch(hop, progress, path.cellArc(hop.pathIndex), current.extra, last = progress)
		return hop
	}

	private fun beganHop(found: HopScan.Launch, note: String) {
		val hop = found.hop
		val path = trip?.path ?: return
		state.phase = Phase.WARPING
		val kind = if (hop.isTransmission) "TRANSMISSION" else "HOP"
		log(
			"$kind onto ${short(hop.target)} landing ${short(hop.landing)} (path cell ${hop.pathIndex}/${path.cells.size - 1}) saves ${fmt(hop.saved)} blocks" +
				"${if (found.extra > 0.0) " and water worth ${fmt(found.extra)}" else ""}, ${fmt(hop.distance)} away, from ${fmt(found.arc)} at ${fmt(rescue.progress)}, $note",
		)
		listener?.invoke(Event(warpEvent(hop), trip, "start ${short(hop.landing)} saves ${fmt(hop.saved)}"))
	}

	/**
	 * No warp goes to [target] (the floor block of an etherwarp, the feet cell of a transmission): it was turned down on this
	 * trip, or the feet would land beside a pad or in or beside something harmful.
	 */
	private fun noWarpTarget(target: Long, lava: LavaEdges): Boolean {
		if (badWarpTargets.contains(target)) return true
		if (safeWarpTargets.contains(target)) return false
		val bad = landsBadly(liveCells, pads, lava, target)
		(if (bad) badWarpTargets else safeWarpTargets).add(target)
		return bad
	}

	/**
	 * The path cell a landing on [cell] goes on from: the cell itself, or the furthest one within [reach] blocks of it that a
	 * straight walk leads to (a transmission often lands a block beside the path); next to it only at its own height. None
	 * beside a pad.
	 */
	private fun landingIndex(path: WalkPath, cell: Long, reach: Int = 1): Int? {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		var beside: Int? = null
		// A ray that ends a little over the floor drops the feet onto it.
		if (!WalkCells.standable(liveCells, cell)) {
			val below = (1..MAX_LANDING_DROP).firstOrNull { WalkCells.standable(liveCells, x, y - it, z) } ?: return null
			return landingIndex(path, BlockPos.asLong(x, y - below, z), reach)
		}
		if (pads.closed(cell)) return null
		for (index in path.cells.size - 1 downTo 0) {
			val other = path.cells[index]
			if (other == cell) return index
			val otherY = BlockPos.getY(other)
			if (beside != null || abs(otherY - y) >= reach || abs(BlockPos.getX(other) - x) > reach || abs(BlockPos.getZ(other) - z) > reach) continue
			val step = if (reach == 1) WalkCells.STEP_HEIGHT else physics.stepHeight
			if (WalkCells.lineWalkable(
					liveCells, x + 0.5, z + 0.5, BlockPos.getX(other) + 0.5, BlockPos.getZ(other) + 0.5, y, WalkCells.feetY(liveCells, cell), otherY, step,
				)
			) {
				beside = index
			}
		}
		return beside
	}

	/** Walker event kind of a hop: WARP for an etherwarp, AOTV for a transmission. */
	private fun warpEvent(hop: EtherwarpHops.Hop): String = if (hop.isTransmission) "AOTV" else "WARP"

	/** The feet stand for the warp: it is clicked standing, or the creep did not get it into sight. */
	private val standsForHop: Boolean get() = hopsOut || step.wantsStand

	/** The warp before its click: [EtherwarpStep] turns and clicks. */
	private fun prepareHop(client: Minecraft, player: LocalPlayer, trip: Trip, steer: WalkFollower.Steer) {
		val current = launch ?: return
		// The caller may have used some since.
		if (options.manaReserve > 0 && (currentGear(every = 1L)?.slotFor(current.hop) ?: -1) < 0) return cancelHop("no mana to spare")
		val stride = stride(player)
		step.atLaunch = steer.progress > current.arc - LAUNCH_SLOWDOWN
		step.atLast = !current.hop.isTransmission && steer.progress + stride.stop > current.last
		step.slide = 1.0 + stride.slideTicks
		step.rests = (step.wantsStand || !WalkKeys.anyMovement) && steer.progress + stride.slide > current.arc - LAUNCH_SPREAD
		// Until the feet get to the launch point the view does not leave their way: they would stop short of it.
		val way = EtherwarpRays.yawOf(steer.targetX - player.x, steer.targetZ - player.z)
		val left = if (abs(Mth.wrapDegrees(current.hop.yaw - way)) > WalkSteering.AIMS_BESIDE) {
			slidesOn(abs(Mth.wrapDegrees(player.yRot - way)).toDouble(), stride)
		} else {
			runsOn(current, gear?.let { untilClick(current, player, it) } ?: 0.0, stride)
		}
		step.along = if (!step.wantsStand && steer.progress + left < current.arc) way else Float.NaN
		when (val result = step.tick(client)) {
			is EtherwarpStep.Result.Failed -> failed(player, trip, launch ?: current, result)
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
				val after = next
				// Nothing is left to walk where the way ends with this warp: a key still down there would carry the feet a block past it.
				if (steer.arrived || after?.lets == true || after?.rest?.cells?.size == 1 || after?.launch?.let(::standsAfter) == true) return coast(player)
				steerKeys(player, steer, friction)
				if (after == null || landsOn(after)) return
				log("HOP keys up: they would lead off the landing")
				after.lets = true
				releaseKeys()
			}
			is EtherwarpStep.Result.Landed -> {
				flightTicks += (flight - flightTicks) * FLIGHT_SMOOTHING
				landed(player, trip, current, result.ticks)
				steerOn(player, friction)
			}
			is EtherwarpStep.Result.Failed -> {
				failed(player, trip, current, result)
				steerOn(player, friction)
			}
		}
	}

	/** The keys that are down now keep the feet on the ground along the way [after] when the warp puts them down in the next tick. */
	private fun landsOn(after: Next): Boolean {
		val cell = step.landingCell
		val y = if (WalkCells.standable(liveCells, cell)) WalkCells.feetY(liveCells, cell) else BlockPos.getY(cell).toDouble()
		return steering.landsOn(BlockPos.getX(cell) + 0.5, y, BlockPos.getZ(cell) + 0.5, after.follower, body, AutomationInput.sneak)
	}

	/** An etherwarp [next] whose target is out of sight after a step from the landing: the feet land standing for it. */
	private fun standsAfter(next: HopScan.Launch): Boolean =
		!next.hop.isTransmission && Stride(0.0, physics.runSpeed, WalkFollower.NORMAL_FRICTION * WalkFollower.GROUND_KEEP).stop > next.last

	/**
	 * The keys for where a warp set the feet down, in the same tick: with those of the flight they would run on, off a narrow
	 * landing, and up they would go for a tick at every warp.
	 */
	private fun steerOn(player: LocalPlayer, friction: Double) {
		if (phase != Phase.WALKING && phase != Phase.WARPING) return
		val follower = follower ?: return
		val motion = player.deltaMovement
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction)
		readBody(player, friction)
		swimming.look(body)
		if (steer.arrived) coast(player) else steerKeys(player, steer, friction)
	}

	/**
	 * In flight: the rest of the path from the landing cell, the hop from there, and the camera on its way to that hop's
	 * target or along the rest of the way.
	 */
	private fun planNext(player: LocalPlayer, trip: Trip) {
		val next = next ?: run {
			val index = landingIndex(trip.path, step.landingCell) ?: launch?.hop?.pathIndex ?: return
			val rest = trip.path.tail(along(trip.path.cells), index)
			Next(rest, HopScan(liveCells, rest, launch?.hop), follow(rest)).also { next = it }
		}
		val rest = next.rest
		if (rest.cells.size < 2) return
		val gear = if (countsMana) null else currentGear()
		if (next.launch == null && gear != null && tick >= nextHopCheck) {
			val pace = pace()
			// Two looks per tick: the camera is to turn on well before the landing.
			repeat(2) { next.scan.step(0.0, 0.0, gear, pace) { noWarpTarget(it, next.scan.lava) } }
			val best = if (next.scan.isReady) next.scan.best(0.0, pace, gear) { launch -> 0.0.takeIf { next.scan.leadsOn(launch, endsShort) } } else null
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
			HumanRotation.setTarget(player, rotation[0], rotation[1], pace = aimPace(turn(player, rotation[0], rotation[1]), 0.0f))
		} else {
			// Where the walk from the landing cell looks: it goes on at once then.
			steerCamera(player, next.follower.update(x, y, z, 0.0, 0.0, onGround = true), x, z)
		}
	}

	private fun landed(player: LocalPlayer, trip: Trip, current: HopScan.Launch, ticks: Int) {
		warpLanded(HotbarSwapGuard.currentTick())
		falls.reset()
		swimming.reset()
		recent = physics.runSpeed
		trip.warps++
		if (current.hop.isTransmission) trip.transmissions++
		trip.warpSaved += current.hop.saved
		log("HOP landed after ${ticks}t at ${fmt(player.x)},${fmt(player.y)},${fmt(player.z)}")
		listener?.invoke(Event(warpEvent(current.hop), trip, "landed ${ticks}t saved ${fmt(current.hop.saved)}"))
		// The rest of the path from the landing cell on is still the way (part of the planned one).
		val after = next
		var rest = after?.rest ?: trip.path.tail(along(trip.path.cells), landingIndex(trip.path, step.landingCell) ?: current.hop.pathIndex)
		val besideGoal = standingCell(player)?.takeIf { rest.cells.size == 1 && state.isShortOf(it) }
		// The last step onto a goal of one cell is on foot.
		if (besideGoal != null) rest = standing(besideGoal, rest.end)
		trip.path = rest
		val follow = after?.launch
		val aim = after?.aim
		launch = null
		hopsOut = false
		next = null
		// The mana or the item may be gone since the next warp was planned: then it is on foot, without its sneak.
		val gear = gear?.takeIf { follow != null && it.slotFor(follow.hop) >= 0 }
		val chained = follow != null && aim != null && gear != null && rest.cells.size > 1
		step.finish(keepCamera = true, keepSneak = chained && !follow.hop.isTransmission)
		if (rest.cells.size == 1) {
			return endOfWay(player, "warped onto the spot")
		}
		beginWalk(rest, after?.follower?.takeIf { besideGoal == null })
		rescue.landed()
		scan = after?.scan?.takeIf { besideGoal == null }
		if (!chained) return
		startHop(player, follow, aim, gear, "chained")
		step.atLast = standsAfter(follow)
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
			// The warp went a little off its cell: on along the way when it is right there, else a new one from here.
			warpLanded(HotbarSwapGuard.currentTick())
			falls.reset()
			swimming.reset()
			val index = standingCell(player)?.let { landingIndex(trip.path, it, ELSEWHERE_REACH) }
			if (index != null && trip.path.cells.size - index > 1) {
				val rest = trip.path.tail(along(trip.path.cells), index)
				trip.path = rest
				beginWalk(rest)
				return rescue.landed()
			}
			return replan(player, "the warp landed off its cell", From.FEET, back = true)
		}
		// On foot along the same path (leaving it replans as usual).
		rescue.begin()
		nextHopCheck = tick + if (result.refused) HOP_REFUSED_PAUSE_TICKS else HOP_FAILED_PAUSE_TICKS
		missesWaterWarp(player, current)
	}

	/** The way counted on [launch] to get over the water ([WaterWay]): without it another warp or a way around is quicker than the swim. */
	private fun missesWaterWarp(player: LocalPlayer, launch: HopScan.Launch) {
		if (launch.extra > 0.0 && state.replansHere < MAX_WATER_REPLANS) replan(player, "no warp over the water", From.FEET)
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
		val yaw = if (sqrt(dx * dx + dz * dz) > WalkFollower.MIN_LOOK_DISTANCE || aimYaw.isNaN()) EtherwarpRays.yawOf(dx, dz) else aimYaw
		val down = steer.groundY + WalkCells.EYE_HEIGHT - (steer.lookY + lookHeight)
		val pitch = Math.toDegrees(atan2(down, steer.lookDistance)).toFloat().coerceIn(MIN_WALK_PITCH, MAX_WALK_PITCH)
		if (swimming.afloat && !swimming.pitch.isNaN()) return aimCamera(player, yaw, swimming.pitch)
		// Up and down the view rests as long as to the sides, and then moves along with the turn ([WalkView]).
		val rests = abs(Mth.wrapDegrees(yaw - aimYaw)) < 0.1f && abs(pitch - aimPitch) < PITCH_CALM
		aimCamera(player, yaw, if (rests) aimPitch else pitch)
	}

	private fun aimCamera(player: LocalPlayer, yaw: Float, pitch: Float) {
		aimYaw = yaw
		aimPitch = pitch
		// The feet wait for a turn onto another way ([WalkSteering]): it is a quick one.
		val turn = abs(Mth.wrapDegrees(yaw - player.yRot))
		val pace = if (turn > QUICK_TURN) maxOf(QUICK_PACE + random.nextFloat() * QUICK_PACE_SPREAD, widePace(turn.toDouble())) else WALK_PACE
		HumanRotation.setTarget(player, yaw, pitch, track = true, slack = HumanRotation.WALK_SLACK, pace = pace)
	}

	/** Degrees the camera has to turn to ([yaw], [pitch]). */
	private fun turn(player: LocalPlayer, yaw: Float, pitch: Float): Double = HopScan.turn(player.yRot, player.xRot, yaw, pitch)

	/** Pace of a turn by [degrees] onto a warp's target, somewhere in its range ([share], 0 to 1). */
	private fun aimPace(degrees: Double, share: Float): Float = maxOf(TURN_PACE_MIN + share * TURN_PACE_SPREAD, widePace(degrees))

	/** At its fastest a turn makes about 4.5 degrees a tick times the root of its degrees, less at a slower pace: this one keeps it below 40. */
	private fun widePace(degrees: Double): Float = (0.125 * sqrt(degrees)).toFloat()

	private fun steerKeys(player: LocalPlayer, steer: WalkFollower.Steer, friction: Double = frictionUnder(player), release: Boolean = standsForHop) {
		readBody(player, friction)
		if (swimming.afloat) return swimKeys(steer.takeUnless { release })
		// With an AOTV warps cover the ground, and they begin on it. Near a pad every tick needs keys to go by.
		steering.update(steer, body, release, aims = launch != null, sprintJumps = sprintJumps && gear?.isRare != false && !pads.isNear)
		// Jump at a planned step, or once when the feet push against an unplanned lip for a few ticks and nothing else gets over it: a lip, no wall.
		val bump = !release && !steering.sneak && !steering.waits && player.horizontalCollision && player.onGround() && !body.waitsForAutostep &&
			rescue.standing in BUMP_JUMP_TICKS + 1..BUMP_JUMP_TICKS + 2 && player.deltaMovement.horizontalDistance() < BUMP_SPEED &&
			WalkRescue.onlyJumps(liveCells, player.x, player.y, player.z, steer.targetX - player.x, steer.targetZ - player.z, physics.stepHeight, minOf(physics.jumpReach, BUMP_HEIGHT))
		press(PadKeys.Keys(steering.forward, steering.left, steering.sprint, steering.sneak, steering.jump || bump))
	}

	/** The [wanted] keys go down, or those that keep the slide off a pad or a portal nearby ([PadGuard.keys]). */
	private fun press(wanted: PadKeys.Keys) {
		val keys = pads.keys(liveCells, body, wanted) ?: wanted
		steering.takeOver(keys.forward, keys.left, keys.sprint)
		WalkKeys.forward = keys.forward > 0
		WalkKeys.back = keys.forward < 0
		WalkKeys.left = keys.left > 0
		WalkKeys.right = keys.left < 0
		WalkKeys.sprint = keys.sprint
		WalkKeys.jump = keys.jump
		holdEdge(keys.sneak)
	}

	private fun readBody(player: LocalPlayer, friction: Double) {
		body.read(player, physics, friction, falls.depth, HumanRotation.yawSpeed, if (HumanRotation.isActive) HumanRotation.targetYaw else Float.NaN)
		body.air = air.ticks
		body.sneaks = step.holdsSneak
	}

	/** The keys in the water, along [steer] or only to stay at its surface. A warp needs the body upright. */
	private fun swimKeys(steer: WalkFollower.Steer?) {
		if (!WalkKeys.active) WalkKeys.activate()
		swimming.update(steer, body, water, upright = launch != null)
		steering.takeOver(swimming.forward, swimming.left, swimming.sprint)
		WalkKeys.release()
		WalkKeys.forward = swimming.forward > 0
		WalkKeys.back = swimming.forward < 0
		WalkKeys.left = swimming.left > 0
		WalkKeys.right = swimming.left < 0
		WalkKeys.sprint = swimming.sprint
		WalkKeys.jump = swimming.jump
		holdEdge(false)
	}

	/** Keys up: the walk goes on from none later. */
	private fun releaseKeys() {
		WalkKeys.release()
		steering.takeOver(0)
	}

	/** Keys up while the way is planned: the run slides on, held at an edge as on the walk. In the water it stays at the surface. */
	private fun coast(player: LocalPlayer) {
		if (swimming.afloat) return swimKeys(null)
		releaseKeys()
		val speed = player.deltaMovement.horizontalDistance()
		if (speed < STILL_SPEED) {
			// Feet that sneak at an edge hold it to the very end of the slide: its last hundredth of a block may lead over it.
			if (speed < AT_REST_SPEED) holdEdge(false)
			return
		}
		steerKeys(player, idle, release = true)
	}

	/**
	 * Under something that holds the body down nothing counts but the nearest place with a surface ([LiquidCells.wayUp]): it goes
	 * there first, all of it, for as long as the air lasts; on a [Dive] to the water over that cell if it gets there. False when it
	 * is under nothing, or knows no such place.
	 */
	private fun rises(player: LocalPlayer): Boolean {
		val clear = standingCell(player) != null
		if (!body.eyesUnder || step.isLanding || clear && !LiquidCells.pressed(liveCells, player.x, player.y, player.z)) {
			if (riseTicks > 0 && !isTravelling) HumanRotation.clear()
			riseTicks = 0
			return false
		}
		val way = LiquidCells.wayUp(liveCells, player.x, player.y, player.z, dive?.cell) ?: return false
		// Its middle is out already: on to the middle of that cell.
		val next = way.getOrNull(1) ?: if (clear) way[0] else return false
		if (++riseTicks > RISE_TICKS) return false
		cancelHop("under water")
		idle.targetX = BlockPos.getX(next) + 0.5
		idle.targetZ = BlockPos.getZ(next) + 0.5
		idle.lookX = idle.targetX
		idle.lookZ = idle.targetZ
		if (way.size > 1) aimCamera(player, EtherwarpRays.yawOf(idle.targetX - player.x, idle.targetZ - player.z), 0.0f)
		swimKeys(idle)
		return true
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
			aroundPlayers = true
			// The way around them once; when the feet still press against them, out of there like out of any other stall.
			if (state.heldUp(player.x, player.z)) {
				trip.stalls++
				replan(player, "a player in the way $at", From.FEET)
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
		val stalls = state.stalled(at, goalDistance(player))
		val stuck = "stalled $stalls times, last $at"
		val left = if (trip.inLegs) state.goal?.distance(player.x, player.y, player.z) ?: 0.0 else remaining
		// Along the way, not to the steering point: that one jumps to and fro when the feet stutter.
		val path = follower?.path?.takeIf { steer != null }
		path?.pointAt((steer?.progress ?: 0.0) + STALL_LOOK, point)
		val dx = if (path != null) point[0] - player.x else 0.0
		val dz = if (path != null) point[2] - player.z else 0.0
		releaseKeys()
		backOnWay = false
		val hop = { !isScrolling && steer != null && hopPast(player, steer.progress, "out of a stall") }
		val way = rescue.next(liveCells, tick, player.x, player.y, player.z, dx, dz, left, hop, { scrollOut(stuck) }, hurts, onlyWarps)
		if (steer != null) follower?.let { rescue.ban(it.path, steer.segment, player.x, player.z, standingCell(player)) }
		log("STALL $stalls $at: $way")
		when (way) {
			WalkRescue.Step.BACK_OFF, WalkRescue.Step.STEP_ASIDE, WalkRescue.Step.JUMP -> {
				trip.backOffs++
				rescueCoast = 0
				state.phase = Phase.RESCUING
			}
			WalkRescue.Step.HOP, WalkRescue.Step.WARP -> Unit
			WalkRescue.Step.ALARM -> fail(Failure.STUCK, stuck, "stuck")
		}
	}

	/** The keys of the step out of a stall, then a coast held at an edge, then the way is planned again from where the feet are. */
	private fun tickRescue(player: LocalPlayer) {
		readBody(player, frictionUnder(player))
		if (rescueCoast == 0 && rescue.tick(liveCells, body, swimming.afloat)) {
			val afloat = swimming.afloat
			// Only the step's own keys on top of those that keep it at the surface.
			if (afloat) swimKeys(null)
			if (!afloat) return press(PadKeys.Keys(rescue.forward, rescue.left, sneak = rescue.sneak, jump = rescue.jump))
			WalkKeys.forward = rescue.forward > 0
			WalkKeys.back = rescue.forward < 0
			WalkKeys.left = rescue.left > 0
			WalkKeys.right = rescue.left < 0
			return steering.takeOver(rescue.forward, rescue.left)
		}
		coast(player)
		if (!carried(player) && ++rescueCoast < RESCUE_COAST_TICKS) return
		rescueCoast = 0
		beganFrom?.let {
			beganFrom = null
			releaseKeys()
			state.phase = it
			return
		}
		// Without a way yet (the trip began beside any walkable cell) it is still to be planned.
		state.phase = if (follower != null) Phase.WALKING else Phase.REPLANNING
		replan(player, AFTER_STALL, From.FEET, leg = follower == null, back = true, rescued = true)
	}

	/** Past a stall or a climb by the AOTV: standing, onto the furthest cell of the way it reaches from here. */
	private fun hopPast(player: LocalPlayer, progress: Double, note: String, least: Double = HOP_OUT_BLOCKS): Boolean {
		val path = trip?.path?.takeIf { follower != null } ?: return false
		val gear = currentGear() ?: return false
		val from = path.cellAt(progress)
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val lava = LavaEdges(liveCells)
		val skip = { target: Long -> noWarpTarget(target, lava) }
		val hop = (if (gear.slot >= 0) EtherwarpHops.find(liveCells, player.x, eyeY, player.z, path, from, gear.range, least, warps = options.warpWays, skip = skip) else null)
			?: (if (gear.transmissionSlot >= 0) EtherwarpHops.findTransmission(liveCells, player.x, player.y, player.z, path, from, gear.transmissionRange, least, skip = skip) else null)
			?: return false
		val found = HopScan.Launch(hop, progress, path.cellArc(hop.pathIndex))
		launch = found
		hopsOut = true
		step.begin(
			gear.slotFor(hop), hop.target, hop.landing, if (hop.isTransmission) gear.transmissionRange else gear.range, hop.aimPoint,
		)
		beganHop(found, note)
		return true
	}

	/**
	 * Plans the way to the goal again ([banEdge] bans the step the walk stalled on first), or the next [leg] towards it: [from]
	 * says where it begins and whether the feet go on meanwhile. The search takes a few ticks ([takePlan]). The old way still
	 * holds when the feet only have to get [back] onto it: that is known at once, and a long way once found is not lost.
	 * [rescued]: after a step out of a stall, which has its own end.
	 */
	private fun replan(
		player: LocalPlayer, reason: String, from: From, banEdge: Boolean = false, leg: Boolean = false, back: Boolean = false, rescued: Boolean = false,
	) {
		cancelHop(reason)
		if (newGoal) {
			// Nothing leads to the old goal any more: the way to the new one is planned next.
			dropPlan()
			if (from == From.FEET) stand()
			return
		}
		val way = way
		val start = if (from == From.AHEAD && way != null) way.cells[cellAhead(AHEAD_TICKS)] else standingCell(player)
		if (start == null) return offTheMap(player, reason)
		// Never back over what the feet stalled on: from half over a cut corner the next cell of the way may still lie before it.
		var onto = way?.let { maxOf(it.cellAt(progress) + 1, rescue.behindStall(it)) }
		if (leg) {
			state.leg(reason)
		} else {
			follower?.let { if (banEdge) onto = rescue.ban(it.path, it.segment, player.x, player.z, standingCell(player), at = true) }
			if (!state.replan(reason, goalDistance(player), rescued)) return giveUp(Failure.STUCK, "too many replans ($reason)")
		}
		searchWay(player, start, reason, ahead = from == From.AHEAD, required = true, back = onto?.takeIf { back && way != null && it < way.cells.size })
		if (from == From.FEET) stand()
	}

	/**
	 * No plan can start here. In the air the walk goes on a little until the feet stand; on an odd block (a fence, a head, in a
	 * cauldron) they go straight to the nearest walkable cell. When neither helps only a warp does.
	 */
	private fun offTheMap(player: LocalPlayer, reason: String) {
		if ((player.onGround() || !onRung(player)) && !state.waitForGround()) return free(player, "off any walkable cell ($reason)", null, onlyWarps = true)
		if (player.onGround() && rescue.toKnownCell(liveCells, player.x, player.y, player.z, physics.rescueDrop)) {
			log("REPLAN ($reason): not on a walkable cell, to the nearest one")
			WalkKeys.activate()
			rescueCoast = 0
			state.phase = Phase.RESCUING
			return
		}
		replanWaitUntil = tick + REPLAN_WAIT_TICKS
		log("REPLAN ($reason): not on a walkable cell, waiting")
	}

	/** No way begins at [standing], where a step out of a stall ended (a ledge): straight back onto the way the feet came on, once a stall ([WalkRescue.toWay]). */
	private fun backOntoWay(player: LocalPlayer, standing: Long): Boolean {
		val path = follower?.path ?: return false
		if (backOnWay || !rescue.toWay(liveCells, path, rescue.progress, standing, player.x, player.y, player.z, physics.rescueDrop)) return false
		log("PLAN ($AFTER_STALL): no way begins at ${short(standing)}, back onto the last one")
		backOnWay = true
		rescueCoast = 0
		WalkKeys.activate()
		state.phase = Phase.RESCUING
		return true
	}

	/** The feet stop until a way from where they are is found. */
	private fun stand() {
		releaseKeys()
		state.phase = Phase.REPLANNING
	}

	/** Gives the goal up; the caller decides what happens next. It may let go of the body then: under water that comes up first, unless there is an alarm to give. */
	private fun fail(failure: Failure, text: String, outcome: String = "gave up", isShutOff: Boolean = false) {
		this.isShutOff = isShutOff
		val up = if (failure.isFailsafe) null else ticksToAir()
		if (up == null) {
			state.fail(failure, text, tick, outcome)
			return failed()
		}
		letGo(travelling = true)
		rest()
		givenUp = GivenUp(failure, text, outcome, tick + up.toLong() + SURFACING_SLACK_TICKS)
		state.phase = Phase.SURFACING
		log("UP for air first (${up.toInt()}t): $text")
	}

	private fun failed() {
		letGo(travelling = true)
		rest()
		log("${if (failure?.isFailsafe == true) "STOP" else "GIVE UP"}: $failureText")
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
	 * of a cell the feet stalled at ([WalkRescue.prices]).
	 */
	private fun floorCost(world: WarpCells): (Int, Int, Int) -> Double {
		val stalled = rescue.prices()
		val blocksPerTick = 1.0 / ticksPerBlock()
		return { x, y, z ->
			(if (world.info(x, y - 1, z).friction > WalkFollower.NORMAL_FRICTION + 0.01) SLIPPERY_FLOOR_COST else 0.0) + stalled(x, y, z) * blocksPerTick
		}
	}

	private fun standingCell(player: LocalPlayer): Long? = LiquidCells.standingCell(liveCells, player.x, player.y, player.z)

	private var runSpeed = WalkPhysics.VANILLA.runSpeed

	/** Walking ticks per block: sprinting speed from the movement-speed attribute, with some slack for turns. */
	fun ticksPerBlock(): Double {
		Minecraft.getInstance().player?.let { runSpeed = WalkPhysics.read(it).runSpeed }
		return WALK_SLACK_FACTOR / runSpeed.coerceAtLeast(0.05)
	}

	fun statusLine(): String {
		val trip = trip
		return "phase=$phase trips=${state.tripCount} trip=${trip?.let { "#${it.id} ${short(it.from)}->${short(it.spot)} ${it.outcome.ifEmpty { "running" }} stalls=${it.stalls} replans=${it.replans}${if (it.inLegs) " legs=${it.legs}" else ""}" } ?: "none"} " +
			"banned=${state.banned.size} autostep=${if (autostep.available) "on" else "off"} planning(${physics.statusText()}) scroll=${tripWarp.statusLine()}"
	}

	companion object {
		const val WALK_SLACK_FACTOR = 1.15
		/**
		 * What a block of way takes a trip longer than a run straight on, in ticks, and the share of the time on foot it takes
		 * with warps (medians of 6,000 crossings of all islands at Speed 100 to 500, docs/travel-warps.md).
		 */
		private const val BENDS_TICKS = 0.3
		private const val WARPED_PACE = 0.57

		/** Waited this long for a walkable cell under the feet before a survey or a trip begins. */
		const val GROUND_WAIT_TICKS = 70
		/** So many of them until the feet stand on an odd block for sure. */
		private const val ODD_BLOCK_WAITS = 20
		/** The way up from under water: as long as the air lasts. */
		private const val RISE_TICKS = 280
		/** So much longer than it should take a body may be on its way to the air before its goal is given up under water. */
		private const val SURFACING_SLACK_TICKS = 40L

		const val BUMP_JUMP_TICKS = 6
		/** Feet that push against a lip of at most this height and do not slide along it (blocks per tick) jump over it. */
		private const val BUMP_HEIGHT = 1.25
		private const val BUMP_SPEED = 0.03
		private const val AFTER_STALL = "after a stall"
		/** After a step out of a stall the feet land and slide at most this long before the next plan. */
		private const val RESCUE_COAST_TICKS = 12
		/** A warp out of a stall is worth it from this many blocks of way on. */
		private const val HOP_OUT_BLOCKS = 4.0
		/** Where no way on foot leads on ([TravelOptions.warpWays]) even the next ledge is. */
		private const val PLANNED_WARP_BLOCKS = 0.5
		/**
		 * With warps a climb or a leap costs so many times its time: they go past most of a way round it (at 1 some walks took four
		 * times as long as round it, at 6 as long as at 3).
		 */
		private const val WARPED_MOVES = 3.0
		/** Less for a climb whose own warps are in its price already: the way round it still has some that are not. */
		private const val WARPED_CLIMBS = 1.5
		/** The run may go over into a leap this many blocks before its start. */
		private const val LEAP_AHEAD = 6.0
		/** The camera turns to its landing this many ticks of the run before that, or this many blocks. */
		private const val LEAP_LOOK_TICKS = 7.0
		private const val LEAP_LOOK = 1.5
		/** Where the way goes from a stall: its point this far on. */
		private const val STALL_LOOK = 1.5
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
		const val PLAN_NODES = 150_000
		/** More than any way: a flood goes on no cell that costs this much. */
		private const val FLOOD_BLOCKS = 1.0E6
		/** Feet that left the way go back onto it when that takes no more than this. */
		private const val BACK_BLOCKS = 24.0

		/** A new piece of the way begins this far ahead of the running feet (ticks): the search is done by then. */
		private const val AHEAD_TICKS = 5.0
		/** A better way has to save this much of the rest (ticks): for less the feet do not turn off. */
		private const val BETTER_TICKS = 20.0
		/** With this much of a leg left the way beyond it is searched, every so many ticks, from at least this far ahead of the feet. */
		private const val NEXT_LEG_BLOCKS = 140.0
		private const val NEXT_LEG_TICKS = 10L
		private const val NEXT_LEG_LEAD = 30.0
		/** At the end of a leg that got nowhere the next search waits this long for chunks. */
		private const val LOAD_WAIT_TICKS = 20L
		/** Feet that get to fewer cells than this are shut in: in a room, or on a tower too high to jump off. */
		private const val SHUT_IN_CELLS = 1_000
		/** Looks for etherwarps on one trip: some may turn out not to work. */
		private const val MAX_WARP_LOOKS = 5
		private const val MAX_WARPS_IN_A_ROW = 3
		/** So long the feet stand for the mana of an etherwarp the way needs. */
		private const val MANA_WAIT_TICKS = 200L
		/** Waiting longer than this for a way it needs, the run slows down. */
		private const val SLOW_AFTER_TICKS = 4L
		/** Standing feet slide on at most this far while something is searched from under them. */
		private const val SURVEY_SLIDE = 2.5

		/** Ticks from a warp's click to its landing until measured, and the weight of each new measurement. */
		private const val ASSUMED_FLIGHT_TICKS = 6.0
		private const val FLIGHT_SMOOTHING = 0.3
		/** What a warp costs beside its flight: slowing down to a sneak and running up again, the click's delay. */
		private const val ETHERWARP_OVERHEAD_TICKS = 6.0
		private const val TRANSMISSION_OVERHEAD_TICKS = 1.5
		/**
		 * What the mana of a warp with the Aspect of the Leech is worth: this share of the ticks it takes to come back. 60 of 100 mana
		 * are back after 30 seconds, so a warp has to save two seconds of walking. More would never see one, less spends the mana on
		 * every other corner and has none where the detour is long.
		 */
		private const val MANA_SHARE = 1.0 / 15.0
		/** One the way is planned over ([WalkWarp]) is clicked standing: so long it takes to stop, to look there and to run up again. */
		private const val STAND_WARP_TICKS = 10.0
		/** Beside its flight a transmission along a ladder takes this long. */
		private const val CLIMB_WARP_TICKS = 5.0
		private const val UNKNOWN_MANA_WARPS = 3
		private const val MAX_LANDING_DROP = 2
		/** A warp that landed off its cell goes on along the way when that is so close. */
		private const val ELSEWHERE_REACH = 3
		/** Before an etherwarp's click the feet sneak for these ticks, at this share of the run. */
		private const val SNEAK_TICKS = 3.0
		private const val SNEAK_SHARE = 0.3
		/** An etherwarp the feet stand for goes on to another target at most this far (degrees) from the first: no turn on the spot. */
		private const val INSTEAD_TURN = 60.0
		/** Weight of each tick in [recent]. */
		private const val RECENT_SHARE = 0.25
		/** After this many ticks of a turn to a target beside or behind the way the view is so far off it that the keys go up. */
		private const val VIEW_LEAVES_TICKS = 3.5
		private const val SLIDE_TICKS = 5.0
		/** What it costs to run up again from a stand. */
		private const val SLOW_START_TICKS = 3.0
		/** The way before a launch point that says where the feet come from. */
		private const val APPROACH_BLOCKS = 2.5
		/** An etherwarp slows down this close to its launch point. */
		private const val LAUNCH_SLOWDOWN = 1.0
		/** Feet this close to the launch point are at it. */
		private const val LAUNCH_SPREAD = 0.5
		/** In flight the next hop is taken up when it launches from this close to the landing. */
		private const val CHAIN_ARC = 1.0
		private const val GEAR_TICKS = 5L
		private const val MENU_SLOT = 8
		/** With less way than this left the tool may come back in hand. */
		private const val KEEP_AOTV_BLOCKS = 12.0
		/** Turns to a warp's target run this much slower than a deliberate flick, drawn per warp. */
		private const val TURN_PACE_MIN = 1.1f
		private const val TURN_PACE_SPREAD = 0.35f
		private const val WALK_PACE = 2.0f
		/** On the way the view rests up and down as long as it is off by no more than this (degrees). */
		private const val PITCH_CALM = 12.0f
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
		/** So many plans around here for one warp over water after the other; then the feet swim. */
		private const val MAX_WATER_REPLANS = 3
		/** The camera looks at a point this high over the ground ahead (drawn per walk), at least this far down. */
		private const val LOOK_POINT_MIN_HEIGHT = 0.4
		private const val LOOK_POINT_HEIGHTS = 0.5
		private const val MIN_WALK_PITCH = 4.0f
		private const val MAX_WALK_PITCH = 50.0f
		/** With more than this (degrees) left to turn the feet may stand for the camera. */
		const val TURNING = 20.0f

		/** The camera looks so far down on the way to the ground under water, drawn per dive. */
		private const val DIVE_PITCH_MIN = 55.0f
		private const val DIVE_PITCH_SPREAD = 20.0f
		/** So long before it goes up for air the caller hears of it: time to reel in. */
		private const val AIR_WARNING_TICKS = 60
		/** With the eyes under water at a goal that is not there, it goes back to it with less air than this: enough to come up from any depth. */
		private const val AIR_LOW = 100.0

		/** A way that ends on feet cell [cell] leads to [goal], or to the surface over it. */
		private fun reaches(cells: WarpCells, goal: TravelGoal, cell: Long): Boolean = goal.contains(cell) || ground(cells, goal, cell) != null

		/** The cell of [goal] on the ground under surface cell [cell], null where the goal is no such one. */
		private fun ground(cells: WarpCells, goal: TravelGoal, cell: Long): Long? = LiquidCells.ground(cells, cell)?.takeIf(goal.cells::contains)

		private val UNKNOWN_CELLS = WarpCells { _, _, _ -> WarpBlocks.UNKNOWN_INFO }

		/** The feet of a warp to [target] (floor block or feet cell) would land on or beside a pad, in or beside something harmful, or beside lava to fall into. */
		private fun landsBadly(cells: WarpCells, pads: PadGuard, lava: LavaEdges, target: Long): Boolean {
			val above = BlockPos.offset(target, 0, 1, 0)
			return pads.closed(target) || pads.closed(above) || WalkCells.nearHarm(cells, target) || lava.harms(above)
		}

		fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		fun fmt(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value)
	}
}
