package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Recommends which ore block to mine next and the one after it.
 *
 * The goal is finishing Mithril/Titanium commissions as fast as possible while one counts here, else Mithril Powder.
 * Every candidate gets a gain: value − R · time, R being what a tick is worth elsewhere (the same goal's average rate
 * while mining), which maximises the goal over a session better than value per tick. Fitted on 6,400 recorded breaks
 * (time model: 4,000 break-to-break gaps, cross-validated by session):
 * - value is what the break yields, the block plus the expected blocks its Mining Spread takes (same ore, a face
 *   touching air, ring by ring): with a commission the share of it they complete, up to the blocks it still needs,
 *   with powder (Mithril per tier, Titanium only through the "Titanium drops +N Mithril Powder" armor bonus) as a tie
 *   break; without one the powder. Mithril also gets the chance to turn into Titanium while Titanium is worth anything;
 * - time is the mining ticks at the current Mining Speed + 3 ticks per break + 1.2 ticks per block of distance + 10.8
 *   ticks per radian of turning beyond the first ~30° + up to 4.7 ticks when the block is hard to see (visibility from
 *   rays to five points on each open face turned towards the eye); mean fits, since the gain is an expectation.
 * The follow-up (the best block once the next one and its likely spread have turned into bedrock, aimed from the next
 * block) is only shown: replaying the recordings, it did not predict what the break after next gave, so it does not
 * change the pick.
 *
 * A pick stays until it is mined or changes (the follow-up then moves up), the player walks away while not mining it,
 * or it stops being reachable and visible; a new pick only replaces a still valid one when clearly better. Mining the
 * follow-up first swaps the two.
 */
object MiningSpreadAdvisor {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private val geometryBuffers2 = XclipsenGeometryBuffers()
	/** [state] is the block when it was picked; any change there (mined, or Mithril replaced by Titanium) ends the pick. */
	data class Pick(val pos: BlockPos, val state: BlockState, val expectedBlocks: Double, val ticks: Int?, val score: Double)

	private data class Outcome(val blocks: Double, val value: Double)

	/** [boundValue] is the most this block could be worth after any earlier break, for exact pruning. */
	private class Candidate(
		val pos: BlockPos,
		val state: BlockState,
		val outcome: Outcome,
		val ticks: Int,
		val direction: Vec3,
		val distance: Double,
		val boundValue: Double,
	)

	private var best: Pick? = null
	private var followUp: Pick? = null
	private var bestLabel = ""
	private var bestFaces = 0
	/** A Titanium cluster worth walking to for a commission, outside reach; drawn with a tracer and a distance label. */
	private var travel: BlockPos? = null
	private var travelLabel = ""
	private var followUpFaces = 0
	private var followUpLabel = ""
	private var lastState = "idle"
	private var lastScoreParts = "none"
	private var lastRate = 0.0
	private var lastTitaniumPowder = 0.0
	private var lastMode = "powder"
	/** Every candidate the last search scored ([x, y, z, score, value, ticks, turn°, distance, visibility]), best first. */
	private var lastSearched: List<List<Any>> = emptyList()
	private var lastSearchAtMs = 0L
	/** Where the player stood when the current recommendation was chosen or last moved up. */
	private var lockPlayerPos: Vec3? = null
	private var followUpRetries = 0

	// Snapshot of the cube around the player, refilled in place; positions outside count as solid, unminable blocks.
	private var snapshotOrigin = BlockPos.ZERO
	private val snapshot = arrayOfNulls<BlockState>(SNAPSHOT_SIDE * SNAPSHOT_SIDE * SNAPSHOT_SIDE)

	/** True when the block of the current pick changed since the last update, so the caller can update right away. */
	fun pickChanged(client: Minecraft): Boolean {
		val pick = best ?: return false
		return client.level?.getBlockState(pick.pos) != pick.state
	}

	fun update(client: Minecraft) {
		val level = client.level ?: return clear("no world")
		val player = client.player ?: return clear("no player")
		val tool = player.mainHandItem
		if (!HypixelOres.isMiningTool(tool)) return clear("no mining tool in hand")
		val toolPower = HypixelOres.toolBreakingPower(tool)
		val origin = player.blockPosition()
		takeSnapshot(origin, level::getBlockState)
		val eye = player.eyePosition
		val look = player.lookAngle
		val reach = player.blockInteractionRange()
		val playerY = player.y
		val view = View()
		val titaniumPowder = titaniumPowder(player)
		val families = IdentityHashMap<BlockState, String>()
		fun family(state: BlockState?): String? = state?.let { families.getOrPut(it) { HypixelOres.spreadFamily(it) ?: NO_FAMILY } }?.takeIf { it != NO_FAMILY }
		// The goal: while a Mithril/Titanium commission counts here (zone ones only in their zone), finish commissions as
		// fast as possible. A block is then worth the share of a commission it completes (100 per commission: 0.4 per
		// block of a 250-block one, 10 per Titanium of a 10-one, each capped at the blocks it still needs) and powder only
		// breaks ties. Without such a commission the goal is Mithril Powder.
		val config = XclipsenIrcBridgeClient.instance?.config()
		val oreCommissions = if (config?.commissionsModuleEnabled == true && config.commissionsAdvisorEnabled) CommissionTracker.activeOreCommissions() else emptyList()
		val commissionShares = HashMap<String, MutableList<Pair<Double, Int>>>()
		for (commission in oreCommissions) {
			val required = commission.required ?: continue
			val left = commission.left ?: continue
			commissionShares.getOrPut(commission.ore!!.family) { ArrayList() } += COMMISSION_UNITS / required to left
		}
		val commissionMode = commissionShares.isNotEmpty()
		val powderWeight = if (commissionMode) POWDER_TIE_BREAK else 1.0
		val titaniumFamily = CommissionTracker.Ore.TITANIUM.family
		val titaniumLeft = oreCommissions.filter { it.ore == CommissionTracker.Ore.TITANIUM }.mapNotNull { it.left }.minOrNull()
		val waitForTitaniumClusters = config?.commissionsTitaniumWait != false
		/** The block's powder (Titanium drops none of its own, armor can add some); a commission counts on top. */
		fun valueOf(state: BlockState): Double = powderWeight * if (family(state) == titaniumFamily) titaniumPowder else HypixelOres.value(state)
		/** Commission share of [blocks] expected blocks of [family], each commission capped at the blocks it still needs. */
		fun commissionValue(family: String, blocks: Double): Double =
			commissionShares[family]?.sumOf { (perBlock, left) -> perBlock * min(blocks, left.toDouble()) } ?: 0.0
		/** Share per block of every commission on [family], uncapped; for the running rate. */
		fun commissionPerBlock(family: String): Double = commissionShares[family]?.sumOf { it.first } ?: 0.0
		val extraByFamily = HashMap<String, Double>()
		// Until the spread is known (Stats menu or measured breaks), a middling spread keeps the tiers from dominating.
		fun expectedExtra(family: String): Double =
			extraByFamily.getOrPut(family) { MiningSpreadFeature.expectedExtraBlocks(family) ?: DEFAULT_EXTRA_BLOCKS }
		val speedByFamily = HashMap<String, Double?>()
		fun speed(state: BlockState?): Double? = family(state)?.let { speedByFamily.getOrPut(it) { MiningSpreadFeature.miningSpeed(it) } }
		fun ticks(state: BlockState?): Int =
			HypixelOres.miningTicks(state?.let(HypixelOres::strength) ?: DEFAULT_STRENGTH, speed(state) ?: ASSUMED_MINING_SPEED)

		// Stay with the ore the player is mining: a Titanium block appearing in a Mithril vein is not a reason to switch.
		val miningFamily = MiningSpreadFeature.lastMinedFamily
		val mithrilFamily = CommissionTracker.Ore.MITHRIL.family
		/** What one Titanium block is worth: its armor powder plus its commission share. */
		val titaniumBlockValue = powderWeight * titaniumPowder + commissionPerBlock(titaniumFamily)
		// What a tick is worth elsewhere. Mithril: the measured powder rate (0.30 per tick, 0.16 blocks per tick) with the
		// commission share those blocks complete, plus the Titanium a Mithril break turns up while it is worth something.
		// Other ores: an average break of the ore mined last (its blocks with the expected spread over its mining ticks
		// plus the usual aiming and walking time).
		val runningRate = miningFamily?.takeIf { it != mithrilFamily }?.let { family ->
			val state = MiningSpreadFeature.lastMinedStates[family] ?: return@let null
			(1.0 + expectedExtra(family)) * (valueOf(state) + commissionPerBlock(family)) / (ticks(state) + NON_MINING_TICKS)
		} ?: (powderWeight * BASE_RATE + BASE_RATE / AVERAGE_MITHRIL_POWDER * commissionPerBlock(mithrilFamily) +
			TITANIUM_PER_BREAK * titaniumBlockValue / AVERAGE_BREAK_TICKS)
		// Mithril in the Dwarven Mines can turn into Titanium; while Titanium is worth something, every Mithril block
		// mined is worth that chance times what the Titanium gives once its own break time is paid.
		val titaniumSpawnValue = if (titaniumBlockValue > 0.0 && PickobulusHelperFeature.resolveMiningIsland() == IslandType.DWARVEN_MINES) {
			TITANIUM_PER_BREAK / MITHRIL_BLOCKS_PER_BREAK *
				max(0.0, titaniumBlockValue - runningRate * (ticks(Blocks.POLISHED_DIORITE.defaultBlockState()) + NON_MINING_TICKS))
		} else 0.0
		fun extraValue(family: String, blocks: Double): Double =
			commissionValue(family, blocks) + if (family == mithrilFamily) titaniumSpawnValue * blocks else 0.0
		lastRate = runningRate
		lastTitaniumPowder = titaniumPowder
		lastMode = if (commissionMode) "commissions" else "powder"
		val speedKnown = MiningSpreadFeature.miningSpeed(MiningSpreadFeature.lastMinedFamily) != null

		/** A face the player can hit: anything but a full collision block next to it (rails, torches and carpets are fine). */
		fun openFace(neighbour: BlockPos, inView: View): Boolean =
			inView.state(neighbour)?.let { !it.isCollisionShapeFullBlock(level, neighbour) } == true

		fun isTarget(pos: BlockPos, inView: View): Boolean {
			val state = inView.state(pos) ?: return false
			family(state) ?: return false
			if (toolPower != null && (HypixelOres.breakingPower(state) ?: 0) > toolPower) return false
			// Vanilla measures block reach to the nearest point of the block, not to its centre.
			if (AABB(pos).distanceToSqr(eye) > reach * reach) return false
			return FACES.any { (fx, fy, fz) -> openFace(pos.offset(fx, fy, fz), inView) }
		}

		/** Eligible spread targets ring by ring (see [MiningSpreadFeature.isEligible]), until [stopAfter] are found. */
		fun eligibleRings(center: BlockPos, inView: View, stopAfter: Int): List<List<BlockPos>> {
			val centerFamily = family(inView.state(center)) ?: return emptyList()
			val rings = ArrayList<List<BlockPos>>()
			var found = 0
			for (ring in 1..MiningSpreadFeature.MAX_SPREAD_RING) {
				if (found >= stopAfter) break
				val members = ArrayList<BlockPos>()
				for (dx in -ring..ring) for (dy in -1..1) for (dz in -ring..ring) {
					if (max(max(abs(dx), abs(dy)), abs(dz)) != ring || !MiningSpreadFeature.isEligible(dy, center.y, playerY)) continue
					val pos = center.offset(dx, dy, dz)
					if (family(inView.state(pos)) != centerFamily) continue
					// The spread itself only takes blocks with a face touching air.
					if (FACES.any { (fx, fy, fz) -> inView.isAir(pos.offset(fx, fy, fz)) }) members += pos
				}
				if (members.isNotEmpty()) {
					rings += members
					found += members.size
				}
			}
			return rings
		}

		/** Expected blocks and worth of breaking [pos]: the block itself plus the share of each ring the spread takes. */
		fun outcome(pos: BlockPos, inView: View, rings: List<List<BlockPos>>? = null): Outcome {
			val state = inView.state(pos) ?: return Outcome(0.0, 0.0)
			val extra = expectedExtra(family(state) ?: return Outcome(0.0, 0.0))
			var remaining = extra
			var blocks = 1.0
			var value = valueOf(state)
			for (ring in rings ?: eligibleRings(pos, inView, stopAfter = ceil(extra).toInt())) {
				if (remaining <= 0.0) break
				val chance = min(1.0, remaining / ring.size)
				blocks += chance * ring.size
				value += chance * ring.sumOf { member -> inView.state(member)?.let(::valueOf) ?: 0.0 }
				remaining -= ring.size
			}
			// The spread only takes the mined ore family, so every expected block counts for the same commissions.
			return Outcome(blocks, value + extraValue(family(state)!!, blocks))
		}

		/** The block and every neighbour the spread takes with at least even odds turn into bedrock. */
		fun simulateBreak(pos: BlockPos, inView: View): Set<BlockPos> {
			val state = inView.state(pos) ?: return setOf(pos)
			var remaining = expectedExtra(family(state) ?: return setOf(pos))
			val taken = HashSet<BlockPos>()
			taken += pos
			for (ring in eligibleRings(pos, inView, stopAfter = Int.MAX_VALUE)) {
				if (remaining <= 0.0) break
				if (remaining / ring.size >= SIMULATE_TAKEN_CHANCE) taken += ring
				remaining -= ring.size
			}
			return taken
		}

		fun direction(pos: BlockPos): Vec3 = Vec3.atCenterOf(pos).subtract(eye).normalize()
		fun angle(from: Vec3, to: Vec3): Double = acos(from.dot(to).coerceIn(-1.0, 1.0))
		/** Ticks one break takes, from mining to the next hit, fitted on the recorded gaps between breaks. */
		fun timeTicks(ticks: Int, distance: Double, turn: Double, visible: Double): Double =
			ticks + BREAK_OVERHEAD_TICKS + DISTANCE_TICKS_PER_BLOCK * distance +
				TURN_TICKS_PER_RADIAN * max(0.0, turn - FREE_TURN_RADIANS) + HIDDEN_TICKS * (1.0 - visible)
		fun gain(value: Double, time: Double): Double = value - runningRate * time

		// Share of the block that can be hit: open faces turned towards the eye, five rays each, weighted by facing.
		// Null once the ray budget of this update is spent, so searches stop instead of treating blocks as hidden.
		val visibilityCache = HashMap<BlockPos, Double>()
		var visibilityChecks = 0
		fun visibility(pos: BlockPos): Double? {
			visibilityCache[pos]?.let { return it }
			if (visibilityChecks >= MAX_VISIBILITY_CHECKS) return null
			visibilityChecks++
			val center = Vec3.atCenterOf(pos)
			var area = 0.0
			for ((fx, fy, fz) in FACES) {
				val neighbourPos = pos.offset(fx, fy, fz)
				if (level.getBlockState(neighbourPos).isCollisionShapeFullBlock(level, neighbourPos)) continue
				val toEye = eye.subtract(center.add(fx * 0.5, fy * 0.5, fz * 0.5))
				val facing = (fx * toEye.x + fy * toEye.y + fz * toEye.z) / toEye.length().coerceAtLeast(1.0e-6)
				if (facing <= 0.0) continue
				var hits = 0
				for ((u, v) in FACE_SAMPLES) {
					val point = when {
						fx != 0 -> center.add(fx * FACE_POINT_OFFSET, u, v)
						fy != 0 -> center.add(u, fy * FACE_POINT_OFFSET, v)
						else -> center.add(u, v, fz * FACE_POINT_OFFSET)
					}
					if (point.distanceToSqr(eye) > reach * reach) continue
					val hit = level.clip(ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
					if (hit.type == HitResult.Type.BLOCK && hit.blockPos == pos) hits++
				}
				area += hits.toDouble() / FACE_SAMPLES.size * facing
			}
			return min(area, 1.0).also { visibilityCache[pos] = it }
		}

		travel = null
		titaniumLeft?.let { left ->
			// Nearest Titanium worth the walk: with waiting on, one break should take a pair unless only one is missing
			// (clusters do not grow by waiting). In reach the normal pick takes any Titanium, lone ones included.
			val target = if (!waitForTitaniumClusters || left <= 1) 1 else TITANIUM_MIN_CLUSTER
			val extra = expectedExtra(titaniumFamily)
			CommissionsFeature.titaniumBlocks(level).asSequence()
				.map { pos ->
					// The spread's rings with |dy| ≤ 1; the floor rule is left out, the player will stand somewhere else.
					var neighbours = 0
					val ring = MiningSpreadFeature.MAX_SPREAD_RING
					for (dx in -ring..ring) for (dy in -1..1) for (dz in -ring..ring) {
						if (dx == 0 && dy == 0 && dz == 0) continue
						val other = pos.offset(dx, dy, dz)
						if (HypixelOres.family(level.getBlockState(other)) == titaniumFamily &&
							FACES.any { (fx, fy, fz) -> level.getBlockState(other.offset(fx, fy, fz)).isAir }) neighbours++
					}
					pos to 1.0 + min(extra, neighbours.toDouble())
				}
				.filter { (_, blocks) -> target <= 1 || blocks + TITANIUM_CLUSTER_SLACK >= target }
				.minByOrNull { (pos, _) -> pos.distSqr(player.blockPosition()) }
				?.takeIf { (pos, _) -> AABB(pos).distanceToSqr(eye) > reach * reach }
				?.let { (pos, blocks) ->
					travel = pos
					travelLabel = "Go · Titanium ×${"%.0f".format(blocks)} · ${Vec3.atCenterOf(pos).distanceTo(eye).toInt()}m"
				}
		}

		val hit = client.hitResult as? BlockHitResult
		val attacked = hit?.takeIf { client.options.keyAttack.isDown && it.type == HitResult.Type.BLOCK }?.blockPos?.immutable()
		// The block the crosshair is on stays valid even if no sample ray reaches it.
		fun valid(pick: Pick?): Boolean = pick != null && view.state(pick.pos) == pick.state &&
			(pick.pos == attacked || (isTarget(pick.pos, view) && (visibility(pick.pos) ?: 1.0) > 0.0))
		val current = best
		val next = followUp
		// Checked before any search, so the ray budget cannot run out on them.
		val currentValid = valid(current)
		val nextValid = valid(next)

		val candidates by lazy {
			val found = ArrayList<Candidate>()
			for (dx in -REACH_RADIUS..REACH_RADIUS) for (dy in -REACH_RADIUS..REACH_RADIUS) for (dz in -REACH_RADIUS..REACH_RADIUS) {
				val pos = origin.offset(dx, dy, dz)
				if (!isTarget(pos, view)) continue
				val state = view.state(pos)!!
				val rings = eligibleRings(pos, view, stopAfter = Int.MAX_VALUE)
				// Bedrock from an earlier break can push the spread out to better blocks further away, so the bound
				// assumes every expected extra block is the best eligible one.
				val bestMember = rings.maxOfOrNull { ring -> ring.maxOf { view.state(it)?.let(::valueOf) ?: 0.0 } } ?: 0.0
				val extra = expectedExtra(family(state)!!)
				val bound = valueOf(state) + extra * bestMember + extraValue(family(state)!!, 1.0 + extra)
				found += Candidate(pos, state, outcome(pos, view, rings), ticks(state), direction(pos), Vec3.atCenterOf(pos).distanceTo(eye), bound)
			}
			// Titanium is only worth anything through a commission or armor powder. Then the gain decides, lone blocks
			// included: the recordings show clusters do not grow by waiting, and a commission's Titanium is worth far more
			// than the Mining Spread a lone block wastes.
			val usable = found.filter { candidate -> family(candidate.state) != titaniumFamily || titaniumLeft != null || titaniumPowder > 0.0 }
			val sameFamily = usable.filter { family(it.state) == miningFamily || family(it.state) == titaniumFamily }
			if (miningFamily != null && sameFamily.isNotEmpty()) sameFamily else usable
		}
		/** Candidates by the highest gain they could reach aimed from [from] (fully visible), best first. */
		fun ranked(from: Vec3, value: (Candidate) -> Double): List<Pair<Candidate, Double>> = candidates
			.map { it to gain(value(it), timeTicks(it.ticks, it.distance, angle(from, it.direction), 1.0)) }
			.sortedByDescending { it.second }

		/** The best visible follow-up once [first] and its likely spread are bedrock, aimed from [first]. */
		fun followUpFor(first: BlockPos): Pick? {
			val after = View(simulateBreak(first, view))
			val from = direction(first)
			var bestPick: Pick? = null
			// Gains can be negative (the running rate is an average), so any visible block can be the follow-up.
			for ((candidate, upper) in ranked(from) { it.boundValue }) {
				if (bestPick != null && upper <= bestPick.score) break
				if (candidate.pos == first || after.isBedrock(candidate.pos) || !isTarget(candidate.pos, after)) continue
				val visible = visibility(candidate.pos) ?: break
				if (visible <= 0.0) continue
				val result = outcome(candidate.pos, after)
				val score = gain(result.value, timeTicks(candidate.ticks, candidate.distance, angle(from, candidate.direction), visible))
				if (bestPick == null || score > bestPick.score) bestPick = Pick(candidate.pos, candidate.state, result.blocks, candidate.ticks, score)
			}
			return bestPick
		}

		/** [follow] stays the follow-up of [first] when the predicted spread of [first] leaves it standing; rescored from [first]. */
		fun keptFollowUp(first: BlockPos, follow: Pick?, followValid: Boolean): Pick? {
			if (follow == null || follow.pos == first || !followValid) return null
			val after = View(simulateBreak(first, view))
			if (after.isBedrock(follow.pos) || !isTarget(follow.pos, after)) return null
			val result = outcome(follow.pos, after)
			val ticks = ticks(follow.state)
			val distance = Vec3.atCenterOf(follow.pos).distanceTo(eye)
			val score = gain(result.value, timeTicks(ticks, distance, angle(direction(first), direction(follow.pos)), visibility(follow.pos) ?: 1.0))
			return follow.copy(expectedBlocks = result.blocks, ticks = ticks, score = score)
		}
		fun refreshed(pick: Pick): Pick = pick.copy(expectedBlocks = outcome(pick.pos, view).blocks, ticks = ticks(pick.state))
		fun publish(nextPick: Pick, follow: Pick?, state: String) {
			best = nextPick
			followUp = follow
			// Labels and open faces are worked out here, not per frame.
			bestFaces = XclipsenWorldRenderUtils.openFaceMask(level, nextPick.pos)
			followUpFaces = follow?.let { XclipsenWorldRenderUtils.openFaceMask(level, it.pos) } ?: 0
			bestLabel = "Next · ${label(nextPick, speedKnown)}"
			followUpLabel = follow?.let { "Then · ${label(it, speedKnown)}" }.orEmpty()
			lastState = state
		}
		/** While holding a pick without a follow-up, look for one only every few updates instead of on every one. */
		fun followUpWhileHolding(first: BlockPos): Pick? {
			if (followUpRetries > 0) {
				followUpRetries--
				return null
			}
			return followUpFor(first).also { if (it == null) followUpRetries = FOLLOW_UP_RETRY_UPDATES }
		}

		if (current != null && next != null && attacked == next.pos && nextValid) {
			// Starting on the follow-up first just swaps the two.
			followUpRetries = 0
			publish(refreshed(next), keptFollowUp(next.pos, current, currentValid) ?: followUpFor(next.pos), "follow-up taken first")
			lockPlayerPos = player.position()
			return
		}
		val stayedNear = lockPlayerPos?.let { player.position().distanceTo(it) <= MOVE_UNLOCK_DISTANCE } == true || attacked == current?.pos
		if (stayedNear && current != null) {
			if (currentValid) {
				publish(refreshed(current), keptFollowUp(current.pos, next, nextValid) ?: followUpWhileHolding(current.pos), "holding ${current.pos.toShortString()}")
				return
			}
			// The marked block was mined (or changed); the follow-up moves up when the break left it standing.
			if (next != null && nextValid) {
				followUpRetries = 0
				publish(refreshed(next), followUpFor(next.pos), "follow-up moved up")
				lockPlayerPos = player.position()
				return
			}
		}

		if (candidates.isEmpty()) return clear("no ore in reach", keepTravel = true)
		followUpRetries = 0
		var chosen: Candidate? = null
		var chosenScore = Double.NEGATIVE_INFINITY
		var evaluated = 0
		val searched = ArrayList<List<Any>>(MAX_EVALUATED)
		for ((candidate, upper) in ranked(look) { it.outcome.value }) {
			// Exact pruning: no later candidate can beat the best score found so far.
			if ((chosen != null && upper <= chosenScore) || evaluated >= MAX_EVALUATED) break
			val visible = visibility(candidate.pos) ?: break
			if (visible <= 0.0) continue
			evaluated++
			val turn = angle(look, candidate.direction)
			val score = gain(candidate.outcome.value, timeTicks(candidate.ticks, candidate.distance, turn, visible))
			searched += listOf(
				candidate.pos.x, candidate.pos.y, candidate.pos.z, rounded(score), rounded(candidate.outcome.value), candidate.ticks,
				Math.round(Math.toDegrees(turn)), rounded(candidate.distance), rounded(visible),
			)
			if (score > chosenScore) {
				chosen = candidate
				chosenScore = score
			}
		}
		lastSearched = searched.sortedByDescending { it[3] as Double }
		lastSearchAtMs = System.currentTimeMillis()
		val winner = chosen ?: return clear("no visible ore", keepTravel = true)
		// A still valid pick (the player walked a little) only gives way to a clearly better block.
		if (current != null && currentValid && current.pos != winner.pos) {
			val held = candidates.firstOrNull { it.pos == current.pos }
			if (held != null) {
				val heldScore = gain(held.outcome.value, timeTicks(held.ticks, held.distance, angle(look, held.direction), visibility(held.pos) ?: 1.0))
				if (heldScore >= chosenScore - KEEP_MARGIN_TICKS * runningRate) {
					publish(refreshed(current), keptFollowUp(current.pos, next, nextValid) ?: followUpFor(current.pos), "kept after moving")
					lockPlayerPos = player.position()
					return
				}
			}
		}
		// The follow-up is planned for the winner only, after the search, so it cannot use up the search's ray budget.
		val follow = followUpFor(winner.pos)
		publish(Pick(winner.pos, winner.state, winner.outcome.blocks, winner.ticks, chosenScore), follow, "recommending ${"%.1f".format(winner.outcome.blocks)} blocks")
		lockPlayerPos = player.position()
		lastScoreParts = "value=${"%.2f".format(winner.outcome.value)}, ticks=${winner.ticks}, vis=${"%.2f".format(visibilityCache[winner.pos] ?: 0.0)}, " +
			"turn=${"%.0f".format(Math.toDegrees(angle(look, winner.direction)))}°, dist=${"%.1f".format(winner.distance)}, follow=${"%.3f".format(follow?.score ?: 0.0)}, " +
			"score=${"%.3f".format(chosenScore)}, rate=${"%.2f".format(runningRate)}, speed=${speed(winner.state)?.toInt() ?: "unknown"}, candidates=${candidates.size}, " +
			"evaluated=$evaluated, visibilityChecks=$visibilityChecks"
	}

	fun render(context: LevelRenderContext) {
		renderTravel(context)
		val first = best ?: return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val follow = followUp?.takeIf { config.miningSpreadAdvisorFollowUp }
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)
		val lineLayer = XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble())
		// Visible Faces mode tints only the open faces with depth testing, so just the part in sight is coloured.
		val faceMode = config.miningSpreadAdvisorFaceOverlay
		val fillLayer = if (faceMode) RenderTypes.debugFilledBox() else XclipsenRenderLayers.getXrayFill()
		val fill = consumers.getBuffer(fillLayer)
		val lines = consumers.getBuffer(lineLayer)
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		fun mark(pos: BlockPos, faces: Int, color: Int, fillAlpha: Float, faceAlpha: Float) {
			val channels = ClientColor.rgbFloatChannels(color)
			if (faceMode) {
				XclipsenWorldRenderUtils.drawFaceOverlay(matrices.last(), fill, pos, faces, channels.red, channels.green, channels.blue, faceAlpha)
				return
			}
			val bounds = AABB(pos).inflate(BOX_INFLATE)
			XclipsenWorldRenderUtils.drawFilledBox(
				matrices.last(), fill, bounds.minX.toFloat(), bounds.minY.toFloat(), bounds.minZ.toFloat(), bounds.maxX.toFloat(), bounds.maxY.toFloat(), bounds.maxZ.toFloat(),
				channels.red, channels.green, channels.blue, fillAlpha,
			)
			XclipsenWorldRenderUtils.drawBox(matrices.last(), lines, bounds, channels.red, channels.green, channels.blue, 1.0f, LINE_WIDTH)
		}
		follow?.let { mark(it.pos, followUpFaces, NEXT_COLOR, NEXT_FILL_ALPHA, FOLLOW_UP_FACE_ALPHA) }
		mark(first.pos, bestFaces, BEST_COLOR, BEST_FILL_ALPHA, BEST_FACE_ALPHA)
		if (config.miningSpreadAdvisorTracer) {
			// Tracer from just in front of the crosshair to the next block, so it can be found when it is off screen.
			val tracerStart = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, TRACER_START_OFFSET)
			val tracerChannels = ClientColor.rgbFloatChannels(BEST_COLOR)
			XclipsenWorldRenderUtils.drawLine(matrices.last(), lines, tracerStart, Vec3.atCenterOf(first.pos), tracerChannels.red, tracerChannels.green, tracerChannels.blue, TRACER_ALPHA, LINE_WIDTH)
			// A second leg from the next block to the follow-up shows the planned order.
			follow?.let {
				val followChannels = ClientColor.rgbFloatChannels(NEXT_COLOR)
				XclipsenWorldRenderUtils.drawLine(matrices.last(), lines, Vec3.atCenterOf(first.pos), Vec3.atCenterOf(it.pos), followChannels.red, followChannels.green, followChannels.blue, TRACER_ALPHA, LINE_WIDTH)
			}
		}
		matrices.popPose()
		XclipsenWorldRenderUtils.drawWorldLabel(context, bestLabel, Vec3.atCenterOf(first.pos).add(0.0, LABEL_HEIGHT, 0.0), color = LABEL_COLOR)
		follow?.let { XclipsenWorldRenderUtils.drawWorldLabel(context, followUpLabel, Vec3.atCenterOf(it.pos).add(0.0, LABEL_HEIGHT, 0.0), color = NEXT_LABEL_COLOR) }
	}

	/** The walk-to Titanium cluster: a box through walls, a tracer from the crosshair and "Go · Titanium ×3 · 12m". */
	private fun renderTravel(context: LevelRenderContext) {
		val target = travel ?: return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers2.begin(context)
		val lineLayer = XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble())
		val lines = consumers.getBuffer(lineLayer)
		val channels = ClientColor.rgbFloatChannels(TRAVEL_COLOR)
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		XclipsenWorldRenderUtils.drawBox(matrices.last(), lines, AABB(target).inflate(BOX_INFLATE), channels.red, channels.green, channels.blue, 1.0f, LINE_WIDTH)
		val tracerStart = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, TRACER_START_OFFSET)
		XclipsenWorldRenderUtils.drawLine(matrices.last(), lines, tracerStart, Vec3.atCenterOf(target), channels.red, channels.green, channels.blue, TRACER_ALPHA, LINE_WIDTH)
		matrices.popPose()
		XclipsenWorldRenderUtils.drawWorldLabel(context, travelLabel, Vec3.atCenterOf(target).add(0.0, LABEL_HEIGHT, 0.0), color = TRAVEL_LABEL_COLOR)
	}

	/** "3.6" expected blocks, plus "· 8t" when the Mining Speed is known. */
	private fun label(pick: Pick, showTicks: Boolean): String =
		"%.1f".format(pick.expectedBlocks) + (pick.ticks?.takeIf { showTicks }?.let { " · ${it}t" } ?: "")

	/** Drops the picks; [keepTravel] keeps a walk-to Titanium target found in the same update (no ore in reach). */
	fun clear(reason: String, keepTravel: Boolean = false) {
		if (!keepTravel) travel = null
		best = null
		followUp = null
		lockPlayerPos = null
		followUpRetries = 0
		lastScoreParts = "none"
		lastSearched = emptyList()
		lastState = reason
	}

	/** The marked blocks for the Mining Spread recorder, so recorded breaks show whether the player followed them. */
	fun recordInfo(): Map<String, Any?>? {
		val pick = best ?: return null
		return linkedMapOf(
			"next" to listOf(pick.pos.x, pick.pos.y, pick.pos.z),
			"score" to Math.round(pick.score * 1000.0) / 1000.0,
			"blocks" to Math.round(pick.expectedBlocks * 100.0) / 100.0,
			"then" to followUp?.pos?.let { listOf(it.x, it.y, it.z) },
			"go" to travel?.let { listOf(it.x, it.y, it.z) },
			"mode" to lastMode,
			"rate" to Math.round(lastRate * 1000.0) / 1000.0,
			"titaniumPowder" to lastTitaniumPowder,
			"searchAgeMs" to System.currentTimeMillis() - lastSearchAtMs,
			"searched" to lastSearched,
		)
	}

	private fun rounded(value: Double): Double = Math.round(value * 1000.0) / 1000.0

	/** "Titanium drops +10 ᠅ Mithril Powder" on worn armor (the Dimensional reforge), summed over the pieces. */
	private fun titaniumPowder(player: net.minecraft.world.entity.player.Player): Double = ARMOR_SLOTS.sumOf { slot ->
		player.getItemBySlot(slot).get(DataComponents.LORE)?.lines()?.firstNotNullOfOrNull { line ->
			TITANIUM_POWDER_PATTERN.find(ChatFormatting.stripFormatting(line.string).orEmpty())?.groupValues?.get(1)?.toDoubleOrNull()
		} ?: 0.0
	}.coerceAtMost(MAX_TITANIUM_POWDER)

	fun statusLine(): String =
		"$lastState, goal=$lastMode, score=($lastScoreParts), titaniumPowder=${"%.0f".format(lastTitaniumPowder)}, family=${MiningSpreadFeature.lastMinedFamily ?: "any"}, " +
			"best=${best?.pos?.toShortString() ?: "none"}, then=${followUp?.pos?.toShortString() ?: "none"}"

	/** The snapshot with simulated bedrock on top. */
	private class View(val bedrock: Set<BlockPos> = emptySet()) {
		fun state(pos: BlockPos): BlockState? = if (pos in bedrock) Blocks.BEDROCK.defaultBlockState() else snapshotState(pos)

		fun isBedrock(pos: BlockPos): Boolean = pos in bedrock

		fun isAir(pos: BlockPos): Boolean = state(pos)?.isAir == true
	}

	private fun takeSnapshot(origin: BlockPos, stateAt: (BlockPos) -> BlockState) {
		snapshotOrigin = origin
		val cursor = BlockPos.MutableBlockPos()
		var index = 0
		for (dx in -SNAPSHOT_RADIUS..SNAPSHOT_RADIUS) for (dy in -SNAPSHOT_RADIUS..SNAPSHOT_RADIUS) for (dz in -SNAPSHOT_RADIUS..SNAPSHOT_RADIUS) {
			snapshot[index++] = stateAt(cursor.set(origin.x + dx, origin.y + dy, origin.z + dz))
		}
	}

	private fun snapshotState(pos: BlockPos): BlockState? {
		val dx = pos.x - snapshotOrigin.x + SNAPSHOT_RADIUS
		val dy = pos.y - snapshotOrigin.y + SNAPSHOT_RADIUS
		val dz = pos.z - snapshotOrigin.z + SNAPSHOT_RADIUS
		if (dx !in 0 until SNAPSHOT_SIDE || dy !in 0 until SNAPSHOT_SIDE || dz !in 0 until SNAPSHOT_SIDE) return null
		return snapshot[(dx * SNAPSHOT_SIDE + dy) * SNAPSHOT_SIDE + dz]
	}

	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	private const val NO_FAMILY = ""
	/** Covers the block reach plus the spread rings and their faces around a block at the edge of reach. */
	private const val REACH_RADIUS = 6
	private const val SNAPSHOT_RADIUS = REACH_RADIUS + MiningSpreadFeature.MAX_SPREAD_RING + 1
	private const val SNAPSHOT_SIDE = SNAPSHOT_RADIUS * 2 + 1
	/** Time model, least-squares fit on 4,000 recorded break-to-break gaps (cross-validated by session). */
	private const val BREAK_OVERHEAD_TICKS = 3.1
	private const val DISTANCE_TICKS_PER_BLOCK = 1.2
	/** Turning costs little up to about 30°, then about 10.8 ticks per radian. */
	private const val FREE_TURN_RADIANS = 0.5
	private const val TURN_TICKS_PER_RADIAN = 10.8
	/** Extra ticks for a block that can barely be seen; a hidden block is harder to hit, not worth less. */
	private const val HIDDEN_TICKS = 4.7
	/** Mithril Powder per tick while mining without commissions (0.29–0.34 measured, short walks included). */
	private const val BASE_RATE = 0.30
	/** Mithril Powder of an average mined Mithril block (6.6 per break over 3.5 blocks), to turn the rate into blocks. */
	private const val AVERAGE_MITHRIL_POWDER = 1.9
	/** Titanium a Mithril break turns up (0.15–0.25 measured) and the ticks of an average break, for the rate. */
	private const val TITANIUM_PER_BREAK = 0.15
	private const val AVERAGE_BREAK_TICKS = 20.0
	/** A still valid pick is kept unless the new best gains more than about two ticks' worth more. */
	private const val KEEP_MARGIN_TICKS = 2.0
	/** Mining time scale before any Mining Speed is known; only the order between blocks matters then. */
	private const val ASSUMED_MINING_SPEED = 3000.0
	private const val DEFAULT_STRENGTH = 500
	/** Expected extra blocks before the spread is known. */
	private const val DEFAULT_EXTRA_BLOCKS = 1.5
	private const val FOLLOW_UP_RETRY_UPDATES = 4
	/** Ticks of a break apart from mining (aiming, walking, the overhead): an average Mithril break takes about 20. */
	private const val NON_MINING_TICKS = 12.0
	private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
	private val TITANIUM_POWDER_PATTERN = Regex("""Titanium drops \+(\d{1,4})\D{0,4}Mithril Powder""")
	private const val MAX_TITANIUM_POWDER = 1000.0
	/** A whole commission in commission mode; a block is worth its share of it. */
	private const val COMMISSION_UNITS = 100.0
	/** Powder per unit of commission progress in commission mode: enough to break ties, never to beat a counted block. */
	private const val POWDER_TIE_BREAK = 0.01
	/** Blocks of an average Mithril break, the mined one plus its spread. */
	private const val MITHRIL_BLOCKS_PER_BREAK = 3.5
	/** Titanium blocks a single break should take (a pair) before the advisor sends the player there with waiting on. */
	private const val TITANIUM_MIN_CLUSTER = 2
	/** Expected blocks just under the target still count, e.g. 2.6 of 3 when the third is likely but not certain. */
	private const val TITANIUM_CLUSTER_SLACK = 0.5
	private const val MAX_EVALUATED = 16
	private const val MAX_VISIBILITY_CHECKS = 48
	/** Ray targets per face: its centre and four points towards the corners. */
	private val FACE_SAMPLES = listOf(0.0 to 0.0, 0.3 to 0.3, 0.3 to -0.3, -0.3 to 0.3, -0.3 to -0.3)
	/** Walking further than this from where the recommendation was made picks a new one. */
	private const val MOVE_UNLOCK_DISTANCE = 2.0
	/** Aims just inside each face, so the ray ends in the block itself and not in the neighbour beside it. */
	private const val FACE_POINT_OFFSET = 0.49
	private const val SIMULATE_TAKEN_CHANCE = 0.5
	private const val LINE_WIDTH = 2.5f
	private const val TRACER_START_OFFSET = 2.0
	private const val TRACER_ALPHA = 0.85f
	private const val BOX_INFLATE = 0.004
	private const val LABEL_HEIGHT = 0.85
	private const val BEST_FILL_ALPHA = 0.32f
	private const val NEXT_FILL_ALPHA = 0.12f
	/** Visible Faces fills the faces solidly; the follow-up stays a little lighter so the order is clear. */
	private const val BEST_FACE_ALPHA = 0.92f
	private const val FOLLOW_UP_FACE_ALPHA = 0.7f

	// Feature-local colours: green for the block to mine now, a cooler teal for the planned follow-up, so both stay
	// distinct from the yellow-to-red spread preview drawn around them.
	private const val BEST_COLOR = 0x3DFF6E
	private const val NEXT_COLOR = 0x2FB3A3
	// Gold for a Titanium cluster to walk to, apart from the green/teal picks in reach.
	private const val TRAVEL_COLOR = 0xFFC83D
	private const val TRAVEL_LABEL_COLOR = 0xFFFFC83D.toInt()
	private const val LABEL_COLOR = 0xFF3DFF6E.toInt()
	private const val NEXT_LABEL_COLOR = 0xFF2FB3A3.toInt()
}
