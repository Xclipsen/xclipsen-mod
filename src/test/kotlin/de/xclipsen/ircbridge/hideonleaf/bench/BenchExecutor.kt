package de.xclipsen.ircbridge.hideonleaf.bench

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.hideonleaf.HideonleafGoal
import de.xclipsen.ircbridge.hideonleaf.HideonleafPathPlanner
import de.xclipsen.ircbridge.hideonleaf.HideonleafPlan
import de.xclipsen.ircbridge.hideonleaf.HideonleafPlanRequest
import de.xclipsen.ircbridge.hideonleaf.HideonleafStands
import de.xclipsen.ircbridge.hideonleaf.HideonleafStep
import de.xclipsen.ircbridge.hideonleaf.HideonleafStepKind
import de.xclipsen.ircbridge.hideonleaf.HideonleafTargetScore
import de.xclipsen.ircbridge.hideonleaf.HideonleafTiming
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A planner under test: the same entry point as [HideonleafPathPlanner.plan]. */
internal fun interface BenchPlanner {
	fun plan(request: HideonleafPlanRequest, cells: WarpCells): HideonleafPlan
}

/** The state a plan is requested from; a [BenchRequestFactory] turns it into the request the bot would send. */
internal class BenchRequestState(
	val id: Long,
	val start: Long,
	val x: Double,
	val y: Double,
	val z: Double,
	val goal: HideonleafGoal,
	val blocked: LongOpenHashSet,
	val banned: LongOpenHashSet,
	val mana: Int,
	val routeSeed: Long,
	/** Camera rotation when the plan is requested. */
	val cameraYaw: Float,
	val cameraPitch: Float,
)

internal fun interface BenchRequestFactory {
	fun create(state: BenchRequestState): HideonleafPlanRequest
}

/** One planner call: the plan and what it cost on the calling thread. */
internal class PlanSample(
	val plan: HideonleafPlan,
	val wallNs: Long,
	val cpuNs: Long,
	val allocatedBytes: Long,
	val cellReads: Long,
)

/** A replayed trip: did the bot get there, how long it took under the Hypixel timings, and what went wrong on the way. */
internal class TripResult(
	val case: BenchCase,
	val success: Boolean,
	val failure: String,
	val ticks: Double,
	val firstPlanTicks: Double,
	val plans: List<PlanSample>,
	val teleports: Int,
	val ethers: Int,
	val transmissions: Int,
	val directs: Int,
	val walks: Int,
	val walkBlocks: Double,
	val aimFailures: Int,
	val offPlanLandings: Int,
	val unsafe: Int,
	val manaWaitTicks: Double,
	val planningTicks: Double,
	val partialPlans: Int,
	/** Where the ticks went: camera turn, rest and sneak before clicks; click settles; teleport flights; walk runs. */
	val aimTicks: Double,
	val clickTicks: Double,
	val flightTicks: Double,
	val walkTicks: Double,
	/** Coast replay of the walk runs per [BenchWalkReplay.Rules] (by ordinal); the timing above does not use it. */
	val walkReplay: Array<BenchWalkReplay.Totals>,
	/**
	 * Hops whose camera was pre-turned to their own aim in flight, those of them that kept it (no second settle), and
	 * those whose fresh aim came out as the pre-turned rotation again (an etherwarp without a robust aim from there).
	 */
	val preTurnHops: Int,
	val preTurnKept: Int,
	val preTurnSame: Int,
	/**
	 * What the bot's target choice ([HideonleafTargetScore]) would have scored this trip's travel as from its start
	 * (etherwarp-onto goals only, else NaN): the estimate and its hop count, the direct etherwarp (NaN without a direct
	 * aim), the first plan's travel (NaN unless complete), and the first plan's own latency (hidden when pre-planned);
	 * the score's own distance (feet to the block's top, not the case's horizontal one) and the first plan's mana surcharge.
	 */
	val targetEstimate: Double,
	val estimatedHops: Int,
	val targetDirect: Double,
	val firstPlanTravel: Double,
	val firstPlanLatency: Double,
	val targetDistance: Double,
	val firstPlanSurcharge: Double,
)

/**
 * Replays plans the way `HideonleafBot` executes them and times the trip with [BenchTiming]: the direct etherwarp check
 * at rest before every hop, fresh aims from the real position (etherwarp: `aimAt` with a per-hop seed; transmission: the
 * planned rotation with jitter, then the ±2/±4° grid, landing within 0.5 of the planned one), the camera turn (pre-turned
 * 2 ticks after the previous click to the hop's own aim from the expected landing, kept when it passes the click check
 * from the real landing, else one more settle on a fresh aim), settle, sneak, mana waits, the teleport latency, falls after transmissions, walk
 * runs, and a replan (with its planning latency) whenever a plan ends early, a landing is off plan or no aim is found.
 * Every landing is checked independently for safety (standable, dry, no shulker, no void beside a transmission landing,
 * no fall beyond [MAX_FALL]). Every walk run is also replayed tick by tick under each version of the bot's walk rules
 * ([BenchWalkReplay]), to count where the feet leave the columns the planner checked.
 */
internal class BenchExecutor(
	terrain: BenchTerrain,
	private val timing: BenchTiming = BenchTiming(),
	val etherRange: Double = ETHER_RANGE,
	val aotvRange: Double = AOTV_RANGE,
) {
	private val cells = terrain.view()
	private val plannerCells = terrain.view()
	private val walkReplay = BenchWalkReplay(terrain.view(), timing.movementSpeed)
	private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

	/** The request the bot builds (HideonleafBot.buildPlanRequest) with Hypixel's numbers for this benchmark. */
	val botRequest: BenchRequestFactory = botRequest()

	/** [botRequest] with another budget, heuristic weight or macro variation (experiments). */
	fun botRequest(
		budgetMs: Long = HideonleafPlanRequest.DEFAULT_BUDGET_MS,
		heuristicWeight: Double = HideonleafPlanRequest.DEFAULT_HEURISTIC_WEIGHT,
		variation: Double = 0.0,
	) = BenchRequestFactory { state ->
		HideonleafPlanRequest(
			state.id, state.start, state.x, state.y, state.z, state.goal, etherRange, aotvRange,
			allowEther = true,
			allowAotv = true,
			blocked = state.blocked,
			walkCostPerBlock = (VANILLA_WALK_SPEED / timing.movementSpeed).coerceIn(0.5, 1.0),
			bannedEdges = state.banned,
			etherwarpManaCost = ETHER_MANA,
			transmissionManaCost = AOTV_MANA,
			budgetMs = budgetMs,
			mana = state.mana,
			maxMana = timing.maxMana.toInt(),
			manaRegenPerTick = timing.manaRegenPerTick,
			manaReserve = ETHER_MANA,
			routeSeed = state.routeSeed,
			routeVariation = variation,
			heuristicWeight = heuristicWeight,
			cameraYaw = state.cameraYaw,
			cameraPitch = state.cameraPitch,
			movementSpeed = timing.movementSpeed,
		)
	}

	/** Calls [planner] on this thread and measures its wall and CPU time, allocations and cell reads. */
	fun measure(planner: BenchPlanner, request: HideonleafPlanRequest): PlanSample {
		plannerCells.resetReads()
		val threadId = Thread.currentThread().threadId()
		val allocatedBefore = threads.getThreadAllocatedBytes(threadId)
		val cpuBefore = threads.currentThreadCpuTime
		val wallBefore = System.nanoTime()
		val plan = planner.plan(request, plannerCells)
		val wall = System.nanoTime() - wallBefore
		val cpu = threads.currentThreadCpuTime - cpuBefore
		val allocated = threads.getThreadAllocatedBytes(threadId) - allocatedBefore
		return PlanSample(plan, wall, cpu, allocated, plannerCells.reads)
	}

	/**
	 * Replays [case] with [planner]. [preplanned]: the first plan was made during the fight (the bot's pre-plan), so
	 * its latency is hidden. [seed] drives the per-hop aim seeds and the route seeds of the requests.
	 */
	fun run(case: BenchCase, planner: BenchPlanner, factory: BenchRequestFactory, seed: Long, preplanned: Boolean): TripResult =
		Trip(case, planner, factory, seed, preplanned).run()

	private inner class Trip(
		private val case: BenchCase,
		private val planner: BenchPlanner,
		private val factory: BenchRequestFactory,
		seed: Long,
		private val preplanned: Boolean,
	) {
		private val random = java.util.Random(seed)
		/** Camera seeds of the walk replays: their own stream, so the replay changes nothing else of the trip. */
		private val replaySeeds = java.util.Random(seed xor REPLAY_SEED_SALT)
		private val replayTotals = Array(BenchWalkReplay.Rules.entries.size) { BenchWalkReplay.Totals() }
		private val goal = case.goal
		private val etherOnto = goal.kind == HideonleafGoal.Kind.ETHER_ONTO
		private val goalGround = case.goalGround

		private var x = case.startX
		private var y = case.startY
		private var z = case.startZ
		private var cell = case.startCell
		private var yaw = case.cameraYaw
		private var pitch = case.cameraPitch
		private var now = 0.0
		private var restAt = 0.0
		private var carrySneak = false

		private var manaValue = case.mana.toDouble()
		private var manaTime = 0.0

		/** Pre-turn in flight: started at [preTurnStart] from the click rotation towards [preTurnYaw]/[preTurnPitch]. */
		private var preTurnStart = Double.NaN
		private var preTurnFromYaw = 0.0f
		private var preTurnFromPitch = 0.0f
		private var preTurnYaw = 0.0f
		private var preTurnPitch = 0.0f
		/** The hop the pre-turn aimed for (null: the direct etherwarp) and the aim seed that hop keeps. */
		private var preTurnStep: HideonleafStep? = null
		private var preTurnSeed = 1L
		private var preTurnHops = 0
		private var preTurnKept = 0
		private var preTurnSame = 0

		private val banned = LongOpenHashSet()
		private val edgeFailures = Long2IntOpenHashMap()
		private val samples = ArrayList<PlanSample>()
		private var firstPlanTicks = Double.NaN
		private var firstPlanTravel = Double.NaN
		private var firstPlanLatency = Double.NaN
		private var firstPlanSurcharge = Double.NaN
		private var teleports = 0
		private var ethers = 0
		private var transmissions = 0
		private var directs = 0
		private var walks = 0
		private var walkBlocks = 0.0
		private var aimFailures = 0
		private var offPlan = 0
		private var unsafe = 0
		private var manaWait = 0.0
		private var planning = 0.0
		private var partials = 0
		private var aimTicks = 0.0
		private var clickTicks = 0.0
		private var flightTicks = 0.0
		private var walkTicks = 0.0
		private var stepFrom = EtherwarpRays.NONE

		fun run(): TripResult {
			var planId = 0L
			while (true) {
				if (now > MAX_TRIP_TICKS) return finish(false, "timeout")
				if (reachedGoal()) return finish(true, "")
				if (tryDirect()) return finish(true, "")
				if (samples.size >= MAX_PLANS) return finish(false, "plans")
				settlePreTurn()
				val request = factory.create(
					BenchRequestState(
						++planId, cell, x, y, z, goal, case.blocked, LongOpenHashSet(banned), mana(now).toInt(), random.nextLong(), yaw, pitch,
					),
				)
				val sample = measure(planner, request)
				samples += sample
				val latency = timing.selectTicks + sample.cpuNs / NANOS_PER_TICK + timing.callbackTicks
				if (samples.size > 1 || !preplanned) {
					planning += latency
					now += latency
				}
				val plan = sample.plan
				if (firstPlanTicks.isNaN()) {
					firstPlanTicks = plan.ticks
					firstPlanLatency = latency
					firstPlanSurcharge = plan.manaSurchargeTicks
					if (plan.complete) firstPlanTravel = HideonleafTargetScore.planTravel(plan)
				}
				if (plan.steps.isEmpty()) return finish(false, "no path")
				if (!plan.complete) partials++
				stepFrom = request.start
				clearPreTurn()
				val outcome = follow(plan.steps)
				if (outcome == GOAL) return finish(true, "")
				if (outcome == UNSAFE) return finish(false, "unsafe")
			}
		}

		/** Executes the steps; returns [GOAL], [UNSAFE] or [REPLAN] (plan done or abandoned). */
		private fun follow(steps: List<HideonleafStep>): Int {
			var index = 0
			while (index < steps.size) {
				if (now > MAX_TRIP_TICKS) return REPLAN
				val step = steps[index]
				if (step.kind == HideonleafStepKind.WALK) {
					var end = index
					while (end < steps.size && steps[end].kind == HideonleafStepKind.WALK) end++
					if (!walk(steps, index, end)) return UNSAFE
					index = end
					if (reachedGoal()) return GOAL
					continue
				}
				// The bot checks the direct etherwarp at rest before every hop (executeNextStep / directPending); right after
				// a walk the plan's own goal shot goes ahead without waiting for the rest first.
				val goalShot = etherOnto && step.kind == HideonleafStepKind.ETHER && step.target == goalGround
				if ((!goalShot || now >= restAt) && tryDirect()) return GOAL
				val outcome = teleport(step, steps.getOrNull(index + 1))
				if (outcome != CONTINUE) return outcome
				if (reachedGoal()) return GOAL
				index++
			}
			return REPLAN
		}

		private fun reachedGoal(): Boolean = when (goal.kind) {
			HideonleafGoal.Kind.ETHER_ONTO -> false
			HideonleafGoal.Kind.NEAR -> {
				val dx = BlockPos.getX(cell) - goal.x
				val dy = BlockPos.getY(cell) - goal.y
				val dz = BlockPos.getZ(cell) - goal.z
				sqrt((dx * dx + dy * dy + dz * dz).toDouble()) <= goal.radius
			}
			HideonleafGoal.Kind.NEAR_COLUMN -> {
				val dx = BlockPos.getX(cell) - goal.x
				val dz = BlockPos.getZ(cell) - goal.z
				sqrt((dx * dx + dz * dz).toDouble()) <= goal.radius
			}
		}

		// ── Direct etherwarp ───────────────────────────────────────────

		/** The bot's directAim from feet at x/y/z: an aimAt whose looks [DIRECT_ROBUST_BLOCKS] off still hit. */
		private fun directAim(fromCell: Long, feetX: Double, feetY: Double, feetZ: Double): FloatArray? {
			if (!etherOnto || banned.contains(HideonleafPathPlanner.edgeKey(fromCell, goalGround))) return null
			val eyeY = feetY + EtherwarpRays.SNEAK_EYE_HEIGHT
			val aim = EtherwarpRays.aimAt(cells, feetX, eyeY, feetZ, goalGround, etherRange) ?: return null
			val dx = BlockPos.getX(goalGround) + 0.5 - feetX
			val dy = BlockPos.getY(goalGround) + 0.5 - eyeY
			val dz = BlockPos.getZ(goalGround) + 0.5 - feetZ
			val margin = Math.toDegrees(DIRECT_ROBUST_BLOCKS / sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1.0)).toFloat()
				.coerceAtMost(DIRECT_ROBUST_MAX_DEG)
			for (offset in DIRECT_OFFSETS) {
				val direction = EtherwarpRays.look(aim[0] + offset[0] * margin, aim[1] + offset[1] * margin)
				if (EtherwarpRays.etherwarpTarget(cells, feetX, eyeY, feetZ, direction[0], direction[1], direction[2], etherRange) != goalGround) {
					return null
				}
			}
			return aim
		}

		private fun tryDirect(): Boolean {
			directAim(cell, x, y, z) ?: return false
			// The bot's direct hop (tryDirectEther, then computeAim): it keeps a direct pre-turn's rotation that still hits
			// the block robustly from here, else it aims at a varied point of its own.
			val preTurned = !preTurnStart.isNaN() && preTurnStep == null
			val aimSeed = if (preTurned) preTurnSeed else random.nextLong() or 1L
			val aim = keptPreTurn(preTurned) { etherHitsRobustly(goalGround) }
				?: EtherwarpRays.aimAt(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, goalGround, etherRange, aimSeed)?.also { sameAsPreTurn(preTurned, it) }
				?: return false
			val aimTime = max(now, restAt)
			var ready = turnDone(aim[0], aim[1], aimTime)
			if (!carrySneak) ready = max(ready, aimTime + timing.sneakTicks)
			aimTicks += ready - now
			ready = waitMana(ready, ETHER_MANA)
			val click = ready + timing.etherClickTicks
			clickTicks += timing.etherClickTicks
			spend(click, ETHER_MANA)
			yaw = aim[0]
			pitch = aim[1]
			teleports++
			ethers++
			directs++
			now = click + timing.teleportLatency + timing.groundTicks
			flightTicks += timing.teleportLatency + timing.groundTicks
			val landing = EtherwarpRays.etherwarpLanding(cells, goalGround)
			moveToCell(landing)
			return true
		}

		// ── Teleports ──────────────────────────────────────────────────

		private fun teleport(step: HideonleafStep, next: HideonleafStep?): Int {
			val ether = step.kind == HideonleafStepKind.ETHER
			// The camera was pre-turned to this hop's own aim: keep it if it passes the click check from here, an etherwarp's
			// only if it hits robustly (adoptPreTurnAim).
			val preTurned = !preTurnStart.isNaN() && preTurnStep === step
			val aimSeed = if (preTurned) preTurnSeed else random.nextLong() or 1L
			// The bot aims (and turns the camera) while the feet still coast after a walk; only the click waits for rest.
			var aimTime = now
			var aim = keptPreTurn(preTurned) {
				if (ether) etherHitsRobustly(step.target) else aimPasses(step, preTurnYaw, preTurnPitch)
			} ?: computeAim(step, aimSeed)?.also { sameAsPreTurn(preTurned, it) }
			if (aim == null) {
				// correctIntoFromCell: step back into the planned from-cell with sneaking WASD, then aim again.
				val from = stepFrom
				if (from != EtherwarpRays.NONE) {
					val dx = BlockPos.getX(from) + 0.5 - x
					val dz = BlockPos.getZ(from) + 0.5 - z
					val horizontal = sqrt(dx * dx + dz * dz)
					if (horizontal in CORRECT_DONE_RADIUS..CORRECT_MAX_DISTANCE && abs(BlockPos.getY(from) - y) <= 1.5) {
						aimTime = max(aimTime, restAt) + timing.correctBaseTicks + horizontal * timing.correctTicksPerBlock
						now = aimTime
						moveToCell(from)
						aim = computeAim(step, aimSeed)
					}
				}
			}
			if (aim == null) {
				aimFailures++
				now = max(aimTime, restAt) + BenchTiming.MAX_AIM_ATTEMPTS * timing.aimAttemptTicks
				carrySneak = false
				recordEdgeFailure(step)
				return REPLAN
			}
			val cost = if (ether) ETHER_MANA else AOTV_MANA
			var ready = max(turnDone(aim[0], aim[1], aimTime), restAt)
			if (ether && !carrySneak) ready = max(ready, aimTime + timing.sneakTicks)
			aimTicks += ready - aimTime
			ready = waitMana(ready, cost)
			val click = ready + if (ether) timing.etherClickTicks else timing.aotvClickTicks
			clickTicks += click - ready
			spend(click, cost)
			yaw = aim[0]
			pitch = aim[1]
			teleports++
			if (ether) ethers++ else transmissions++
			carrySneak = ether && next != null && next.kind == HideonleafStepKind.ETHER

			if (ether) {
				val direction = EtherwarpRays.look(aim[0], aim[1])
				val hit = EtherwarpRays.etherwarpTarget(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, direction[0], direction[1], direction[2], etherRange)
				if (hit != step.target) {
					// aimAt verifies its aim, so this would be a planner/aim mismatch: the bot's click-time check stops it.
					aimFailures++
					now = click
					recordEdgeFailure(step)
					return REPLAN
				}
				val landing = EtherwarpRays.etherwarpLanding(cells, hit)
				now = click + timing.teleportLatency + timing.groundTicks
				flightTicks += timing.teleportLatency + timing.groundTicks
				moveToCell(landing)
				if (hit == goalGround && etherOnto) return GOAL
				preTurn(click, next, step)
				if (!safeLanding(landing, transmission = false)) {
					unsafe++
					return UNSAFE
				}
				if (landing != step.to) {
					offPlan++
					return REPLAN
				}
			} else {
				val direction = EtherwarpRays.look(aim[0], aim[1].coerceIn(-90.0f, 90.0f))
				val predicted = Transmission.predict(
					cells, x, y, z, EtherwarpRays.STAND_EYE_HEIGHT, direction[0], direction[1], direction[2], aotvRange,
				)
				if (predicted == null) {
					aimFailures++
					now = click
					recordEdgeFailure(step)
					return REPLAN
				}
				val lx = floor(predicted[0]).toInt()
				val lz = floor(predicted[2]).toInt()
				val settled = HideonleafStands.settle(cells, lx, floor(predicted[1]).toInt(), lz, DEEP_FALL)
				if (settled == null) {
					unsafe++
					return UNSAFE
				}
				val landingCell = BlockPos.asLong(lx, settled, lz)
				val feet = TravelRays.feetY(cells, landingCell)
				val fall = predicted[1] - feet
				now = click + timing.teleportLatency + timing.fallTicks(fall) + timing.groundTicks
				flightTicks += timing.teleportLatency + timing.fallTicks(fall) + timing.groundTicks
				x = predicted[0]
				y = feet
				z = predicted[2]
				cell = landingCell
				restAt = now
				preTurn(click, next, step)
				if (fall > MAX_FALL + 0.5 || !safeLanding(landingCell, transmission = true)) {
					unsafe++
					return UNSAFE
				}
				val expectedFeet = TravelRays.feetY(cells, step.to)
				val ex = x - (BlockPos.getX(step.to) + 0.5)
				val ey = y - expectedFeet
				val ez = z - (BlockPos.getZ(step.to) + 0.5)
				if (sqrt(ex * ex + ey * ey + ez * ez) > MAX_LANDING_DEVIATION) {
					offPlan++
					return REPLAN
				}
			}
			stepFrom = step.to
			return CONTINUE
		}

		/** The bot's computeAim from the real position; null when no aim reproduces the planned hop. */
		private fun computeAim(step: HideonleafStep, aimSeed: Long): FloatArray? {
			if (step.kind == HideonleafStepKind.ETHER) {
				return EtherwarpRays.aimAt(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, step.target, etherRange, aimSeed)
			}
			val expected = step.landing ?: return null
			val varied = variedTransmissionAim(step, aimSeed)
			transmissionAim(varied[0], varied[1], expected)?.let { return it }
			for (yawOffset in AIM_OFFSETS) {
				for (pitchOffset in AIM_OFFSETS) {
					transmissionAim(step.yaw + yawOffset, step.pitch + pitchOffset, expected)?.let { return it }
				}
			}
			return null
		}

		/** The bot's variedTransmissionAim: the planned rotation plus the per-hop offset [seed] draws. */
		private fun variedTransmissionAim(step: HideonleafStep, seed: Long): FloatArray {
			val jitter = java.util.Random(seed)
			val jitterYaw = (jitter.nextFloat() - 0.5f) * 2.0f * AOTV_AIM_JITTER
			val jitterPitch = (jitter.nextFloat() - 0.5f) * 2.0f * AOTV_AIM_JITTER * 0.7f
			return floatArrayOf(step.yaw + jitterYaw, (step.pitch + jitterPitch).coerceIn(-90.0f, 90.0f))
		}

		/** The bot's click-time check (aimPasses) of [aimYaw]/[aimPitch] from the feet here. */
		private fun aimPasses(step: HideonleafStep, aimYaw: Float, aimPitch: Float): Boolean {
			if (step.kind == HideonleafStepKind.ETHER) return etherHits(step.target, aimYaw, aimPitch)
			val expected = step.landing ?: return true
			return transmissionAim(aimYaw, aimPitch, expected) != null
		}

		private fun etherHits(target: Long, aimYaw: Float, aimPitch: Float): Boolean {
			val direction = EtherwarpRays.look(aimYaw, aimPitch)
			return EtherwarpRays.etherwarpTarget(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, direction[0], direction[1], direction[2], etherRange) == target
		}

		/** The pre-turned rotation's etherwarp from the feet here hits [target] robustly (the bot's adoptPreTurnAim). */
		private fun etherHitsRobustly(target: Long): Boolean =
			EtherwarpRays.hitsRobustly(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, preTurnYaw, preTurnPitch, target, etherRange)

		/**
		 * A fresh [aim] of a [preTurned] hop that is the pre-turned rotation again: aimAt found no robust aim from here
		 * and fell back to the same exact hit, so the camera does not move.
		 */
		private fun sameAsPreTurn(preTurned: Boolean, aim: FloatArray) {
			if (preTurned && aim[0] == preTurnYaw && aim[1] == preTurnPitch) preTurnSame++
		}

		/** The pre-turned rotation when the hop was [preTurned] and it [passes]; counts the outcome. */
		private inline fun keptPreTurn(preTurned: Boolean, passes: () -> Boolean): FloatArray? {
			if (!preTurned) return null
			preTurnHops++
			if (!passes()) return null
			preTurnKept++
			return floatArrayOf(preTurnYaw, preTurnPitch)
		}

		private fun transmissionAim(aimYaw: Float, rawPitch: Float, expected: DoubleArray): FloatArray? {
			val aimPitch = rawPitch.coerceIn(-90.0f, 90.0f)
			val direction = EtherwarpRays.look(aimYaw, aimPitch)
			val landing = Transmission.predict(
				cells, x, y, z, EtherwarpRays.STAND_EYE_HEIGHT, direction[0], direction[1], direction[2], aotvRange,
			) ?: return null
			if (abs(landing[0] - expected[0]) > AOTV_LANDING_TOLERANCE || abs(landing[1] - expected[1]) > AOTV_LANDING_TOLERANCE ||
				abs(landing[2] - expected[2]) > AOTV_LANDING_TOLERANCE
			) return null
			return floatArrayOf(aimYaw, aimPitch)
		}

		private fun recordEdgeFailure(step: HideonleafStep) {
			val to = if (step.kind == HideonleafStepKind.ETHER) step.target else step.to
			for (from in longArrayOf(stepFrom, cell).distinct()) {
				if (from == EtherwarpRays.NONE) continue
				val key = HideonleafPathPlanner.edgeKey(from, to)
				val failures = edgeFailures.addTo(key, 1) + 1
				if (failures >= EDGE_BAN_FAILURES) banned.add(key)
			}
		}

		/**
		 * Pre-turn after a click (preTurnNextHop): from [PRETURN] ticks after it towards the next hop's own aim from
		 * the expected landing (plannedPreTurnAim, with the seed that hop keeps), or straight to a varied direct
		 * etherwarp aim when the landing will see the shulker's block.
		 */
		private fun preTurn(click: Double, next: HideonleafStep?, step: HideonleafStep) {
			clearPreTurn()
			if (next == null || next.kind == HideonleafStepKind.WALK) return
			val seed = random.nextLong() or 1L
			val feet = TravelRays.feetY(cells, step.to)
			val centerX = BlockPos.getX(step.to) + 0.5
			val centerZ = BlockPos.getZ(step.to) + 0.5
			val direct = directAim(step.to, centerX, feet, centerZ)?.let {
				EtherwarpRays.aimAt(cells, centerX, feet + EtherwarpRays.SNEAK_EYE_HEIGHT, centerZ, goalGround, etherRange, seed) ?: it
			}
			val aim = direct ?: plannedPreTurnAim(step, next, feet, seed)
			preTurnStart = click + timing.preTurnDelay
			preTurnFromYaw = yaw
			preTurnFromPitch = pitch
			preTurnYaw = aim[0]
			preTurnPitch = aim[1]
			preTurnStep = if (direct != null) null else next
			preTurnSeed = seed
		}

		/** The bot's plannedPreTurnAim: [next]'s aim with [seed] from where [step] should land (feet at [feetY]). */
		private fun plannedPreTurnAim(step: HideonleafStep, next: HideonleafStep, feetY: Double, seed: Long): FloatArray {
			if (next.kind == HideonleafStepKind.AOTV) return variedTransmissionAim(next, seed)
			val landing = step.landing?.takeIf { step.kind == HideonleafStepKind.AOTV }
			val landX = landing?.get(0) ?: (BlockPos.getX(step.to) + 0.5)
			val landZ = landing?.get(2) ?: (BlockPos.getZ(step.to) + 0.5)
			return EtherwarpRays.aimAt(cells, landX, feetY + EtherwarpRays.SNEAK_EYE_HEIGHT, landZ, next.target, etherRange, seed)
				?: floatArrayOf(next.yaw, next.pitch)
		}

		private fun clearPreTurn() {
			preTurnStart = Double.NaN
		}

		/** A replan follows: the camera has meanwhile reached the pre-turn's target. */
		private fun settlePreTurn() {
			if (preTurnStart.isNaN()) return
			yaw = preTurnYaw
			pitch = preTurnPitch
			clearPreTurn()
		}

		/** When the camera rests exactly on [aimYaw]/[aimPitch] if the fresh aim is set at [aimTime]. */
		private fun turnDone(aimYaw: Float, aimPitch: Float, aimTime: Double): Double {
			if (preTurnStart.isNaN()) return aimTime + timing.turnTicks(angle(yaw, pitch, aimYaw, aimPitch))
			val main = preTurnStart + timing.turnTicks(angle(preTurnFromYaw, preTurnFromPitch, preTurnYaw, preTurnPitch))
			val correction = angle(preTurnYaw, preTurnPitch, aimYaw, aimPitch)
			clearPreTurn()
			return max(main, aimTime + timing.turnTicks(correction))
		}

		// ── Walking ────────────────────────────────────────────────────

		/** Walk run over steps [from] until [until]; false when a walked cell is unsafe. */
		private fun walk(steps: List<HideonleafStep>, from: Int, until: Int): Boolean {
			val walkStart = now
			var length = 0.0
			var ups = 0
			var drops = 0
			var px = x
			var pz = z
			var py = BlockPos.getY(cell)
			var lastYaw = yaw
			for (i in from until until) {
				val target = steps[i].to
				val tx = BlockPos.getX(target)
				val ty = BlockPos.getY(target)
				val tz = BlockPos.getZ(target)
				if (!HideonleafStands.isStandable(cells, tx, ty, tz) || blockedCell(target) || blockedCell(BlockPos.offset(target, 0, 1, 0))) {
					unsafe++
					return false
				}
				val dx = tx + 0.5 - px
				val dz = tz + 0.5 - pz
				val segment = hypot(dx, dz)
				if (segment > 1.0E-6) lastYaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
				if (i == from) {
					// Forward is held only once the camera is within ~50° of the walk direction.
					val turn = abs(Mth.wrapDegrees(lastYaw - yaw))
					if (turn > WALK_TURN_LIMIT) now += timing.turnTicks(turn.toDouble()) * WALK_TURN_SHARE
				}
				length += segment
				if (ty > py) ups += ty - py
				if (ty < py) drops += py - ty
				px = tx + 0.5
				pz = tz + 0.5
				py = ty
			}
			replayWalk(steps, from, until)
			val run = timing.walk(length)
			now += run[0] + ups * timing.jumpTicks + drops * timing.dropTicksPerBlock
			walkTicks += now - walkStart
			restAt = now + run[1]
			walks++
			walkBlocks += length
			carrySneak = false
			clearPreTurn()
			yaw = lastYaw
			// The pitch is held at the next teleport's planned pitch while walking.
			steps.getOrNull(until)?.let { if (it.kind != HideonleafStepKind.WALK) pitch = it.pitch }
			stepFrom = steps[until - 1].to
			moveToCell(steps[until - 1].to)
			return true
		}

		/** [BenchWalkReplay] of the walk run over steps [from] until [until] from the current feet, once per rule set. */
		private fun replayWalk(steps: List<HideonleafStep>, from: Int, until: Int) {
			val path = (from until until).map { steps[it].to }
			val walkPitch = steps.getOrNull(until)?.takeIf { it.kind != HideonleafStepKind.WALK }?.pitch ?: pitch
			val etherAfter = steps.getOrNull(until)?.kind == HideonleafStepKind.ETHER
			val cameraSeed = replaySeeds.nextLong()
			for (rules in BenchWalkReplay.Rules.entries) {
				replayTotals[rules.ordinal].add(walkReplay.replay(path, cell, x, z, yaw, pitch, walkPitch, cameraSeed, rules, etherAfter))
			}
		}

		// ── Bookkeeping ────────────────────────────────────────────────

		private fun moveToCell(target: Long) {
			cell = target
			x = BlockPos.getX(target) + 0.5
			y = TravelRays.feetY(cells, target)
			z = BlockPos.getZ(target) + 0.5
			restAt = max(restAt, now)
		}

		private fun mana(at: Double): Double = min(timing.maxMana, manaValue + (at - manaTime).coerceAtLeast(0.0) * timing.manaRegenPerTick)

		private fun waitMana(ready: Double, cost: Int): Double {
			val available = mana(ready)
			if (available >= cost) return ready
			val wait = (cost - available) / timing.manaRegenPerTick
			manaWait += wait
			return ready + wait
		}

		private fun spend(at: Double, cost: Int) {
			manaValue = mana(at) - cost
			manaTime = at
		}

		private fun blockedCell(target: Long): Boolean = case.blocked.contains(target)

		/** Independent landing check: standable, dry, no shulker; transmissions also no void column beside the feet. */
		private fun safeLanding(target: Long, transmission: Boolean): Boolean {
			val tx = BlockPos.getX(target)
			val ty = BlockPos.getY(target)
			val tz = BlockPos.getZ(target)
			if (!HideonleafStands.isStandable(cells, tx, ty, tz) || !TravelRays.isDry(cells, tx, ty, tz)) return false
			if (blockedCell(target) || blockedCell(BlockPos.offset(target, 0, 1, 0))) return false
			return !transmission || TravelRays.edgeColumns(cells, tx, ty, tz, 6, 24) != TravelRays.VOID_EDGE
		}

		private fun finish(success: Boolean, failure: String): TripResult = TripResult(
			case, success, failure, now, firstPlanTicks, samples, teleports, ethers, transmissions, directs, walks, walkBlocks,
			aimFailures, offPlan, unsafe, manaWait, planning, partials, aimTicks, clickTicks, flightTicks, walkTicks, replayTotals,
			preTurnHops, preTurnKept, preTurnSame, targetScore[0], targetScore[1].toInt(), targetScore[2], firstPlanTravel, firstPlanLatency,
			targetScore[3], firstPlanSurcharge,
		)

		/**
		 * The bot's target score of this trip from its start ([HideonleafTargetScore.evaluate] at Look Speed 1): the
		 * estimate, its hop count, the direct etherwarp (NaN without a direct aim) and the distance; all NaN unless the
		 * goal is an etherwarp onto a shulker's block.
		 */
		private val targetScore: DoubleArray = run {
			if (!etherOnto) return@run doubleArrayOf(Double.NaN, Double.NaN, Double.NaN, Double.NaN)
			val gx = BlockPos.getX(goalGround) + 0.5
			val gy = BlockPos.getY(goalGround) + 1.0
			val gz = BlockPos.getZ(goalGround) + 0.5
			val distance = sqrt((x - gx) * (x - gx) + (y - gy) * (y - gy) + (z - gz) * (z - gz))
			val eyeY = y + EtherwarpRays.SNEAK_EYE_HEIGHT
			val towards = EtherwarpRays.rotationTo(x, eyeY, z, gx, gy, gz)
			val estimate = HideonleafTargetScore.estimateTicks(distance, HideonleafTiming.angle(yaw, pitch, towards[0], towards[1]), 1.0, true, etherRange)
			val hops = HideonleafTargetScore.estimatedHops(distance, etherRange, true).toDouble()
			val aim = if (distance <= etherRange + DIRECT_RANGE_SLACK) EtherwarpRays.aimAt(cells, x, eyeY, z, goalGround, etherRange) else null
			val direct = aim?.let { HideonleafTargetScore.directTicks(HideonleafTiming.angle(yaw, pitch, it[0], it[1]), 1.0) } ?: Double.NaN
			doubleArrayOf(estimate, hops, direct, distance)
		}
	}

	companion object {
		/** Hypixel: etherwarp 57 + 4 (tuned transmission adds to both), instant transmission 8 + 4; mana 81 and 21. */
		const val ETHER_RANGE = 61.0
		const val AOTV_RANGE = 12.0
		const val ETHER_MANA = 81
		const val AOTV_MANA = 21
		private const val VANILLA_WALK_SPEED = 0.1
		private const val NANOS_PER_TICK = 50_000_000.0
		const val MAX_TRIP_TICKS = 1200.0
		const val MAX_PLANS = 8

		/** Bot constants (HideonleafBot, HideonleafTargetScore). */
		private const val DIRECT_RANGE_SLACK = 1.5
		private const val DIRECT_ROBUST_BLOCKS = 0.2
		private const val DIRECT_ROBUST_MAX_DEG = 0.5f
		private val DIRECT_OFFSETS = arrayOf(floatArrayOf(1.0f, 0.0f), floatArrayOf(-1.0f, 0.0f), floatArrayOf(0.0f, 1.0f), floatArrayOf(0.0f, -1.0f))
		private const val AOTV_AIM_JITTER = 1.5f
		private val AIM_OFFSETS = floatArrayOf(0.0f, 2.0f, -2.0f, 4.0f, -4.0f)
		private const val AOTV_LANDING_TOLERANCE = 0.5
		private const val MAX_LANDING_DEVIATION = 1.0
		private const val EDGE_BAN_FAILURES = 2
		private const val CORRECT_DONE_RADIUS = 0.3
		private const val CORRECT_MAX_DISTANCE = 2.0
		private const val WALK_TURN_LIMIT = 50.0f
		private const val WALK_TURN_SHARE = 0.5
		private const val REPLAY_SEED_SALT = 0x5741_4C4B_5245_504CL

		/** Longest fall the planner may plan after a teleport (HideonleafPathPlanner MAX_TELEPORT_FALL). */
		private const val MAX_FALL = 3
		private const val DEEP_FALL = 64

		private const val CONTINUE = 0
		private const val GOAL = 1
		private const val REPLAN = 2
		private const val UNSAFE = 3

		fun angle(fromYaw: Float, fromPitch: Float, toYaw: Float, toPitch: Float): Double =
			hypot(Mth.wrapDegrees(toYaw - fromYaw).toDouble(), (toPitch - fromPitch).toDouble())
	}
}
