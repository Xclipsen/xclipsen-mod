package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.NearBestChoice
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.Random

/**
 * Target selection for the Auto Miner, which mines the ore in reach of the player's eye (the player may walk meanwhile):
 * the block to mine next with a point to aim at, and where to throw Pickobulus. Config-independent: the caller passes
 * everything in a [TargetRequest].
 *
 * It runs the Next Block Advisor's search ([MiningScene]): only target blocks in reach with an open face and enough
 * Breaking Power, their expected Mining Spread, how well they can be seen and how long their break takes. The modes
 * differ in what a break is worth:
 * - [Mode.BEST]: the advisor's goal ([NextBlockValue]): powder, or commission progress while a Mithril/Titanium
 *   commission counts, as the gain value − R · time;
 * - [Mode.FASTEST]: expected blocks per minute ([AutoMinerScoring.Fastest]), e.g. Mithril during the Mithril Gourmand;
 * - [Mode.MINESHAFT]: mineshaft portal chance and pity per minute ([AutoMinerScoring.Mineshaft]); meaningful only in the
 *   Glacite Tunnels, which the caller checks.
 * Fallback families ([TargetRequest.fallbackFamilies]) score below every target of the mode ([AutoMinerScoring.Fallback]).
 *
 * A break's time counts the bot's own turn ([AutoMinerScoring.botTurnTicks]: every degree costs, none is free) and, with
 * a [TargetRequest.trail], a human-like order ([AutoMinerScoring.orderShare], [AutoMinerScoring.turnShare]): the block next
 * to the crosshair first, finish the vein the last block belongs to, keep the direction of the last step, then move on to
 * the nearest vein. Variation only draws among near-best blocks on
 * top of that.
 *
 * Client thread only. A call snapshots the cube around the player, scores the blocks in reach and checks the visibility
 * of at most [MiningScene.MAX_VISIBILITY_CHECKS] blocks (the advisor's ray budget), so it can run every few ticks.
 * Reads the world only; nothing is sent to the server.
 */
object AutoMinerTargeting {
	enum class Mode { BEST, FASTEST, MINESHAFT }

	data class TargetRequest(
		val mode: Mode = Mode.BEST,
		/**
		 * Ore families of [HypixelOres.family] on the current island: "mithril", "titanium", "umber", "tungsten",
		 * "glacite", "obsidian", "coal"…"quartz", "pure_coal"…"pure_quartz", "gemstone:<glass colour>".
		 */
		val families: Set<String> = emptySet(),
		/**
		 * Ore families mined only while no target of [families] can be ([AutoMinerScoring.Fallback]): the Mithril
		 * Gourmand's Titanium.
		 */
		val fallbackFamilies: Set<String> = emptySet(),
		/** MINESHAFT: the wished shaft type ([AutoMinerScoring.wishedShaftFamily]: "titanium", "tungsten", "umber", a gemstone). */
		val wishedShaft: String? = null,
		/** MINESHAFT: how much more the wished type's blocks are worth, as a share (0.5 = +50 %). */
		val wishedBonus: Double = AutoMinerScoring.DEFAULT_WISHED_BONUS,
		/** 0..1: how far a pick may stray from the best block ([NearBestChoice]); 0 always takes the best. */
		val variation: Double = 0.0,
		/** Blocks never picked (say, ones the macro gave up on); the world around them stays as it is. */
		val excluded: Set<BlockPos> = emptySet(),
		/**
		 * The block being mined now, to plan the next one: it and every block its Mining Spread likely takes count as
		 * mined, so they are never picked twice, blocks behind vanishing ones (Glacite, gemstones) can be picked, and the
		 * next block is aimed from it. Null when nothing is mined.
		 */
		val after: BlockPos? = null,
		/** BEST: count active Mithril/Titanium commissions, like the advisor with its commission option on. */
		val countCommissions: Boolean = true,
		/** The bot's last targets for the human-like order; null picks the plain best. */
		val trail: Trail? = null,
		/** What the order follows besides [trail]: the way the player works along a vein. */
		val order: PlannedOrder? = null,
		/** The camera's Look Speed factor: a slower camera makes turns cost more ([AutoMinerScoring.botTurnTicks]). */
		val lookSpeed: Double = 1.0,
		/** Source of the varied pick and the aim point. */
		val random: Random = DEFAULT_RANDOM,
		/**
		 * The mining tool to plan with (Breaking Power); null takes the held one. The Auto Miner passes its tool while the
		 * player holds another item (the AOTV), so it finds the next ore and swaps back for it.
		 */
		val tool: ItemStack? = null,
	)

	/** An order planned ahead for a whole vein (the Auto Miner's standing line along it). */
	interface PlannedOrder {
		/** [pos] is one of the vein's blocks, whatever stands there now. */
		fun contains(pos: BlockPos): Boolean

		/** Ticks [pos] is worth waiting (positive) or hurrying for (negative). */
		fun extraTicks(pos: BlockPos): Double

		/** Pickobulus targets within this many blocks of the player on each axis. */
		val throwRadius: Int get() = PICKOBULUS_CENTER_RADIUS
	}

	/** Where the bot's order continues from ([AutoMinerScoring.stepTicks]). */
	data class Trail(
		/** The block being mined ([TargetRequest.after]) or, when nothing is mined now, the last target. */
		val last: BlockPos,
		/** Its ore family (it may be bedrock already). */
		val family: String,
		/** The target before [last], for the direction of the last step; null when unknown. */
		val before: BlockPos? = null,
	)

	data class TargetPick(
		val pos: BlockPos,
		/** The block when it was picked; any change there means it was mined or replaced. */
		val state: BlockState,
		/** The ore family scored. */
		val family: String,
		/** A random visible point on an open face of the block, to look at from the eye. */
		val aim: Vec3,
		/** The block plus the blocks its Mining Spread is expected to take. */
		val expectedBlocks: Double,
		/** Mining ticks at the current Mining Speed (an assumed speed before any is known). */
		val ticks: Int,
		/** Ticks of the whole break: mining, overhead, distance, turning from the previous aim, visibility. */
		val time: Double,
		/** The mode's score: the gain for BEST, blocks per minute for FASTEST, pity points per minute for MINESHAFT. */
		val score: Double,
		/** Share of the block that can be hit, 0..1. */
		val visibility: Double,
		/** This block and the neighbours its spread takes with at least even odds; pass it to plan the pick after it. */
		val expectedTaken: Set<BlockPos>,
	)

	data class PickobulusAim(
		/** The block the throw should hit. */
		val center: BlockPos,
		/** Where the throw ray hits it. */
		val hitPoint: Vec3,
		/** A point to look at from the eye so the throw (it starts a little above the eye) hits [center]. */
		val lookAt: Vec3,
		/** Target value the prediction expects the throw to break, in the mode's block values (pity halved in MINESHAFT). */
		val value: Double,
		/** Target blocks in the prediction. */
		val targetBlocks: Int,
		/** Whether the learned Pickobulus model ([PickobulusLearning]) weighted the prediction, else the fixed rule. */
		val learned: Boolean,
	)

	private val snapshot = MiningSnapshot()
	/** Where throws are looked for: it holds the explosions of the furthest ones. */
	private var throwSnapshot = MiningSnapshot(PICKOBULUS_CENTER_RADIUS + PICKOBULUS_LOW)
	private var pickobulusValues = DoubleArray(0)
	private var pickobulusSums = DoubleArray(0)
	private var pickobulusRanks = LongArray(0)
	private var lastStatus = "idle"

	/** The last [pick] found targets in reach that only other players hide from the eye. */
	var hiddenByPlayer = false
		private set

	/**
	 * The block to mine next under [request], or null when no target in reach can be seen (or no mining tool is held).
	 * With [TargetRequest.after] it plans the block after the one being mined. Call it whenever a new target is needed;
	 * between calls [isStillMinable] tells whether the current one still stands.
	 */
	fun pick(client: Minecraft, request: TargetRequest): TargetPick? {
		hiddenByPlayer = false
		val scene = scene(client, request) ?: return null
		val value = valueModel(scene, request)
		val after = request.after
		val view = if (after != null) scene.View(scene.simulateBreak(after, scene.plain)) else scene.plain
		val from = after?.let(scene::direction) ?: scene.look
		val candidates = scene.collect(value, view)
		if (candidates.isEmpty()) return none("no target in reach")
		val variation = NearBestChoice.clamp(request.variation)
		val order = orderTicks(scene, view, request, from)
		fun search(among: List<MiningScene.Candidate>) =
			scene.search(among, view, from, value, MAX_EVALUATED, request.excluded, order?.ticks ?: NO_ORDER) { best ->
				AutoMinerScoring.margin(variation, value.variationScale(best))
			}
		var evaluated = search(candidates)
		// Fallback blocks rank below every other target, so hidden ones (an open face towards another cave) can use up the
		// ray budget before any fallback block is looked at: with no other target in sight, they get a budget of their own.
		if (evaluated.isEmpty() && request.fallbackFamilies.isNotEmpty()) {
			val fallback = candidates.filter { it.family in request.fallbackFamilies }
			if (fallback.isNotEmpty()) {
				scene.extendVisibilityBudget(MiningScene.MAX_VISIBILITY_CHECKS)
				evaluated = search(fallback)
			}
		}
		if (evaluated.isEmpty()) {
			hiddenByPlayer = scene.hiddenByObstacles()
			return none("no visible target (${candidates.size} in reach${if (hiddenByPlayer) ", a player is in the way" else ""})")
		}
		val scores = DoubleArray(evaluated.size) { evaluated[it].score }
		val bestScore = scores.max()
		val index = AutoMinerScoring.pickIndex(scores, variation, request.random, value.variationScale(bestScore))
		if (index < 0) return none("no finite score")
		val chosen = evaluated[index]
		val candidate = chosen.item
		val aim = scene.aimPoint(candidate.pos, request.random, view) ?: Vec3.atCenterOf(candidate.pos)
		lastStatus = "picked ${candidate.pos.toShortString()} ${candidate.family} mode=${request.mode} score=${"%.3f".format(chosen.score)} " +
			"(best ${"%.3f".format(bestScore)}), blocks=${"%.1f".format(chosen.outcome.blocks)}, candidates=${candidates.size}, " +
			"evaluated=${evaluated.size}, visibilityChecks=${scene.visibilityChecks}, after=${after?.toShortString() ?: "none"}, " +
			"order=${order?.let { "${it.label}${if (it.contains(candidate.pos)) " (in it)" else " (left it)"}" } ?: "none"}"
		return TargetPick(
			candidate.pos, candidate.state, candidate.family, aim, chosen.outcome.blocks, candidate.ticks, chosen.time, chosen.score,
			chosen.visible, scene.simulateBreak(candidate.pos, view),
		)
	}

	/**
	 * Where to throw Pickobulus under [request] while the held tool's ability is Pickobulus and ready: the block whose
	 * predicted explosion ([PickobulusHelperFeature.calculate], weighted by [PickobulusLearning] once it has enough uses)
	 * holds the most target value, among blocks near the player ([PlannedOrder.throwRadius]) that the throw can reach
	 * through an open face. Null when Pickobulus is not ready or no throw would break a target.
	 */
	fun pickobulusAim(client: Minecraft, request: TargetRequest): PickobulusAim? {
		val player = client.player ?: return null
		if (!PickobulusHelperFeature.isReadyInHand(player)) return none("pickobulus not ready")
		val began = System.nanoTime()
		val reach = request.order?.throwRadius ?: PICKOBULUS_CENTER_RADIUS
		val radius = reach + PICKOBULUS_LOW
		if (throwSnapshot.radius != radius) throwSnapshot = MiningSnapshot(radius)
		val snapshot = throwSnapshot
		val scene = scene(client, request, snapshot) ?: return null
		val value = valueModel(scene, request)
		val view = scene.plain
		val side = snapshot.side
		if (pickobulusValues.size != side * side * side) pickobulusValues = DoubleArray(side * side * side)
		val values = pickobulusValues
		// What each block is worth when Pickobulus breaks it (the fixed rule: an ore with a face touching air).
		var index = 0
		val cursor = BlockPos.MutableBlockPos()
		for (dx in -radius..radius) for (dy in -radius..radius) for (dz in -radius..radius) {
			val state = view.state(cursor.setWithOffset(scene.origin, dx, dy, dz))
			val family = state?.let(scene::targetFamily)
			values[index++] = if (family == null || cursor in request.excluded || !touchesAir(cursor, view)) 0.0 else scene.blockValue(value, state, family, direct = false)
		}
		pickobulusSums = AutoMinerScoring.prefixSums(values, side, pickobulusSums)
		// Every place in the cube by its sum; whether a throw can land there is only asked of the best ones.
		val across = 2 * reach + 1
		if (pickobulusRanks.size < across * across * across) pickobulusRanks = LongArray(across * across * across)
		val ranks = pickobulusRanks
		var count = 0
		for (dx in -reach..reach) for (dy in -reach..reach) for (dz in -reach..reach) {
			val x = dx + radius
			val y = dy + radius
			val z = dz + radius
			val total = AutoMinerScoring.boxSum(
				pickobulusSums, side,
				x - PICKOBULUS_LOW, y - PICKOBULUS_LOW, z - PICKOBULUS_LOW, x + PICKOBULUS_HIGH, y + PICKOBULUS_HIGH, z + PICKOBULUS_HIGH,
			)
			if (total > 0.0) ranks[count++] = (total.toFloat().toRawBits().toLong() shl 32) or (((dx + reach) * across + dy + reach) * across + dz + reach).toLong()
		}
		if (count == 0) return none("pickobulus: no target in range")
		ranks.sort(0, count)
		val centers = (count - 1 downTo 0).asSequence().map {
			val place = ranks[it].toInt()
			scene.origin.offset(place / across / across - reach, place / across % across - reach, place % across - reach) to Float.fromBits((ranks[it] ushr 32).toInt()).toDouble()
		}.filter { (pos, _) ->
			view.state(pos)?.let { !it.isAir && !it.getCollisionShape(scene.level, pos).isEmpty } == true && touchesAir(pos, view)
		}.iterator()
		val start = PickobulusHelperFeature.throwStart(player)
		val stateAt = scene.level::getBlockState
		var best: PickobulusAim? = null
		var rays = 0
		val hidden = ArrayList<BlockPos>()
		fun check(most: Int, samples: List<Pair<Double, Double>>, apart: Boolean) {
			val allowed = rays + MAX_PICKOBULUS_RAYS
			var checked = 0
			while (checked++ < most && centers.hasNext()) {
				val (center, fixedValue) = centers.next()
				val known = best
				if (known != null && (apart || !known.learned && fixedValue <= known.value) || rays >= allowed) return
				if (apart && hidden.any { it.distChessboard(center) <= 1 }) continue
				val hit = throwHit(scene, start, center, view, samples) { rays++ < allowed }
				if (hit == null) {
					hidden += center
					continue
				}
				// Never throw through or close past another player.
				if (MiningSearchCore.segmentBlocked(start, hit, scene.obstacles)) continue
				val predicted = LinkedHashSet<BlockPos>()
				PickobulusHelperFeature.calculate(stateAt, center, predicted)
				val chances = HashMap<BlockPos, Double>()
				val learned = PickobulusHelperFeature.learnedChances(stateAt, center, predicted, 0.0, chances)
				val weights: Map<BlockPos, Double> = if (learned) chances else predicted.associateWith { 1.0 }
				var total = 0.0
				var blocks = 0
				for ((pos, chance) in weights) {
					val at = snapshot.index(pos)
					val blockValue = if (at < 0) 0.0 else values[at]
					if (blockValue <= 0.0) continue
					total += chance * blockValue
					blocks++
				}
				if (total <= 0.0 || (known != null && total <= known.value)) continue
				val lookAt = scene.eye.add(hit.subtract(start))
				best = PickobulusAim(center, hit, lookAt, total, blocks, learned)
			}
		}
		check(PICKOBULUS_CHECKED_CENTERS, THROW_SAMPLES, apart = false)
		// The best ones may all lie on the far side of a wall: then a look away from those, a ray per face.
		if (best == null) check(count, THROW_SAMPLES.take(1), apart = true)
		val cost = "$count with targets, $rays rays, ${"%.1f".format((System.nanoTime() - began) / 1.0E6)} ms"
		lastStatus = best?.let { "pickobulus ${it.center.toShortString()} value=${"%.2f".format(it.value)} blocks=${it.targetBlocks} learned=${it.learned} ($cost)" }
			?: "pickobulus: no reachable centre ($cost)"
		return best
	}

	/** Whether [pick]'s block still stands as picked, in reach with an open face; cheap enough for every tick. */
	fun isStillMinable(client: Minecraft, pick: TargetPick): Boolean {
		val level = client.level ?: return false
		val player = client.player ?: return false
		if (level.getBlockState(pick.pos) != pick.state) return false
		val reach = player.blockInteractionRange()
		if (AABB(pick.pos).distanceToSqr(player.eyePosition) > reach * reach) return false
		return MiningSearchCore.FACES.any { (fx, fy, fz) ->
			val neighbour = pick.pos.offset(fx, fy, fz)
			!level.getBlockState(neighbour).isCollisionShapeFullBlock(level, neighbour)
		}
	}

	/**
	 * The families among [families] with a target block in reach of the eye now (open face, Breaking Power of [tool], null:
	 * the held one); no rays.
	 */
	fun familiesInReach(client: Minecraft, families: Set<String>, tool: ItemStack? = null): Set<String> {
		if (families.isEmpty()) return emptySet()
		val scene = scene(client, TargetRequest(families = families, tool = tool)) ?: return emptySet()
		return scene.targetFamiliesInReach()
	}

	/** [familiesInReach] with the number of target blocks of each family. */
	fun familyCountsInReach(client: Minecraft, families: Set<String>, tool: ItemStack? = null): Map<String, Int> {
		if (families.isEmpty()) return emptyMap()
		val scene = scene(client, TargetRequest(families = families, tool = tool)) ?: return emptyMap()
		return scene.targetFamilyCountsInReach()
	}

	/** A fresh aim point on [pos] from the player's eye now ([BlockSight.aimPoint]), or null when no ray reaches it. */
	fun aimPoint(client: Minecraft, pos: BlockPos): Vec3? = sight(client)?.aimPoint(pos, DEFAULT_RANDOM)

	/**
	 * A lazy aim point on [pos] near where the camera looks now ([BlockSight.lazyAimPoint], [look] a unit vector), or
	 * null when no ray from the eye reaches the block that way.
	 */
	fun lazyAimPoint(client: Minecraft, pos: BlockPos, look: Vec3): Vec3? = sight(client)?.lazyAimPoint(pos, look, DEFAULT_RANDOM)

	/**
	 * The yaw/pitch box around an aim at [point] (seen as [yaw]/[pitch] from the eye) on [pos] in which the crosshair
	 * stays on the block ([BlockSight.faceBox]); null without a player.
	 */
	internal fun faceBox(client: Minecraft, pos: BlockPos, point: Vec3, yaw: Float, pitch: Float): HumanRotation.AimBox? =
		sight(client)?.faceBox(pos, MiningFaceAim.faceOf(Vec3.atCenterOf(pos), point), yaw, pitch)

	/** Whether a ray from the player's eye now ends in [pos] at [point] (one ray), clear of other players. */
	fun canHit(client: Minecraft, pos: BlockPos, point: Vec3): Boolean = sight(client)?.reaches(pos, point) == true

	/**
	 * Whether the line from [from] to [to] passes through or close past ([PLAYER_CLEARANCE]) another player's hitbox
	 * right now: a player who stepped into the line to the block being mined, or into a Pickobulus throw.
	 */
	fun playerInLine(client: Minecraft, from: Vec3, to: Vec3): Boolean {
		val obstacles = playerObstacles(client, from, from.distanceTo(to))
		return obstacles.isNotEmpty() && MiningSearchCore.segmentBlocked(from, to, obstacles)
	}

	/**
	 * Hitboxes of the other players (not the local one, no spectators) within [reach] of [eye] plus a margin, inflated
	 * by [PLAYER_CLEARANCE]: the obstacles no line of sight or throw may cross. One pass over the world's players.
	 */
	private fun playerObstacles(client: Minecraft, eye: Vec3, reach: Double): List<AABB> {
		val level = client.level ?: return emptyList()
		val self = client.player
		val limit = reach + PLAYER_SEARCH_MARGIN
		var boxes: ArrayList<AABB>? = null
		for (other in level.players()) {
			if (other === self || other.isSpectator) continue
			val box = other.boundingBox
			if (box.distanceToSqr(eye) > limit * limit) continue
			(boxes ?: ArrayList<AABB>(2).also { boxes = it }) += box.inflate(PLAYER_CLEARANCE)
		}
		return boxes ?: emptyList()
	}

	/** Whether a Pickobulus thrown along the camera's look now would hit [center] (one ray from the throw start). */
	fun throwHits(client: Minecraft, center: BlockPos): Boolean {
		val level = client.level ?: return false
		val player = client.player ?: return false
		val start = PickobulusHelperFeature.throwStart(player)
		val end = start.add(player.lookAngle.scale(PickobulusHelperFeature.THROW_REACH))
		val hit = level.clip(ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
		return hit.type == HitResult.Type.BLOCK && hit.blockPos == center
	}

	/** What the last call did, for a `/xclipsen dev` status line. */
	fun statusLine(): String = lastStatus

	private fun sight(client: Minecraft): BlockSight? {
		val level = client.level ?: return null
		val player = client.player ?: return null
		val reach = player.blockInteractionRange()
		return BlockSight(level, player, player.eyePosition, reach, playerObstacles(client, player.eyePosition, reach))
	}

	/** The human-like order of a pick: the vein it stays in and the extra ticks of each candidate. */
	private class Order(val label: String, val contains: (BlockPos) -> Boolean, val ticks: (MiningScene.Candidate) -> Double)

	/** The order after the last block ([TargetRequest.trail]) and along the plan ([TargetRequest.order]); null without either. */
	private fun orderTicks(scene: MiningScene, view: MiningScene.View, request: TargetRequest, from: Vec3): Order? {
		val planned = request.order
		val trail = request.trail ?: return planned?.let { plan -> Order("line", plan::contains) { plan.extraTicks(it.pos) } }
		val trailed = trailTicks(scene, view, trail, from, planned)
		planned ?: return trailed
		return Order(trailed.label, trailed.contains) { trailed.ticks(it) + planned.extraTicks(it.pos) }
	}

	private fun trailTicks(scene: MiningScene, view: MiningScene.View, trail: Trail, from: Vec3, planned: PlannedOrder?): Order {
		val last = trail.last
		// Already mined blocks (bedrock until they regenerate, also the simulated break of the block being mined) still
		// belong to the vein they were part of; where they vanish, the vein goes on across the hole they left.
		val gap = if (HypixelOres.leavesAir(trail.family)) VEIN_GAP_BLOCKS else 0
		val connected = if (planned != null) emptySet() else MiningSearchCore.connected(last, MAX_VEIN_BLOCKS) { pos ->
			view.state(pos)?.let { it.`is`(Blocks.BEDROCK) || scene.family(it) == trail.family } == true
		}
		val vein: (BlockPos) -> Boolean = planned?.let { it::contains } ?: connected::contains
		val before = trail.before
		val sweepX = if (before != null) last.x - before.x else 0
		val sweepY = if (before != null) last.y - before.y else 0
		val sweepZ = if (before != null) last.z - before.z else 0
		return Order(if (planned != null) "line" else "vein ${connected.size}", vein) { candidate ->
			val pos = candidate.pos
			val sameVein = vein(pos) || (candidate.family == trail.family && pos.distChessboard(last) <= gap)
			val share = AutoMinerScoring.orderShare(pos.x - last.x, pos.y - last.y, pos.z - last.z, sameVein, sweepX, sweepY, sweepZ) +
				turnShare(from, candidate.direction)
			share * (candidate.ticks + ORDER_BASE_TICKS)
		}
	}

	/** [AutoMinerScoring.turnShare] of the camera's turn from looking along [from] to looking along [to] (unit vectors). */
	private fun turnShare(from: Vec3, to: Vec3): Double {
		val yaw = Mth.wrapDegrees(EtherwarpRays.yawOf(to.x, to.z) - EtherwarpRays.yawOf(from.x, from.z))
		val pitch = EtherwarpRays.pitchOf(to.x, to.y, to.z) - EtherwarpRays.pitchOf(from.x, from.y, from.z)
		return AutoMinerScoring.turnShare(yaw.toDouble(), pitch.toDouble())
	}

	private fun scene(client: Minecraft, request: TargetRequest, snapshot: MiningSnapshot = this.snapshot): MiningScene? {
		val level = client.level ?: return none("no world")
		val player = client.player ?: return none("no player")
		val tool = request.tool ?: player.mainHandItem
		if (!HypixelOres.isMiningTool(tool)) return none("no mining tool in hand")
		val families = (request.families + request.fallbackFamilies).mapTo(HashSet()) { it.trim().lowercase() }
		val lookSpeed = request.lookSpeed.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
		return MiningScene(
			level, player, snapshot, HypixelOres.toolBreakingPower(tool),
			familyOf = HypixelOres::family,
			isTargetFamily = { _, family -> family in families },
			turnTicks = { AutoMinerScoring.botTurnTicks(it) / lookSpeed },
			obstacles = playerObstacles(client, player.eyePosition, maxOf(player.blockInteractionRange(), PickobulusHelperFeature.THROW_REACH)),
			minVisible = MIN_VISIBLE,
		)
	}

	private fun valueModel(scene: MiningScene, request: TargetRequest): MiningValueModel {
		val goal = when (request.mode) {
			Mode.BEST -> MiningSpreadAdvisor.goalValue(scene, if (request.countCommissions) CommissionTracker.activeOreCommissions() else emptyList())
			Mode.FASTEST -> AutoMinerScoring.Fastest
			Mode.MINESHAFT -> AutoMinerScoring.Mineshaft(AutoMinerScoring.wishedShaftFamily(request.wishedShaft), request.wishedBonus)
		}
		return if (request.fallbackFamilies.isEmpty()) goal else AutoMinerScoring.Fallback(goal, request.fallbackFamilies)
	}

	private fun touchesAir(pos: BlockPos, view: MiningScene.View): Boolean =
		MiningSearchCore.FACES.any { (fx, fy, fz) -> view.isAir(pos.offset(fx, fy, fz)) }

	/**
	 * A point on an open face of [center] that a throw from [start] hits first (the helper's ray, collision shapes), the
	 * [samples] of each face in turn; null when none does or [rayAllowed] runs out.
	 */
	private fun throwHit(
		scene: MiningScene, start: Vec3, center: BlockPos, view: MiningScene.View, samples: List<Pair<Double, Double>>, rayAllowed: () -> Boolean,
	): Vec3? {
		val middle = Vec3.atCenterOf(center)
		for ((fx, fy, fz) in MiningSearchCore.FACES) {
			if (!view.isAir(center.offset(fx, fy, fz))) continue
			val toStart = start.subtract(middle.add(fx * 0.5, fy * 0.5, fz * 0.5))
			if (fx * toStart.x + fy * toStart.y + fz * toStart.z <= 0.0) continue
			for ((u, v) in samples) {
				val point = when {
					fx != 0 -> middle.add(fx * FACE_POINT_OFFSET, u, v)
					fy != 0 -> middle.add(u, fy * FACE_POINT_OFFSET, v)
					else -> middle.add(u, v, fz * FACE_POINT_OFFSET)
				}
				if (point.distanceToSqr(start) > PickobulusHelperFeature.THROW_REACH * PickobulusHelperFeature.THROW_REACH) continue
				if (!rayAllowed()) return null
				val hit = scene.level.clip(ClipContext(start, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, scene.player))
				if (hit.type == HitResult.Type.BLOCK && hit.blockPos == center) return point
			}
		}
		return null
	}

	private fun <T> none(reason: String): T? {
		lastStatus = reason
		return null
	}

	private val DEFAULT_RANDOM = Random()
	private val NO_ORDER: (MiningScene.Candidate) -> Double = { 0.0 }
	/** The order's share applies to the break plus this fixed part (instant blocks still keep their order). */
	private const val ORDER_BASE_TICKS = 3.0
	/** Other players count as obstacles this far around their hitbox (rays to a block never pass closer). */
	const val PLAYER_CLEARANCE = 0.3
	/** Players this far beyond the reach can still stand in a line of sight (their hitbox reaches in). */
	private const val PLAYER_SEARCH_MARGIN = 1.0
	/** The vein of the last block is followed this far at most (the snapshot bounds it anyway). */
	private const val MAX_VEIN_BLOCKS = 512
	/** Blocks of the same ore this near the last one belong to its vein even across the hole vanished blocks left. */
	private const val VEIN_GAP_BLOCKS = 3
	/** Blocks one pick scores at most after pruning, like the advisor. */
	private const val MAX_EVALUATED = 16
	/**
	 * A target seen less than this share (about one ray of five on a face turned towards the eye) is a sliver of a block:
	 * taken only without a clearer one in reach ([MiningSearchCore.hiddenTicks]).
	 */
	private const val MIN_VISIBLE = 0.15
	/** Pickobulus targets within this many blocks of the player on each axis, unless a [PlannedOrder] throws further. */
	const val PICKOBULUS_CENTER_RADIUS = 7
	/** The fixed prediction's cube around the hit block: offsets -3..+2 on each axis ([PickobulusHelperFeature.calculate]). */
	private const val PICKOBULUS_LOW = 3
	private const val PICKOBULUS_HIGH = 2
	/** Best centres by the fixed rule that get their throw checked and, with a learned model, rescored. */
	private const val PICKOBULUS_CHECKED_CENTERS = 12
	private const val MAX_PICKOBULUS_RAYS = 96
	private const val FACE_POINT_OFFSET = 0.49
	/** The middle of a face, then points towards its corners. */
	private val THROW_SAMPLES = listOf(0.0 to 0.0, 0.3 to 0.3, 0.3 to -0.3, -0.3 to 0.3, -0.3 to -0.3)
}
