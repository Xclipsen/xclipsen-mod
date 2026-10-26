package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Recommends which ore block to mine next for the most blocks per break, using the Mining Spread rule from the
 * recordings. Mined blocks turn into bedrock, and bedrock does not expose a neighbour, so every break uses up spread
 * targets around it; the advisor therefore also plays one break ahead and prefers a block that leaves a good follow-up
 * in reach. Among blocks that are about as good as the best one, the one closest to the crosshair wins, so the
 * recommendation follows where the player is already looking. Works on a snapshot of the blocks around the player
 * taken every few ticks.
 */
object MiningSpreadAdvisor {
	/** [state] is the block when it was picked; any change there (mined, or Mithril replaced by Titanium) ends the pick. */
	data class Pick(val pos: BlockPos, val state: BlockState, val expectedBlocks: Double)

	private var best: Pick? = null
	private var followUp: Pick? = null
	private var lastState = "idle"
	/** Where the player stood when the current recommendation was chosen. */
	private var lockPlayerPos: Vec3? = null

	// Snapshot of the cube around the player; positions outside count as solid, unminable blocks.
	private var snapshotOrigin = BlockPos.ZERO
	private var snapshot: Array<BlockState> = emptyArray()

	/**
	 * Keeps a recommendation steady: the marked block stays until it is mined or changes (then the follow-up moves up),
	 * the player walks away, or the block stops being reachable and visible. Only then is a new block chosen. Mining
	 * the follow-up first swaps the two; mining any other block leaves the recommendation as it is.
	 */
	fun update(client: Minecraft) {
		val level = client.level ?: return clear("no world")
		val player = client.player ?: return clear("no player")
		if (!HypixelOres.isMiningTool(player.mainHandItem)) return clear("no mining tool in hand")
		val origin = player.blockPosition()
		takeSnapshot(origin) { level.getBlockState(it) }
		val eye = player.eyePosition
		val look = player.lookAngle
		val reach = player.blockInteractionRange()
		// Larger is closer to the crosshair: the cosine between the look direction and the direction to the block.
		fun aim(pos: BlockPos): Double = Vec3.atCenterOf(pos).subtract(eye).normalize().dot(look)
		// A block counts as visible when a ray from the eye reaches one of its open faces without hitting anything first.
		// Mining turns blocks into bedrock, which blocks sight just like ore, so this also holds for the follow-up.
		val visibility = HashMap<BlockPos, Boolean>()
		fun visible(pos: BlockPos): Boolean = visibility.getOrPut(pos) {
			FACES.any { (fx, fy, fz) ->
				if (!level.getBlockState(pos.offset(fx, fy, fz)).isAir) return@any false
				val target = Vec3.atCenterOf(pos).add(fx * FACE_POINT_OFFSET, fy * FACE_POINT_OFFSET, fz * FACE_POINT_OFFSET)
				if (target.distanceToSqr(eye) > reach * reach) return@any false
				val hit = level.clip(ClipContext(eye, target, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
				hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
			}
		}
		val playerY = player.y
		val view = View()
		// Stay with the ore the player is mining: a Titanium block appearing in a Mithril vein is not a reason to switch.
		val miningFamily = MiningSpreadFeature.lastMinedFamily
		val candidates by lazy {
			val found = ArrayList<Pair<BlockPos, Double>>()
			for (dx in -REACH_RADIUS..REACH_RADIUS) for (dy in -REACH_RADIUS..REACH_RADIUS) for (dz in -REACH_RADIUS..REACH_RADIUS) {
				val pos = origin.offset(dx, dy, dz)
				if (isTarget(pos, view, eye, reach)) found += pos to expectedBlocks(pos, view, playerY)
			}
			val sameFamily = found.filter { (pos, _) -> view.state(pos)?.let(HypixelOres::spreadFamily) == miningFamily }
			if (miningFamily != null && sameFamily.isNotEmpty()) sameFamily else found
		}
		fun valid(pick: Pick?): Boolean =
			pick != null && view.state(pick.pos) == pick.state && isTarget(pick.pos, view, eye, reach) && visible(pick.pos)
		fun pickAt(pos: BlockPos, expected: Double): Pick = Pick(pos, view.state(pos) ?: Blocks.AIR.defaultBlockState(), expected)
		fun refreshed(pick: Pick): Pick = pick.copy(expectedBlocks = expectedBlocks(pick.pos, view, playerY))
		/** The best visible block once [first] and its likely spread have turned into bedrock. */
		fun followUpFor(first: BlockPos): Pick? {
			val after = View(simulateBreak(first, view, playerY))
			val options = candidates.asSequence()
				.map { it.first }
				.filter { it != first && !after.isBedrock(it) && isTarget(it, after, eye, reach) }
				.map { it to expectedBlocks(it, after, playerY) }
				.toList()
			val bestNext = options.maxOfOrNull { it.second } ?: return null
			val (near, rest) = options.partition { it.second >= bestNext - NEAR_BEST_TOLERANCE }
			return (near.sortedByDescending { aim(it.first) } + rest.sortedByDescending { it.second })
				.take(MAX_RAYCASTS)
				.firstOrNull { visible(it.first) }
				?.let { pickAt(it.first, it.second) }
		}

		val hit = client.hitResult as? BlockHitResult
		val attacked = hit?.takeIf { client.options.keyAttack.isDown && it.type == HitResult.Type.BLOCK }?.blockPos?.immutable()
		val attackedOre = attacked?.takeIf { HypixelOres.spreadFamily(level.getBlockState(it)) != null }

		val current = best
		val next = followUp
		if (current != null && next != null && attackedOre == next.pos && valid(next)) {
			// Starting on the follow-up first just swaps the order.
			best = refreshed(next)
			followUp = followUpFor(next.pos)
			lastState = "follow-up taken first"
			return
		}

		val stayedNear = lockPlayerPos?.let { player.position().distanceTo(it) <= MOVE_UNLOCK_DISTANCE } == true
		if (stayedNear && current != null) {
			if (valid(current)) {
				best = refreshed(current)
				followUp = next?.takeIf { it.pos != current.pos && valid(it) }?.let(::refreshed) ?: followUpFor(current.pos)
				lastState = "holding ${current.pos.toShortString()}"
				return
			}
			// The marked block was mined (or changed); the follow-up moves up when it is still good.
			if (valid(next)) {
				best = refreshed(next!!)
				followUp = followUpFor(next.pos)
				lastState = "follow-up moved up"
				return
			}
		}

		if (candidates.isEmpty()) return clear("no ore in reach")
		val bestNow = candidates.maxOf { it.second }
		// Play one break ahead for the strong candidates nearest the crosshair: their likely spread turns into bedrock first.
		val shortlist = candidates.filter { it.second >= bestNow - NEAR_BEST_TOLERANCE }.sortedByDescending { aim(it.first) }.take(LOOKAHEAD_CANDIDATES)
		val scored = shortlist.map { (pos, now) ->
			val after = followUpFor(pos)
			Triple(pickAt(pos, now), after, now + FOLLOW_UP_WEIGHT * (after?.expectedBlocks ?: 0.0))
		}
		val bestTotal = scored.maxOf { it.third }
		// Closest to the crosshair among the near-best, and only a block the crosshair can actually reach from here.
		val ordered = scored.filter { it.third >= bestTotal - NEAR_BEST_TOLERANCE }.sortedByDescending { aim(it.first.pos) } +
			scored.filter { it.third < bestTotal - NEAR_BEST_TOLERANCE }.sortedByDescending { it.third }
		val chosen = ordered.take(MAX_RAYCASTS).firstOrNull { (pick, _, _) -> visible(pick.pos) } ?: return clear("no visible ore")
		best = chosen.first
		followUp = chosen.second
		lockPlayerPos = player.position()
		lastState = "recommending ${"%.1f".format(chosen.first.expectedBlocks)} blocks"
	}

	fun render(context: LevelRenderContext) {
		val first = best ?: return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = context.bufferSource()
		val lineLayer = XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble())
		val fillLayer = XclipsenRenderLayers.getXrayFill()
		val fill = consumers.getBuffer(fillLayer)
		val lines = consumers.getBuffer(lineLayer)
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		fun box(pos: BlockPos, color: Int, fillAlpha: Float) {
			val channels = ClientColor.rgbFloatChannels(color)
			val bounds = AABB(pos).inflate(BOX_INFLATE)
			XclipsenWorldRenderUtils.drawFilledBox(
				matrices.last(), fill, bounds.minX.toFloat(), bounds.minY.toFloat(), bounds.minZ.toFloat(), bounds.maxX.toFloat(), bounds.maxY.toFloat(), bounds.maxZ.toFloat(),
				channels.red, channels.green, channels.blue, fillAlpha,
			)
			XclipsenWorldRenderUtils.drawBox(matrices.last(), lines, bounds, channels.red, channels.green, channels.blue, 1.0f, LINE_WIDTH)
		}
		followUp?.let { box(it.pos, NEXT_COLOR, NEXT_FILL_ALPHA) }
		box(first.pos, BEST_COLOR, BEST_FILL_ALPHA)
		// Tracer from just in front of the crosshair to the next block, so it can be found when it is off screen.
		val tracerStart = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, TRACER_START_OFFSET)
		val tracerChannels = ClientColor.rgbFloatChannels(BEST_COLOR)
		XclipsenWorldRenderUtils.drawLine(matrices.last(), lines, tracerStart, Vec3.atCenterOf(first.pos), tracerChannels.red, tracerChannels.green, tracerChannels.blue, TRACER_ALPHA, LINE_WIDTH)
		// A second leg from the next block to the follow-up shows the planned order.
		followUp?.let {
			val followChannels = ClientColor.rgbFloatChannels(NEXT_COLOR)
			XclipsenWorldRenderUtils.drawLine(matrices.last(), lines, Vec3.atCenterOf(first.pos), Vec3.atCenterOf(it.pos), followChannels.red, followChannels.green, followChannels.blue, TRACER_ALPHA, LINE_WIDTH)
		}
		consumers.endBatch(fillLayer)
		consumers.endBatch(lineLayer)
		matrices.popPose()
		XclipsenWorldRenderUtils.drawWorldLabel(context, "Next · ${"%.1f".format(first.expectedBlocks)}", Vec3.atCenterOf(first.pos).add(0.0, LABEL_HEIGHT, 0.0), color = LABEL_COLOR)
		followUp?.let { XclipsenWorldRenderUtils.drawWorldLabel(context, "Then", Vec3.atCenterOf(it.pos).add(0.0, LABEL_HEIGHT, 0.0), color = NEXT_LABEL_COLOR) }
	}

	fun clear(reason: String) {
		best = null
		followUp = null
		lockPlayerPos = null
		lastState = reason
	}

	fun statusLine(): String = "${lastState}, family=${MiningSpreadFeature.lastMinedFamily ?: "any"}, best=${best?.pos?.toShortString() ?: "none"}, then=${followUp?.pos?.toShortString() ?: "none"}"

	/** The snapshot with simulated bedrock on top. */
	private class View(val bedrock: Set<BlockPos> = emptySet()) {
		fun state(pos: BlockPos): BlockState? = if (pos in bedrock) Blocks.BEDROCK.defaultBlockState() else snapshotState(pos)

		fun isBedrock(pos: BlockPos): Boolean = pos in bedrock

		fun isAir(pos: BlockPos): Boolean = state(pos)?.isAir == true
	}

	private fun isTarget(pos: BlockPos, view: View, eye: Vec3, reach: Double): Boolean {
		val state = view.state(pos) ?: return false
		if (HypixelOres.spreadFamily(state) == null) return false
		if (Vec3.atCenterOf(pos).distanceToSqr(eye) > reach * reach) return false
		return FACES.any { (fx, fy, fz) -> view.isAir(pos.offset(fx, fy, fz)) }
	}

	/** The mined block plus the extra blocks the spread is expected to take: all eligible ones up to the stat. */
	private fun expectedBlocks(pos: BlockPos, view: View, playerY: Double): Double {
		val state = view.state(pos) ?: return 0.0
		val expected = MiningSpreadFeature.expectedExtraBlocks(MiningSpreadFeature.family(state)) ?: 0.0
		val needed = ceil(expected).toInt()
		val eligible = eligibleRings(pos, view, playerY, stopAfter = needed).sumOf { it.size }
		return 1.0 + min(expected, eligible.toDouble())
	}

	/** Bedrock for the mined block and every neighbour the spread takes with at least even odds. */
	private fun simulateBreak(pos: BlockPos, view: View, playerY: Double): Set<BlockPos> {
		val state = view.state(pos) ?: return setOf(pos)
		var remaining = MiningSpreadFeature.expectedExtraBlocks(MiningSpreadFeature.family(state)) ?: 0.0
		val taken = HashSet<BlockPos>()
		taken += pos
		for (ring in eligibleRings(pos, view, playerY, stopAfter = Int.MAX_VALUE)) {
			if (remaining <= 0.0) break
			val chance = remaining / ring.size
			if (chance >= SIMULATE_TAKEN_CHANCE) taken += ring
			remaining -= ring.size
		}
		return taken
	}

	/** Eligible neighbours ring by ring (see [MiningSpreadFeature.isEligible]); stops once [stopAfter] are found. */
	private fun eligibleRings(origin: BlockPos, view: View, playerY: Double, stopAfter: Int): List<List<BlockPos>> {
		val originState = view.state(origin) ?: return emptyList()
		val family = MiningSpreadFeature.family(originState)
		val rings = ArrayList<List<BlockPos>>()
		var found = 0
		for (ring in 1..MiningSpreadFeature.MAX_SPREAD_RING) {
			if (found >= stopAfter) break
			val members = ArrayList<BlockPos>()
			for (dx in -ring..ring) for (dy in -1..1) for (dz in -ring..ring) {
				if (max(max(abs(dx), abs(dy)), abs(dz)) != ring || !MiningSpreadFeature.isEligible(dy, origin.y, playerY)) continue
				val pos = origin.offset(dx, dy, dz)
				val state = view.state(pos) ?: continue
				if (!MiningSpreadFeature.isMineable(state) || MiningSpreadFeature.family(state) != family) continue
				if (FACES.any { (fx, fy, fz) -> view.isAir(pos.offset(fx, fy, fz)) }) members += pos
			}
			if (members.isNotEmpty()) {
				rings += members
				found += members.size
			}
		}
		return rings
	}

	private fun takeSnapshot(origin: BlockPos, stateAt: (BlockPos) -> BlockState) {
		snapshotOrigin = origin
		snapshot = Array(SNAPSHOT_SIDE * SNAPSHOT_SIDE * SNAPSHOT_SIDE) { index ->
			val dz = index % SNAPSHOT_SIDE - SNAPSHOT_RADIUS
			val dy = index / SNAPSHOT_SIDE % SNAPSHOT_SIDE - SNAPSHOT_RADIUS
			val dx = index / (SNAPSHOT_SIDE * SNAPSHOT_SIDE) - SNAPSHOT_RADIUS
			stateAt(origin.offset(dx, dy, dz))
		}
	}

	private fun snapshotState(pos: BlockPos): BlockState? {
		val dx = pos.x - snapshotOrigin.x + SNAPSHOT_RADIUS
		val dy = pos.y - snapshotOrigin.y + SNAPSHOT_RADIUS
		val dz = pos.z - snapshotOrigin.z + SNAPSHOT_RADIUS
		if (dx !in 0 until SNAPSHOT_SIDE || dy !in 0 until SNAPSHOT_SIDE || dz !in 0 until SNAPSHOT_SIDE) return null
		return snapshot.getOrNull((dx * SNAPSHOT_SIDE + dy) * SNAPSHOT_SIDE + dz)
	}

	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	/** Covers the block reach plus the spread rings and their faces around a block at the edge of reach. */
	private const val REACH_RADIUS = 6
	private const val SNAPSHOT_RADIUS = REACH_RADIUS + MiningSpreadFeature.MAX_SPREAD_RING + 1
	private const val SNAPSHOT_SIDE = SNAPSHOT_RADIUS * 2 + 1
	private const val LOOKAHEAD_CANDIDATES = 12
	/** How many expected blocks a choice may give up for being nearer the crosshair. */
	private const val NEAR_BEST_TOLERANCE = 0.5
	private const val MAX_RAYCASTS = 8
	/** Walking further than this from where the recommendation was made picks a new one. */
	private const val MOVE_UNLOCK_DISTANCE = 2.0
	/** Aims just inside each face, so the ray ends in the block itself and not in the neighbour beside it. */
	private const val FACE_POINT_OFFSET = 0.49
	private const val FOLLOW_UP_WEIGHT = 0.6
	private const val SIMULATE_TAKEN_CHANCE = 0.5
	private const val LINE_WIDTH = 2.5f
	private const val TRACER_START_OFFSET = 2.0
	private const val TRACER_ALPHA = 0.85f
	private const val BOX_INFLATE = 0.004
	private const val LABEL_HEIGHT = 0.85
	private const val BEST_FILL_ALPHA = 0.32f
	private const val NEXT_FILL_ALPHA = 0.12f

	// Feature-local colours: green for the block to mine now, a cooler teal for the planned follow-up, so both stay
	// distinct from the yellow-to-red spread preview drawn around them.
	private const val BEST_COLOR = 0x3DFF6E
	private const val NEXT_COLOR = 0x2FB3A3
	private const val LABEL_COLOR = 0xFF3DFF6E.toInt()
	private const val NEXT_LABEL_COLOR = 0xFF2FB3A3.toInt()
}
