package de.xclipsen.testmod

import de.xclipsen.ircbridge.HypixelOres
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.TreeMap
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The stand-in miner of the mining auto test until the Auto Miner exists: it looks at the centre of a visible face of
 * the nearest ore in reach and holds the attack key, so vanilla sends the dig actions (start, abort) exactly as for a
 * player; when the block is gone (bedrock or air) it looks at the next one. A target the crosshair does not reach (it lands on
 * another block) is skipped for a while. It measures on the client how many ticks each block took from the start until
 * the break arrived. Client thread only.
 */
object ScriptedMiner {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/miner")
	private const val REACH = 4.5

	/** Ticks the crosshair may sit on another block before the target is skipped (the pick runs once per frame). */
	private const val MISS_TICKS = 10
	private const val SKIP_TICKS = 100

	/** How far inside a face the aim point lies. */
	private const val FACE_INSET = 0.05

	/** Aim points on a face: its centre, then a quarter block towards each edge. */
	private val FACE_OFFSETS = listOf(0.0 to 0.0, 0.25 to 0.0, -0.25 to 0.0, 0.0 to 0.25, 0.0 to -0.25)

	/**
	 * An aim point counts only when rays this far beside it reach the block too: vanilla's crosshair ray (float angles)
	 * differs slightly from the computed one and must not end on a neighbour whose edge the ray grazes.
	 */
	private const val AIM_MARGIN = 0.08

	var running = false
		private set

	/** Only blocks this accepts are mined (the commission walker's goal family); null mines every ore. */
	var filter: ((net.minecraft.world.level.block.state.BlockState) -> Boolean)? = null

	/** A block is targeted right now (false: nothing minable in reach, or between blocks). */
	val hasTarget: Boolean get() = target != null

	/** Blocks broken since the game started. */
	val breakCount: Int get() = breaks
	private var target: BlockPos? = null
	private var aimPoint: Vec3? = null
	private var missTicks = 0
	private var clientTicks = 0
	private val skipped = HashMap<BlockPos, Int>()
	private var targetBlock = ""
	private var targetRequired = 0

	/** Client ticks since the crosshair was on [target] with the dig running, or -1 before. */
	private var digTicks = -1
	private var breaks = 0
	private var lost = 0
	private var idleTicks = 0

	/** "block expected=N" to client ticks to count. */
	private val timings = TreeMap<String, TreeMap<Int, Int>>()

	fun start(client: Minecraft) {
		running = true
		target = null
		digTicks = -1
		skipped.clear()
		LOGGER.info("[MiningScript] started")
	}

	fun stop(client: Minecraft) {
		if (!running) return
		running = false
		target = null
		client.options.keyAttack.setDown(false)
		LOGGER.info("[MiningScript] stopped after {} breaks", breaks)
	}

	fun tick(client: Minecraft) {
		if (!running) return
		val player = client.player ?: return
		val level = client.level ?: return
		val gameMode = client.gameMode ?: return
		clientTicks++
		skipped.values.removeIf { it <= clientTicks }
		target?.let { current ->
			val state = level.getBlockState(current)
			if (state.`is`(Blocks.BEDROCK) || state.isAir) {
				// Broke: the server's bedrock or air arrived (or the pingless prediction removed it).
				breaks++
				// 0: the block went before the client's dig even showed (pingless prediction, or Mining Spread took it).
				timings.getOrPut("$targetBlock expected=${targetRequired}t") { TreeMap() }.merge(digTicks.coerceAtLeast(0), 1, Int::plus)
				LOGGER.info("[MiningScript] BROKE {} at {} client={}t expected={}t", targetBlock, current.toShortString(), digTicks, targetRequired)
				target = null
			} else {
				aimPoint = if (requiredTicks(player, level, current) == null) null else aimPoint(player, level, current)
				if (aimPoint == null) {
					lost++
					target = null
				}
			}
		}
		if (target == null) {
			target = findTarget(player, level)?.also { found ->
				targetBlock = blockName(level, found)
				targetRequired = requiredTicks(player, level, found) ?: 0
				aimPoint = aimPoint(player, level, found)
				digTicks = -1
				missTicks = 0
			}
		}
		val current = target
		val point = aimPoint
		if (current == null || point == null) {
			idleTicks++
			client.options.keyAttack.setDown(false)
			return
		}
		aim(player, point)
		client.options.keyAttack.setDown(true)
		val hit = client.hitResult
		val onTarget = hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos == current
		if (digTicks < 0 && gameMode.isDestroying && onTarget) digTicks = 0
		if (digTicks >= 0) digTicks++
		missTicks = if (onTarget) 0 else missTicks + 1
		if (missTicks > MISS_TICKS) {
			LOGGER.info("[MiningScript] skipping {} at {}: the crosshair stays on {}", targetBlock, current.toShortString(), (hit as? BlockHitResult)?.blockPos?.toShortString())
			skipped[current] = clientTicks + SKIP_TICKS
			lost++
			target = null
		}
	}

	fun statusLine(): String = "target=${target?.toShortString() ?: "none"} $targetBlock breaks=$breaks lost=$lost idle=${idleTicks}t"

	/** Client-side break times per block and expected server ticks (start sent to break seen). */
	fun summaryLines(): List<String> {
		val lines = ArrayList<String>()
		lines += "client breaks=$breaks lost=$lost idleTicks=$idleTicks"
		for ((key, histogram) in timings) {
			lines += "client $key n=${histogram.values.sum()} seen=${histogram.entries.joinToString(",") { "${it.key}t x${it.value}" }}"
		}
		return lines
	}

	private fun requiredTicks(player: LocalPlayer, level: Level, pos: BlockPos): Int? {
		if (player.eyePosition.distanceTo(Vec3.atCenterOf(pos)) > REACH) return null
		return MiningOreRules.miningTicks(level.getBlockState(pos).block, pos.z, HypixelOres.toolBreakingPower(player.mainHandItem), MiningBridge.miningSpeed)
	}

	/** The nearest ore in reach with a robust aim point. */
	private fun findTarget(player: LocalPlayer, level: Level): BlockPos? {
		val eye = player.eyePosition
		val radius = ceil(REACH).toInt()
		val origin = BlockPos.containing(eye)
		val candidates = ArrayList<Pair<BlockPos, Double>>()
		for (pos in BlockPos.betweenClosed(origin.offset(-radius, -radius, -radius), origin.offset(radius, radius, radius))) {
			val distance = eye.distanceToSqr(Vec3.atCenterOf(pos))
			if (distance > REACH * REACH || pos in skipped || requiredTicks(player, level, pos) == null) continue
			if (filter?.invoke(level.getBlockState(pos)) == false) continue
			candidates += pos.immutable() to distance
		}
		candidates.sortBy { it.second }
		return candidates.firstOrNull { aimPoint(player, level, it.first) != null }?.first
	}

	/**
	 * A point just inside a face of [pos] that the eye sees with a margin ([AIM_MARGIN]), nearest faces first, or null
	 * when no face is robustly visible.
	 */
	private fun aimPoint(player: LocalPlayer, level: Level, pos: BlockPos): Vec3? {
		val eye = player.eyePosition
		val center = Vec3.atCenterOf(pos)
		val faces = Direction.entries.mapNotNull { direction ->
			val normal = Vec3(direction.stepX.toDouble(), direction.stepY.toDouble(), direction.stepZ.toDouble())
			val face = center.add(normal.scale(0.5))
			if (eye.subtract(face).dot(normal) <= 0.0) null else direction to eye.distanceToSqr(face)
		}.sortedBy { it.second }
		for ((direction, _) in faces) {
			val normal = Vec3(direction.stepX.toDouble(), direction.stepY.toDouble(), direction.stepZ.toDouble())
			val (u, v) = faceAxes(direction)
			val inset = center.add(normal.scale(0.5 - FACE_INSET))
			for ((du, dv) in FACE_OFFSETS) {
				val point = inset.add(u.scale(du)).add(v.scale(dv))
				if (eye.distanceToSqr(point) > REACH * REACH) continue
				val probes = listOf(point, point.add(u.scale(AIM_MARGIN)), point.subtract(u.scale(AIM_MARGIN)), point.add(v.scale(AIM_MARGIN)), point.subtract(v.scale(AIM_MARGIN)))
				if (probes.all { reaches(player, level, eye, it, pos) }) return point
			}
		}
		return null
	}

	private fun faceAxes(direction: Direction): Pair<Vec3, Vec3> = when (direction.axis) {
		Direction.Axis.X -> Vec3(0.0, 1.0, 0.0) to Vec3(0.0, 0.0, 1.0)
		Direction.Axis.Y -> Vec3(1.0, 0.0, 0.0) to Vec3(0.0, 0.0, 1.0)
		Direction.Axis.Z -> Vec3(1.0, 0.0, 0.0) to Vec3(0.0, 1.0, 0.0)
	}

	private fun reaches(player: LocalPlayer, level: Level, eye: Vec3, point: Vec3, pos: BlockPos): Boolean {
		val hit = level.clip(ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
		return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
	}

	private fun aim(player: LocalPlayer, point: Vec3) {
		val delta = point.subtract(player.eyePosition)
		val horizontal = sqrt(delta.x * delta.x + delta.z * delta.z)
		val yaw = Math.toDegrees(atan2(delta.z, delta.x)).toFloat() - 90f
		val pitch = (-Math.toDegrees(atan2(delta.y, horizontal))).toFloat()
		player.yRot = yaw
		player.xRot = pitch
		player.yRotO = yaw
		player.xRotO = pitch
	}

	private fun blockName(level: Level, pos: BlockPos): String =
		net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).block).path
}
