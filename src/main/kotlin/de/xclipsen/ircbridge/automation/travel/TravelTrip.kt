package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AotvClickGuard
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.HumanRotation
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.phys.HitResult
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Trips to a goal for a bot without travel states of its own (the farm bot): walks, etherwarps and instant
 * transmissions through a [TravelExecutor], replanning by itself until the feet are within the goal's radius.
 *
 * - [goTo] / [goToColumn] start a trip, or retarget the running one. Cheap to call every tick with a moving goal: a
 *   goal that moved less than [Options.retargetDistance] (or its radius) from the one the route was planned for keeps
 *   the route; a larger move replans at most every [Options.minReplanTicks] ticks, never with a plan request in flight
 *   and never with a clicked teleport in the air. A route that ended, failed or fell replans at once.
 * - [tick] every client tick while the bot runs, also between trips: the shared [WorldSnapshot] fills around the player.
 * - [cancel] ends a trip; [reset] also forgets edge bans and the snapshot (bot start, bot stop, world change).
 *
 * Teleports need an AOTV in the hotbar ([AotvItems]: ranges, Etherwarp, mana costs); without one, or with
 * `allowTeleports` off, the trip walks. Before a teleport the executor selects the AOTV's hotbar slot (a genuine hotbar
 * key); selecting the bot's own item again is the bot's job. The bot owns the inputs while it runs
 * ([de.xclipsen.ircbridge.automation.AutomationControl.acquire], [MovementInput.activate]) and sets
 * [HumanRotation.speedFactor] to its [Options.lookSpeed]. An arrival leaves the camera to the bot (it turns to its
 * mob next); [cancel] and a failure clear the camera target. Traces go to [sink]: the `PLAN#` lines, the executor's
 * WALK / AIM / TP lines and the trip's own `TRIP` lines.
 */
internal class TravelTrip(
	private val sink: AutomationDebug.Sink,
	/** Crosshair checks of the AOTV clicks (by default no entity and no interactable block may take the click). */
	private val guard: AotvClickGuard = AotvClickGuard(),
) {
	enum class Status { IDLE, RUNNING, ARRIVED, FAILED }

	/** How the trips plan and how they follow a moving goal; read for every plan request. */
	class Options(
		/** Etherwarps (the AOTV needs Etherwarp) and instant transmissions, when the trip may teleport at all. */
		val allowEther: Boolean = true,
		val allowAotv: Boolean = true,
		/** Mana kept back for the bot's own use: spending into it is priced like waiting for it. */
		val manaReserve: Int = 0,
		/** Planner search budget: 60–100 ms suit short moves; the default suits a trip across the island. */
		val budgetMs: Long = TravelPlanRequest.DEFAULT_BUDGET_MS,
		/** Heuristic weight: higher plans faster and less optimally (3 suits rough goals). */
		val heuristicWeight: Double = TravelPlanRequest.DEFAULT_HEURISTIC_WEIGHT,
		/** Ticks added to every teleport (the bot swaps away from its weapon and back), see [TravelPlanRequest.teleportSurchargeTicks]. */
		val teleportSurchargeTicks: Double = 0.0,
		/** Route variation 0..1 ([RouteNoise]); 0 takes the cheapest route. */
		val routeVariation: Double = 0.0,
		/** The bot's look speed, as set on HumanRotation: the planner prices camera turns with it. */
		val lookSpeed: Double = 1.0,
		/** Cells the routes treat as solid (mobs to walk around); copied for every plan request. */
		val blocked: LongOpenHashSet = LongOpenHashSet(),
		/** Columns no route may stand in or land on. */
		val noGo: NoGoColumns = NoGoColumns.NONE,
		/** A goal that moved less than this (or less than its radius) keeps the running route. */
		val retargetDistance: Double = DEFAULT_RETARGET_DISTANCE,
		/** Least ticks between the plan requests of a moved goal or of a new trip. */
		val minReplanTicks: Int = DEFAULT_MIN_REPLAN_TICKS,
		/** Failed routes (a stalled walk, an aim that keeps failing, a landing off the plan) before a trip fails. */
		val maxReplans: Int = DEFAULT_MAX_REPLANS,
		/** How the routes walk ([WalkProfile]); passed on to the executor and the planner. */
		val walkProfile: WalkProfile = WalkProfile.CAREFUL,
		/**
		 * Follow profile: the goal is a mob the bot follows. The walk runs into its last cell without braking, a moved
		 * goal's route is spliced into the running walk instead of stopping it, a walk about to end short of the goal plans
		 * on ahead, and an arrival leaves the movement keys to the bot (it takes over at speed).
		 */
		val followsMob: Boolean = false,
	)

	/** The bot's options; set before [goTo]. */
	var options = Options()

	var status = Status.IDLE
		private set

	/** Why the last trip failed, or "". */
	var failure = ""
		private set

	val active: Boolean
		get() = status == Status.RUNNING

	/** Teleport clicks and falls of the current (or last) trip. */
	var teleports = 0
		private set
	var falls = 0
		private set

	/** Ticks the current (or last) trip has run. */
	val ticks: Int
		get() = ((if (status == Status.RUNNING) HotbarSwapGuard.currentTick() else endTick) - startTick).toInt()

	private var label = ""
	private var goalKind = TravelGoal.Kind.NEAR
	private var goalX = 0.0
	private var goalY = 0.0
	private var goalZ = 0.0
	private var radius = 0.0
	private var teleportsAllowed = true
	/** The goal the running route (or the plan in flight) was requested for. */
	private var plannedX = 0.0
	private var plannedY = 0.0
	private var plannedZ = 0.0
	private var retargetPending = false
	private var needsPlan = false
	/** The next plan request skips the throttle (the route ended, failed or fell). */
	private var urgentPlan = false
	private var lastRequestTick = Long.MIN_VALUE / 2
	private var phaseTicks = 0
	private var startTick = 0L
	private var endTick = 0L
	private var replans = 0
	/** Plans in a row without a route; a plan with one resets it. */
	private var planFailures = 0
	/** A fall ended the route: the next plan waits until the feet stand. */
	private var awaitingLanding = false
	private var bestDistance = Double.MAX_VALUE
	private var progressTick = 0L

	/**
	 * Walking guide of a trip whose teleport routes got stuck: the feet cells of a complete walking route to the goal
	 * (start first); the trip then teleports along it leg by leg ([legEnd]). Null without one.
	 */
	private var guide: LongArray? = null
	/** Walked blocks from each guide cell to the goal. */
	private var guideRemaining = DoubleArray(0)
	/** The goal the guide was planned for (its end lies anywhere within the goal's radius). */
	private var guideGoalX = 0.0
	private var guideGoalY = 0.0
	private var guideGoalZ = 0.0
	/** The guide cell the player stood nearest at the last request, and the end cell of the leg planned from there. */
	private var guideIndex = 0
	private var guideLeg = -1
	/** The trip follows a guide: teleport routes straight at the goal failed or stopped gaining on it. */
	private var guideWanted = false
	/** The guide for this goal came back incomplete: the trip plans straight at the goal again. */
	private var guideUnavailable = false
	/** The teleport route to the current leg failed: the leg is walked. */
	private var legWalk = false
	private var guideRequest: TravelPlanRequest? = null
	private var guideRequestTick = 0L
	/** The plan in flight (or the route) may teleport. */
	private var planTeleports = false

	private val host: TravelExecutor.Host = object : TravelExecutor.Host {
		override val phaseTicks: Int
			get() = this@TravelTrip.phaseTicks

		override val clock: Int
			get() = HotbarSwapGuard.currentTick().toInt()

		override fun stateText(): String = "${status.name.lowercase(Locale.ROOT)}/${mover.phase}"

		override fun onPhase(phase: TravelExecutor.Phase, reason: String) {
			log { "TRIP ${mover.phase} -> $phase after ${this@TravelTrip.phaseTicks}t ($reason)" }
			this@TravelTrip.phaseTicks = 0
			if (phase != TravelExecutor.Phase.TELEPORT_PREPARE) mover.waitingForMana = false
			mover.syncPhase(phase)
		}

		override fun onEnd(end: TravelExecutor.End, reason: String) = routeEnded(end, reason)

		override fun onPlanReceived(plan: TravelPlan, request: TravelPlanRequest) {
			if (plan.steps.isNotEmpty()) planFailures = 0
		}

		/**
		 * A walk cell reached or a teleport landed. On a complete route, or on a leg of a complete walking guide, that is
		 * progress even while the straight distance grows (the way down into a crypt starts at its entrance, a mountain
		 * path winds); on a partial route only gaining on the goal counts.
		 */
		override fun onProgress() {
			if (mover.lastPlanComplete || guide != null) progressTick = HotbarSwapGuard.currentTick()
		}

		override fun clickSafe(client: Minecraft, player: LocalPlayer, intent: String): Boolean {
			val blocked = guard.blocker(client, player) ?: return true
			if (sink.enabled && sink.isDue("tripGuard", GUARD_LOG_TICKS)) sink.writeThrottled("tripGuard", GUARD_LOG_TICKS, "GUARD $intent click blocked: $blocked")
			return false
		}

		override val clickGuard: (HitResult?) -> String?
			get() = guard.guard

		override fun onTeleportClick(
			player: LocalPlayer, aotv: AotvItems.Aotv, step: TravelStep, ether: Boolean, yaw: Float, pitch: Float, final: Boolean,
			manaBefore: Int, expected: DoubleArray,
		) {
			teleports++
		}

		override fun fallingText(player: LocalPlayer): String? {
			if (standing(player)) return null
			val fall = player.fallDistance
			return if (fall > FALL_DISTANCE) "falling (fall distance ${AutomationDebug.d2(fall)})" else null
		}
	}

	private val mover: TravelExecutor = TravelExecutor(host, sink)

	/** Goes to within [radius] blocks of [x]/[y]/[z] (feet); see the class comment. False for an invalid goal. */
	fun goTo(player: LocalPlayer, x: Double, y: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String): Boolean =
		start(player, TravelGoal.Kind.NEAR, x, y, z, radius, allowTeleports, label)

	/** Goes to within [radius] blocks horizontally of [x]/[z], at any height. */
	fun goToColumn(player: LocalPlayer, x: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String): Boolean =
		start(player, TravelGoal.Kind.NEAR_COLUMN, x, player.y, z, radius, allowTeleports, label)

	/** One client tick; call it every tick while the bot runs. */
	fun tick(client: Minecraft, player: LocalPlayer): Status {
		val level = client.level ?: return status
		WorldSnapshot.tick(level, player.x, player.z)
		if (Autostep.sample(player.maxUpStep().toDouble(), player.lastSentInput.shift())) {
			log { "AUTOSTEP ${if (Autostep.available) "on" else "off"}: step height ${AutomationDebug.d2(player.maxUpStep().toDouble())}" }
		}
		if (status != Status.RUNNING) return status
		phaseTicks++
		val now = HotbarSwapGuard.currentTick()
		// A clicked teleport is always awaited: its landing decides what comes next.
		if (mover.phase != TravelExecutor.Phase.TELEPORT_WAIT) {
			if (awaitingLanding) {
				if (!standing(player)) return status
				awaitingLanding = false
			}
			if (reached(player)) {
				arrive(player)
				return status
			}
			if (!watchProgress(player, now)) return status
			if (spliceWanted(player, now)) {
				retargetPending = false
				requestSplice(player)
			} else if (retargetPending && mover.phase != TravelExecutor.Phase.PLANNING &&
				// A follow walk keeps going: the moved goal's route is spliced into it once the throttle allows.
				!(options.walkProfile == WalkProfile.FOLLOW && mover.canSplice) &&
				(mover.phase == TravelExecutor.Phase.IDLE || now - lastRequestTick >= options.minReplanTicks)
			) {
				if (mover.phase != TravelExecutor.Phase.IDLE) {
					log { "TRIP route dropped in ${mover.phase} after ${phaseTicks}t: the goal moved to ${goalText()}" }
					stopRoute()
				}
				retargetPending = false
				needsPlan = true
			}
			if (mover.phase == TravelExecutor.Phase.IDLE) {
				guideRequest?.let { pending ->
					if (now - guideRequestTick <= GUIDE_TIMEOUT_TICKS) return status
					pending.cancelled.set(true)
					guideRequest = null
					guideUnavailable = true
					log { "TRIP guide #${pending.id} timed out: planning straight at the goal" }
					planAgain()
				}
				if (needsPlan && (urgentPlan || now - lastRequestTick >= options.minReplanTicks)) request(player)
				return status
			}
		}
		mover.tick(client, player)
		return status
	}

	/**
	 * Ends the running trip (status IDLE): its route, plan request, keys and camera target are dropped. With [handOver]
	 * the bot takes over at speed: the movement keys and the camera's pursuit stay as they are for it to steer on.
	 */
	fun cancel(reason: String, handOver: Boolean = false) {
		if (status == Status.RUNNING) {
			log { "TRIP ${if (handOver) "handed over" else "cancelled"}: $label: $reason after ${ticks}t" }
			endTick = HotbarSwapGuard.currentTick()
			if (!handOver) HumanRotation.clear()
		}
		stopRoute(releaseKeys = !handOver)
		status = Status.IDLE
		failure = ""
	}

	/** [cancel], and forgets edge bans, failures and the shared world snapshot (bot start, bot stop, world change). */
	fun reset(reason: String) {
		cancel(reason)
		mover.clearEdgeBans()
		mover.teleportFailures = 0
		lastRequestTick = Long.MIN_VALUE / 2
		WorldSnapshot.clear()
		Autostep.reset()
	}

	/** Draws the running route (cached geometry only); call it from the bot's world render callback. */
	fun render(context: LevelRenderContext) {
		if (status == Status.RUNNING) PathRenderer.render(context)
	}

	fun statusLine(): String =
		"trip=${status.name.lowercase(Locale.ROOT)}${if (failure.isNotEmpty()) " ($failure)" else ""}, label=${label.ifEmpty { "none" }}, " +
			"goal=${goalText()}, phase=${mover.phase.name.lowercase(Locale.ROOT)}, ${mover.planStatus()}, teleports=$teleports, falls=$falls, " +
			"replans=$replans, tpFails=${mover.teleportFailures}, waitingMana=${mover.waitingForMana}, bannedEdges=${mover.bannedEdgeCount}, " +
			"guide=${guide?.let { "${guideIndex + 1}/${it.size}${if (guideLeg >= 0) " leg ${guideLeg + 1}" else ""}" } ?: if (guideRequest != null) "planning" else "none"}"

	private fun start(
		player: LocalPlayer, kind: TravelGoal.Kind, x: Double, y: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String,
	): Boolean {
		if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !radius.isFinite() || radius < 0.0) return false
		val r = radius.coerceAtMost(MAX_RADIUS)
		val now = HotbarSwapGuard.currentTick()
		if (status == Status.RUNNING && kind == goalKind && allowTeleports == teleportsAllowed) {
			setGoal(x, y, z, r, label)
			if (!retargetPending && !keepsRoute(kind, plannedX, plannedY, plannedZ, x, y, z, r, options.retargetDistance)) {
				retargetPending = true
				bestDistance = Double.MAX_VALUE
				progressTick = now
				log { "TRIP goal of $label moved to ${goalText()}: replanning" }
			}
			return true
		}
		// Standing there already: no new trip, no trace (a bot may call this every tick).
		if (status == Status.ARRIVED && kind == goalKind && within(kind, x, y, z, r, player.x, player.y, player.z)) {
			setGoal(x, y, z, r, label)
			return true
		}
		if (status == Status.RUNNING) stopRoute()
		goalKind = kind
		setGoal(x, y, z, r, label)
		teleportsAllowed = allowTeleports
		status = Status.RUNNING
		failure = ""
		replans = 0
		planFailures = 0
		teleports = 0
		falls = 0
		startTick = now
		phaseTicks = 0
		bestDistance = Double.MAX_VALUE
		progressTick = now
		retargetPending = false
		awaitingLanding = false
		mover.teleportFailures = 0
		dropGuide()
		guideWanted = false
		guideUnavailable = false
		log {
			"TRIP start: $label from ${AutomationDebug.xyz(player.x, player.y, player.z)} to ${goalText()} " +
				"teleports=${if (allowTeleports) "on" else "off"} aotv=${AotvItems.findAotv(player)?.let { "slot${it.slot + 1}" } ?: "none"}"
		}
		if (reached(player)) {
			arrive(player)
			return true
		}
		needsPlan = true
		urgentPlan = false
		// A new trip plans at once: the throttle is for a moving goal's replans, not for the bot's next target.
		lastRequestTick = Long.MIN_VALUE / 2
		request(player)
		return true
	}

	private fun setGoal(x: Double, y: Double, z: Double, radius: Double, label: String) {
		goalX = x
		goalY = y
		goalZ = z
		this.radius = radius
		this.label = label
	}

	private fun request(player: LocalPlayer) {
		needsPlan = false
		urgentPlan = false
		lastRequestTick = HotbarSwapGuard.currentTick()
		plannedX = goalX
		plannedY = goalY
		plannedZ = goalZ
		// Without an AOTV in the hotbar, or with teleports off, the route only walks.
		val aotv = if (teleportsAllowed) AotvItems.findAotv(player) else null
		// Aimed at cells whose whole column lies within the radius: a walk ends anywhere in its last cell.
		val finalGoal = TravelGoal(goalKind, Mth.floor(goalX), Mth.floor(goalY), Mth.floor(goalZ), planRadius(goalKind, goalX, goalY, goalZ, radius))
		if (aotv == null) {
			// A walk-only search is cheap per node: it may expand far more before settling for a partial route.
			plan(player, null, finalGoal, label, WALK_MAX_EXPANSIONS)
			return
		}
		guide?.let {
			// The goal moved away from the one the guide was planned for (a retarget): the next guide is for the new goal.
			if (!keepsGuide(guideGoalX, guideGoalY, guideGoalZ, goalX, goalY, goalZ)) {
				log { "TRIP the goal left the guide's end: a new guide" }
				dropGuide()
				guideUnavailable = false
			}
		}
		if (guideWanted && !guideUnavailable) {
			val leg = guidedGoal(player, finalGoal) ?: return
			val text = if (leg === finalGoal) "$label, last guide leg" else "$label, guide leg to cell ${guideLeg + 1}/${guide!!.size}"
			plan(player, if (legWalk) null else aotv, leg, text, WALK_MAX_EXPANSIONS)
			return
		}
		plan(player, aotv, finalGoal, label, TravelPlanRequest.DEFAULT_MAX_EXPANSIONS)
	}

	private fun plan(player: LocalPlayer, aotv: AotvItems.Aotv?, goal: TravelGoal, label: String, maxExpansions: Int) {
		val trip = options
		planTeleports = aotv != null
		mover.requestPlan(
			player, aotv, goal, label,
			TravelExecutor.Options(
				allowEther = trip.allowEther,
				allowAotv = trip.allowAotv,
				budgetMs = trip.budgetMs,
				heuristicWeight = trip.heuristicWeight,
				manaReserve = trip.manaReserve,
				routeVariation = trip.routeVariation,
				lookSpeed = trip.lookSpeed,
				blocked = LongOpenHashSet(trip.blocked),
				noGo = trip.noGo,
				teleportSurchargeTicks = trip.teleportSurchargeTicks,
				maxExpansions = if (aotv == null) maxExpansions else TravelPlanRequest.DEFAULT_MAX_EXPANSIONS,
				walkProfile = trip.walkProfile,
				endBrake = !trip.followsMob,
			),
		)
	}

	/**
	 * Follow profile: whether to splice a new route into the running walk now ([TravelExecutor.requestSplice]): the goal
	 * moved ([retargetPending]), or, following a mob, the walk is about to end short of it; at most every
	 * [Options.minReplanTicks] and never while one is in flight.
	 */
	private fun spliceWanted(player: LocalPlayer, now: Long): Boolean =
		spliceDue(
			options.walkProfile == WalkProfile.FOLLOW && mover.canSplice, mover.splicing, now - lastRequestTick, options.minReplanTicks,
			retargetPending, options.followsMob, mover.followRemaining,
		) && (retargetPending || !reached(player))

	/** Plans the moved goal's route while the walk goes on; the walk takes it over where the feet are when it arrives. */
	private fun requestSplice(player: LocalPlayer) {
		lastRequestTick = HotbarSwapGuard.currentTick()
		plannedX = goalX
		plannedY = goalY
		plannedZ = goalZ
		val aotv = if (teleportsAllowed && !guideWanted) AotvItems.findAotv(player) else null
		val goal = TravelGoal(goalKind, Mth.floor(goalX), Mth.floor(goalY), Mth.floor(goalZ), planRadius(goalKind, goalX, goalY, goalZ, radius))
		val trip = options
		log { "TRIP splicing a new route into the walk: the goal is at ${goalText()}" }
		mover.requestSplice(
			player, aotv, goal, label,
			TravelExecutor.Options(
				allowEther = trip.allowEther, allowAotv = trip.allowAotv, budgetMs = trip.budgetMs, heuristicWeight = trip.heuristicWeight,
				manaReserve = trip.manaReserve, routeVariation = trip.routeVariation, lookSpeed = trip.lookSpeed,
				blocked = LongOpenHashSet(trip.blocked), noGo = trip.noGo, teleportSurchargeTicks = trip.teleportSurchargeTicks,
				maxExpansions = if (aotv == null) WALK_MAX_EXPANSIONS else TravelPlanRequest.DEFAULT_MAX_EXPANSIONS,
				walkProfile = trip.walkProfile, endBrake = !trip.followsMob,
			),
		)
	}

	/**
	 * The goal of the next plan of a guided trip: the end of the next leg along the [guide], or [finalGoal] once the
	 * rest of the guide is about as straight as the line to the goal. Null while the guide is being planned (it is
	 * requested here when missing, or when the player left it).
	 */
	private fun guidedGoal(player: LocalPlayer, finalGoal: TravelGoal): TravelGoal? {
		val cells = guide
		val at = if (cells == null) -1 else attachIndex(cells, player.x, player.y, player.z, GUIDE_ATTACH_DISTANCE)
		if (cells == null || at < 0) {
			if (cells != null) log { "TRIP left the guide at ${AutomationDebug.xyz(player.x, player.y, player.z)}: planning a new one" }
			requestGuide(player)
			return null
		}
		guideIndex = at
		val leg = legEnd(cells, guideRemaining, at, player.x, player.y, player.z, LEG_RANGE)
		val next = if (leg >= cells.size - 1) -1 else leg
		if (next != guideLeg) legWalk = false
		guideLeg = next
		if (next < 0) return finalGoal
		val cell = cells[leg]
		return TravelGoal(TravelGoal.Kind.NEAR, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell), LEG_RADIUS)
	}

	/** Plans the walking guide (planner thread); [onGuide] takes it. The trip waits idle meanwhile. */
	private fun requestGuide(player: LocalPlayer) {
		dropGuide()
		guideGoalX = goalX
		guideGoalY = goalY
		guideGoalZ = goalZ
		val goal = TravelGoal(goalKind, Mth.floor(goalX), Mth.floor(goalY), Mth.floor(goalZ), radius)
		val request = mover.buildRequest(
			player, null, goal,
			TravelExecutor.Options(
				budgetMs = GUIDE_BUDGET_MS,
				blocked = LongOpenHashSet(options.blocked),
				noGo = options.noGo,
				maxExpansions = WALK_MAX_EXPANSIONS,
			),
		)
		guideRequest = request
		guideRequestTick = HotbarSwapGuard.currentTick()
		log { "TRIP guide #${request.id} request: walking route from ${AutomationDebug.cell(request.start)} to ${goalText()}" }
		if (!TravelPlanner.submit(request, WorldSnapshot.newView()) { plan -> onGuide(plan, request) }) {
			guideRequest = null
			guideUnavailable = true
			planAgain()
		}
	}

	/** The walking guide arrived (client thread): follow it when complete, else plan straight at the goal again. */
	private fun onGuide(plan: TravelPlan, request: TravelPlanRequest) {
		if (request !== guideRequest) return
		guideRequest = null
		if (status != Status.RUNNING) return
		// Same shape as the executor's plan line, so the report counts the guide's search time too.
		log {
			"PLAN#${plan.id} ${if (plan.complete) "complete" else "partial"} hops=${plan.steps.size} ms=${plan.millis} expanded=${plan.expanded} " +
				"guide=walk vantages=0 (0 ms)"
		}
		if (plan.complete && plan.steps.isNotEmpty()) {
			val cells = LongArray(plan.steps.size + 1)
			cells[0] = request.start
			for ((i, step) in plan.steps.withIndex()) cells[i + 1] = step.to
			guide = cells
			guideRemaining = remainingLengths(cells)
			guideIndex = 0
			guideLeg = -1
			legWalk = false
			log { "TRIP guide #${plan.id}: ${cells.size} cells, ${AutomationDebug.d2(guideRemaining[0])} blocks on foot" }
		} else {
			guideUnavailable = true
			log { "TRIP guide #${plan.id} incomplete: planning straight at the goal" }
		}
		planAgain()
	}

	private fun dropGuide() {
		guideRequest?.cancelled?.set(true)
		guideRequest = null
		guide = null
		guideRemaining = DoubleArray(0)
		guideIndex = 0
		guideLeg = -1
		legWalk = false
	}

	/** The executor handed back: plan again, or end the trip. */
	private fun routeEnded(end: TravelExecutor.End, reason: String) {
		log { "TRIP ${mover.phase} -> IDLE after ${phaseTicks}t ($end: $reason)" }
		// The carried sneak goes with the phase ([TravelExecutor.syncPhase]); a fall also forgets the hop, as the
		// Hideonleaf fall guard does.
		mover.syncPhase(TravelExecutor.Phase.IDLE)
		mover.dropRoute(forgetStep = end == TravelExecutor.End.FALLING)
		mover.waitingForMana = false
		phaseTicks = 0
		MovementInput.releaseMovement()
		if (status != Status.RUNNING) return
		when (end) {
			TravelExecutor.End.ROUTE_DONE, TravelExecutor.End.FINAL_LANDED -> planAgain()
			TravelExecutor.End.REPLAN, TravelExecutor.End.NO_AOTV -> failedRoute(reason)
			TravelExecutor.End.TELEPORT_FAILED ->
				if (mover.teleportFailures >= MAX_TELEPORT_FAILURES) fail("repeated teleport failures") else failedRoute(reason)
			TravelExecutor.End.PLAN_FAILED -> {
				// No route closer from a cell the full radius takes (the plans' tighter goal cells are out of reach, say
				// on a ledge): as close as planning gets.
				val player = Minecraft.getInstance().player
				if (player != null && onGoalCell(player, radius)) {
					log { "TRIP no route closer ($reason): the feet cell is within the radius" }
					arrive(player)
					return
				}
				if (++planFailures >= MAX_PLAN_FAILURES) {
					fail("planning failed: $reason")
					return
				}
				when {
					// Teleport routes straight at the goal found nothing better than standing here (above a crypt, on a
					// ledge): follow a walking route instead, with teleports along it.
					!guideWanted && planTeleports -> {
						guideWanted = true
						log { "TRIP no teleport route to the goal from here ($reason): following a walking guide" }
					}
					guide != null && planTeleports && !legWalk -> {
						legWalk = true
						log { "TRIP no teleport route along the guide's ${if (guideLeg >= 0) "leg to cell ${guideLeg + 1}" else "last leg"} ($reason): walking it" }
					}
				}
				planAgain()
			}
			TravelExecutor.End.PLANNER_UNAVAILABLE -> fail(reason)
			TravelExecutor.End.FALLING -> {
				falls++
				awaitingLanding = true
				planAgain()
			}
		}
	}

	private fun failedRoute(reason: String) {
		if (++replans > options.maxReplans) fail("$reason (after ${replans - 1} replans)") else planAgain()
	}

	private fun planAgain() {
		needsPlan = true
		urgentPlan = true
	}

	/**
	 * The no-progress watchdog: without a block gained on the goal for [NO_PROGRESS_TICKS] (mana waits pause it) the
	 * trip fails. False when it did.
	 */
	private fun watchProgress(player: LocalPlayer, now: Long): Boolean {
		val distance = distance(goalKind, goalX, goalY, goalZ, player.x, player.y, player.z)
		if (distance < bestDistance - PROGRESS_BLOCKS || mover.waitingForMana) {
			if (distance < bestDistance) bestDistance = distance
			progressTick = now
			return true
		}
		if (!guideWanted && teleportsAllowed && now - progressTick > GUIDE_STALL_TICKS) {
			guideWanted = true
			log { "TRIP no gain on the goal for ${GUIDE_STALL_TICKS / 20} s: following a walking guide from the next plan on" }
		}
		if (now - progressTick <= NO_PROGRESS_TICKS) return true
		fail("no progress for ${NO_PROGRESS_TICKS / 20} s (${AutomationDebug.d2(distance)} from the goal)")
		return false
	}

	/**
	 * Within the radius by the exact feet, or standing on a goal cell of the plans ([planRadius]) with no route left to
	 * walk: no plan gets any closer (and none is requested for it). While a route runs, the walk goes on into its last
	 * cell: the feet entering a goal cell at its far corner are not within the radius yet.
	 */
	private fun reached(player: LocalPlayer): Boolean {
		if (within(goalKind, goalX, goalY, goalZ, radius, player.x, player.y, player.z)) return true
		return mover.phase == TravelExecutor.Phase.IDLE && onGoalCell(player, planRadius(goalKind, goalX, goalY, goalZ, radius))
	}

	/** The feet cell passes the planner's goal test ([cellWithin]) with [cellRadius]. */
	private fun onGoalCell(player: LocalPlayer, cellRadius: Double): Boolean {
		val cell = PlayerMotion.feetCell(player)
		return cellWithin(
			goalKind, Mth.floor(goalX), Mth.floor(goalY), Mth.floor(goalZ), cellRadius, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell),
		)
	}

	private fun arrive(player: LocalPlayer) {
		endTick = HotbarSwapGuard.currentTick()
		log {
			"TRIP arrived: $label at ${AutomationDebug.xyz(player.x, player.y, player.z)} after ${ticks}t " +
				"($teleports teleports, $falls falls, $replans replans)"
		}
		// A followed mob: the bot takes over the keys at speed (no release into a standstill first).
		stopRoute(releaseKeys = !options.followsMob)
		status = Status.ARRIVED
	}

	private fun fail(reason: String) {
		endTick = HotbarSwapGuard.currentTick()
		log { "TRIP failed: $label: $reason after ${ticks}t ($teleports teleports, $falls falls, $replans replans)" }
		HumanRotation.clear()
		stopRoute()
		failure = reason
		status = Status.FAILED
	}

	/** Drops the route, the plan request and (unless not [releaseKeys]) the movement keys; the executor goes idle. */
	private fun stopRoute(releaseKeys: Boolean = true) {
		guideRequest?.cancelled?.set(true)
		guideRequest = null
		mover.cancelRequest()
		mover.dropRoute(forgetStep = true)
		mover.syncPhase(TravelExecutor.Phase.IDLE)
		mover.waitingForMana = false
		if (releaseKeys) MovementInput.releaseMovement()
		phaseTicks = 0
		needsPlan = false
		urgentPlan = false
		retargetPending = false
		awaitingLanding = false
	}

	private fun standing(player: LocalPlayer): Boolean =
		player.onGround() || player.isInWater || player.isInLava || player.onClimbable() || player.isPassenger || player.abilities.flying

	private fun goalText(): String =
		"${if (goalKind == TravelGoal.Kind.NEAR_COLUMN) "column " else ""}${AutomationDebug.xyz(goalX, goalY, goalZ)} r=${AutomationDebug.d2(radius)}"

	private inline fun log(message: () -> String) {
		if (sink.enabled) sink.write(message())
	}

	companion object {
		const val DEFAULT_RETARGET_DISTANCE = 1.5
		const val DEFAULT_MIN_REPLAN_TICKS = 10
		const val DEFAULT_MAX_REPLANS = 8
		/** A short-move search budget (ms) for [Options.budgetMs]. */
		const val SHORT_BUDGET_MS = 80L
		/** Following a mob: a walk with fewer blocks left than this, short of the goal, plans on ahead ([spliceWanted]). */
		const val SPLICE_AHEAD_BLOCKS = 3.0
		/** Teleports in a row that did not move the player before the trip fails. */
		private const val MAX_TELEPORT_FAILURES = 3
		/** Plans in a row without a route ("no path", planner timeout) before the trip fails. */
		private const val MAX_PLAN_FAILURES = 3
		private const val MAX_RADIUS = 64.0
		/** A trip fails without gaining [PROGRESS_BLOCKS] on its goal for this long. */
		private const val NO_PROGRESS_TICKS = 15 * 20
		private const val PROGRESS_BLOCKS = 1.0
		/** Still airborne after a teleport with more fall than this: a fall, not a landing. */
		private const val FALL_DISTANCE = 3.0
		private const val GUARD_LOG_TICKS = 10

		/** Expansions of walk-only searches (guides, trips without teleports): cheap per node, so many more. */
		const val WALK_MAX_EXPANSIONS = 150_000
		/** Search budget of a walking guide. */
		private const val GUIDE_BUDGET_MS = 400L
		/** A guide request without an answer for this long is given up. */
		private const val GUIDE_TIMEOUT_TICKS = 40
		/** Without a block gained on the goal for this long, a trip with teleports follows a walking guide. */
		private const val GUIDE_STALL_TICKS = 5 * 20
		/** The player counts as on the guide within this distance of one of its cells. */
		const val GUIDE_ATTACH_DISTANCE = 6.0
		/** A leg ends at most this far from the player: within etherwarp range. */
		const val LEG_RANGE = 48.0
		/** A leg is about straight: its walked length at most this factor of its straight length, plus [LEG_SLACK]. */
		const val LEG_DETOUR_FACTOR = 1.4
		const val LEG_SLACK = 4.0
		private const val LEG_RADIUS = 2.0
		/** A guide stays while the goal is within this distance of its end cell. */
		private const val GUIDE_KEEP_DISTANCE = 4.0
		/** Half a block's diagonal: how far the feet may stand from the centre of the cell a walk ended in. */
		private const val CELL_HALF_DIAGONAL = 0.71

		/**
		 * Follow profile: whether a new route is spliced into the running walk now. Only into a follow walk that can take
		 * one ([canSplice]) with none in flight ([splicing]), at most every [minReplanTicks] ([ticksSinceRequest] since the
		 * last request); then for a moved goal ([retargetPending]), or, following a mob ([followsMob]), when fewer than
		 * [SPLICE_AHEAD_BLOCKS] of the walk's legs are left ([followRemaining]; the caller also checks the goal is not reached).
		 */
		fun spliceDue(
			canSplice: Boolean, splicing: Boolean, ticksSinceRequest: Long, minReplanTicks: Int, retargetPending: Boolean, followsMob: Boolean,
			followRemaining: Double,
		): Boolean {
			if (!canSplice || splicing || ticksSinceRequest < minReplanTicks) return false
			return retargetPending || (followsMob && followRemaining < SPLICE_AHEAD_BLOCKS)
		}

		/** Distance of the feet at [x]/[y]/[z] from the goal point (horizontal for [TravelGoal.Kind.NEAR_COLUMN]). */
		fun distance(kind: TravelGoal.Kind, goalX: Double, goalY: Double, goalZ: Double, x: Double, y: Double, z: Double): Double {
			val dx = x - goalX
			val dy = if (kind == TravelGoal.Kind.NEAR_COLUMN) 0.0 else y - goalY
			val dz = z - goalZ
			return sqrt(dx * dx + dy * dy + dz * dz)
		}

		/**
		 * The radius of the planner's goal test ([cellWithin], centre to centre) for a goal of [radius] around the point
		 * [goalX]/[goalY]/[goalZ]: small enough that feet anywhere in the column of a goal cell are within [radius] of the
		 * point (the walk ends anywhere in its last cell, and the point need not be its cell's centre). 0 (the goal's own
		 * cell) for radii too small for that.
		 */
		fun planRadius(kind: TravelGoal.Kind, goalX: Double, goalY: Double, goalZ: Double, radius: Double): Double {
			val dx = goalX - Mth.floor(goalX) - 0.5
			val dy = if (kind == TravelGoal.Kind.NEAR_COLUMN) 0.0 else goalY - Mth.floor(goalY)
			val dz = goalZ - Mth.floor(goalZ) - 0.5
			return max(0.0, radius - CELL_HALF_DIAGONAL - sqrt(dx * dx + dy * dy + dz * dz))
		}

		/** The feet at [x]/[y]/[z] are within [radius] of the goal point. */
		fun within(kind: TravelGoal.Kind, goalX: Double, goalY: Double, goalZ: Double, radius: Double, x: Double, y: Double, z: Double): Boolean =
			distance(kind, goalX, goalY, goalZ, x, y, z) <= radius

		/** The planner's goal test ([RouteSearch]): feet cell [cellX]/[cellY]/[cellZ] within [radius] of goal block [goalX]/[goalY]/[goalZ]. */
		fun cellWithin(kind: TravelGoal.Kind, goalX: Int, goalY: Int, goalZ: Int, radius: Double, cellX: Int, cellY: Int, cellZ: Int): Boolean {
			val dx = (cellX - goalX).toDouble()
			val dy = if (kind == TravelGoal.Kind.NEAR_COLUMN) 0.0 else (cellY - goalY).toDouble()
			val dz = (cellZ - goalZ).toDouble()
			return sqrt(dx * dx + dy * dy + dz * dz) <= radius
		}

		/** Walked blocks from every cell of [cells] to its last (cell centres, consecutive cells). */
		fun remainingLengths(cells: LongArray): DoubleArray {
			val remaining = DoubleArray(cells.size)
			for (i in cells.size - 2 downTo 0) remaining[i] = remaining[i + 1] + cellDistance(cells[i], cells[i + 1])
			return remaining
		}

		/** The cell of [cells] nearest to the feet at [x]/[y]/[z] within [maxDistance] (the later one on a tie); -1 when none. */
		fun attachIndex(cells: LongArray, x: Double, y: Double, z: Double, maxDistance: Double): Int {
			var best = -1
			var bestDistance = maxDistance
			for (i in cells.indices) {
				val distance = feetDistance(cells[i], x, y, z)
				if (distance <= bestDistance) {
					best = i
					bestDistance = distance
				}
			}
			return best
		}

		/**
		 * End of the leg from guide cell [from]: the farthest cell within [range] of the feet whose walked way from
		 * [from] is about straight ([LEG_DETOUR_FACTOR], [LEG_SLACK]), so a route straight at it falls into no trap and a
		 * teleport can take it in one go. At least the next cell.
		 */
		fun legEnd(cells: LongArray, remaining: DoubleArray, from: Int, x: Double, y: Double, z: Double, range: Double): Int {
			var end = minOf(from + 1, cells.size - 1)
			for (i in from + 1 until cells.size) {
				val straight = feetDistance(cells[i], x, y, z)
				if (straight > range) break
				if (remaining[from] - remaining[i] <= straight * LEG_DETOUR_FACTOR + LEG_SLACK) end = i
			}
			return end
		}

		private fun cellDistance(a: Long, b: Long): Double {
			val dx = (BlockPos.getX(a) - BlockPos.getX(b)).toDouble()
			val dy = (BlockPos.getY(a) - BlockPos.getY(b)).toDouble()
			val dz = (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()
			return sqrt(dx * dx + dy * dy + dz * dz)
		}

		fun feetDistance(cell: Long, x: Double, y: Double, z: Double): Double {
			val dx = BlockPos.getX(cell) + 0.5 - x
			val dy = BlockPos.getY(cell) - y
			val dz = BlockPos.getZ(cell) + 0.5 - z
			return sqrt(dx * dx + dy * dy + dz * dz)
		}

		/**
		 * A goal that moved from [fromX]/[fromY]/[fromZ], the one the walking guide was planned for, to [toX]/[toY]/[toZ]
		 * keeps the guide. Not the guide's end: a guide stops anywhere within a wide goal's radius.
		 */
		fun keepsGuide(fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): Boolean {
			val dx = toX - fromX
			val dy = toY - fromY
			val dz = toZ - fromZ
			return sqrt(dx * dx + dy * dy + dz * dz) <= GUIDE_KEEP_DISTANCE
		}

		/** A goal that moved from the planned [fromX]/[fromY]/[fromZ] to [toX]/[toY]/[toZ] keeps the running route. */
		fun keepsRoute(
			kind: TravelGoal.Kind, fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double, radius: Double,
			retargetDistance: Double,
		): Boolean = distance(kind, fromX, fromY, fromZ, toX, toY, toZ) <= max(radius, retargetDistance)
	}
}
