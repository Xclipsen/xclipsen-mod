package de.xclipsen.ircbridge.minigame.ui

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.state.gui.GuiElementRenderState
import net.minecraft.client.renderer.state.gui.GuiRenderState
import org.joml.Matrix3x2f
import org.slf4j.LoggerFactory
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import kotlin.math.sqrt

/**
 * Drawing primitives for game boards. Shapes take GUI coordinates (floats allowed for centres) but are rasterised
 * in physical pixels, so circles and diagonals stay smooth at every GUI scale. Each disc, ring, line or rounded
 * rectangle is submitted as one GUI element however many pixel rows it covers ([BoardShapeSpans]); `fine = false`
 * rasterises in GUI pixels instead, for shapes too small to profit from the finer edge.
 */
object BoardPainter {
	/** Board surfaces built from the shared tokens, so every game board sits in the same monochrome frame. */
	const val BOARD_BACKGROUND = XclipsenUiTokens.SURFACE_INPUT
	const val CELL = XclipsenUiTokens.SURFACE_SETTING
	const val CELL_HOVER = XclipsenUiTokens.SURFACE_HOVER
	const val CELL_SELECTED = XclipsenUiTokens.SURFACE_SELECTED
	const val GRID_LINE = XclipsenUiTokens.BORDER_SUBTLE
	const val MARKER = XclipsenUiTokens.ACCENT
	const val HINT_TEXT = XclipsenUiTokens.TEXT_DISABLED

	/** The backdrop behind a [BoardGrid]: a dark inset with a subtle border, [padding] GUI pixels around the cells. */
	fun frame(context: GuiGraphicsExtractor, grid: BoardGrid, padding: Int = 3) {
		frame(context, grid.left - padding, grid.top - padding, grid.right + padding, grid.bottom + padding)
	}

	fun frame(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int) {
		context.fill(left, top, right, bottom, BOARD_BACKGROUND)
		outline(context, left, top, right, bottom, GRID_LINE)
	}

	/** Fills cell [index] of [grid], optionally inset by [inset] GUI pixels. */
	fun cell(context: GuiGraphicsExtractor, grid: BoardGrid, index: Int, color: Int, inset: Int = 0) {
		val left = grid.cellLeftOf(index) + inset
		val top = grid.cellTopOf(index) + inset
		context.fill(left, top, left + grid.cellSize - inset * 2, top + grid.cellSize - inset * 2, color)
	}

	fun outline(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, color: Int, thickness: Int = 1) {
		context.fill(left, top, right, top + thickness, color)
		context.fill(left, bottom - thickness, right, bottom, color)
		context.fill(left, top + thickness, left + thickness, bottom - thickness, color)
		context.fill(right - thickness, top + thickness, right, bottom - thickness, color)
	}

	/** A filled circle around ([centerX], [centerY]). */
	fun disc(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float, color: Int, fine: Boolean = true) {
		ring(context, centerX, centerY, radius, radius, color, fine)
	}

	/** A circle outline of [thickness] GUI pixels whose outer edge has [radius]. */
	fun ring(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float, thickness: Float, color: Int, fine: Boolean = true) {
		if (radius <= 0f) return
		val scale = pixelScale(fine)
		val spans = scratch.reset()
		spans.ring(centerX * scale, centerY * scale, radius * scale, (radius - thickness).coerceAtLeast(0f) * scale)
		submit(context, scale, color, spans)
	}

	/** An X of two diagonal strokes inside a square of [halfSize] around the centre. */
	fun cross(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, halfSize: Float, thickness: Float, color: Int, fine: Boolean = true) {
		line(context, centerX - halfSize, centerY - halfSize, centerX + halfSize, centerY + halfSize, thickness, color, fine)
		line(context, centerX + halfSize, centerY - halfSize, centerX - halfSize, centerY + halfSize, thickness, color, fine)
	}

	/** A straight stroke of [thickness] GUI pixels with square ends, e.g. a winning line. */
	fun line(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, thickness: Float, color: Int, fine: Boolean = true) {
		val length = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
		if (length <= 0f || thickness <= 0f) return
		val scale = pixelScale(fine)
		val spans = scratch.reset()
		spans.line(x0 * scale, y0 * scale, (x1 - x0) / length, (y1 - y0) / length, thickness * scale / 2f, length * scale)
		submit(context, scale, color, spans)
	}

	/** A rectangle with rounded corners of [radius] GUI pixels, e.g. a tile or a card. */
	fun roundedRect(context: GuiGraphicsExtractor, left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int, fine: Boolean = true) {
		if (right <= left || bottom <= top) return
		val scale = pixelScale(fine)
		val l = left * scale
		val t = top * scale
		val r = right * scale
		val b = bottom * scale
		val spans = scratch.reset()
		spans.roundedRect(l, t, r, b, (radius * scale).coerceIn(0f, minOf(r - l, b - t) / 2f))
		submit(context, scale, color, spans)
	}

	/** The GUI scale for physical-pixel shapes, or 1 to rasterise in GUI pixels when not [fine]. */
	private fun pixelScale(fine: Boolean): Int = if (fine) Minecraft.getInstance().window.guiScale.coerceAtLeast(1) else 1

	/**
	 * Submits the spans of one shape, built in units of 1/[scale] GUI pixel, as a single GUI element. A `fill` per
	 * row would cost a render state, a matrix copy and a node search each, thousands per frame on a full board.
	 */
	private fun submit(context: GuiGraphicsExtractor, scale: Int, color: Int, spans: BoardShapeSpans) {
		if (spans.count == 0) return
		val pose = Matrix3x2f(context.pose())
		if (scale != 1) pose.scale(1f / scale, 1f / scale)
		if (GuiElementAccess.submit(context, pose, color, spans)) return
		// Without access to the render state, the merged spans still go out as ordinary fills.
		val stack = context.pose()
		stack.pushMatrix()
		stack.set(pose)
		for (index in 0 until spans.count) context.fill(spans.left(index), spans.top(index), spans.right(index), spans.bottom(index), color)
		stack.popMatrix()
	}

	// Shapes are built on the render thread one at a time, so one builder is reused for all of them.
	private val scratch = BoardShapeSpans()
}

/**
 * All spans of one shape as one GUI element, with the vertices `fill` would emit for each span: the same pipeline,
 * colour and vertex order, so the pixels match a fill per span exactly.
 */
private class SpanShapeRenderState(
	private val pose: Matrix3x2f,
	private val spans: IntArray,
	private val color: Int,
	private val scissorArea: ScreenRectangle?,
	private val bounds: ScreenRectangle?,
) : GuiElementRenderState {
	override fun buildVertices(consumer: VertexConsumer) {
		var offset = 0
		while (offset < spans.size) {
			val left = spans[offset].toFloat()
			val top = spans[offset + 1].toFloat()
			val right = spans[offset + 2].toFloat()
			val bottom = spans[offset + 3].toFloat()
			consumer.addVertexWith2DPose(pose, right, bottom).setColor(color)
			consumer.addVertexWith2DPose(pose, right, top).setColor(color)
			consumer.addVertexWith2DPose(pose, left, top).setColor(color)
			consumer.addVertexWith2DPose(pose, left, bottom).setColor(color)
			offset += 4
		}
	}

	override fun pipeline(): RenderPipeline = RenderPipelines.GUI

	override fun textureSetup(): TextureSetup = TextureSetup.noTexture()

	override fun scissorArea(): ScreenRectangle? = scissorArea

	override fun bounds(): ScreenRectangle? = bounds
}

/**
 * The GUI render state and the active scissor of a [GuiGraphicsExtractor], which keeps both private. The scissor
 * stack's class is package-private, so a mixin accessor cannot name it; method handles are resolved once instead.
 * When a Minecraft update renames them, [submit] reports false and the painter falls back to plain fills.
 */
private object GuiElementAccess {
	private val LOGGER = LoggerFactory.getLogger("XclipsenBoardPainter")
	private val renderState: MethodHandle?
	private val scissor: MethodHandle?

	init {
		var state: MethodHandle? = null
		var peek: MethodHandle? = null
		try {
			val owner = GuiGraphicsExtractor::class.java
			val lookup = MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
			val stackField = owner.getDeclaredField("scissorStack")
			val stackLookup = MethodHandles.privateLookupIn(stackField.type, MethodHandles.lookup())
			val top = stackLookup.findVirtual(stackField.type, "peek", MethodType.methodType(ScreenRectangle::class.java))
			peek = MethodHandles.filterReturnValue(lookup.unreflectGetter(stackField), top)
			state = lookup.findGetter(owner, "guiRenderState", GuiRenderState::class.java)
		} catch (exception: Exception) {
			// ReflectiveOperationException for renamed members, RuntimeException (e.g. IllegalArgumentException) otherwise.
			LOGGER.warn("Board shapes fall back to one fill per span: the GUI render state is not accessible", exception)
			state = null
		}
		renderState = state
		scissor = peek.takeIf { state != null }
	}

	/** Adds the spans as one element in [pose]; false when the render state is not accessible. */
	fun submit(context: GuiGraphicsExtractor, pose: Matrix3x2f, color: Int, spans: BoardShapeSpans): Boolean {
		val stateHandle = renderState ?: return false
		val scissorHandle = scissor ?: return false
		val state = stateHandle.invoke(context) as GuiRenderState
		val scissorArea = scissorHandle.invoke(context) as ScreenRectangle?
		// The same bounds `fill` computes per rectangle, taken over the whole shape.
		val area = ScreenRectangle(spans.minLeft, spans.minTop, spans.maxRight - spans.minLeft, spans.maxBottom - spans.minTop).transformMaxBounds(pose)
		val bounds = if (scissorArea != null) scissorArea.intersection(area) else area
		state.addGuiElement(SpanShapeRenderState(pose, spans.copyData(), color, scissorArea, bounds))
		return true
	}
}
