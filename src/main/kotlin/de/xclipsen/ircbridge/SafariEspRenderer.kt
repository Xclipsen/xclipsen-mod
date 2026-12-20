package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/** How [SafariEspRenderer.renderBox] draws a box: translucent fill, wireframe outline, or both. Stored by [serializedName]. */
enum class EspBoxStyle(val serializedName: String, val displayName: String, val fill: Boolean, val outline: Boolean) {
	BOX("box", "Box", fill = true, outline = false),
	WIREFRAME("wireframe", "Wireframe", fill = false, outline = true),
	BOTH("both", "Both", fill = true, outline = true),
	;

	companion object {
		fun from(value: String?): EspBoxStyle = entries.firstOrNull {
			it.serializedName.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true)
		} ?: BOX
	}
}

/**
 * The shared x-ray ESP renderer: boxes seen through walls and tracers from the crosshair. Used by the Safari ESPs,
 * Visitor Helper, Sven 5 Solver and CH Scanner.
 */
object SafariEspRenderer {
	private val geometryBuffers = XclipsenGeometryBuffers()
	fun renderBoxes(context: LevelRenderContext, boxes: List<AABB>, color: Int, showBoxes: Boolean = true, tracerEnabled: Boolean = true) =
		renderBoxes(context, boxes, color, showBoxes, showBoxes, tracerEnabled)

	/** Like [renderBox] for many boxes of one [color]. */
	fun renderBoxes(context: LevelRenderContext, boxes: List<AABB>, color: Int, fill: Boolean, outline: Boolean, tracer: Boolean) {
		if (boxes.isEmpty() || (!fill && !outline && !tracer)) {
			return
		}
		val (red, green, blue) = ClientColor.rgbFloatChannels(color)
		draw(context) { entry, lineConsumer, fillConsumer, tracerStart ->
			for (box in boxes) {
				drawTarget(entry, lineConsumer, fillConsumer, tracerStart, box, color, red, green, blue, fill, outline, tracer)
			}
		}
	}

	/** One box in [color]: a translucent [fill], a wireframe [outline] and a [tracer] from the crosshair to its centre. */
	fun renderBox(context: LevelRenderContext, box: AABB, color: Int, fill: Boolean, outline: Boolean, tracer: Boolean) {
		if (!fill && !outline && !tracer) {
			return
		}
		val (red, green, blue) = ClientColor.rgbFloatChannels(color)
		draw(context) { entry, lineConsumer, fillConsumer, tracerStart ->
			drawTarget(entry, lineConsumer, fillConsumer, tracerStart, box, color, red, green, blue, fill, outline, tracer)
		}
	}

	private inline fun draw(context: LevelRenderContext, drawTargets: (PoseStack.Pose, VertexConsumer, VertexConsumer, Vec3) -> Unit) {
		val client = Minecraft.getInstance()
		if (client.player == null) return
		if (client.gui.hud.isHidden()) {
			return
		}

		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)
		val lineLayer = XclipsenRenderLayers.getXrayLine(OUTLINE_WIDTH)
		val fillLayer = XclipsenRenderLayers.getXrayFill()

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val lineConsumer = consumers.getBuffer(lineLayer)
		val fillConsumer = consumers.getBuffer(fillLayer)
		val tracerStart = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, TRACER_START_OFFSET)

		drawTargets(entry, lineConsumer, fillConsumer, tracerStart)

		matrices.popPose()
	}

	private fun drawTarget(
		entry: PoseStack.Pose,
		lineConsumer: VertexConsumer,
		fillConsumer: VertexConsumer,
		tracerStart: Vec3,
		box: AABB,
		color: Int,
		red: Float,
		green: Float,
		blue: Float,
		fill: Boolean,
		outline: Boolean,
		tracer: Boolean,
	) {
		if (fill) {
			XclipsenWorldRenderUtils.drawFilledBox(
				entry,
				fillConsumer,
				box.minX.toFloat(),
				box.minY.toFloat(),
				box.minZ.toFloat(),
				box.maxX.toFloat(),
				box.maxY.toFloat(),
				box.maxZ.toFloat(),
				red,
				green,
				blue,
				FILL_ALPHA,
			)
		}
		if (outline) XclipsenWorldRenderUtils.drawBox(entry, lineConsumer, box, red, green, blue, OUTLINE_ALPHA, OUTLINE_WIDTH.toFloat())
		if (tracer) drawTracer(lineConsumer, entry, tracerStart, box.center, color)
	}

	private fun drawTracer(consumer: VertexConsumer, entry: PoseStack.Pose, start: Vec3, end: Vec3, color: Int) {
		val delta = end.subtract(start)
		val lengthSquared = delta.lengthSqr()
		if (!delta.x.isFinite() || !delta.y.isFinite() || !delta.z.isFinite() || lengthSquared < 0.0001) {
			return
		}
		val length = sqrt(lengthSquared)
		val normalX = (delta.x / length).toFloat()
		val normalY = (delta.y / length).toFloat()
		val normalZ = (delta.z / length).toFloat()
		val (red, green, blue) = ClientColor.rgbChannels(color)
		consumer.addVertex(entry, start.x.toFloat(), start.y.toFloat(), start.z.toFloat())
			.setColor(red, green, blue, TRACER_ALPHA)
			.setNormal(entry, normalX, normalY, normalZ)
			.setLineWidth(OUTLINE_WIDTH.toFloat())
		consumer.addVertex(entry, end.x.toFloat(), end.y.toFloat(), end.z.toFloat())
			.setColor(red, green, blue, TRACER_ALPHA)
			.setNormal(entry, normalX, normalY, normalZ)
			.setLineWidth(OUTLINE_WIDTH.toFloat())
	}

	private const val OUTLINE_WIDTH = 2.5
	private const val TRACER_START_OFFSET = 2.0
	private const val FILL_ALPHA = 0.14f
	private const val OUTLINE_ALPHA = 0.95f
	private const val TRACER_ALPHA = 235
}
