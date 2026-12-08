package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.XclipsenGeometryBuffers
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB

/**
 * Draws the running plan of the bot that drives the player (one at a time, [de.xclipsen.ircbridge.automation.AutomationControl]);
 * geometry is built once per plan so the frame callback only replays floats, without allocating.
 */
internal object PathRenderer {
	private val geometryBuffers = XclipsenGeometryBuffers()
	/** x0, y0, z0, x1, y1, z1, kind per segment. */
	private var segments = FloatArray(0)
	private var targetBoxes: List<AABB> = emptyList()

	fun setPlan(startX: Double, startY: Double, startZ: Double, steps: List<TravelStep>) {
		val values = FloatArray(steps.size * 7)
		var previousX = startX
		var previousY = startY + LINE_OFFSET
		var previousZ = startZ
		val boxes = ArrayList<AABB>()
		steps.forEachIndexed { index, step ->
			val x = BlockPos.getX(step.to) + 0.5
			val y = BlockPos.getY(step.to) + LINE_OFFSET
			val z = BlockPos.getZ(step.to) + 0.5
			val offset = index * 7
			values[offset] = previousX.toFloat()
			values[offset + 1] = previousY.toFloat()
			values[offset + 2] = previousZ.toFloat()
			values[offset + 3] = x.toFloat()
			values[offset + 4] = y.toFloat()
			values[offset + 5] = z.toFloat()
			values[offset + 6] = step.kind.ordinal.toFloat()
			if (step.kind == TravelStepKind.ETHER && step.target != EtherwarpRays.NONE) boxes += AABB(BlockPos.of(step.target)).inflate(0.002)
			previousX = x
			previousY = y
			previousZ = z
		}
		segments = values
		targetBoxes = boxes
	}

	fun clear() {
		segments = FloatArray(0)
		targetBoxes = emptyList()
	}

	fun render(context: LevelRenderContext) {
		if (segments.isEmpty()) return
		val client = Minecraft.getInstance()
		if (client.player == null || client.gui.hud.isHidden()) return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val consumer = geometryBuffers.begin(context).getBuffer(XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble()))
		var offset = 0
		while (offset + 6 < segments.size) {
			val color = KIND_COLORS[segments[offset + 6].toInt().coerceIn(0, KIND_COLORS.size - 1)]
			XclipsenWorldRenderUtils.drawSegment(
				entry,
				consumer,
				segments[offset],
				segments[offset + 1],
				segments[offset + 2],
				segments[offset + 3],
				segments[offset + 4],
				segments[offset + 5],
				color[0],
				color[1],
				color[2],
				LINE_ALPHA,
				LINE_WIDTH,
			)
			offset += 7
		}
		val ether = KIND_COLORS[TravelStepKind.ETHER.ordinal]
		// Indexed: no iterator per frame.
		val boxes = targetBoxes
		for (index in boxes.indices) {
			XclipsenWorldRenderUtils.drawBox(entry, consumer, boxes[index], ether[0], ether[1], ether[2], LINE_ALPHA, LINE_WIDTH)
		}
		matrices.popPose()
	}

	private const val LINE_OFFSET = 0.1
	private const val LINE_WIDTH = 2.0f
	private const val LINE_ALPHA = 0.9f

	/** Path colours by step kind (walk green, etherwarp purple, instant transmission amber): bot-only debug overlay. */
	private val KIND_COLORS = arrayOf(
		floatArrayOf(0.35f, 0.9f, 0.45f),
		floatArrayOf(0.75f, 0.45f, 1.0f),
		floatArrayOf(1.0f, 0.75f, 0.25f),
	)
}
