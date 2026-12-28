package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.HumanRotation
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.level.material.Fluids
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.IdentityHashMap
import java.util.Random
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * One look at the ore around the player, shared by the Next Block Advisor and the Auto Miner: which blocks can be mined
 * from here (in reach, an open face, enough Breaking Power), what breaking one is expected to take with its Mining
 * Spread, how well it can be seen and how long its break takes. What a block is worth comes from a [MiningValueModel];
 * the pure parts live in [MiningSearchCore]. Built for one update on the client thread and dropped after it.
 *
 * [familyOf] groups blocks into ore families (the spread only takes the mined family) and names every block that may be
 * a target; [isTargetFamily] narrows the targets further (the spread still takes non-target blocks of the mined family).
 * Families without a spread model, gemstones and plain blocks, break alone. At most [visibilityBudget] blocks get their
 * visibility checked (five rays per face turned towards the eye), which bounds the cost of one update.
 *
 * Time model, least-squares fit on 4,000 recorded break-to-break gaps (cross-validated by session): the mining ticks
 * at the current Mining Speed + 3 ticks per break + 1.2 ticks per block of distance + 10.8 ticks per radian of turning
 * beyond the first ~30° + up to 4.7 ticks when the block is hard to see; mean fits, since a score is an expectation.
 */
internal class MiningScene(
	val level: Level,
	val player: Player,
	private val snapshot: MiningSnapshot,
	private val toolPower: Int?,
	private val familyOf: (BlockState) -> String?,
	private val isTargetFamily: ((BlockState, String) -> Boolean)? = null,
	private val visibilityBudget: Int = MAX_VISIBILITY_CHECKS,
	/** Ticks a turn of the given radians costs; by default the fit below (a player's turns, the first ~30° free). */
	private val turnTicks: (Double) -> Double = { playerTurnTicks(it) },
	/** Boxes no line of sight may cross (the Auto Miner: other players, inflated); none for the advisor. */
	val obstacles: List<AABB> = emptyList(),
	/** A block seen less than this share costs [MiningSearchCore.BARELY_VISIBLE_TICKS] more (the Auto Miner); 0: none. */
	private val minVisible: Double = 0.0,
	/** False: [fill] comes later, before anything is asked about the blocks. */
	fillNow: Boolean = true,
) {
	/** A block in reach that can be mined, with what breaking it yields in the plain world. */
	class Candidate(
		val pos: BlockPos,
		val state: BlockState,
		val family: String,
		val outcome: MiningSearchCore.Outcome,
		val ticks: Int,
		val direction: Vec3,
		val distance: Double,
		/** The most this block could be worth after any earlier break, for exact pruning. */
		val boundValue: Double,
		/** The world it was collected in; [outcome] is exact there. */
		val view: View,
	)

	/**
	 * The snapshot after an earlier break: [taken] are the blocks it is expected to have mined. Most ores turn into
	 * bedrock, others vanish and open the blocks behind them ([HypixelOres.leavesAir]).
	 */
	inner class View(val taken: Set<BlockPos> = emptySet()) {
		private val vanished: Set<BlockPos> =
			taken.filterTo(HashSet()) { pos -> family(snapshot.state(pos))?.let(HypixelOres::leavesAir) == true }

		/** Lines of sight in this world: through the vanished blocks. */
		internal val sight: BlockSight by lazy {
			if (vanished.isEmpty()) worldSight else BlockSight(WorldWithout(level, vanished), player, eye, reach, obstacles)
		}
		internal val visibility: HashMap<BlockPos, Double> by lazy { if (vanished.isEmpty()) worldVisibility else HashMap() }

		fun state(pos: BlockPos): BlockState? = when (pos) {
			!in taken -> snapshot.state(pos)
			in vanished -> Blocks.AIR.defaultBlockState()
			else -> Blocks.BEDROCK.defaultBlockState()
		}

		fun isTaken(pos: BlockPos): Boolean = pos in taken

		fun isAir(pos: BlockPos): Boolean = state(pos)?.isAir == true
	}

	val origin: BlockPos = player.blockPosition()
	val eye: Vec3 = player.eyePosition
	val look: Vec3 = player.lookAngle
	val reach: Double = player.blockInteractionRange()
	private val playerY = player.y

	private val worldSight = BlockSight(level, player, eye, reach, obstacles)
	private val worldVisibility = HashMap<BlockPos, Double>()
	private val families = IdentityHashMap<BlockState, String>()

	init {
		if (fillNow) fill()
	}

	fun fill() = snapshot.fill(origin, level::getBlockState)

	/** The world as it is. */
	val plain = View()

	private val targetStates = IdentityHashMap<BlockState, Boolean>()
	private val powders = IdentityHashMap<BlockState, Double>()
	private val extraByFamily = HashMap<String, Double>()
	private val speedByFamily = HashMap<String, Double?>()

	/** Blocks whose visibility was checked in this update (each spends five rays per face turned towards the eye). */
	var visibilityChecks = 0
		private set
	private var visibilityLimit = visibilityBudget

	/** [checks] more blocks may get their visibility checked in this update (a second search over other blocks). */
	fun extendVisibilityBudget(checks: Int) {
		visibilityLimit += checks
	}

	fun family(state: BlockState?): String? =
		state?.let { families.getOrPut(it) { familyOf(it) ?: NO_FAMILY } }?.takeIf { it != NO_FAMILY }

	/** The family of [state] when it is a target, else null. */
	fun targetFamily(state: BlockState): String? {
		val family = family(state) ?: return null
		val filter = isTargetFamily ?: return family
		return family.takeIf { targetStates.getOrPut(state) { filter(state, family) } }
	}

	/** [expectedExtraOf] of [family], looked up once. */
	fun expectedExtra(family: String): Double = extraByFamily.getOrPut(family) { expectedExtraOf(family) }

	fun speed(state: BlockState?): Double? = family(state)?.let { speedByFamily.getOrPut(it) { MiningSpreadFeature.miningSpeed(it) } }

	/** Mining ticks of [state] at the current Mining Speed (an assumed one before any is known). */
	fun ticks(state: BlockState?): Int = HypixelOres.miningTicks(
		state?.let { HypixelOres.strength(it) ?: HypixelOres.hardStoneStrength(it) } ?: DEFAULT_STRENGTH,
		speed(state) ?: ASSUMED_MINING_SPEED,
	)

	/** What one block of [state] is worth to [value] when it is of [family]. */
	fun blockValue(value: MiningValueModel, state: BlockState, family: String, direct: Boolean): Double =
		value.blockValue(family, powders.getOrPut(state) { HypixelOres.value(state) }, direct)

	/** A face the player can hit: anything but a full collision block next to it (rails, torches and carpets are fine). */
	fun openFace(neighbour: BlockPos, view: View): Boolean =
		view.state(neighbour)?.let { !it.isCollisionShapeFullBlock(level, neighbour) } == true

	fun isTarget(pos: BlockPos, view: View): Boolean {
		val state = view.state(pos) ?: return false
		targetFamily(state) ?: return false
		if (toolPower != null && (HypixelOres.breakingPower(state) ?: 0) > toolPower) return false
		// Vanilla measures block reach to the nearest point of the block, not to its centre.
		if (AABB(pos).distanceToSqr(eye) > reach * reach) return false
		return MiningSearchCore.FACES.any { (fx, fy, fz) -> openFace(pos.offset(fx, fy, fz), view) }
	}

	/** Eligible spread targets ring by ring ([MiningSearchCore.eligibleRings]), until [stopAfter] are found. */
	fun eligibleRings(center: BlockPos, view: View, stopAfter: Int): List<List<BlockPos>> {
		val centerFamily = family(view.state(center)) ?: return emptyList()
		return MiningSearchCore.eligibleRings(center, centerFamily, playerY, stopAfter, { family(view.state(it)) }, view::isAir)
	}

	/** Expected blocks and worth of breaking [pos]: the block itself plus the share of each ring the spread takes. */
	fun outcome(pos: BlockPos, view: View, value: MiningValueModel, rings: List<List<BlockPos>>? = null): MiningSearchCore.Outcome {
		val state = view.state(pos) ?: return MiningSearchCore.Outcome(0.0, 0.0)
		val family = family(state) ?: return MiningSearchCore.Outcome(0.0, 0.0)
		val extra = expectedExtra(family)
		val spread = MiningSearchCore.spreadOutcome(
			blockValue(value, state, family, direct = true),
			extra,
			rings ?: eligibleRings(pos, view, stopAfter = ceil(extra).toInt()),
		) { member -> view.state(member)?.let { blockValue(value, it, family, direct = false) } ?: 0.0 }
		return MiningSearchCore.Outcome(spread.blocks, spread.value + value.extraValue(family, spread.blocks))
	}

	/** The block and every neighbour the spread takes with at least even odds: the [View.taken] of the world after it. */
	fun simulateBreak(pos: BlockPos, view: View): Set<BlockPos> {
		val state = view.state(pos) ?: return setOf(pos)
		val extra = expectedExtra(family(state) ?: return setOf(pos))
		if (extra <= 0.0) return setOf(pos)
		return MiningSearchCore.likelyTaken(pos, extra, eligibleRings(pos, view, stopAfter = Int.MAX_VALUE))
	}

	fun direction(pos: BlockPos): Vec3 = Vec3.atCenterOf(pos).subtract(eye).normalize()

	/** Ticks one break takes, from mining to the next hit, fitted on the recorded gaps between breaks. */
	fun timeTicks(ticks: Int, distance: Double, turn: Double, visible: Double): Double =
		ticks + BREAK_OVERHEAD_TICKS + DISTANCE_TICKS_PER_BLOCK * distance + turnTicks(turn) + MiningSearchCore.hiddenTicks(visible, minVisible)

	/**
	 * Share of the block that can be hit ([BlockSight.visibleArea]). Null once the ray budget of this update is spent, so
	 * searches stop instead of treating blocks as hidden.
	 */
	fun visibility(pos: BlockPos, view: View = plain): Double? {
		view.visibility[pos]?.let { return it }
		if (visibilityChecks >= visibilityLimit) return null
		visibilityChecks++
		return view.sight.visibleArea(pos).also { view.visibility[pos] = it }
	}

	/** A block whose visibility was checked in this update, in the world as it is, is hidden only by the [obstacles]. */
	fun hiddenByObstacles(): Boolean {
		if (obstacles.isEmpty()) return false
		val open = BlockSight(level, player, eye, reach)
		return worldVisibility.any { (pos, area) -> area <= 0.0 && open.visibleArea(pos) > 0.0 }
	}

	/** A random visible point on an open face of [pos] to aim at ([BlockSight.aimPoint]), outside the visibility budget. */
	fun aimPoint(pos: BlockPos, random: Random, view: View = plain): Vec3? = view.sight.aimPoint(pos, random)

	/** The families of every target block in reach (an open face, enough Breaking Power), without visibility rays. */
	fun targetFamiliesInReach(): Set<String> = targetFamilyCountsInReach().keys

	/** How many target blocks of each family are in reach. */
	fun targetFamilyCountsInReach(): Map<String, Int> {
		val found = HashMap<String, Int>()
		for (dx in -REACH_RADIUS..REACH_RADIUS) for (dy in -REACH_RADIUS..REACH_RADIUS) for (dz in -REACH_RADIUS..REACH_RADIUS) {
			val pos = origin.offset(dx, dy, dz)
			if (isTarget(pos, plain)) plain.state(pos)?.let(::family)?.let { found.merge(it, 1, Int::plus) }
		}
		return found
	}

	/** Every block in reach that can be mined in [view], with its outcome there and pruning bound under [value]. */
	fun collect(value: MiningValueModel, view: View = plain): List<Candidate> {
		val found = ArrayList<Candidate>()
		for (dx in -REACH_RADIUS..REACH_RADIUS) for (dy in -REACH_RADIUS..REACH_RADIUS) for (dz in -REACH_RADIUS..REACH_RADIUS) {
			val pos = origin.offset(dx, dy, dz)
			if (!isTarget(pos, view)) continue
			val state = view.state(pos)!!
			val family = family(state)!!
			val extra = expectedExtra(family)
			val rings = if (extra > 0.0) eligibleRings(pos, view, stopAfter = Int.MAX_VALUE) else emptyList()
			// Bedrock from an earlier break can push the spread out to better blocks further away, so the bound assumes
			// every expected extra block is the best eligible one.
			val bestMember = rings.maxOfOrNull { ring -> ring.maxOf { member -> view.state(member)?.let { blockValue(value, it, family, direct = false) } ?: 0.0 } } ?: 0.0
			val bound = blockValue(value, state, family, direct = true) + extra * bestMember + value.extraValue(family, 1.0 + extra)
			found += Candidate(pos, state, family, outcome(pos, view, value, rings), ticks(state), direction(pos), Vec3.atCenterOf(pos).distanceTo(eye), bound, view)
		}
		return found
	}

	/**
	 * [candidates] by the highest score they could reach aimed from [from] (fully visible), best first; [extraTicks] adds
	 * a fixed time per candidate (the Auto Miner's human-like order).
	 */
	fun ranked(
		candidates: List<Candidate>,
		from: Vec3,
		value: MiningValueModel,
		extraTicks: (Candidate) -> Double = NO_EXTRA,
		bound: (Candidate) -> Double,
	): List<Pair<Candidate, Double>> =
		candidates
			.map { it to value.score(bound(it), timeTicks(it.ticks, it.distance, angle(from, it.direction), 1.0) + extraTicks(it)) }
			.sortedByDescending { it.second }

	/**
	 * Scores [candidates] in [view] aimed from [from] ([MiningSearchCore.scan]). In the world they were collected in
	 * ([collect]) the outcomes are exact; in another one they are worked out again (the spread may reach other blocks) and
	 * blocks no longer targets there are passed over, as is every block in [exclude]. [margin] keeps near-best blocks in the scan;
	 * [extraTicks] adds a fixed time per candidate to its break (the Auto Miner's human-like order).
	 */
	fun search(
		candidates: List<Candidate>,
		view: View,
		from: Vec3,
		value: MiningValueModel,
		maxEvaluated: Int,
		exclude: Set<BlockPos> = emptySet(),
		extraTicks: (Candidate) -> Double = NO_EXTRA,
		margin: (Double) -> Double = NO_MARGIN,
	): List<MiningSearchCore.Scored<Candidate>> {
		return MiningSearchCore.scan(
			ranked(candidates, from, value, extraTicks) { if (it.view === view) it.outcome.value else it.boundValue },
			maxEvaluated,
			margin,
			skip = { it.pos in exclude || (it.view !== view && !isTarget(it.pos, view)) },
			visibility = { visibility(it.pos, view) },
		) { candidate, visible ->
			val outcome = if (candidate.view === view) candidate.outcome else outcome(candidate.pos, view, value)
			val time = timeTicks(candidate.ticks, candidate.distance, angle(from, candidate.direction), visible) + extraTicks(candidate)
			MiningSearchCore.Scored(candidate, outcome, value.score(outcome.value, time), visible, time)
		}
	}

	companion object {
		fun angle(from: Vec3, to: Vec3): Double = acos(from.dot(to).coerceIn(-1.0, 1.0))

		/** A player's turn time: the first [FREE_TURN_RADIANS] cost little, then [TURN_TICKS_PER_RADIAN]. */
		fun playerTurnTicks(turn: Double): Double = TURN_TICKS_PER_RADIAN * max(0.0, turn - FREE_TURN_RADIANS)

		private val NO_MARGIN: (Double) -> Double = { 0.0 }
		private val NO_EXTRA: (Candidate) -> Double = { 0.0 }
		private const val NO_FAMILY = ""
		/** Covers the block reach plus the spread rings and their faces around a block at the edge of reach. */
		const val REACH_RADIUS = 6
		/** Blocks whose visibility one update checks at most. */
		const val MAX_VISIBILITY_CHECKS = 48
		private const val BREAK_OVERHEAD_TICKS = 3.1
		private const val DISTANCE_TICKS_PER_BLOCK = 1.2
		/** Turning costs little up to about 30°, then about 10.8 ticks per radian. */
		private const val FREE_TURN_RADIANS = 0.5
		private const val TURN_TICKS_PER_RADIAN = 10.8
		/** Mining time scale before any Mining Speed is known; only the order between blocks matters then. */
		private const val ASSUMED_MINING_SPEED = 3000.0
		private const val DEFAULT_STRENGTH = 500
		/** Expected extra blocks before the spread is known. */
		private const val DEFAULT_EXTRA_BLOCKS = 1.5

		/** Expected extra blocks a break of [family] takes; until the spread is known a middling one, 0 without a spread. */
		fun expectedExtraOf(family: String): Double =
			if (HypixelOres.isSpreadFamily(family)) MiningSpreadFeature.expectedExtraBlocks(family) ?: DEFAULT_EXTRA_BLOCKS else 0.0

		/** Whether [expectedExtraOf] of [family] is more than an assumption. */
		fun knowsExtraOf(family: String): Boolean = !HypixelOres.isSpreadFamily(family) || MiningSpreadFeature.expectedExtraBlocks(family) != null
	}
}

/** [level] with the blocks in [removed] gone, for lines of sight ([BlockGetter.clip]) after a break. */
private class WorldWithout(private val level: BlockGetter, private val removed: Set<BlockPos>) : BlockGetter {
	override fun getBlockState(pos: BlockPos): BlockState = if (pos in removed) Blocks.AIR.defaultBlockState() else level.getBlockState(pos)

	override fun getFluidState(pos: BlockPos): FluidState = if (pos in removed) Fluids.EMPTY.defaultFluidState() else level.getFluidState(pos)

	override fun getBlockEntity(pos: BlockPos): BlockEntity? = if (pos in removed) null else level.getBlockEntity(pos)

	override fun getHeight(): Int = level.height

	override fun getMinY(): Int = level.minY
}

/**
 * Rays from an [eye] to the faces of one block: how much of it can be hit and a point to aim at. Shared by [MiningScene]
 * and the Auto Miner's re-aim while the player moves, which needs no snapshot. Reads the world only.
 */
internal class BlockSight(
	private val level: BlockGetter,
	private val player: Player,
	val eye: Vec3,
	private val reach: Double,
	/** Boxes a ray must not cross ([MiningSearchCore.segmentBlocked]): the Auto Miner's other players. */
	private val obstacles: List<AABB> = emptyList(),
) {
	/** Share of the block that can be hit: open faces turned towards the eye, five rays each, weighted by facing. */
	fun visibleArea(pos: BlockPos): Double {
		val center = Vec3.atCenterOf(pos)
		var area = 0.0
		for ((fx, fy, fz) in MiningSearchCore.FACES) {
			val facing = facing(pos, center, fx, fy, fz)
			if (facing <= 0.0) continue
			var hits = 0
			for ((u, v) in FACE_SAMPLES) {
				if (reaches(pos, facePoint(center, fx, fy, fz, u, v))) hits++
			}
			area += hits.toDouble() / FACE_SAMPLES.size * facing
		}
		return min(area, 1.0)
	}

	/**
	 * A random point on an open face of [pos] that a ray from the eye reaches, to aim at: one of the visibility samples
	 * (faces turned more towards the eye drawn more often), moved a little within its face when a ray still reaches it
	 * there. Null when no sample ray reaches the block. Up to 16 rays (at most three faces look at the eye).
	 */
	fun aimPoint(pos: BlockPos, random: Random): Vec3? {
		val center = Vec3.atCenterOf(pos)
		val faces = IntArray(MiningSearchCore.FACES.size * FACE_SAMPLES.size)
		val samples = IntArray(faces.size)
		val weights = DoubleArray(faces.size)
		var count = 0
		var total = 0.0
		for ((face, offset) in MiningSearchCore.FACES.withIndex()) {
			val (fx, fy, fz) = offset
			val facing = facing(pos, center, fx, fy, fz)
			if (facing <= 0.0) continue
			for ((sample, uv) in FACE_SAMPLES.withIndex()) {
				if (!reaches(pos, facePoint(center, fx, fy, fz, uv.first, uv.second))) continue
				faces[count] = face
				samples[count] = sample
				weights[count] = facing
				total += facing
				count++
			}
		}
		if (count == 0) return null
		var rest = random.nextDouble() * total
		var chosen = count - 1
		for (i in 0 until count) {
			rest -= weights[i]
			if (rest < 0.0) {
				chosen = i
				break
			}
		}
		val (fx, fy, fz) = MiningSearchCore.FACES[faces[chosen]]
		val (u, v) = FACE_SAMPLES[samples[chosen]]
		val jittered = facePoint(center, fx, fy, fz, u + (random.nextDouble() * 2.0 - 1.0) * AIM_JITTER, v + (random.nextDouble() * 2.0 - 1.0) * AIM_JITTER)
		return if (reaches(pos, jittered)) jittered else facePoint(center, fx, fy, fz, u, v)
	}

	/**
	 * A lazy point on [pos] to aim at, as a player picks one: on each open face turned towards the eye, the point nearest
	 * to where the camera looks now ([look], a unit vector; [MiningFaceAim.nearestUv]) within [MiningFaceAim.AIM_LIMIT],
	 * then moved a little inwards and along the face; the face whose point needs the smallest turn wins. A point
	 * no ray reaches ([reachesAround]: not on a knife's edge either) moves halfway towards its face centre, then onto it.
	 * Without any such point, the visibility samples of the open faces stand in (the one nearest the look). Null when no
	 * ray reaches the block that way. Up to 45 rays, 120 for a block seen only in part (at most three faces look at the eye).
	 */
	fun lazyAimPoint(pos: BlockPos, look: Vec3, random: Random): Vec3? {
		val center = Vec3.atCenterOf(pos)
		val uv = DoubleArray(2)
		var best: Vec3? = null
		var bestDot = -2.0
		for ((face, offset) in MiningSearchCore.FACES.withIndex()) {
			val (fx, fy, fz) = offset
			if (facing(pos, center, fx, fy, fz) <= 0.0) continue
			MiningFaceAim.nearestUv(center, face, eye, look, MiningFaceAim.AIM_LIMIT, uv)
			val u = scatter(uv[0], random)
			val v = scatter(uv[1], random)
			for (step in 0..2) {
				val keep = 1.0 - step * 0.5
				val point = MiningFaceAim.facePoint(center, face, u * keep, v * keep)
				if (!reachesAround(pos, center, face, u * keep, v * keep, point)) continue
				val dot = look.dot(point.subtract(eye).normalize())
				if (dot > bestDot) {
					bestDot = dot
					best = point
				}
				break
			}
		}
		if (best != null) return best
		for ((face, offset) in MiningSearchCore.FACES.withIndex()) {
			val (fx, fy, fz) = offset
			if (facing(pos, center, fx, fy, fz) <= 0.0) continue
			for ((u, v) in FACE_SAMPLES) {
				val point = MiningFaceAim.facePoint(center, face, u, v)
				if (!reachesAround(pos, center, face, u, v, point)) continue
				val dot = look.dot(point.subtract(eye).normalize())
				if (dot > bestDot) {
					bestDot = dot
					best = point
				}
			}
		}
		return best
	}

	/**
	 * [reaches] for [point] (at [u]/[v] of [face]) and for four points [LAZY_MARGIN] around it: an aim whose ray only
	 * slips past a neighbour's edge or corner would let the crosshair, a hair off, land on that neighbour.
	 */
	private fun reachesAround(pos: BlockPos, center: Vec3, face: Int, u: Double, v: Double, point: Vec3): Boolean {
		if (!reaches(pos, point)) return false
		for (i in 0..3) {
			val du = if (i == 0) LAZY_MARGIN else if (i == 1) -LAZY_MARGIN else 0.0
			val dv = if (i == 2) LAZY_MARGIN else if (i == 3) -LAZY_MARGIN else 0.0
			if (!reaches(pos, MiningFaceAim.facePoint(center, face, u + du, v + dv))) return false
		}
		return true
	}

	/** A lazy in-plane coordinate: pulled up to [LAZY_PULL] inwards and scattered by up to [LAZY_SCATTER], within the margin. */
	private fun scatter(value: Double, random: Random): Double {
		val inwards = if (value > 0.0) -1.0 else if (value < 0.0) 1.0 else 0.0
		return (value + inwards * random.nextDouble() * LAZY_PULL + (random.nextDouble() * 2.0 - 1.0) * LAZY_SCATTER)
			.coerceIn(-MiningFaceAim.AIM_LIMIT, MiningFaceAim.AIM_LIMIT)
	}

	/**
	 * The yaw/pitch box around an aim at [aimYaw]/[aimPitch] on [face] of [pos] in which the crosshair stays on the block:
	 * [MiningFaceAim.box] within [MiningFaceAim.BOX_LIMIT], shrunk towards the aim while a ray to one of its corners or
	 * edge midpoints is blocked (a neighbour or another player covers part of the face); only the aim itself when that
	 * does not end. Up to 24 rays.
	 */
	fun faceBox(pos: BlockPos, face: Int, aimYaw: Float, aimPitch: Float): HumanRotation.AimBox {
		val center = Vec3.atCenterOf(pos)
		val bounds = DoubleArray(4)
		MiningFaceAim.box(center, face, eye, aimYaw.toDouble(), aimPitch.toDouble(), MiningFaceAim.BOX_LIMIT, bounds)
		val direction = DoubleArray(3)
		var clear = false
		for (round in 0 until BOX_RAY_ROUNDS) {
			clear = true
			for (yawStep in 0..2) for (pitchStep in 0..2) {
				if (!clear || (yawStep == 1 && pitchStep == 1)) continue
				val yaw = aimYaw + bounds[0] + (bounds[1] - bounds[0]) * yawStep / 2.0
				val pitch = aimPitch + bounds[2] + (bounds[3] - bounds[2]) * pitchStep / 2.0
				MiningFaceAim.direction(yaw, pitch, direction)
				val point = MiningFaceAim.rayPoint(center, face, eye, direction[0], direction[1], direction[2])
				clear = point != null && reaches(pos, point)
			}
			if (clear) break
			for (i in 0..3) bounds[i] *= BOX_RAY_SHRINK
		}
		if (!clear) bounds.fill(0.0)
		return HumanRotation.AimBox(
			(aimYaw + bounds[0]).toFloat(), (aimYaw + bounds[1]).toFloat(), (aimPitch + bounds[2]).toFloat(), (aimPitch + bounds[3]).toFloat(),
		)
	}

	/** Whether a ray from the eye to [point] (in reach) ends in [pos] without crossing an obstacle. */
	fun reaches(pos: BlockPos, point: Vec3): Boolean {
		if (point.distanceToSqr(eye) > reach * reach) return false
		if (MiningSearchCore.segmentBlocked(eye, point, obstacles)) return false
		val hit = level.clip(ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
		return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
	}

	/** How directly the face ([fx], [fy], [fz]) of [pos] looks at the eye, 0 or less when it is closed or turned away. */
	private fun facing(pos: BlockPos, center: Vec3, fx: Int, fy: Int, fz: Int): Double {
		val neighbourPos = pos.offset(fx, fy, fz)
		if (level.getBlockState(neighbourPos).isCollisionShapeFullBlock(level, neighbourPos)) return 0.0
		val toEye = eye.subtract(center.add(fx * 0.5, fy * 0.5, fz * 0.5))
		return (fx * toEye.x + fy * toEye.y + fz * toEye.z) / toEye.length().coerceAtLeast(1.0e-6)
	}

	private fun facePoint(center: Vec3, fx: Int, fy: Int, fz: Int, u: Double, v: Double): Vec3 = when {
		fx != 0 -> center.add(fx * FACE_POINT_OFFSET, u, v)
		fy != 0 -> center.add(u, fy * FACE_POINT_OFFSET, v)
		else -> center.add(u, v, fz * FACE_POINT_OFFSET)
	}

	private companion object {
		/** Ray targets per face: its centre and four points towards the corners. */
		val FACE_SAMPLES = listOf(0.0 to 0.0, 0.3 to 0.3, 0.3 to -0.3, -0.3 to 0.3, -0.3 to -0.3)
		/** Aims just inside each face, so the ray ends in the block itself and not in the neighbour beside it. */
		const val FACE_POINT_OFFSET = MiningFaceAim.FACE_POINT_OFFSET
		/** How far an aim point may move from its sample within the face (samples sit 0.3 from the centre). */
		const val AIM_JITTER = 0.12
		/** A lazy aim point moves up to this far inwards from the nearest point of its face, and up to this far along it. */
		const val LAZY_PULL = 0.12
		const val LAZY_SCATTER = 0.05
		/** A lazy aim's ray must also reach the points this far (blocks) around it. */
		const val LAZY_MARGIN = 0.03
		/** Rounds of corner rays for a box, each shrinking it by [BOX_RAY_SHRINK] when one is blocked. */
		const val BOX_RAY_ROUNDS = 3
		const val BOX_RAY_SHRINK = 0.6
	}
}

/** The cube of [radius] blocks around the player, refilled in place for each update; positions outside count as unknown (null). */
internal class MiningSnapshot(val radius: Int = RADIUS) {
	val side = 2 * radius + 1
	var origin: BlockPos = BlockPos.ZERO
		private set
	private val states = arrayOfNulls<BlockState>(side * side * side)

	fun fill(origin: BlockPos, stateAt: (BlockPos) -> BlockState) {
		this.origin = origin
		val cursor = BlockPos.MutableBlockPos()
		var index = 0
		for (dx in -radius..radius) for (dy in -radius..radius) for (dz in -radius..radius) {
			states[index++] = stateAt(cursor.set(origin.x + dx, origin.y + dy, origin.z + dz))
		}
	}

	fun state(pos: BlockPos): BlockState? {
		val at = index(pos)
		return if (at < 0) null else states[at]
	}

	/** The block at [index] of the cube. */
	fun state(index: Int): BlockState? = states[index]

	/** Where [pos] lies in the cube, in the order of x, y, z; -1 outside. */
	fun index(pos: BlockPos): Int {
		val dx = pos.x - origin.x + radius
		val dy = pos.y - origin.y + radius
		val dz = pos.z - origin.z + radius
		if (dx !in 0 until side || dy !in 0 until side || dz !in 0 until side) return -1
		return (dx * side + dy) * side + dz
	}

	private companion object {
		const val RADIUS = MiningScene.REACH_RADIUS + MiningSpreadFeature.MAX_SPREAD_RING + 1
	}
}
