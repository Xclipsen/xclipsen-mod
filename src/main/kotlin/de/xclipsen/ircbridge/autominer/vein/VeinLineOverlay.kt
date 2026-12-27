package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.XclipsenGeometryBuffers
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * `/xclipsen dev miner line show|off|status` (developer mode, client thread): draws the standing line of a Mithril vein
 * ([VeinSurvey]) with its one-block steps and the ore it reaches and misses: the running Auto Miner's own, else one planned
 * for the vein under the crosshair. Moves nothing and changes no miner. The geometry is built once per line; a frame only
 * replays it.
 */
internal object VeinLineOverlay {
	private val buffers = XclipsenGeometryBuffers()

	/** The vein under the crosshair, planned for this overlay alone. */
	private val own = VeinSurvey()
	/** What is drawn: [own] or the Auto Miner's; null while the overlay is off. */
	private var shown: VeinSurvey? = null
	/** The line the geometry below was built for. */
	private var built: VeinLine? = null

	/** Corners of the line, x, y and z each. */
	private var points = FloatArray(0)
	private var stepBoxes: Array<AABB> = emptyArray()
	private var oreBoxes: Array<AABB> = emptyArray()

	/**
	 * Shows the line of the [running] Auto Miner's vein; without one, or with [steps] off, plans it for the crosshair block.
	 * The reason when it cannot.
	 */
	fun show(client: Minecraft, running: VeinSurvey?, steps: Boolean): String? {
		off()
		if (steps && running?.map != null) {
			shown = running
			return null
		}
		val hit = (client.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK } ?: return "look at a Mithril or Titanium block"
		own.begin(client, hit.blockPos, steps)?.let { return it }
		shown = own
		return null
	}

	fun off() {
		own.clear()
		shown = null
		forget()
	}

	private fun forget() {
		built = null
		points = FloatArray(0)
		stepBoxes = emptyArray()
		oreBoxes = emptyArray()
	}

	fun onTick(devMode: Boolean) {
		val shown = shown ?: return
		if (!devMode) return off()
		own.tick()
		val line = shown.line
		if (line !== built) {
			forget()
			built = line
			line?.let(::buildLine)
		}
		// Also when ore the map did not know grew back.
		val map = shown.map ?: return
		if (line != null && oreBoxes.size != map.size) oreBoxes = Array(map.size) { AABB(BlockPos.of(map.position(it))).inflate(-ORE_INSET) }
	}

	/** Every client-side block change ([de.xclipsen.ircbridge.mixin.LevelChunkMixin]). */
	fun onBlockStateChanged(pos: BlockPos, newState: BlockState) = own.onBlockChanged(pos, newState)

	fun onWorldChange() = off()

	fun statusLine(): String {
		val shown = shown ?: return "off"
		return "${if (shown === own) "crosshair vein" else "the Auto Miner's vein"}, ${shown.statusLine()}"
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
		val line = built ?: return
		val map = shown?.map ?: return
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
