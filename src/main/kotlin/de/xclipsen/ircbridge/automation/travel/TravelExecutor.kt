package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.ActionBarStats
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.mixin.LocalPlayerSprintAccessor
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.phys.HitResult
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Runs travel plans on the client thread, tick by tick: asks the shared [TravelPlanner] for a route, walks its walk
 * runs and clicks its etherwarps and instant transmissions with the AOTV, all through genuine inputs ([MovementInput]
 * keys, [AutomationInput] hotbar keys and use clicks, [HumanRotation] camera turns). Each bot owns one executor and
 * plugs its own rules in through a [Host]: its states and log sink, what counts as its final hop, a shortcut it may
 * take. The planner thread and the world snapshot ([WorldSnapshot]) are shared by every executor; one bot drives the
 * player at a time ([de.xclipsen.ircbridge.automation.AutomationControl]).
 *
 * The executor runs in [Phase]s that mirror the host's own states: [Host.onPhase] asks the host to enter one (the host
 * logs and counts its state change and then calls [syncPhase]); [Host.onEnd] hands control back with an [End]. The host
 * calls [tick] every client tick while the phase is not [Phase.IDLE], and [syncPhase] on every state change of its own.
 * Before a teleport the executor selects the AOTV's hotbar slot itself (a genuine hotbar key); switching back to the
 * caller's own item afterwards is the caller's job.
 */
internal class TravelExecutor(private val host: Host, private val sink: AutomationDebug.Sink) {
	enum class Phase { IDLE, PLANNING, WALK, TELEPORT_PREPARE, TELEPORT_WAIT }

	/** Why the executor handed control back ([Host.onEnd]). */
	enum class End {
		/** The route's steps are done (a complete route reached its goal, a partial one its end). */
		ROUTE_DONE,
		/** The planner found no route ("no path") or did not answer in time ("planner timeout"). */
		PLAN_FAILED,
		/** The planner thread did not take the request. */
		PLANNER_UNAVAILABLE,
		/** A route that teleports, without an AOTV in the hotbar. */
		NO_AOTV,
		/** The route broke off (a stalled walk, an aim that keeps failing, a landing off the plan): plan again from here. */
		REPLAN,
		/** A clicked teleport never moved the player ([teleportFailures] counts them in a row). */
		TELEPORT_FAILED,
		/** The player is still falling after a teleport ([Host.fallingText]). */
		FALLING,
		/** The host's final hop ([Host.isFinalHop]) landed; the host's own landing logic follows. */
		FINAL_LANDED,
	}

	/** The bot that runs the executor: its states, its rules and its traces. */
	interface Host {
		/** Ticks since the host's last state change, counted by the host every client tick. */
		val phaseTicks: Int

		/** The host's tick clock (its run ticks); edge bans expire on it. */
		val clock: Int

		/** The host's state, for the trace of a plan that arrives too late. */
		fun stateText(): String

		/** Enter the host state for [phase] (trace it, reset its counters) and call [syncPhase]. */
		fun onPhase(phase: Phase, reason: String)

		/** The executor stopped driving for [end]; [reason] is the trace text. The host picks its next state. */
		fun onEnd(end: End, reason: String)

		/** The route made progress (keeps the host's stuck watchdog quiet). */
		fun onProgress() {}

		/** Before each next step of the route: false when the host took over instead (its state changed). */
		fun beforeStep(player: LocalPlayer, reason: String): Boolean = true

		/** Before a teleport is prepared: true when the host dropped it (its state changed, e.g. winding down). */
		fun dropsTeleport(player: LocalPlayer): Boolean = false

		/** [step] is the host's final hop: its landing ends the route with [End.FINAL_LANDED]. */
		fun isFinalHop(step: TravelStep): Boolean = false

		/** How traces name what follows a final hop (the hop after any other teleport is "CONTINUE_PLAN"). */
		val finalHopLabel: String
			get() = "FINAL"

		/** Appended to "plan #N finished" when the route ends short of the host's own goal. */
		fun routeEndNote(): String = ""

		/**
		 * Whether a received route's first step waits (the host's decision pause): asked when the plan arrives ([plan] set;
		 * the host traces it) and then every tick ([plan] null) until it returns false.
		 */
		fun holdsFirstStep(player: LocalPlayer, plan: TravelPlan?): Boolean = false

		/** A plan for the request in flight arrived, before its trace. */
		fun onPlanReceived(plan: TravelPlan, request: TravelPlanRequest) {}

		/** The host's shortcut from the feet at rest ([beginShortcut]); true when it started one. */
		fun tryShortcut(player: LocalPlayer, aotv: AotvItems.Aotv, context: String): Boolean = false

		/** A shortcut target exists: a hop begun before the feet rested checks [tryShortcut] once they do. */
		fun hasShortcutTarget(): Boolean = false

		/** The shortcut's aim from the expected landing of [landing] (the teleport in flight), drawn with [seed], or null. */
		fun shortcutPreTurnAim(player: LocalPlayer, landing: TravelStep?, seed: Long): FloatArray? = null

		/** How traces name the shortcut's target. */
		val shortcutLabel: String
			get() = "the shortcut target"

		/** Whether an AOTV click may be queued now ([de.xclipsen.ircbridge.automation.AotvClickGuard.blocker]). */
		fun clickSafe(client: Minecraft, player: LocalPlayer, intent: String): Boolean

		/** Crosshair check of a queued AOTV click when vanilla consumes it ([AutomationInput.clickAotv]). */
		val clickGuard: (HitResult?) -> String?

		/** A hop's AOTV click was queued: the host's click trace and telemetry. */
		fun onTeleportClick(
			player: LocalPlayer, aotv: AotvItems.Aotv, step: TravelStep, ether: Boolean, yaw: Float, pitch: Float, final: Boolean,
			manaBefore: Int, expected: DoubleArray,
		) {
		}

		/** Fresh prediction from the live camera, for the trace of an aim that failed at click time. */
		fun explainAim(player: LocalPlayer, ether: Boolean, aotv: AotvItems.Aotv): String {
			val level = Minecraft.getInstance().level ?: return "no level"
			val cells = EtherwarpRays.levelCells(level)
			if (ether) {
				return "ether ${TravelRays.describeEtherwarp(
					cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, player.yRot, player.xRot, aotv.etherwarpRange,
				)}"
			}
			return "aotv landing=${AutomationDebug.vec(
				Transmission.predictLook(cells, player.x, player.y, player.z, player.yRot, player.xRot, aotv.transmissionRange),
			)}"
		}

		/** Why the player is still falling (the host's fall rules), or null: a landing then counts as a fall ([End.FALLING]). */
		fun fallingText(player: LocalPlayer): String? = null

		/** The mana wait before a click ran out ([MANA_WAIT_MAX_MS]); the host decides what follows. */
		fun onManaTimeout(player: LocalPlayer, mana: Int, cost: Int) {
			onEnd(End.REPLAN, "mana wait timed out; replanning")
		}
	}

	/**
	 * How a route may travel. [allowEther]/[allowAotv] switch the teleport kinds (both need an AOTV in the hotbar; its
	 * ranges, Etherwarp and mana costs are read from the item, [AotvItems]). [blocked] cells are solid for walking and
	 * never a landing; [manaReserve] is kept back (spending into it is priced like waiting for it);
	 * [teleportSurchargeTicks] is added to every teleport's cost (a caller that first swaps away from its weapon).
	 */
	class Options(
		val allowEther: Boolean = true,
		val allowAotv: Boolean = true,
		val budgetMs: Long = TravelPlanRequest.DEFAULT_BUDGET_MS,
		val heuristicWeight: Double = TravelPlanRequest.DEFAULT_HEURISTIC_WEIGHT,
		val manaReserve: Int = 0,
		val routeVariation: Double = 0.0,
		val lookSpeed: Double = 1.0,
		val blocked: LongOpenHashSet = LongOpenHashSet(),
		val noGo: NoGoColumns = NoGoColumns.NONE,
		val teleportSurchargeTicks: Double = 0.0,
		/** Node expansions of the search ([TravelPlanRequest.maxExpansions]). */
		val maxExpansions: Int = TravelPlanRequest.DEFAULT_MAX_EXPANSIONS,
		/** How the route's walks are planned and walked ([WalkProfile]); the default walks as before. */
		val walkProfile: WalkProfile = WalkProfile.CAREFUL,
		/**
		 * Follow profile: a walk that ends the route brakes into its last cell (today's rest rules). Off for a moving goal
		 * (a mob the bot follows): the walk runs on into its last cell and the host takes over.
		 */
		val endBrake: Boolean = true,
	)

	var phase = Phase.IDLE
		private set

	// Route.
	private var planSeq = 0L
	/** The plan request whose plan the route waits for, or null. */
	var pendingRequest: TravelPlanRequest? = null
		private set
	private var planSteps: List<TravelStep> = emptyList()
	/** Steps of the running route taken so far. */
	var planIndex = 0
		private set
	var planId = 0L
		private set
	/** Feet cell the current plan started from (the from-cell of its first step). */
	private var planStartCell = EtherwarpRays.NONE
	/** The route may teleport: a missing AOTV ends it ([End.NO_AOTV]). */
	private var routeTeleports = true
	/** The follow legs of the running route's walk runs ([TravelPlan.followWalks]; empty for the careful profile). */
	private var planFollowWalks: List<FollowWalk> = emptyList()
	/** [Options.endBrake] of the request in flight, and of the running route. */
	private var requestEndBrake = true
	private var routeEndBrake = true
	/** A received route's first step waits for the host ([Host.holdsFirstStep]). */
	private var heldForPause = false
	var lastPlanSteps = 0
		private set
	var lastPlanComplete = false
		private set
	var lastPlanMs = 0L
		private set
	var lastPlanExpanded = 0
		private set
	var lastPlanAtMs = 0L
		private set
	/** Teleports and stalled walks that failed in a row; a landing resets it. */
	var teleportFailures = 0
	/**
	 * A mana wait before a teleport click holds the route. The host's own AOTV clicks (the Hideonleaf escape) set it too,
	 * so its watchdogs pause on one flag; the host clears it on its state changes.
	 */
	var waitingForMana = false
	/** Wall clock when the current TELEPORT_PREPARE mana wait began (0 while not waiting), see [MANA_WAIT_MAX_MS]. */
	private var manaWaitSinceMs = 0L

	// Loop protection: teleport edges whose fresh prediction keeps failing.
	private val edgeFailures = Long2IntOpenHashMap()
	/** Edge key -> host clock tick at which the ban expires. */
	private val bannedEdges = Long2IntOpenHashMap()
	/** Walks that stalled towards a cell: the second stall bans that walk edge like a failing teleport edge. */
	private val walkStalls = WalkStalls()
	private var stepFromCell = EtherwarpRays.NONE
	private var correctTicks = 0

	// Walking.
	private var walkCells: List<Long> = emptyList()
	private var walkIndex = 0
	private var walkBestDistance = Double.MAX_VALUE
	private var walkStallTicks = 0
	/** Pitch held while walking: the next teleport's planned pitch, or the current one (no intermediate nod). */
	private var walkPitch = Float.NaN
	/** Walk yaw last given to the camera; NaN before the first of a walk run. */
	private var walkAimYaw = Float.NaN
	/** The cell the feet started the walk in (the direction into its first cell); the last column off the path logged. */
	private var walkStartCell = 0L
	private val walkTurnScratch = DoubleArray(2)
	private var walkOffColumn = Long.MIN_VALUE
	/** Debug trace only: the columns the planner checked for this walk ([WalkModel.checkedColumns]), null without a trace. */
	private var walkChecked: LongOpenHashSet? = null
	/** Debug trace only: feet height when the walk last stood on the ground (NaN before), for unplanned drops. */
	private var walkGroundY = Double.NaN

	// Follow walk ([WalkProfile.FOLLOW]).
	/** The running walk's legs, or null for a careful walk (also once a follow walk handed its end to the careful rules). */
	private var follow: FollowWalk? = null
	/** The leg the feet are on, the best progress along the legs so far and the arc position of each walk cell. */
	private var followLeg = 0
	private var followBest = 0.0
	private var followCellArc = DoubleArray(0)
	/** Yaw last given to the camera by the follow walk (NaN before the first). */
	private var followYaw = Float.NaN
	/** A teleport follows the walk run: its end keeps the careful rest rules. */
	private var followTeleportAfter = false
	/** The running walk started as a follow walk (it stays one after handing its end to the careful rules). */
	private var walkFollowed = false
	/** The follow walk's corridor (also after its careful end), for the unplanned-drop trace; null for a careful walk. */
	private var followCorridor: LongOpenHashSet? = null
	private val followPoint = DoubleArray(2)
	private val followDirection = DoubleArray(2)
	/** Feet height of each walk cell and of the walk's start cell, read on the walk's first tick ([followFlightSafe]). */
	private var followCellY = DoubleArray(0)
	private var followStartY = Double.NaN
	/** The walk's last press was taken for a walk (no sprint key, no sprint, no double tap): debug check of the model. */
	private var walkPressWalked = false
	/** The sneak of the walk's end before an etherwarp is down: it stays down until the walk ends ([finishWalk] carries it on). */
	private var walkEndSneak = false

	// Teleports.
	/** The running hop, or null. */
	var step: TravelStep? = null
		private set
	private var aimYaw = 0.0f
	private var aimPitch = 0.0f
	private var aimValid = false
	private var aimFromX = 0.0
	private var aimFromY = 0.0
	private var aimFromZ = 0.0
	private var settledTicks = 0
	private var aimAttempts = 0
	/** The hop's click and the position its teleport is detected against. */
	private val clickWatch = TeleportWatch()
	private val clickTick: Long
		get() = clickWatch.clickTick
	private var movedTicks = -1
	private var sneakReleaseTicks = 0
	/** The running hop is the host's final hop ([Host.isFinalHop]). */
	private var finalHop = false
	/** Settled ticks required before this hop's click (randomised per hop, see [settleTicksFor]). */
	private var settleTarget = SETTLED_TICKS_ETHER
	/** The camera already turns towards the next hop's planned aim while this teleport is still in flight. */
	private var preTurned = false
	/** The in-flight pre-turn aimed at the shortcut's target (a shortcut is expected from the landing). */
	private var preTurnedDirect = false
	/** The hop began before the feet rested: check the shortcut once they do, before turning to the planned aim. */
	private var directPending = false
	/** With [directPending]: the camera already looks at the shortcut's target; hold it until the check ran. */
	private var directHold = false
	/** The running teleport is the host's shortcut ([beginShortcut]). */
	private var directStep = false
	/** Sneak stays held from an etherwarp click through its landing into the next etherwarp (no unsneak/sneak flip). */
	private var carrySneak = false
	/** Per-hop seed of the varied aim point (etherwarp face point, transmission offset); stable across re-aims of one hop. */
	private var aimSeed = 1L
	/**
	 * The rotation the in-flight pre-turn sent the camera to ([preTurnNextHop]): [preTurnStep]'s own varied aim from the
	 * expected landing, drawn with [preTurnSeed] (the seed that hop then keeps), or with [preTurnStep] null the
	 * shortcut's aim. The hop keeps it instead of a fresh aim when it passes the click's check ([adoptPreTurnAim]).
	 */
	private var preTurnAim = false
	private var preTurnYaw = 0.0f
	private var preTurnPitch = 0.0f
	private var preTurnSeed = 1L
	private var preTurnStep: TravelStep? = null
	/** This hop's first aim tries the pre-turned rotation before a fresh one ([adoptPreTurnAim]). */
	private var adoptPreTurn = false

	/** Steps of the running route. */
	val planSize: Int
		get() = planSteps.size

	/** Clicked and waiting for the teleport to move the player ([Phase.TELEPORT_WAIT] before it was observed). */
	val awaitingTeleport: Boolean
		get() = phase == Phase.TELEPORT_WAIT && movedTicks < 0

	val bannedEdgeCount: Int
		get() = bannedEdges.size

	/** The executor's part of a status line. */
	fun planStatus(): String {
		val planAge = if (lastPlanAtMs == 0L) "never" else "${(System.currentTimeMillis() - lastPlanAtMs) / 1000}s ago"
		return "path=$lastPlanSteps, hop=${planIndex}/${planSteps.size}, complete=$lastPlanComplete, planMs=$lastPlanMs, expanded=$lastPlanExpanded, lastPlan=$planAge"
	}

	/** The host changed its state ([Host.onPhase] or one of its own, then [Phase.IDLE]): the executor follows. */
	fun syncPhase(next: Phase) {
		phase = next
		heldForPause = false
		if (next != Phase.TELEPORT_PREPARE && next != Phase.TELEPORT_WAIT) carrySneak = false
	}

	/** One client tick of the running phase. */
	fun tick(client: Minecraft, player: LocalPlayer) {
		when (phase) {
			Phase.PLANNING -> tickPlanning(player)
			Phase.WALK -> tickWalk(player)
			Phase.TELEPORT_PREPARE -> tickTeleportPrepare(client, player)
			Phase.TELEPORT_WAIT -> tickTeleportWait(player)
			Phase.IDLE -> Unit
		}
	}

	/** Cancels the plan request in flight; [forget] also drops it (a plan that still arrives is traced as ignored). */
	fun cancelRequest(forget: Boolean = true) {
		pendingRequest?.cancelled?.set(true)
		if (forget) pendingRequest = null
	}

	/** Drops the rest of the route and its drawn path; [forgetStep] also the running hop. */
	fun dropRoute(forgetStep: Boolean = false) {
		planSteps = emptyList()
		planFollowWalks = emptyList()
		follow = null
		cancelSplice()
		PathRenderer.clear()
		if (forgetStep) step = null
	}

	/** Drops the sneak an etherwarp carries into the next one (the host took over, e.g. a fall). */
	fun dropCarriedSneak() {
		carrySneak = false
	}

	// ── Edge failures ──────────────────────────────────────────────────

	/** Forgets every failed and banned edge (a new lobby or world). */
	fun clearEdgeBans() {
		edgeFailures.clear()
		bannedEdges.clear()
		walkStalls.clear()
	}

	fun isEdgeBanned(from: Long, to: Long): Boolean {
		val expiry = bannedEdges.getOrDefault(TravelPlanner.edgeKey(from, to), Int.MIN_VALUE)
		return expiry > host.clock
	}

	private fun stepEdgeTarget(step: TravelStep): Long = if (step.kind == TravelStepKind.ETHER) step.target else step.to

	/**
	 * Counts a failed fresh prediction for the step's edge from its planned and its actual from-cell; bans repeats. The
	 * host's shortcut is banned after its first failure: retrying it from the same cell would only swing the camera to its
	 * target and back to the route again.
	 */
	private fun recordEdgeFailure(player: LocalPlayer, step: TravelStep, why: String) {
		val to = stepEdgeTarget(step)
		val actual = PlayerMotion.feetCell(player)
		val banAfter = if (directStep && step === this.step) DIRECT_EDGE_BAN_FAILURES else EDGE_BAN_FAILURES
		for (from in longArrayOf(stepFromCell, actual).distinct()) {
			if (from == EtherwarpRays.NONE) continue
			val key = TravelPlanner.edgeKey(from, to)
			val failures = edgeFailures.addTo(key, 1) + 1
			log {
				"EDGE ${step.kind}${if (banAfter == DIRECT_EDGE_BAN_FAILURES) " (direct)" else ""} ${AutomationDebug.cell(from)} -> " +
					"${AutomationDebug.cell(to)} failed ($why), $failures/$banAfter"
			}
			if (failures >= banAfter) {
				bannedEdges.put(key, host.clock + EDGE_BAN_TICKS)
				log { "EDGE banned for ${EDGE_BAN_TICKS / 20} s: ${step.kind} ${AutomationDebug.cell(from)} -> ${AutomationDebug.cell(to)}" }
			}
		}
	}

	/** Currently banned edges (expired bans are dropped). */
	private fun activeBannedEdges(): LongOpenHashSet {
		val iterator = bannedEdges.long2IntEntrySet().iterator()
		val result = LongOpenHashSet()
		while (iterator.hasNext()) {
			val entry = iterator.next()
			if (entry.intValue <= host.clock) {
				edgeFailures.remove(entry.longKey)
				iterator.remove()
			} else {
				result.add(entry.longKey)
			}
		}
		return result
	}

	// ── Planning ───────────────────────────────────────────────────────

	/**
	 * A plan request from the live position to [goal]. Without [aotv] (or with both teleport kinds off in [options]) the
	 * route only walks.
	 */
	fun buildRequest(player: LocalPlayer, aotv: AotvItems.Aotv?, goal: TravelGoal, options: Options = Options()): TravelPlanRequest {
		// The real feet cell: on a slab at 138.5 that is cell 139 (the planner then casts from 138.5 like the bot).
		val start = PlayerMotion.feetCell(player)
		return TravelPlanRequest(
			++planSeq,
			start,
			player.x,
			player.y,
			player.z,
			goal,
			aotv?.etherwarpRange ?: 0.0,
			aotv?.transmissionRange ?: 0.0,
			allowEther = aotv != null && aotv.etherwarp && options.allowEther,
			allowAotv = aotv != null && options.allowAotv,
			blocked = options.blocked,
			// Hypixel Speed makes walking much faster than vanilla (attribute 0.4 = four times walking speed).
			walkCostPerBlock = (VANILLA_WALK_SPEED / PlayerMotion.movementSpeed(player)).coerceIn(0.5, 1.0),
			bannedEdges = activeBannedEdges(),
			etherwarpManaCost = aotv?.etherwarpManaCost ?: 0,
			transmissionManaCost = aotv?.transmissionManaCost ?: 0,
			budgetMs = options.budgetMs,
			mana = ActionBarStats.currentMana(),
			maxMana = ActionBarStats.maxMana,
			manaRegenPerTick = ActionBarStats.manaRegenPerTick(),
			manaReserve = options.manaReserve,
			heuristicWeight = options.heuristicWeight,
			// Read here on the client thread: the planner thread only sees the request.
			routeVariation = options.routeVariation,
			// The first hop's camera turn starts here; walks are priced at the real movement speed, turns at the look speed
			// the route will run at.
			cameraYaw = player.yRot,
			cameraPitch = player.xRot,
			movementSpeed = PlayerMotion.baseMovementSpeed(player),
			lookSpeed = options.lookSpeed,
			autostep = Autostep.available,
			noGo = options.noGo,
			teleportSurchargeTicks = options.teleportSurchargeTicks,
			maxExpansions = options.maxExpansions,
			walkProfile = options.walkProfile,
			sinceSneakTicks = if (options.walkProfile == WalkProfile.FOLLOW) Autostep.unsneakedTicks else Int.MAX_VALUE,
		)
	}

	/** Plans a route to [goal] ([label] names it in the trace) and waits for it in [Phase.PLANNING]; false when the planner refused. */
	fun requestPlan(player: LocalPlayer, aotv: AotvItems.Aotv?, goal: TravelGoal, label: String, options: Options = Options()): Boolean {
		preTurnedDirect = false
		preTurnAim = false
		val request = buildRequest(player, aotv, goal, options)
		val start = request.start
		pendingRequest = request
		requestEndBrake = options.endBrake
		// The camera keeps a small drift while the planner runs instead of resting dead-still on the last aim.
		HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
		log {
			"PLAN#${request.id} request for $label from ${AutomationDebug.xyz(player.x, player.y, player.z)} cell=${AutomationDebug.cell(start)} " +
				"goal=${goal.kind}[${goal.x},${goal.y},${goal.z}]${if (goal.radius > 0.0) " r=${AutomationDebug.d2(goal.radius)}" else ""} " +
				"ether=${request.allowEther}/${AutomationDebug.d2(request.etherRange)} aotv=${AutomationDebug.d2(request.aotvRange)} " +
				"blocked=${request.blocked.size} banned=${request.bannedEdges.size} walkCost=${AutomationDebug.d2(request.walkCostPerBlock)} " +
				"budget=${request.budgetMs}ms weight=${AutomationDebug.d2(request.heuristicWeight)} " +
				"noise=${AutomationDebug.d2(RouteNoise.routeNoiseShare(request.routeVariation))} ${manaText(request)}" +
				if (request.teleportSurchargeTicks > 0.0) " surcharge=${AutomationDebug.d2(request.teleportSurchargeTicks)}t" else ""
		}
		host.onPhase(Phase.PLANNING, "plan #${request.id}")
		val submitted = TravelPlanner.submit(request, WorldSnapshot.newView()) { plan -> onPlan(plan) }
		if (!submitted) host.onEnd(End.PLANNER_UNAVAILABLE, "planner unavailable")
		return submitted
	}

	/** The splice request in flight ([requestSplice]), or null. */
	private var spliceRequest: TravelPlanRequest? = null
	private var spliceEndBrake = true

	/** A follow walk runs: a new route may be spliced into it ([requestSplice]). */
	val canSplice: Boolean
		get() = phase == Phase.WALK && follow != null

	/** Blocks left on the running follow walk's legs, or NaN without one. */
	val followRemaining: Double
		get() {
			val legs = follow ?: return Double.NaN
			return legs.length - followBest
		}

	/**
	 * Plans a new route to [goal] while the follow walk goes on ([canSplice]): the walk keeps its keys and its legs
	 * until the plan arrives, then the new route takes over from where the feet are ([onSplice]); a plan that finds
	 * nothing, or arrives after the walk ended, is dropped. False when the planner refused (nothing changes).
	 */
	fun requestSplice(player: LocalPlayer, aotv: AotvItems.Aotv?, goal: TravelGoal, label: String, options: Options): Boolean {
		spliceRequest?.cancelled?.set(true)
		val request = buildRequest(player, aotv, goal, options)
		spliceRequest = request
		spliceEndBrake = options.endBrake
		log {
			"PLAN#${request.id} splice request for $label from ${AutomationDebug.xyz(player.x, player.y, player.z)} cell=${AutomationDebug.cell(request.start)} " +
				"goal=${goal.kind}[${goal.x},${goal.y},${goal.z}]${if (goal.radius > 0.0) " r=${AutomationDebug.d2(goal.radius)}" else ""} " +
				"budget=${request.budgetMs}ms weight=${AutomationDebug.d2(request.heuristicWeight)}"
		}
		val submitted = TravelPlanner.submit(request, WorldSnapshot.newView()) { plan -> onSplice(plan) }
		if (!submitted) spliceRequest = null
		return submitted
	}

	/** Whether a splice plan is in flight. */
	val splicing: Boolean
		get() = spliceRequest != null

	/** Drops the splice request in flight (the route was dropped or ended). */
	fun cancelSplice() {
		spliceRequest?.cancelled?.set(true)
		spliceRequest = null
	}

	/** The splice plan arrived (client thread): the walk takes the new route from where the feet are now. */
	private fun onSplice(plan: TravelPlan) {
		val request = spliceRequest
		if (request == null || plan.id != request.id) return
		spliceRequest = null
		val player = Minecraft.getInstance().player ?: return
		if (phase != Phase.WALK) {
			log { "PLAN#${plan.id} splice dropped: the walk ended (state=${host.stateText()})" }
			return
		}
		host.onPlanReceived(plan, request)
		log { debugPlan(plan, request) }
		if (plan.steps.isEmpty()) {
			log { "PLAN#${plan.id} splice found nothing: the walk keeps its route" }
			return
		}
		lastPlanSteps = plan.steps.size
		lastPlanComplete = plan.complete
		lastPlanMs = plan.millis
		lastPlanExpanded = plan.expanded
		lastPlanAtMs = System.currentTimeMillis()
		planSteps = plan.steps
		planIndex = 0
		planId = plan.id
		planStartCell = request.start
		routeTeleports = request.allowEther || request.allowAotv
		planFollowWalks = plan.followWalks
		routeEndBrake = spliceEndBrake
		PathRenderer.setPlan(player.x, player.y, player.z, plan.steps)
		log { "WALK spliced plan #${plan.id} in at ${AutomationDebug.xyz(player.x, player.y, player.z)} v=${AutomationDebug.d2(player.deltaMovement.horizontalDistance())}" }
		executeNextStep(player, "plan #${plan.id} spliced")
	}

	/**
	 * Waits in [Phase.PLANNING] for a request planned ahead ([buildRequest], submitted by the host); its plan goes to
	 * [onPlan] (the host hands over one that already arrived).
	 */
	fun adoptRequest(request: TravelPlanRequest, reason: String) {
		pendingRequest = request
		requestEndBrake = true
		host.onPhase(Phase.PLANNING, reason)
	}

	/** The plan of a request in flight arrived (client thread); a plan for any other request is ignored. */
	fun onPlan(plan: TravelPlan) {
		val request = pendingRequest
		if (request == null || plan.id != request.id || phase != Phase.PLANNING) {
			log { "PLAN#${plan.id} ignored (current=${request?.id}, state=${host.stateText()})" }
			return
		}
		pendingRequest = null
		host.onPlanReceived(plan, request)
		log { debugPlan(plan, request) }
		if (plan.steps.any { it.kind != TravelStepKind.WALK }) log { debugPlanMana(plan, request) }
		lastPlanSteps = plan.steps.size
		lastPlanComplete = plan.complete
		lastPlanMs = plan.millis
		lastPlanExpanded = plan.expanded
		lastPlanAtMs = System.currentTimeMillis()
		if (plan.steps.isEmpty()) {
			planFailed("no path")
			return
		}
		val player = Minecraft.getInstance().player ?: return
		planSteps = plan.steps
		planIndex = 0
		planId = plan.id
		planStartCell = request.start
		routeTeleports = request.allowEther || request.allowAotv
		planFollowWalks = plan.followWalks
		routeEndBrake = requestEndBrake
		PathRenderer.setPlan(player.x, player.y, player.z, plan.steps)
		// Planned during the host's pause: only the first step waits for the rest of it ([tickPlanning]).
		if (host.holdsFirstStep(player, plan)) {
			heldForPause = true
			return
		}
		executeNextStep(player, "plan #${plan.id} received")
	}

	/** PLANNING: waits for the planner (bounded); a route held by the host's pause ([onPlan]) starts once it is over. */
	private fun tickPlanning(player: LocalPlayer) {
		if (heldForPause) {
			if (host.holdsFirstStep(player, null)) return
			heldForPause = false
			executeNextStep(player, "plan #$planId after the decision pause")
			return
		}
		if (host.phaseTicks > PLAN_TIMEOUT_TICKS) planFailed("planner timeout")
	}

	private fun planFailed(reason: String) {
		pendingRequest?.cancelled?.set(true)
		pendingRequest = null
		host.onEnd(End.PLAN_FAILED, reason)
	}

	/** Mana state a plan request is priced with: mana, regen and reserve (waits and reserve dips cost ticks). */
	private fun manaText(request: TravelPlanRequest): String {
		if (!request.manaAware) return "mana=unknown(flat ${TravelPlanRequest.MANA_TICKS}t/mana)"
		return "mana=${request.mana}/${request.maxMana} regen=${AutomationDebug.d2(request.manaRegenPerTick)}/t reserve=${request.manaReserve} " +
			"(flat ${TravelPlanRequest.MANA_TICKS}t/mana + waits and reserve dips)"
	}

	/**
	 * Debug: how mana shaped the route. A surcharge means the route waits for mana or dips into the reserve, so the
	 * instant transmissions in it were chosen (partly) to save mana.
	 */
	private fun debugPlanMana(plan: TravelPlan, request: TravelPlanRequest): String {
		val ethers = plan.steps.count { it.kind == TravelStepKind.ETHER }
		val transmissions = plan.steps.count { it.kind == TravelStepKind.AOTV }
		val pressure = request.manaAware && plan.manaSurchargeTicks > MANA_PRESSURE_LOG_TICKS
		val verdict = when {
			!request.manaAware -> "mana unknown: flat price, route by time only"
			!pressure -> "no mana pressure: route by time"
			transmissions > 0 -> "mana pressure: route favours $transmissions AOTV over etherwarp to save mana"
			else -> "mana pressure, but no cheaper AOTV route found"
		}
		return "MANA plan#${plan.id}: ETHER=$ethers AOTV=$transmissions spends=${plan.manaSpent} " +
			"surcharge=${AutomationDebug.d2(plan.manaSurchargeTicks)}t ${manaText(request)} -> $verdict"
	}

	private fun debugPlan(plan: TravelPlan, request: TravelPlanRequest): String {
		val builder = StringBuilder()
		builder.append("PLAN#").append(plan.id).append(if (plan.complete) " complete" else " partial")
			.append(" hops=").append(plan.steps.size).append(" ms=").append(plan.millis).append(" expanded=").append(plan.expanded)
			.append(" start=").append(AutomationDebug.xyz(request.startX, request.startY, request.startZ))
			.append(" goal=").append(request.goal.kind).append("[").append(request.goal.x).append(",").append(request.goal.y).append(",").append(request.goal.z).append("]")
			.append(" rate=").append(if (plan.expanded > 0) String.format(Locale.ROOT, "%.3f", plan.millis.toDouble() / plan.expanded) else "-").append("ms/exp")
			.append(" vantages=").append(plan.vantages).append(" (").append(plan.vantageMs).append(" ms)")
			.append(" banned=").append(request.bannedEdges.size)
		if (plan.note.isNotEmpty()) builder.append(" end=").append(plan.note)
		if (plan.steps.isEmpty()) builder.append(" -> nothing found (no edge from the start reaches closer to the goal within the budget)")
		var fromX = request.startX
		var fromY = request.startY
		var fromZ = request.startZ
		val level = Minecraft.getInstance().level
		val cells = if (level != null) EtherwarpRays.levelCells(level) else null
		for ((index, step) in plan.steps.withIndex()) {
			builder.append("\n    #").append(index + 1).append(' ').append(if (step.kind == TravelStepKind.ETHER) "ETHERWARP" else step.kind.name)
				.append(" from ").append(AutomationDebug.xyz(fromX, fromY, fromZ))
			if (step.kind != TravelStepKind.WALK) builder.append(" aim=").append(AutomationDebug.rot(step.yaw, step.pitch))
			if (step.target != EtherwarpRays.NONE) {
				builder.append(" target=").append(AutomationDebug.cell(step.target))
				if (cells != null) builder.append(" land=").append(AutomationDebug.cell(EtherwarpRays.etherwarpLanding(cells, step.target)))
			}
			step.landing?.let { builder.append(" landing=").append(AutomationDebug.vec(it)) }
			builder.append(" to=").append(AutomationDebug.cell(step.to))
			fromX = BlockPos.getX(step.to) + 0.5
			fromY = if (cells != null) TravelRays.feetY(cells, step.to) else BlockPos.getY(step.to).toDouble()
			fromZ = BlockPos.getZ(step.to) + 0.5
		}
		return builder.toString()
	}

	// ── Plan execution ─────────────────────────────────────────────────

	/**
	 * Continues the plan with its next hop without replanning: first the host's shortcut (from feet at rest), otherwise
	 * the next walk run or teleport.
	 */
	private fun executeNextStep(player: LocalPlayer, reason: String) {
		if (!host.beforeStep(player, reason)) return
		val aotv = AotvItems.findAotv(player)
		if (aotv == null && routeTeleports) {
			host.onEnd(End.NO_AOTV, "no Aspect of the Void in the hotbar")
			return
		}
		// The shortcut check runs only with the feet at rest; a hop that starts before then checks it once they rest.
		val atRest = PlayerMotion.isAtRest(player)
		val holdDirect = preTurnedDirect
		preTurnedDirect = false
		if (aotv != null && atRest && host.tryShortcut(player, aotv, "hop ${planIndex + 1}/${planSteps.size}")) return
		if (planIndex >= planSteps.size) {
			host.onEnd(End.ROUTE_DONE, "plan #$planId finished${host.routeEndNote()} ($reason)")
			return
		}
		val next = planSteps[planIndex]
		if (next.kind == TravelStepKind.WALK) {
			var end = planIndex
			while (end < planSteps.size && planSteps[end].kind == TravelStepKind.WALK) end++
			val cells = planSteps.subList(planIndex, end).map { it.to }
			val first = planIndex + 1
			planIndex = end
			// A walk run that ends in the cell the player already stands in moves nothing: skip it, no walk rotation.
			if (cells.last() == PlayerMotion.feetCell(player)) {
				log { "WALK skipped: plan #$planId hops $first..$end end in the current cell ${AutomationDebug.cell(cells.last())}" }
				executeNextStep(player, "zero-length walk skipped")
				return
			}
			// Hold the next teleport's pitch while walking, so the camera tweens straight to that aim afterwards.
			walkPitch = if (end < planSteps.size) planSteps[end].pitch else Float.NaN
			val legs = planFollowWalks.firstOrNull { it.firstStep == first - 1 && it.endStep == end }
			beginWalk(player, cells, "plan #$planId hops $first..$end: ${cells.size} walk cells${if (legs != null) ", ${legs.size - 1} legs" else ""}", legs, end < planSteps.size)
			return
		}
		if (aotv == null) {
			host.onEnd(End.NO_AOTV, "no Aspect of the Void in the hotbar")
			return
		}
		stepFromCell = if (planIndex == 0) planStartCell else planSteps[planIndex - 1].to
		planIndex++
		val final = host.isFinalHop(next)
		beginTeleport(next, final)
		directPending = host.hasShortcutTarget() && !atRest && !final
		directHold = directPending && holdDirect
	}

	/**
	 * The host's shortcut: [shortcut] replaces the rest of the route, as the final hop from [from] (its feet cell). A
	 * failed shortcut is banned at once ([recordEdgeFailure]).
	 */
	fun beginShortcut(shortcut: TravelStep, from: Long) {
		planSteps = emptyList()
		planIndex = 0
		PathRenderer.clear()
		stepFromCell = from
		beginTeleport(shortcut, true)
		directStep = true
	}

	// ── Walking (walk runs inside a plan) ──────────────────────────────

	private fun beginWalk(player: LocalPlayer, cells: List<Long>, reason: String, legs: FollowWalk? = null, teleportAfter: Boolean = false) {
		walkCells = cells
		walkIndex = 0
		walkBestDistance = Double.MAX_VALUE
		walkStallTicks = 0
		walkAimYaw = Float.NaN
		walkStartCell = PlayerMotion.feetCell(player)
		walkOffColumn = Long.MIN_VALUE
		walkChecked = if (!sink.enabled) null else legs?.coast ?: WalkModel.checkedColumns(cells, walkStartCell)
		walkGroundY = Double.NaN
		beginFollow(legs, teleportAfter)
		walkPressWalked = false
		walkEndSneak = false
		// Without a next teleport the pitch is frozen here: re-reading player.xRot every tick would feed the walk aim's
		// drift back into its own target and let the pitch creep (up to about a degree per tick, towards ±90°).
		if (walkPitch.isNaN()) {
			val base = HumanRotation.baseTargetPitch
			walkPitch = if (base.isNaN()) player.xRot else base
			log { "WALK pitch frozen at ${AutomationDebug.a1(walkPitch)} (${if (base.isNaN()) "current camera" else "base of the running aim"}; no teleport follows)" }
		} else {
			log { "WALK pitch held at the next teleport's ${AutomationDebug.a1(walkPitch)}" }
		}
		host.onPhase(Phase.WALK, reason)
	}

	private fun tickWalk(player: LocalPlayer) {
		val level = Minecraft.getInstance().level ?: return
		follow?.let { legs -> if (tickFollow(player, level, legs)) return }
		if (walkPressWalked && player.isSprinting) {
			log { "WALK sprint the walk model did not foresee at ${AutomationDebug.xyz(player.x, player.y, player.z)}" }
		}
		val cells = EtherwarpRays.levelCells(level)
		// Advance past every cell already reached before steering, so a reached cell never sets a walk rotation.
		val velocity = player.deltaMovement.horizontalDistance()
		val blocksPerTick = PlayerMotion.movementSpeed(player) * GROUND_BLOCKS_PER_SPEED
		var horizontal: Double
		var cell: Long
		var targetY: Double
		while (true) {
			if (walkIndex >= walkCells.size) {
				finishWalk(player)
				return
			}
			cell = walkCells[walkIndex]
			val dx = BlockPos.getX(cell) + 0.5 - player.x
			val dz = BlockPos.getZ(cell) + 0.5 - player.z
			horizontal = sqrt(dx * dx + dz * dz)
			targetY = TravelRays.feetY(cells, cell)
			val last = walkIndex == walkCells.size - 1
			// Arrival scales with the real speed: with Speed the player covers about a block per tick. A cell the walk
			// turns on is reached only within [WalkModel.TURN_LEAD] of its centre line (or standing, where the
			// straight way on passes no other column): heading for the next cell from further back cuts the inside
			// corner, a cell the planner never checks. The last cell is also reached standing anywhere in its column.
			val arriveRadius = WalkModel.arriveRadius(last, velocity, blocksPerTick)
			val arrived = (horizontal < arriveRadius &&
				WalkModel.turnReached(walkCells, walkIndex, walkStartCell, player.x, player.z, velocity, walkTurnScratch)) ||
				(last && WalkModel.standingIn(cell, player.x, player.z, velocity))
			if (!arrived || abs(player.y - targetY) >= 1.1) break
			// The end of a follow walk: feet still on the edge above a lower last cell have not stepped down into it (a
			// replan from there would plan the same step again).
			if (last && walkFollowed && player.y - targetY > FOLLOW_END_ABOVE) break
			log {
				val along = walkTurnAlong(player, walkIndex)
				"WALK cell ${walkIndex + 1}/${walkCells.size} ${AutomationDebug.cell(cell)} reached at ${AutomationDebug.xyz(player.x, player.y, player.z)} " +
					"dist=${AutomationDebug.d2(horizontal)} v=${AutomationDebug.d2(velocity)}${if (along.isNaN()) "" else " turn at ${AutomationDebug.d2(along)}"}"
			}
			walkIndex++
			walkBestDistance = Double.MAX_VALUE
			walkStallTicks = 0
			host.onProgress()
		}
		if (sink.enabled) {
			traceWalkOffPath(player, cell, velocity)
			traceWalkDrop(player)
		}
		val targetX = BlockPos.getX(cell) + 0.5
		val targetZ = BlockPos.getZ(cell) + 0.5
		val dx = targetX - player.x
		val dz = targetZ - player.z
		val last = walkIndex == walkCells.size - 1
		if (horizontal < walkBestDistance - 0.05) {
			walkBestDistance = horizontal
			walkStallTicks = 0
		} else if (++walkStallTicks > WALK_STALL_TICKS) {
			walkStalled(player, cell)
			return
		}
		val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
		// Pitch does not steer: keep the next teleport's pitch (or the one frozen in beginWalk) instead of nodding to a walk pitch.
		// The yaw goes to the camera only when it changed noticeably, not as a new aim every tick.
		if (walkAimYaw.isNaN() || abs(Mth.wrapDegrees(yaw - walkAimYaw)) > WALK_REAIM_ANGLE || !HumanRotation.isActive) {
			walkAimYaw = yaw
			HumanRotation.setTarget(player, yaw, walkPitch, track = true, slack = HumanRotation.WALK_SLACK)
		}
		val yawError = abs(Mth.wrapDegrees(yaw - player.yRot))
		val remaining = horizontal + (walkCells.size - walkIndex - 1)
		val sprint = !player.isInWater && remaining > WalkModel.SPRINT_REMAINING
		// Forward stays released while one more tick of it would carry the run's coast off the columns the planner checked
		// (at Speed 400 one tick of forward adds about a block of coast): off the leg it is on, off a turn's next leg
		// towards the old direction, or past the last cell. A run already sprinting keeps sprinting while forward stays down,
		// and a fresh press within vanilla's double-tap window of the previous one sprints without the sprint key.
		val motion = player.deltaMovement
		val doubleTap = WalkModel.doubleTap(
			(player as LocalPlayerSprintAccessor).xclipsenSprintTriggerTime(), player.input.hasForwardImpulse(), player.input.keyPresses.shift(),
			player.isSprinting,
		)
		// Vanilla crouches on last tick's shift key: the next tick moves crouched (at the sneaking speed) after a sneak now.
		val crouch = if (player.input.keyPresses.shift()) PlayerMotion.sneakingSpeed(player) else 1.0
		val decision = WalkModel.forward(
			walkCells, walkIndex, walkStartCell, player.x, player.z, motion.x, motion.z, player.yRot, PlayerMotion.baseMovementSpeed(player),
			sprint, player.isSprinting, doubleTap, crouch, walkTurnScratch,
		)
		val braking = decision == WalkModel.HOLD || decision == WalkModel.HOLD_END
		// Coasting into the end of a walk before an etherwarp: sneak once the feet are level with the last cell, so
		// vanilla's edge protection stops the coast at an edge (sneaking any earlier would also block the step down into
		// a lower last cell). The server then already sees the sneak for the click. Once down it stays down until the walk
		// ends (finishWalk carries it into the aim): released for each step on and pressed again for the next brake it
		// would flip. Those steps then move crouched, which the walk model takes into account.
		if (last && decision == WalkModel.HOLD_END && etherAfterWalk() && player.onGround() && abs(player.y - targetY) < WALK_LEVEL_EPSILON) {
			walkEndSneak = true
		}
		MovementInput.sneak = walkEndSneak
		val turnLimit = if (velocity > 0.5) 30.0f else 50.0f
		MovementInput.forward = yawError < turnLimit && !braking
		MovementInput.sprint = MovementInput.forward && sprint && decision != WalkModel.STEP_ON
		walkPressWalked = MovementInput.forward && !MovementInput.sprint && !player.isSprinting && !doubleTap
		// In water the jump key swims up and, against a bank, lifts the body out: it stays down for as long as the next
		// cell lies higher than the floating feet or the swim pushes against a block. A single tap (the dry rule, which
		// also needs ground under the feet) only bobs the player in the water and the walk stalls at the shore.
		val swimOut = player.isInWater && (targetY > player.y + WALK_SWIM_OUT_RISE || player.horizontalCollision)
		if (swimOut) MovementInput.sneak = false
		changed("walkSwimOut", swimOut) {
			"WALK ${if (swimOut) "swimming out of the water" else "swim-out jump released"} at ${AutomationDebug.xyz(player.x, player.y, player.z)} " +
				"towards ${AutomationDebug.cell(cell)} (feet y ${AutomationDebug.d2(targetY)})"
		}
		// A rise the Autostep Talisman's step height covers is walked up without the jump key (the walk holds no sneak
		// before it: the end sneak waits for the last cell's level). Walking into it still collides when the server has not
		// given the step height back yet: then the jump goes as before.
		val autostep = Autostep.stepsUpNow(player.maxUpStep().toDouble(), targetY - player.y, MovementInput.sneak || player.lastSentInput.shift())
		changed("walkAutostep", autostep) {
			"WALK ${if (autostep) "stepping up" else "step-up over"} at ${AutomationDebug.xyz(player.x, player.y, player.z)} towards ${AutomationDebug.cell(cell)} " +
				"(feet y ${AutomationDebug.d2(targetY)}, step height ${AutomationDebug.d2(player.maxUpStep().toDouble())})"
		}
		MovementInput.jump = swimOut || player.onGround() && (
			(targetY > player.y + 0.5 && horizontal < 1.6 && !autostep) || (player.horizontalCollision && MovementInput.forward)
			)
	}

	// ── Follow walk ([WalkProfile.FOLLOW]) ─────────────────────────────

	/** Starts the follow walk over [legs] (null: a careful walk); [teleportAfter]: a teleport follows the run. */
	private fun beginFollow(legs: FollowWalk?, teleportAfter: Boolean) {
		follow = legs
		followLeg = 0
		followBest = 0.0
		followYaw = Float.NaN
		followTeleportAfter = teleportAfter
		walkFollowed = legs != null
		followCorridor = legs?.corridor
		followCellY = DoubleArray(0)
		if (legs == null) return
		// Each walk cell's position along the legs: its centre projected onto the leg it belongs to.
		followCellArc = DoubleArray(walkCells.size)
		var leg = 0
		for (i in walkCells.indices) {
			while (leg < legs.size - 2 && legs.cellIndex[leg + 1] < i) leg++
			val cell = walkCells[i]
			followCellArc[i] = legs.arc[leg] + legParameter(legs, leg, BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5).coerceIn(0.0, 1.0) * legLength(legs, leg)
		}
	}

	/**
	 * One tick of the follow walk: track the progress along the legs, steer at a look-ahead point (pure pursuit, the
	 * look-ahead scaled with the speed, capped by the plan's corner cuts and kept in its corridor), keep the camera on
	 * that course through [HumanRotation.follow], hold forward through turns below [SteerKeys.FORWARD_DEGREES] with a
	 * strafe toward the course, and let go of keys only where the coast after them would leave the columns the plan lets
	 * it coast into. A run that ends in a teleport, or ends the route with [Options.endBrake], hands its last stretch to
	 * the careful rules (rest, end sneak) and returns false; true when the tick was handled.
	 */
	private fun tickFollow(player: LocalPlayer, level: net.minecraft.client.multiplayer.ClientLevel, legs: FollowWalk): Boolean {
		val x = player.x
		val z = player.z
		val motion = player.deltaMovement
		val velocity = motion.horizontalDistance()
		val previousLeg = followLeg
		while (followLeg < legs.size - 2) {
			val t = legParameter(legs, followLeg, x, z)
			if (t >= 1.0 || segmentDistance(legs, followLeg + 1, x, z) < segmentDistance(legs, followLeg, x, z)) followLeg++ else break
		}
		val progress = legs.arc[followLeg] + legParameter(legs, followLeg, x, z).coerceIn(0.0, 1.0) * legLength(legs, followLeg)
		if (followLeg != previousLeg) {
			log { "WALK leg ${followLeg + 1}/${legs.size - 1} at ${AutomationDebug.xyz(x, player.y, z)} v=${AutomationDebug.d2(velocity)}" }
		}
		while (walkIndex < walkCells.size - 1 && followCellArc[walkIndex] <= progress) {
			walkIndex++
			host.onProgress()
		}
		val remaining = legs.length - progress
		val speed = PlayerMotion.baseMovementSpeed(player)
		val press = WalkModel.acceleration(speed, sprint = true)
		// The careful end: rest for the teleport (end sneak included) or at the route's end, once the run's coast reaches it.
		if ((followTeleportAfter || routeEndBrake) && remaining <= (velocity + press) * WalkModel.COAST_FACTOR + FOLLOW_TAIL_MARGIN) {
			while (walkIndex < walkCells.size - 1 && followCellArc[walkIndex] < progress) walkIndex++
			log { "WALK careful end from cell ${walkIndex + 1}/${walkCells.size} at ${AutomationDebug.xyz(x, player.y, z)} v=${AutomationDebug.d2(velocity)}" }
			follow = null
			walkBestDistance = Double.MAX_VALUE
			walkStallTicks = 0
			walkAimYaw = Float.NaN
			// The careful rules steer with forward alone: a strafe of the follow walk would carry the feet off the cells.
			MovementInput.left = false
			MovementInput.right = false
			return false
		}
		if (remaining <= max(FOLLOW_ARRIVE, velocity)) {
			finishWalk(player)
			return true
		}
		val cell = walkCells[walkIndex]
		if (sink.enabled) {
			traceWalkOffPath(player, cell, velocity)
			traceWalkDrop(player)
		}
		if (progress > followBest + FOLLOW_PROGRESS) {
			followBest = progress
			walkStallTicks = 0
		} else if (++walkStallTicks > WALK_STALL_TICKS) {
			walkStalled(player, cell)
			return true
		}
		// The look-ahead point: scaled with the speed, never past a corner by more than its cut (nor into it from
		// further back than the cut), and only as far as the straight way there stays in the corridor.
		var targetArc = min(progress + (FOLLOW_LOOKAHEAD_BASE + FOLLOW_LOOKAHEAD_PER_SPEED * velocity).coerceAtMost(FOLLOW_LOOKAHEAD_MAX), legs.length)
		for (w in followLeg + 1 until legs.size - 1) {
			val before = legs.arc[w] - progress
			if (legs.arc[w] >= targetArc) break
			val cap = if (before > legs.cut[w]) legs.arc[w] else legs.arc[w] + legs.cut[w]
			if (cap < targetArc) targetArc = cap
		}
		pointAt(legs, targetArc, followPoint)
		while (targetArc - progress > FOLLOW_LOOKAHEAD_MIN && !legs.corridorClear(x, z, followPoint[0], followPoint[1])) {
			targetArc = progress + (targetArc - progress) * 0.5
			pointAt(legs, targetArc, followPoint)
		}
		if (targetArc - progress < FOLLOW_LOOKAHEAD_MIN) {
			targetArc = min(progress + FOLLOW_LOOKAHEAD_MIN, legs.length)
			pointAt(legs, targetArc, followPoint)
		}
		val dx = followPoint[0] - x
		val dz = followPoint[1] - z
		val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
		// One continuous pursuit of the course: small shifts only move its goal, no new aim per cell.
		if (followYaw.isNaN() || abs(Mth.wrapDegrees(yaw - followYaw)) > FOLLOW_REAIM_ANGLE || !HumanRotation.isActive) {
			followYaw = yaw
			HumanRotation.follow(player, yaw, walkPitch, HumanRotation.WALK_SLACK)
		}
		val sprint = !player.isInWater && remaining > WalkModel.SPRINT_REMAINING
		val sprinting = player.isSprinting || sprint
		val acceleration = WalkModel.acceleration(speed, sprinting)
		val wanted = SteerKeys.keys(Mth.wrapDegrees(yaw - player.yRot).toDouble())
		var keys = safeKeys(legs, player, wanted, x, z, motion.x, motion.z, acceleration)
		changed("followBrake", keys != wanted) {
			if (keys != wanted) {
				"WALK brake at ${AutomationDebug.xyz(x, player.y, z)} v=${AutomationDebug.d2(velocity)}: the coast would leave the checked columns" +
					if (legs.brake.getOrElse(followLeg + 1) { false }) " (a harmful drop ahead)" else ""
			} else {
				"WALK brake over at ${AutomationDebug.xyz(x, player.y, z)}"
			}
		}
		// Down steps at speed: the run flies over them, and a flight over several lands as one long fall. Forward only
		// while every flight ahead lands safely; when even a released run would not, the sneak holds it at the edge.
		val cells = EtherwarpRays.levelCells(level)
		if (followCellY.size != walkCells.size) {
			followCellY = DoubleArray(walkCells.size) { TravelRays.feetY(cells, walkCells[it]) }
			followStartY = TravelRays.feetY(cells, walkStartCell)
		}
		if (keys != 0) {
			val push = if (keys and SteerKeys.FORWARD != 0) acceleration else acceleration / WalkModel.SPRINT_FACTOR
			if (!followFlightSafe(legs, player, progress, velocity, push)) keys = 0
		}
		val edgeSneak = keys == 0 && player.onGround() && !followFlightSafe(legs, player, progress, velocity, 0.0)
		changed("followDescent", keys == 0 && wanted != 0) {
			if (keys == 0 && wanted != 0) {
				"WALK descent brake at ${AutomationDebug.xyz(x, player.y, z)} v=${AutomationDebug.d2(velocity)}${if (edgeSneak) " (sneaking at the edge)" else ""}"
			} else {
				"WALK descent brake over at ${AutomationDebug.xyz(x, player.y, z)} v=${AutomationDebug.d2(velocity)}"
			}
		}
		MovementInput.sneak = edgeSneak
		MovementInput.forward = keys and SteerKeys.FORWARD != 0
		MovementInput.left = keys and SteerKeys.LEFT != 0
		MovementInput.right = keys and SteerKeys.RIGHT != 0
		MovementInput.sprint = MovementInput.forward && sprint
		// Rises: the next cell's feet height, as on the cell path (a step-up with the talisman needs no jump).
		val targetY = TravelRays.feetY(cells, cell)
		val cellDx = BlockPos.getX(cell) + 0.5 - x
		val cellDz = BlockPos.getZ(cell) + 0.5 - z
		val horizontal = sqrt(cellDx * cellDx + cellDz * cellDz)
		val swimOut = player.isInWater && (targetY > player.y + WALK_SWIM_OUT_RISE || player.horizontalCollision)
		val autostep = Autostep.stepsUpNow(player.maxUpStep().toDouble(), targetY - player.y, player.lastSentInput.shift())
		MovementInput.jump = swimOut || player.onGround() && (
			(targetY > player.y + 0.5 && horizontal < 1.6 && !autostep) || (player.horizontalCollision && MovementInput.forward && !autostep)
			)
		return true
	}

	/**
	 * The keys of [wanted] whose coast (one more tick of their push, [acceleration], then released) keeps the feet in
	 * columns [legs] lets them coast into: the wanted keys, else forward alone, else the strafe alone, else none.
	 */
	private fun safeKeys(legs: FollowWalk, player: LocalPlayer, wanted: Int, x: Double, z: Double, vx: Double, vz: Double, acceleration: Double): Int {
		for (option in 0 until 3) {
			val keys = when (option) {
				0 -> wanted
				1 -> wanted and SteerKeys.FORWARD
				else -> wanted and SteerKeys.FORWARD.inv()
			}
			if (keys == 0 || (option > 0 && keys == wanted)) continue
			if (!SteerKeys.direction(keys, player.yRot, followDirection)) continue
			val push = if (keys and SteerKeys.FORWARD != 0) acceleration else acceleration / WalkModel.SPRINT_FACTOR
			if (WalkModel.coastStays(legs, x, z, vx + followDirection[0] * push, vz + followDirection[1] * push)) return keys
		}
		return 0
	}

	/**
	 * Whether the run, pushed by [push] this tick and released after, lands every flight off the steps ahead within
	 * [FOLLOW_SAFE_FALL], or within the drop the plan itself makes into the landing cell (at most
	 * [FOLLOW_PLANNED_FALL_MAX], still harmless): on the ground it keeps [WalkModel.GROUND_DRAG] of its speed per tick,
	 * in the air 0.91 while gravity pulls the feet down; the ground along the legs is the feet height of the walk cell
	 * nearest each point. Followed until the run stands (a standing run flies off nothing), the walk's end, or
	 * [FOLLOW_FLIGHT_TICKS].
	 */
	private fun followFlightSafe(legs: FollowWalk, player: LocalPlayer, progress: Double, velocity: Double, push: Double): Boolean {
		var arc = progress
		var y = player.y
		var vy = player.deltaMovement.y
		var vh = velocity
		var grounded = player.onGround()
		var top = if (grounded) y else y + player.fallDistance
		var index = max(0, walkIndex - 1)
		for (tick in 0 until FOLLOW_FLIGHT_TICKS) {
			val move = vh + if (tick == 0) push else 0.0
			if (grounded && move < FOLLOW_FLIGHT_STOP) return true
			arc += move
			if (arc >= legs.length) return true
			while (index < walkCells.size - 1 && arc > (followCellArc[index] + followCellArc[index + 1]) * 0.5) index++
			val ground = if (index == 0 && arc < followCellArc[0] - 0.5) followStartY else followCellY[index]
			if (grounded) {
				if (ground < y - FOLLOW_STEP_EPSILON) {
					grounded = false
					top = y
					vy = -FLIGHT_GRAVITY * FLIGHT_VERTICAL_DRAG
				} else {
					y = max(y, ground)
				}
			}
			if (!grounded) {
				y += vy
				if (y <= ground) {
					val planned = (if (index == 0) followStartY else followCellY[index - 1]) - followCellY[index]
					if (top - ground > max(FOLLOW_SAFE_FALL, min(planned + FOLLOW_PLANNED_FALL_TOLERANCE, FOLLOW_PLANNED_FALL_MAX))) return false
					grounded = true
					y = ground
					vy = 0.0
				} else {
					vy = (vy - FLIGHT_GRAVITY) * FLIGHT_VERTICAL_DRAG
				}
			}
			vh = move * if (grounded) WalkModel.GROUND_DRAG else FLIGHT_AIR_DRAG
			if (grounded && vh < FOLLOW_FLIGHT_STOP) return true
		}
		return true
	}

	private fun legLength(legs: FollowWalk, leg: Int): Double = legs.arc[leg + 1] - legs.arc[leg]

	/** The position of the feet at ([x], [z]) along leg [leg] (0 at its start, 1 at its end; unclamped). */
	private fun legParameter(legs: FollowWalk, leg: Int, x: Double, z: Double): Double {
		val ax = legs.xs[leg]
		val az = legs.zs[leg]
		val ex = legs.xs[leg + 1] - ax
		val ez = legs.zs[leg + 1] - az
		val lengthSq = ex * ex + ez * ez
		if (lengthSq < 1.0E-9) return 1.0
		return ((x - ax) * ex + (z - az) * ez) / lengthSq
	}

	private fun segmentDistance(legs: FollowWalk, leg: Int, x: Double, z: Double): Double {
		val t = legParameter(legs, leg, x, z).coerceIn(0.0, 1.0)
		val px = legs.xs[leg] + (legs.xs[leg + 1] - legs.xs[leg]) * t
		val pz = legs.zs[leg] + (legs.zs[leg + 1] - legs.zs[leg]) * t
		return FollowWalk.distance(x, z, px, pz)
	}

	/** The point at arc length [arc] along the legs into [out]. */
	private fun pointAt(legs: FollowWalk, arc: Double, out: DoubleArray) {
		var leg = followLeg
		while (leg < legs.size - 2 && legs.arc[leg + 1] < arc) leg++
		val length = legLength(legs, leg)
		val t = if (length < 1.0E-9) 1.0 else ((arc - legs.arc[leg]) / length).coerceIn(0.0, 1.0)
		out[0] = legs.xs[leg] + (legs.xs[leg + 1] - legs.xs[leg]) * t
		out[1] = legs.zs[leg] + (legs.zs[leg + 1] - legs.zs[leg]) * t
	}

	/** The walk made no progress towards [cell] for [WALK_STALL_TICKS]: ban its edge on a repeat and replan. */
	private fun walkStalled(player: LocalPlayer, cell: Long) {
		MovementInput.releaseMovement()
		log { "WALK stalled at ${AutomationDebug.xyz(player.x, player.y, player.z)} towards ${AutomationDebug.cell(cell)} (${walkIndex + 1}/${walkCells.size})" }
		val bans = walkStalls.stalled(walkStartCell, walkCells, walkIndex, PlayerMotion.feetCell(player))
		for (index in 0 until bans.size) bannedEdges.put(bans.getLong(index), host.clock + EDGE_BAN_TICKS)
		if (!bans.isEmpty) {
			log { "EDGE banned for ${EDGE_BAN_TICKS / 20} s: WALK towards ${AutomationDebug.cell(cell)} stalled again (${bans.size} edges)" }
		}
		teleportFailures++
		host.onEnd(End.REPLAN, "walk stalled")
	}

	private fun finishWalk(player: LocalPlayer) {
		// The sneak of a walk's end before an etherwarp stays down: the edge protection keeps holding the coast, and
		// TELEPORT_PREPARE carries it into the aim instead of releasing and pressing it again.
		val keepSneak = MovementInput.sneak && etherAfterWalk()
		MovementInput.releaseMovement()
		if (keepSneak) {
			MovementInput.sneak = true
			carrySneak = true
		}
		log {
			"WALK done at ${AutomationDebug.xyz(player.x, player.y, player.z)} (last cell ${AutomationDebug.cell(walkCells.last())}) " +
				"v=${AutomationDebug.d2(player.deltaMovement.horizontalDistance())}${if (keepSneak) " sneaking" else ""}"
		}
		executeNextStep(player, "walk finished")
		// No etherwarp follows after all (the route ended or was dropped): the sneak ends with the walk.
		if (keepSneak && phase != Phase.TELEPORT_PREPARE) {
			MovementInput.sneak = false
			carrySneak = false
		}
	}

	/** The plan step after the running walk is an etherwarp. */
	private fun etherAfterWalk(): Boolean = planSteps.getOrNull(planIndex)?.kind == TravelStepKind.ETHER

	/**
	 * Where the feet are along the walk's direction into walk cell [index] when the walk turns there (its direction to
	 * the next cell differs): the signed distance past the cell's centre line, negative before it. NaN where the walk
	 * goes straight on and at its last cell.
	 */
	private fun walkTurnAlong(player: LocalPlayer, index: Int): Double =
		WalkModel.turnAlongAt(walkCells, index, walkStartCell, player.x, player.z, walkTurnScratch)

	/**
	 * Debug trace: the feet centre entered a column the planner did not check for this walk ([walkChecked]: the walk
	 * cells, a diagonal's corners, a turn's overshoot cell, the end's coast cells), once per column.
	 */
	private fun traceWalkOffPath(player: LocalPlayer, towards: Long, velocity: Double) {
		val x = Mth.floor(player.x)
		val z = Mth.floor(player.z)
		val column = WalkModel.column(x, z)
		if (column == walkOffColumn) return
		if (walkChecked?.contains(column) != false) return
		walkOffColumn = column
		log {
			"WALK off path in column $x,$z at ${AutomationDebug.xyz(player.x, player.y, player.z)} towards ${AutomationDebug.cell(towards)} " +
				"(${walkIndex + 1}/${walkCells.size}) v=${AutomationDebug.d2(velocity)}"
		}
	}

	/**
	 * Debug trace: the feet landed more than [UNPLANNED_DROP] lower than they last stood, in a column that is no walk
	 * cell (the planner's drops end in one) nor, on a follow walk, in its corridor.
	 */
	private fun traceWalkDrop(player: LocalPlayer) {
		if (!player.onGround()) return
		val drop = walkGroundY - player.y
		walkGroundY = player.y
		if (drop.isNaN() || drop <= UNPLANNED_DROP) return
		val x = Mth.floor(player.x)
		val z = Mth.floor(player.z)
		if (walkCells.any { BlockPos.getX(it) == x && BlockPos.getZ(it) == z }) return
		// A follow walk's legs cross the columns of their corridor, not only the cells.
		if (followCorridor?.contains(WalkModel.column(x, z)) == true) return
		log { "WALK unplanned drop of ${AutomationDebug.d2(drop)} blocks in column $x,$z at ${AutomationDebug.xyz(player.x, player.y, player.z)}" }
	}

	// ── Teleports ──────────────────────────────────────────────────────

	private fun afterLabel(): String = if (finalHop) host.finalHopLabel else "CONTINUE_PLAN"

	private fun beginTeleport(next: TravelStep, final: Boolean) {
		step = next
		finalHop = final
		aimValid = false
		settledTicks = 0
		settleTarget = settleTicksFor(next.kind, Random.nextDouble())
		// The camera already turned to this hop's aim (or to the shortcut) in flight: try that rotation first, with the
		// seed it was drawn with, so a re-aim from a shifted position varies the same way.
		adoptPreTurn = preTurnAim && (preTurnStep === next || (preTurnStep == null && final))
		aimSeed = if (adoptPreTurn) preTurnSeed else Random.nextLong() or 1L
		preTurned = false
		directPending = false
		directHold = false
		directStep = false
		preTurnedDirect = false
		aimAttempts = 0
		correctTicks = 0
		waitingForMana = false
		manaWaitSinceMs = 0L
		MovementInput.forward = false
		MovementInput.sprint = false
		MovementInput.jump = false
		host.onPhase(
			Phase.TELEPORT_PREPARE,
			"${next.kind} hop ${planIndex}/${planSteps.size} to ${AutomationDebug.cell(next.to)} target=${AutomationDebug.cell(next.target)} after=${afterLabel()}",
		)
	}

	private fun tickTeleportPrepare(client: Minecraft, player: LocalPlayer) {
		prepareTeleport(client, player)
		if (phase == Phase.TELEPORT_PREPARE) floatForTeleport(player)
	}

	/**
	 * A teleport prepared in water: the jump key keeps the player at the surface (a held sneak alone sinks them to the
	 * bottom before the position ever counts as at rest), and the sneak for an etherwarp waits until the eyes are out of
	 * the water. Jump and sneak together about cancel, so the player floats there for the aim and the click. Standing on
	 * the bottom of shallow water with the eyes out needs neither: that is at rest ([PlayerMotion.isAtRest]).
	 */
	private fun floatForTeleport(player: LocalPlayer) {
		val swimming = player.isInWater
		changed("teleportFloat", swimming) {
			"AIM ${if (swimming) "in water: floating up to the surface for the click" else "out of the water"} at " +
				"${AutomationDebug.xyz(player.x, player.y, player.z)} underwater=${player.isUnderWater}"
		}
		if (!swimming) return
		// Shallow water (a swamp floor, mud): standing on the bottom with the eyes above the surface is at rest already.
		// A held jump there only bounced the player out of the water and back every 12 ticks, never settling for the
		// click (live 1.4.5 at -619,94,64: stuck until the watchdog hopped lobbies).
		if (player.onGround() && !player.isUnderWater) {
			MovementInput.jump = false
			return
		}
		MovementInput.jump = true
		if (player.isUnderWater) MovementInput.sneak = false
	}

	private fun prepareTeleport(client: Minecraft, player: LocalPlayer) {
		val current = step ?: run {
			host.onEnd(End.REPLAN, "no step")
			return
		}
		// The host may drop the hop here (dropped only at rest: a click needs rest too, so a released sneak moves nothing).
		if (host.dropsTeleport(player)) return
		val aotv = AotvItems.findAotv(player) ?: run {
			host.onEnd(End.NO_AOTV, "no Aspect of the Void in the hotbar")
			return
		}
		val ether = current.kind == TravelStepKind.ETHER
		MovementInput.releaseMovement()
		// Sneak only once an aim exists, i.e. when a click will follow: no 1.62/1.27 eye flip on a failing hop. A sneak
		// carried over from the previous etherwarp stays held (the server already sees it, no extra tick).
		MovementInput.sneak = ether && (aimValid || carrySneak)
		if (!AutomationInput.selectHotbar(player, aotv.slot)) return

		val cost = if (ether) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val mana = ActionBarStats.currentMana()
		waitingForMana = mana in 0 until cost
		changed("waitMana", waitingForMana) { "PAUSE waitingForMana=$waitingForMana mana=$mana cost=$cost" }
		if (waitingForMana) {
			// Bounded: a mana wait pauses the watchdogs, so one that never ends (a wrong cost, no regen) would stall the bot.
			val now = System.currentTimeMillis()
			if (manaWaitSinceMs == 0L) manaWaitSinceMs = now
			if (now - manaWaitSinceMs > MANA_WAIT_MAX_MS) {
				manaWaitSinceMs = 0L
				waitingForMana = false
				carrySneak = false
				host.onManaTimeout(player, mana, cost)
				return
			}
			// Idle while the mana refills: stand up (a crouch held through a wait of up to MANA_WAIT_MAX_MS looks scripted)
			// and let the camera drift loosely instead of holding it dead still; aim and sneak are redone afterwards. Hanging
			// on a vine or ladder, the held sneak is what keeps the player in place, so it is held there for the wait.
			carrySneak = false
			MovementInput.sneak = player.onClimbable() && !player.onGround()
			aimValid = false
			HumanRotation.loosen(player, HumanRotation.IDLE_SLACK)
			host.onProgress()
			return
		}
		manaWaitSinceMs = 0L
		val floating = PlayerMotion.floatingAtRest(player)
		val stable = PlayerMotion.isAtRest(player) || floating
		if (directPending) {
			if (stable) {
				directPending = false
				directHold = false
				if (host.tryShortcut(player, aotv, "hop $planIndex/${planSteps.size} at rest")) return
			} else if (directHold && host.phaseTicks <= DIRECT_HOLD_MAX_TICKS) {
				// The camera already looks at the shortcut's target: keep it there until the feet rest and the check ran,
				// instead of turning to the planned hop first and maybe back again.
				return
			}
		}

		// Aim from the live position as early as possible (the camera can already turn while the player settles);
		// recompute when the position changed since.
		// Floating bobs the eyes a little: only a larger vertical shift redoes the aim there (the click re-predicts anyway).
		val aimMoveY = if (floating) FLOAT_AIM_MOVE_Y else 0.05
		if (aimValid && (abs(player.x - aimFromX) > 0.05 || abs(player.y - aimFromY) > aimMoveY || abs(player.z - aimFromZ) > 0.05)) aimValid = false
		if (!aimValid) {
			val preTurnCandidate = adoptPreTurn
			val kept = adoptPreTurnAim(player, current, aotv)
			if (!kept && !computeAim(player, current, aotv)) {
				if (correctIntoFromCell(player)) return
				if (!stable) return
				log {
					"AIM none for ${current.kind} target=${AutomationDebug.cell(current.target)} from ${AutomationDebug.xyz(player.x, player.y, player.z)} " +
						"cell=${AutomationDebug.cell(PlayerMotion.feetCell(player))} planned-from=${AutomationDebug.cell(stepFromCell)} " +
						"(attempt ${aimAttempts + 1}/$MAX_AIM_ATTEMPTS, planned ${AutomationDebug.rot(current.yaw, current.pitch)})"
				}
				carrySneak = false
				if (++aimAttempts >= MAX_AIM_ATTEMPTS) {
					teleportFailures++
					recordEdgeFailure(player, current, "no fresh aim")
					host.onEnd(End.REPLAN, "fresh prediction for the hop failed; replanning")
				}
				return
			}
			MovementInput.releaseMovement()
			MovementInput.sneak = ether
			log {
				"AIM ${current.kind} target=${AutomationDebug.cell(current.target)} aim=${AutomationDebug.rot(aimYaw, aimPitch)} " +
					"planned=${AutomationDebug.rot(current.yaw, current.pitch)} from ${AutomationDebug.xyz(player.x, player.y, player.z)} " +
					"cam=${AutomationDebug.rot(player.yRot, player.xRot)} stable=$stable settle=${settleTarget}t " +
					"preTurn=${preTurnOutcome(kept, preTurnCandidate)} carriedSneak=$carrySneak sentShift=${player.lastSentInput.shift()}"
			}
			aimValid = true
			aimFromX = player.x
			aimFromY = player.y
			aimFromZ = player.z
			settledTicks = 0
			HumanRotation.setTarget(player, aimYaw, aimPitch)
		}
		// Aim and click only from a stable position, with the camera exactly on a precise aim.
		if (!stable) return
		if (!HumanRotation.isSettledPrecise(player)) {
			settledTicks = 0
			return
		}
		if (++settledTicks < settleTarget) return
		// The server decides etherwarp vs. instant transmission by the sneak state it has seen.
		if (ether != player.lastSentInput.shift()) return
		if (!AutomationInput.canClickThisTick() || player.inventory.selectedSlot != aotv.slot) return
		if (!host.clickSafe(client, player, "teleport")) return
		// Re-predict from the exact current position and rotation on the click tick.
		if (!validateCurrentAim(player, current, aotv)) {
			log { "AIM invalid at click time: ${host.explainAim(player, ether, aotv)}" }
			aimValid = false
			if (++aimAttempts >= MAX_AIM_ATTEMPTS) {
				teleportFailures++
				recordEdgeFailure(player, current, "aim invalid at click time")
				host.onEnd(End.REPLAN, "aim invalid at click time; replanning")
			}
			return
		}
		val manaBefore = ActionBarStats.currentMana()
		if (!AutomationInput.clickAotv(client, host.clickGuard)) return
		host.onTeleportClick(player, aotv, current, ether, aimYaw, aimPitch, finalHop, manaBefore, expectedLanding(current))
		ActionBarStats.beginCostObservation(ether)
		recordClick(player)
		sneakReleaseTicks = if (ether) SNEAK_HOLD_AFTER_CLICK_TICKS else 0
		// The next hop is another etherwarp: keep sneaking through the landing instead of releasing and re-pressing.
		carrySneak = ether && !finalHop && planSteps.getOrNull(planIndex)?.kind == TravelStepKind.ETHER
		preTurned = false
		preTurnAim = false
		host.onPhase(
			Phase.TELEPORT_WAIT,
			"clicked ${current.kind} after ${host.phaseTicks}t (settle ${settleTarget}t${if (carrySneak) ", sneak carried" else ""})",
		)
	}

	/**
	 * The player drifted out of the cell the hop was planned from (walk momentum) and no aim works from here: step back
	 * into it with sneaking WASD relative to the current camera, without turning. True while correcting.
	 */
	private fun correctIntoFromCell(player: LocalPlayer): Boolean {
		val from = stepFromCell
		if (from == EtherwarpRays.NONE || correctTicks >= MAX_CORRECT_TICKS) return false
		val dx = BlockPos.getX(from) + 0.5 - player.x
		val dz = BlockPos.getZ(from) + 0.5 - player.z
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < CORRECT_DONE_RADIUS || horizontal > CORRECT_MAX_DISTANCE || abs(BlockPos.getY(from) - player.y) > 1.5) {
			if (correctTicks > 0) MovementInput.releaseMovement()
			return false
		}
		if (correctTicks == 0) {
			log { "AIM correcting ${AutomationDebug.d2(horizontal)} back into the planned cell ${AutomationDebug.cell(from)} from ${AutomationDebug.xyz(player.x, player.y, player.z)}" }
		}
		correctTicks++
		val yaw = Math.toRadians(player.yRot.toDouble())
		val forwardX = -kotlin.math.sin(yaw)
		val forwardZ = kotlin.math.cos(yaw)
		val along = dx * forwardX + dz * forwardZ
		// Minecraft's left strafe moves along (cos yaw, sin yaw).
		val side = dx * kotlin.math.cos(yaw) + dz * kotlin.math.sin(yaw)
		MovementInput.sneak = true
		MovementInput.forward = along > CORRECT_AXIS_DEADZONE
		MovementInput.back = along < -CORRECT_AXIS_DEADZONE
		MovementInput.left = side > CORRECT_AXIS_DEADZONE
		MovementInput.right = side < -CORRECT_AXIS_DEADZONE
		return true
	}

	private fun recordClick(player: LocalPlayer) {
		clickWatch.click(player, HotbarSwapGuard.currentTick())
		movedTicks = -1
	}

	/** Aim for the step from the current position: exact face-point aim for etherwarp, nearby rotations for AOTV. */
	private fun computeAim(player: LocalPlayer, current: TravelStep, aotv: AotvItems.Aotv): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		if (current.kind == TravelStepKind.ETHER) {
			val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
			// A per-hop point around the face centre (still robust), not the exact centre every time.
			val aim = EtherwarpRays.aimAt(cells, player.x, eyeY, player.z, current.target, aotv.etherwarpRange, aimSeed) ?: return false
			aimYaw = aim[0]
			aimPitch = aim[1]
			return true
		}
		val expected = current.landing ?: return false
		// First a small per-hop offset from the planned rotation (no two hops share its exact angles), then the grid.
		val varied = variedTransmissionAim(current, aimSeed)
		if (tryTransmissionAim(cells, player, varied[0], varied[1], expected, aotv)) return true
		for (yawOffset in AIM_OFFSETS) {
			for (pitchOffset in AIM_OFFSETS) {
				if (tryTransmissionAim(cells, player, current.yaw + yawOffset, current.pitch + pitchOffset, expected, aotv)) return true
			}
		}
		return false
	}

	private fun tryTransmissionAim(
		cells: WarpCells, player: LocalPlayer, yaw: Float, rawPitch: Float, expected: DoubleArray, aotv: AotvItems.Aotv,
	): Boolean {
		val pitch = rawPitch.coerceIn(-90.0f, 90.0f)
		val landing = Transmission.predictLook(cells, player.x, player.y, player.z, yaw, pitch, aotv.transmissionRange) ?: return false
		if (!closeTo(landing, expected, AOTV_LANDING_TOLERANCE)) return false
		aimYaw = yaw
		aimPitch = pitch
		return true
	}

	/**
	 * The camera already turned to this hop's aim while the teleport before it flew ([preTurnNextHop]): keep that
	 * rotation when it passes the click's own check from where the feet are now ([aimPasses]), so the camera settles
	 * once instead of a second time on a fresh aim. An etherwarp keeps it only where it also hits robustly from the live
	 * eye, as [computeAim]'s aims do ([EtherwarpRays.hitsRobustly]): it was aimed from the expected landing, which a
	 * transmission misses by up to half a block, so an exact hit from here may sit on the block's edge. Tried once per
	 * hop; the click still checks the real camera rotation.
	 */
	private fun adoptPreTurnAim(player: LocalPlayer, current: TravelStep, aotv: AotvItems.Aotv): Boolean {
		if (!adoptPreTurn) return false
		adoptPreTurn = false
		val keep = if (current.kind == TravelStepKind.ETHER) {
			val level = Minecraft.getInstance().level ?: return false
			EtherwarpRays.hitsRobustly(
				EtherwarpRays.levelCells(level), player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, preTurnYaw, preTurnPitch,
				current.target, aotv.etherwarpRange,
			)
		} else {
			aimPasses(player, current, aotv, preTurnYaw, preTurnPitch)
		}
		if (!keep) return false
		aimYaw = preTurnYaw
		aimPitch = preTurnPitch
		return true
	}

	/**
	 * The AIM line's pre-turn outcome: kept, a fresh aim that is the pre-turned rotation again (an etherwarp without a
	 * robust aim from here: aimAt falls back to the same exact hit), another fresh aim, or no pre-turn.
	 */
	private fun preTurnOutcome(kept: Boolean, preTurned: Boolean): String = when {
		kept -> "kept"
		preTurned && aimYaw == preTurnYaw && aimPitch == preTurnPitch -> "same"
		preTurned -> "fresh"
		else -> "none"
	}

	private fun validateCurrentAim(player: LocalPlayer, current: TravelStep, aotv: AotvItems.Aotv): Boolean =
		aimPasses(player, current, aotv, player.yRot, player.xRot)

	/** The click-time check of [yaw]/[pitch] from the live feet: the etherwarp hits the target block, the transmission lands as planned. */
	private fun aimPasses(player: LocalPlayer, current: TravelStep, aotv: AotvItems.Aotv, yaw: Float, pitch: Float): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		if (current.kind == TravelStepKind.ETHER) {
			val direction = EtherwarpRays.look(yaw, pitch)
			val hit = EtherwarpRays.etherwarpTarget(
				cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z,
				direction[0], direction[1], direction[2], aotv.etherwarpRange,
			)
			return hit == current.target
		}
		val landing = Transmission.predictLook(cells, player.x, player.y, player.z, yaw, pitch, aotv.transmissionRange) ?: return false
		val expected = current.landing ?: return true
		return closeTo(landing, expected, AOTV_LANDING_TOLERANCE)
	}

	/** Feet position the step should end at (standing height of its cell): the etherwarp landing or the settled AOTV cell. */
	private fun expectedLanding(current: TravelStep): DoubleArray {
		val level = Minecraft.getInstance().level
		val feetY = if (level != null) TravelRays.feetY(EtherwarpRays.levelCells(level), current.to) else BlockPos.getY(current.to).toDouble()
		return doubleArrayOf(BlockPos.getX(current.to) + 0.5, feetY, BlockPos.getZ(current.to) + 0.5)
	}

	private fun tickTeleportWait(player: LocalPlayer) {
		if (clickWatch.dropped()) {
			// No teleport is coming: back to the hop with the aim kept (no failure, no pre-turn). The click follows again
			// once the crosshair is clear and the camera settled; the sneak is redone there from the step.
			log { "TP click +${HotbarSwapGuard.currentTick() - clickTick}t ago dropped when consumed (an entity under the crosshair); clicking again when clear" }
			sneakReleaseTicks = 0
			carrySneak = false
			settledTicks = 0
			host.onPhase(Phase.TELEPORT_PREPARE, "teleport click dropped by the crosshair check; aim kept")
			return
		}
		if (sneakReleaseTicks > 0) sneakReleaseTicks--
		if (sneakReleaseTicks == 0 && !carrySneak) MovementInput.sneak = false
		preTurnNextHop(player)
		val current = step
		val moved = clickWatch.moved(player)
		if (moved && movedTicks < 0) {
			movedTicks = 0
			log {
				"TP observed +${HotbarSwapGuard.currentTick() - clickTick}t after click: now ${AutomationDebug.xyz(player.x, player.y, player.z)} after=${afterLabel()}"
			}
		}
		if (movedTicks >= 0) {
			movedTicks++
			if (current == null) {
				host.onEnd(End.REPLAN, "teleport without step")
				return
			}
			// Landings can be mid-air (instant transmission, or an etherwarp onto a slab or mud that drops the feet a
			// little): continue only once the player stands, so the next aim starts from the settled feet height. Held
			// sneak on a vine or ladder stops the fall without ground: hanging still counts as landed.
			if (!player.onGround() && !PlayerMotion.hangingOnClimbable(player) && movedTicks < AOTV_LAND_TIMEOUT_TICKS) return
			// Still in the air when the landing wait ran out: a fall, not a landing to continue the plan from.
			val falling = host.fallingText(player)
			if (falling != null) {
				host.onEnd(End.FALLING, "hop landing: $falling after ${movedTicks}t")
				return
			}
			teleportFailures = 0
			host.onProgress()
			MovementInput.sneak = carrySneak
			val expected = expectedLanding(current)
			val ex = player.x - expected[0]
			val ey = player.y - expected[1]
			val ez = player.z - expected[2]
			val deviation = sqrt(ex * ex + ey * ey + ez * ez)
			log {
				"TP landed ${AutomationDebug.xyz(player.x, player.y, player.z)} expected=${AutomationDebug.vec(expected)} " +
					"deviation=${AutomationDebug.d2(deviation)} +${HotbarSwapGuard.currentTick() - clickTick}t after click"
			}
			if (finalHop) {
				host.onEnd(End.FINAL_LANDED, "final hop landed")
				return
			}
			if (deviation > MAX_LANDING_DEVIATION) {
				host.onEnd(End.REPLAN, "landing deviates ${AutomationDebug.d2(deviation)} blocks; replanning")
				return
			}
			// An etherwarp lands on the cell centre: a landing one cell off can still be within the deviation above.
			// feetCell maps slab, mud and carpet standing heights to the planned cell; transmission landings are fractional.
			if (current.kind == TravelStepKind.ETHER) {
				val landed = PlayerMotion.feetCell(player)
				if (landed != current.to) {
					host.onEnd(End.REPLAN, "landed in ${AutomationDebug.cell(landed)}, planned ${AutomationDebug.cell(current.to)}; replanning")
					return
				}
			}
			executeNextStep(player, "hop landed")
			return
		}
		if (host.phaseTicks > TELEPORT_TIMEOUT_TICKS) {
			carrySneak = false
			MovementInput.sneak = false
			val falling = host.fallingText(player)
			if (falling != null) {
				log { "TP no movement after ${host.phaseTicks}t and $falling: fall guard instead of replanning" }
				host.onEnd(End.FALLING, "teleport timeout: $falling")
				return
			}
			teleportFailures++
			log {
				"TP failed: no movement after ${host.phaseTicks}t ($teleportFailures in a row) at ${AutomationDebug.xyz(player.x, player.y, player.z)}"
			}
			host.onEnd(End.TELEPORT_FAILED, "teleport failed")
		}
	}

	/**
	 * While the clicked teleport is in flight, turns the camera to the next hop's own aim (the varied point its landing
	 * would pick, see [plannedPreTurnAim]), so the landing can keep it ([adoptPreTurnAim]) and click without a second
	 * settle. Starts [PRETURN_DELAY_TICKS] after the click left the client (the use packet carries the click rotation;
	 * the turn reaches the server only in later movement packets).
	 */
	private fun preTurnNextHop(player: LocalPlayer) {
		if (preTurned || finalHop) return
		if (AutomationInput.hasPendingClick() || HotbarSwapGuard.currentTick() - clickTick < PRETURN_DELAY_TICKS) return
		preTurned = true
		val next = planSteps.getOrNull(planIndex) ?: return
		if (next.kind == TravelStepKind.WALK) return
		val seed = Random.nextLong() or 1L
		val direct = host.shortcutPreTurnAim(player, step, seed)
		if (direct != null) {
			// The landing should see the shortcut's target: turn there right away, not to the hop that would follow.
			preTurnedDirect = true
			rememberPreTurn(null, direct, seed)
			HumanRotation.setTarget(player, direct[0], direct[1])
			log {
				"PRETURN direct to ${host.shortcutLabel} ${AutomationDebug.rot(direct[0], direct[1])} instead of hop ${planIndex + 1}/${planSteps.size} " +
					"from cam=${AutomationDebug.rot(player.yRot, player.xRot)} +${HotbarSwapGuard.currentTick() - clickTick}t after the click"
			}
			return
		}
		val aim = plannedPreTurnAim(player, next, seed)
		rememberPreTurn(next, aim, seed)
		HumanRotation.setTarget(player, aim[0], aim[1])
		log {
			"PRETURN to hop ${planIndex + 1}/${planSteps.size} ${next.kind} aim=${AutomationDebug.rot(aim[0], aim[1])} " +
				"planned=${AutomationDebug.rot(next.yaw, next.pitch)} from cam=${AutomationDebug.rot(player.yRot, player.xRot)} " +
				"+${HotbarSwapGuard.currentTick() - clickTick}t after the click (sneak carried=$carrySneak)"
		}
	}

	private fun rememberPreTurn(next: TravelStep?, aim: FloatArray, seed: Long) {
		preTurnAim = true
		preTurnStep = next
		preTurnYaw = aim[0]
		preTurnPitch = aim[1]
		preTurnSeed = seed
	}

	/**
	 * [next]'s aim as its landing would compute it ([computeAim] with [seed]) from the expected landing of the teleport
	 * in flight: the varied etherwarp point, or the planned transmission rotation with its per-hop offset; the planned
	 * rotation where no etherwarp aim is found from there.
	 */
	private fun plannedPreTurnAim(player: LocalPlayer, next: TravelStep, seed: Long): FloatArray {
		if (next.kind == TravelStepKind.AOTV) return variedTransmissionAim(next, seed)
		val planned = floatArrayOf(next.yaw, next.pitch)
		val landing = step ?: return planned
		val aotv = AotvItems.findAotv(player) ?: return planned
		val level = Minecraft.getInstance().level ?: return planned
		val cells = EtherwarpRays.levelCells(level)
		val feet = landingEstimate(cells, landing)
		return EtherwarpRays.aimAt(cells, feet[0], feet[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, feet[2], next.target, aotv.etherwarpRange, seed) ?: planned
	}

	// ── Trace helpers (the host's sink, with the host's throttle and change keys) ──

	private inline fun log(message: () -> String) {
		if (sink.enabled) sink.write(message())
	}

	private inline fun changed(key: String, value: Any?, message: () -> String) {
		if (sink.enabled && sink.isChanged(key, value.toString())) sink.write(message())
	}

	companion object {
		/** A TELEPORT_PREPARE mana wait ends after this long ([Host.onManaTimeout]). */
		const val MANA_WAIT_MAX_MS = 30_000L
		/** PLANNING gives up on the planner after this long ("planner timeout"). */
		const val PLAN_TIMEOUT_TICKS = 60
		private const val MAX_AIM_ATTEMPTS = 3
		/** Settled ticks before a teleport click (the rotation has been sent by then); +1 with [SETTLE_EXTRA_TICK_CHANCE]. */
		private const val SETTLED_TICKS_ETHER = 1
		private const val SETTLED_TICKS_AOTV = 2
		private const val SETTLE_EXTRA_TICK_CHANCE = 0.25
		private const val SETTLE_TWO_EXTRA_TICKS_CHANCE = 0.07
		/** Ticks after the teleport click before the camera turns towards the next hop (see [preTurnNextHop]). */
		private const val PRETURN_DELAY_TICKS = 2
		/** An etherwarp click keeps the sneak held this long (the server reads it with the click). */
		const val SNEAK_HOLD_AFTER_CLICK_TICKS = 3
		/** A clicked teleport that has not moved the player after this long failed. */
		const val TELEPORT_TIMEOUT_TICKS = 15
		/** Actual landing farther than this from the planned one triggers a replan. */
		private const val MAX_LANDING_DEVIATION = 1.0
		private const val AOTV_LAND_TIMEOUT_TICKS = 20
		private const val AOTV_LANDING_TOLERANCE = 0.5
		private val AIM_OFFSETS = floatArrayOf(0.0f, 2.0f, -2.0f, 4.0f, -4.0f)
		/** Max per-hop yaw offset (pitch 0.7x) tried first on a transmission aim; the landing must still match. */
		private const val AOTV_AIM_JITTER = 1.5f
		/** Mana surcharge (ticks) above which a plan's route counts as shaped by mana in the debug line. */
		private const val MANA_PRESSURE_LOG_TICKS = 0.5
		private const val VANILLA_WALK_SPEED = 0.1
		/** Ground blocks per tick per movement-speed point while sprinting (vanilla 0.1 sprints ~0.28 b/t). */
		private const val GROUND_BLOCKS_PER_SPEED = 2.8
		/** Feet within this height of the last walk cell's floor count as level with it. */
		private const val WALK_LEVEL_EPSILON = 0.1
		/** Debug trace: a landing this much lower than the walk last stood, outside its cells, is an unplanned drop. */
		private const val UNPLANNED_DROP = 1.2

		/** Follow walk: look-ahead of the pure pursuit, base plus per block per tick of speed, its cap and its floor (blocks). */
		private const val FOLLOW_LOOKAHEAD_BASE = 1.0
		private const val FOLLOW_LOOKAHEAD_PER_SPEED = 1.6
		private const val FOLLOW_LOOKAHEAD_MAX = 3.5
		private const val FOLLOW_LOOKAHEAD_MIN = 0.5
		/** Follow walk: the camera follows a course change larger than this (degrees). */
		private const val FOLLOW_REAIM_ANGLE = 0.5f
		/** Follow walk: progress along the legs that counts against a stall (blocks). */
		private const val FOLLOW_PROGRESS = 0.05
		/** Follow walk: the run ends this close to the end of its legs (or within a tick's travel). */
		private const val FOLLOW_ARRIVE = 0.4
		/** Follow walk: the careful end starts this much before the run's coast reaches the end (blocks). */
		private const val FOLLOW_TAIL_MARGIN = 1.0
		/** Follow walk: feet more than this above a lower last cell still stand on the edge above it. */
		private const val FOLLOW_END_ABOVE = 0.55
		/** Follow walk: the longest fall a flight off the steps ahead may end in (fall damage starts above 3 blocks). */
		private const val FOLLOW_SAFE_FALL = 2.5
		/** Follow walk: a planned drop of up to 3 blocks lands without damage; the flight may match it this closely. */
		private const val FOLLOW_PLANNED_FALL_MAX = 3.0
		private const val FOLLOW_PLANNED_FALL_TOLERANCE = 0.1
		/** Follow walk: ticks of a run (and its flights) [followFlightSafe] follows ahead. */
		private const val FOLLOW_FLIGHT_TICKS = 40
		/** Follow walk: below this speed (blocks per tick) on the ground the run counts as standing. */
		private const val FOLLOW_FLIGHT_STOP = 0.03
		/** Follow walk: ground lower than the feet by more than this is a step down the run flies off. */
		private const val FOLLOW_STEP_EPSILON = 0.05
		/** Vanilla free fall per tick: gravity, then the vertical drag; horizontally the air keeps 0.91 per tick. */
		private const val FLIGHT_GRAVITY = 0.08
		private const val FLIGHT_VERTICAL_DRAG = 0.98
		private const val FLIGHT_AIR_DRAG = 0.91
		private const val WALK_STALL_TICKS = 40
		/** Walk in water: the jump key stays down while the next cell's feet lie this much above the floating feet. */
		private const val WALK_SWIM_OUT_RISE = 0.2
		/** Floating at the surface before a teleport: the aim is redone only after this much vertical bobbing. */
		private const val FLOAT_AIM_MOVE_Y = 0.35
		/** The walk direction is passed on to the camera once it changed by more than this (degrees). */
		private const val WALK_REAIM_ANGLE = 1.5f
		/** Failed fresh predictions (AIM none / invalid at click time) before an edge is banned for [EDGE_BAN_TICKS]. */
		private const val EDGE_BAN_FAILURES = 2
		/** A shortcut that failed once is not tried again from that cell. */
		private const val DIRECT_EDGE_BAN_FAILURES = 1
		/** At most this long a hop keeps the camera on a pre-turned shortcut aim while waiting for the feet to rest. */
		private const val DIRECT_HOLD_MAX_TICKS = 10
		const val EDGE_BAN_TICKS = 60 * 20
		/** Drift correction back into the planned from-cell before re-aiming a teleport. */
		private const val MAX_CORRECT_TICKS = 30
		private const val CORRECT_DONE_RADIUS = 0.3
		private const val CORRECT_MAX_DISTANCE = 2.0
		private const val CORRECT_AXIS_DEADZONE = 0.1

		/**
		 * Settled ticks before a teleport click for the random draw [roll] in 0..1: 1 for an etherwarp (exact block
		 * raycast), 2 for a transmission; sometimes one more, rarely two (a human's click lands a little after the
		 * crosshair stops, not always on the same tick).
		 */
		fun settleTicksFor(kind: TravelStepKind, roll: Double): Int {
			val base = if (kind == TravelStepKind.ETHER) SETTLED_TICKS_ETHER else SETTLED_TICKS_AOTV
			return when {
				roll < SETTLE_TWO_EXTRA_TICKS_CHANCE -> base + 2
				roll < SETTLE_TWO_EXTRA_TICKS_CHANCE + SETTLE_EXTRA_TICK_CHANCE -> base + 1
				else -> base
			}
		}

		/** The planned transmission rotation plus the small per-hop offset [seed] draws (computeAim's first try). */
		fun variedTransmissionAim(current: TravelStep, seed: Long): FloatArray {
			val random = java.util.Random(seed)
			val jitterYaw = (random.nextFloat() - 0.5f) * 2.0f * AOTV_AIM_JITTER
			val jitterPitch = (random.nextFloat() - 0.5f) * 2.0f * AOTV_AIM_JITTER * 0.7f
			return floatArrayOf(current.yaw + jitterYaw, (current.pitch + jitterPitch).coerceIn(-90.0f, 90.0f))
		}

		/** Feet position [step] should land at: an etherwarp's cell centre, a transmission's planned landing over its settled cell. */
		fun landingEstimate(cells: WarpCells, step: TravelStep): DoubleArray {
			val feetY = TravelRays.feetY(cells, step.to)
			val landing = step.landing
			if (step.kind == TravelStepKind.AOTV && landing != null) return doubleArrayOf(landing[0], feetY, landing[2])
			return doubleArrayOf(BlockPos.getX(step.to) + 0.5, feetY, BlockPos.getZ(step.to) + 0.5)
		}

		private fun closeTo(a: DoubleArray, b: DoubleArray, tolerance: Double): Boolean =
			abs(a[0] - b[0]) <= tolerance && abs(a[1] - b[1]) <= tolerance && abs(a[2] - b[2]) <= tolerance
	}
}
