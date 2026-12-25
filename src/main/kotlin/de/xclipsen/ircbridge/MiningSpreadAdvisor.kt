package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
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

	/** The cube around the player, refilled in place on every update. */
	private val snapshot = MiningSnapshot()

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
		val scene = MiningScene(level, player, snapshot, HypixelOres.toolBreakingPower(tool), HypixelOres::spreadFamily)
		val view = scene.plain
		val eye = scene.eye
		val look = scene.look
		val reach = scene.reach
		// The goal ([NextBlockValue]): while a Mithril/Titanium commission counts here (zone ones only in their zone),
		// finish commissions as fast as possible, powder only breaking ties; without such a commission Mithril Powder.
		val config = XclipsenIrcBridgeClient.instance?.config()
		val oreCommissions = if (config?.commissionsModuleEnabled == true && config.commissionsAdvisorEnabled) CommissionTracker.activeOreCommissions() else emptyList()
		val goal = goalValue(scene, oreCommissions)
		val titaniumFamily = CommissionTracker.Ore.TITANIUM.family
		val titaniumLeft = oreCommissions.filter { it.ore == CommissionTracker.Ore.TITANIUM }.mapNotNull { it.left }.minOrNull()
		val waitForTitaniumClusters = config?.commissionsTitaniumWait != false
		// Stay with the ore the player is mining: a Titanium block appearing in a Mithril vein is not a reason to switch.
		val miningFamily = MiningSpreadFeature.lastMinedFamily
		lastRate = goal.runningRate
		lastTitaniumPowder = goal.titaniumPowder
		lastMode = if (goal.commissionMode) "commissions" else "powder"
		val speedKnown = MiningSpreadFeature.miningSpeed(MiningSpreadFeature.lastMinedFamily) != null

		travel = null
		titaniumLeft?.let { left ->
			// Nearest Titanium worth the walk: with waiting on, one break should take a pair unless only one is missing
			// (clusters do not grow by waiting). In reach the normal pick takes any Titanium, lone ones included.
			val target = if (!waitForTitaniumClusters || left <= 1) 1 else TITANIUM_MIN_CLUSTER
			val extra = scene.expectedExtra(titaniumFamily)
			CommissionsFeature.titaniumBlocks(level).asSequence()
				.map { pos ->
					// The spread's rings with |dy| ≤ 1; the floor rule is left out, the player will stand somewhere else.
					var neighbours = 0
					val ring = MiningSpreadFeature.MAX_SPREAD_RING
					for (dx in -ring..ring) for (dy in -1..1) for (dz in -ring..ring) {
						if (dx == 0 && dy == 0 && dz == 0) continue
						val other = pos.offset(dx, dy, dz)
						if (HypixelOres.family(level.getBlockState(other)) == titaniumFamily &&
							MiningSearchCore.FACES.any { (fx, fy, fz) -> level.getBlockState(other.offset(fx, fy, fz)).isAir }) neighbours++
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
			(pick.pos == attacked || (scene.isTarget(pick.pos, view) && (scene.visibility(pick.pos) ?: 1.0) > 0.0))
		val current = best
		val next = followUp
		// Checked before any search, so the ray budget cannot run out on them.
		val currentValid = valid(current)
		val nextValid = valid(next)

		val candidates by lazy {
			val found = scene.collect(goal)
			// Titanium is only worth anything through a commission or armor powder. Then the gain decides, lone blocks
			// included: the recordings show clusters do not grow by waiting, and a commission's Titanium is worth far more
			// than the Mining Spread a lone block wastes.
			val usable = found.filter { candidate -> candidate.family != titaniumFamily || titaniumLeft != null || goal.titaniumPowder > 0.0 }
			val sameFamily = usable.filter { it.family == miningFamily || it.family == titaniumFamily }
			if (miningFamily != null && sameFamily.isNotEmpty()) sameFamily else usable
		}

		/** The best visible follow-up once [first] and its likely spread are bedrock, aimed from [first]. */
		fun followUpFor(first: BlockPos): Pick? {
			val after = scene.View(scene.simulateBreak(first, view))
			// Gains can be negative (the running rate is an average), so any visible block can be the follow-up.
			val option = scene.search(candidates, after, scene.direction(first), goal, maxEvaluated = Int.MAX_VALUE).maxByOrNull { it.score } ?: return null
			return Pick(option.item.pos, option.item.state, option.outcome.blocks, option.item.ticks, option.score)
		}

		/** [follow] stays the follow-up of [first] when the predicted spread of [first] leaves it standing; rescored from [first]. */
		fun keptFollowUp(first: BlockPos, follow: Pick?, followValid: Boolean): Pick? {
			if (follow == null || follow.pos == first || !followValid) return null
			val after = scene.View(scene.simulateBreak(first, view))
			if (after.isBedrock(follow.pos) || !scene.isTarget(follow.pos, after)) return null
			val result = scene.outcome(follow.pos, after, goal)
			val ticks = scene.ticks(follow.state)
			val distance = Vec3.atCenterOf(follow.pos).distanceTo(eye)
			val turn = MiningScene.angle(scene.direction(first), scene.direction(follow.pos))
			val score = goal.score(result.value, scene.timeTicks(ticks, distance, turn, scene.visibility(follow.pos) ?: 1.0))
			return follow.copy(expectedBlocks = result.blocks, ticks = ticks, score = score)
		}
		fun refreshed(pick: Pick): Pick = pick.copy(expectedBlocks = scene.outcome(pick.pos, view, goal).blocks, ticks = scene.ticks(pick.state))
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
		// Exact pruning inside the search: it stops once no later candidate can beat the best score found so far.
		val evaluated = scene.search(candidates, view, look, goal, MAX_EVALUATED)
		lastSearched = evaluated.map { option ->
			val candidate = option.item
			listOf(
				candidate.pos.x, candidate.pos.y, candidate.pos.z, rounded(option.score), rounded(candidate.outcome.value), candidate.ticks,
				Math.round(Math.toDegrees(MiningScene.angle(look, candidate.direction))), rounded(candidate.distance), rounded(option.visible),
			)
		}.sortedByDescending { it[3] as Double }
		lastSearchAtMs = System.currentTimeMillis()
		val chosen = evaluated.maxByOrNull { it.score } ?: return clear("no visible ore", keepTravel = true)
		val winner = chosen.item
		val chosenScore = chosen.score
		// A still valid pick (the player walked a little) only gives way to a clearly better block.
		if (current != null && currentValid && current.pos != winner.pos) {
			val held = candidates.firstOrNull { it.pos == current.pos }
			if (held != null) {
				val heldTurn = MiningScene.angle(look, held.direction)
				val heldScore = goal.score(held.outcome.value, scene.timeTicks(held.ticks, held.distance, heldTurn, scene.visibility(held.pos) ?: 1.0))
				if (heldScore >= chosenScore - KEEP_MARGIN_TICKS * goal.runningRate) {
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
		lastScoreParts = "value=${"%.2f".format(winner.outcome.value)}, ticks=${winner.ticks}, vis=${"%.2f".format(chosen.visible)}, " +
			"turn=${"%.0f".format(Math.toDegrees(MiningScene.angle(look, winner.direction)))}°, dist=${"%.1f".format(winner.distance)}, follow=${"%.3f".format(follow?.score ?: 0.0)}, " +
			"score=${"%.3f".format(chosenScore)}, rate=${"%.2f".format(goal.runningRate)}, speed=${scene.speed(winner.state)?.toInt() ?: "unknown"}, candidates=${candidates.size}, " +
			"evaluated=${evaluated.size}, visibilityChecks=${scene.visibilityChecks}"
	}

	/**
	 * The advisor's goal for one update ([NextBlockValue]) with [oreCommissions] counting: the Titanium powder of the worn
	 * armor, an average break of the ore mined last for the running rate, and Titanium spawns in the Dwarven Mines. Also
	 * the Auto Miner's BEST mode.
	 */
	internal fun goalValue(scene: MiningScene, oreCommissions: List<CommissionTracker.Commission>): NextBlockValue {
		val commissionShares = HashMap<String, MutableList<Pair<Double, Int>>>()
		for (commission in oreCommissions) {
			val required = commission.required ?: continue
			val left = commission.left ?: continue
			commissionShares.getOrPut(commission.ore!!.family) { ArrayList() } += NextBlockValue.COMMISSION_UNITS / required to left
		}
		// Mining another ore than Mithril: an average break of it sets the running rate. Titanium is never stored there.
		val minedOre = MiningSpreadFeature.lastMinedFamily?.takeIf { it != CommissionTracker.Ore.MITHRIL.family }?.let { family ->
			val state = MiningSpreadFeature.lastMinedStates[family] ?: return@let null
			NextBlockValue.MinedOre(family, HypixelOres.averageValue(family, state), scene.expectedExtra(family), scene.ticks(state))
		}
		val titaniumTicks = if (PickobulusHelperFeature.resolveMiningIsland() == IslandType.DWARVEN_MINES) {
			scene.ticks(Blocks.POLISHED_DIORITE.defaultBlockState())
		} else null
		return NextBlockValue(commissionShares, titaniumPowder(scene.player), minedOre, titaniumTicks)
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

	/** A still valid pick is kept unless the new best gains more than about two ticks' worth more. */
	private const val KEEP_MARGIN_TICKS = 2.0
	private const val FOLLOW_UP_RETRY_UPDATES = 4
	private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
	private val TITANIUM_POWDER_PATTERN = Regex("""Titanium drops \+(\d{1,4})\D{0,4}Mithril Powder""")
	private const val MAX_TITANIUM_POWDER = 1000.0
	/** Titanium blocks a single break should take (a pair) before the advisor sends the player there with waiting on. */
	private const val TITANIUM_MIN_CLUSTER = 2
	/** Expected blocks just under the target still count, e.g. 2.6 of 3 when the third is likely but not certain. */
	private const val TITANIUM_CLUSTER_SLACK = 0.5
	private const val MAX_EVALUATED = 16
	/** Walking further than this from where the recommendation was made picks a new one. */
	private const val MOVE_UNLOCK_DISTANCE = 2.0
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
