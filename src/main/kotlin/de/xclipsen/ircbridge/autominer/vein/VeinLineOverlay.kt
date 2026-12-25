package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.XclipsenGeometryBuffers
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkCells
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale

/**
 * `/xclipsen dev miner line show|off|status` (developer mode, client thread): plans the standing line of the Mithril vein
 * under the crosshair ([VeinLinePlanner], a slice per tick) and draws it with its one-block steps and the ore it reaches
 * and misses. Moves nothing and changes no miner. The geometry is built once per plan; a frame only replays it.
 */
internal object VeinLineOverlay {
	private val buffers = XclipsenGeometryBuffers()

	private var map: VeinMap? = null
	private var planner: VeinLinePlanner? = null
	private var steps = true
	private var ticks = 0
	private var nanos = 0L
	private var worstNanos = 0L

	/** Corners of the line, x, y and z each. */
	private var points = FloatArray(0)
	private var stepBoxes: Array<AABB> = emptyArray()
	private var oreBoxes: Array<AABB> = emptyArray()

	/** Starts planning for the crosshair block from where the player stands; the reason when it cannot. */
	fun show(client: Minecraft, steps: Boolean): String? {
		val player = client.player ?: return "not in a world"
		val level = client.level ?: return "not in a world"
		val hit = (client.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK } ?: return "look at a Mithril or Titanium block"
		if (VeinMap.kindOf(level.getBlockState(hit.blockPos)) == VeinMap.NONE) return "no Mithril or Titanium under the crosshair"
		val cells = EtherwarpRays.levelCells(level)
		val start = WalkCells.standingCell(cells, player.x, player.y, player.z) ?: return "not standing on a walkable cell"
		off()
		this.steps = steps
		val map = VeinMap(hit.blockPos.asLong())
		planner = VeinLinePlanner(map, cells, oresOf(level), start, steps)
		this.map = map
		return null
	}

	fun off() {
		map = null
		planner = null
		ticks = 0
		nanos = 0L
		worstNanos = 0L
		points = FloatArray(0)
		stepBoxes = emptyArray()
		oreBoxes = emptyArray()
	}

	fun onTick(devMode: Boolean) {
		val planner = planner ?: return
		if (!devMode) return off()
		if (planner.status == VeinLinePlanner.Status.RUNNING) {
			val began = System.nanoTime()
			planner.run(CHECKS_PER_TICK)
			val took = System.nanoTime() - began
			ticks++
			nanos += took
			worstNanos = maxOf(worstNanos, took)
			planner.line?.let(::buildLine)
		}
		// Also when ore the map did not know grew back.
		val map = map ?: return
		if (planner.line != null && oreBoxes.size != map.size) oreBoxes = Array(map.size) { AABB(BlockPos.of(map.position(it))).inflate(-ORE_INSET) }
	}

	/** Every client-side block change ([de.xclipsen.ircbridge.mixin.LevelChunkMixin]): mined and regrown ore. */
	fun onBlockStateChanged(pos: BlockPos, newState: BlockState) {
		val map = map ?: return
		val level = Minecraft.getInstance().level ?: return
		map.onBlockChanged(pos.asLong(), VeinMap.kindOf(newState), EtherwarpRays.levelCells(level))
	}

	fun onWorldChange() = off()

	fun statusLine(): String {
		val planner = planner ?: return "off"
		val map = map ?: return "off"
		val cost = String.format(Locale.ROOT, "planned=%d ticks (%.1f ms, worst %.1f ms), cells=%d, checks=%d", ticks, nanos / 1.0e6, worstNanos / 1.0e6, planner.cellCount, planner.sightChecks)
		val vein = "plan=${planner.status.name.lowercase()}, steps=${if (steps) "on" else "off"}, vein=${map.size} (${map.aliveCount} standing)"
		val line = planner.line ?: return "$vein, $cost"
		return "$vein, reached=${share(line.reached, line.blocks)}, fromThisFloor=${share(planner.seenFromGround, line.blocks)}, " +
			String.format(Locale.ROOT, "length=%.1f, ", line.length) +
			"stepsUp=${line.steps.count { it.rise > 0 }}, stepsDown=${line.steps.count { it.rise < 0 }}, grownSince=${map.size - line.blocks}, $cost"
	}

	private fun share(blocks: Int, of: Int): String = "$blocks (${blocks * 100 / of}%)"

	private fun oresOf(level: ClientLevel): VeinMap.Ores {
		val mutable = BlockPos.MutableBlockPos()
		return VeinMap.Ores { x, y, z -> VeinMap.kindOf(level.getBlockState(mutable.set(x, y, z))) }
	}

	// ── Drawing ─────────────────────────────────────────────────────────

	private fun buildLine(line: VeinLine) {
		val corners = maxOf(2, (line.length / POINT_SPACING).toInt() + 1)
		points = FloatArray(corners * 3)
		for (i in 0 until corners) {
			val s = line.length * i / (corners - 1)
			points[i * 3] = line.x(s).toFloat()
			points[i * 3 + 1] = (line.feetY(s) + LINE_HEIGHT).toFloat()
			points[i * 3 + 2] = line.z(s).toFloat()
		}
		// Both ends (one place on a line without length), then the steps.
		val marks = listOf(0.0, line.length) + line.steps.map { it.s }
		stepBoxes = Array(marks.size) {
			val size = if (it < 2) END_SIZE else STEP_SIZE
			AABB.ofSize(Vec3(line.x(marks[it]), line.feetY(marks[it]) + LINE_HEIGHT, line.z(marks[it])), size, size, size)
		}
	}

	fun render(context: LevelRenderContext) {
		if (oreBoxes.isEmpty()) return
		val line = planner?.line ?: return
		val map = map ?: return
		if (Minecraft.getInstance().gui.hud.isHidden()) return
		val camera = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		matrices.pushPose()
		matrices.translate(-camera.x, -camera.y, -camera.z)
		val entry = matrices.last()
		val consumer = buffers.begin(context).getBuffer(XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble()))
		for (block in oreBoxes.indices) {
			val color = if (!map.isAlive(block)) MINED else if (line.along(block).isNaN()) MISSED else REACHED
			XclipsenWorldRenderUtils.drawBox(entry, consumer, oreBoxes[block], color[0], color[1], color[2], color[3], ORE_LINE_WIDTH)
		}
		for (i in 3 until points.size step 3) {
			XclipsenWorldRenderUtils.drawSegment(
				entry, consumer, points[i - 3], points[i - 2], points[i - 1], points[i], points[i + 1], points[i + 2],
				LINE[0], LINE[1], LINE[2], LINE[3], LINE_WIDTH,
			)
		}
		for (mark in stepBoxes.indices) {
			val color = if (mark < 2) LINE else STEP
			XclipsenWorldRenderUtils.drawBox(entry, consumer, stepBoxes[mark], color[0], color[1], color[2], color[3], LINE_WIDTH)
		}
		matrices.popPose()
	}

	/** Sight checks per tick: about a millisecond, a normal vein is planned within a second. */
	private const val CHECKS_PER_TICK = 1000

	private const val POINT_SPACING = 0.5
	private const val LINE_HEIGHT = 0.1
	private const val LINE_WIDTH = 3.0f
	private const val ORE_LINE_WIDTH = 1.5f
	/** Ore boxes sit inside their block, so neighbours of different colours stay apart. */
	private const val ORE_INSET = 0.1
	private const val END_SIZE = 0.3
	private const val STEP_SIZE = 0.2

	/** Colours of this debug overlay: the line pink, its steps amber, ore in reach green, out of reach red, mined grey. */
	private val LINE = floatArrayOf(1.0f, 0.3f, 0.7f, 1.0f)
	private val STEP = floatArrayOf(1.0f, 0.75f, 0.25f, 1.0f)
	private val REACHED = floatArrayOf(0.35f, 0.9f, 0.45f, 0.6f)
	private val MISSED = floatArrayOf(1.0f, 0.35f, 0.3f, 0.6f)
	private val MINED = floatArrayOf(0.6f, 0.6f, 0.6f, 0.35f)
}
