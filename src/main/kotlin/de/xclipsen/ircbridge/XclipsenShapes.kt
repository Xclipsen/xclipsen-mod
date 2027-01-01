package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.RenderPipeline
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
 * Shared GUI shapes for every screen: rounded rectangles (filled, horizontal gradient, frame), discs, rings and
 * lines. Shapes take GUI coordinates (floats allowed) but are rasterised in physical pixels, so curves stay
 * smooth at every GUI scale; `fine = false` rasterises in GUI pixels instead, for shapes too small to profit from it.
 * Each shape is submitted as one GUI element however many pixel rows it covers ([XclipsenShapeSpans]).
 *
 * Rounded corners are capped at half the pixel height and width, so no row is covered twice and translucent fills
 * (glass cards, pills) stay even.
 */
object XclipsenShapes {
	/** A rectangle with rounded corners of [radius] GUI pixels, e.g. a card, a window or a switch pill. */
	fun roundedRect(context: GuiGraphicsExtractor, left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int, fine: Boolean = true) {
		roundedRectGradient(context, left, top, right, bottom, radius, color, color, fine)
	}

	fun roundedRect(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, radius: Int, color: Int, fine: Boolean = true) {
		roundedRectGradient(context, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), radius.toFloat(), color, color, fine)
	}

	/**
	 * A rounded rectangle filled with a horizontal gradient from [leftColor] at its left edge to [rightColor] at its
	 * right edge (ARGB, alpha included), e.g. the filled part of a switch or slider in the accent gradient.
	 */
	fun roundedRectGradient(
		context: GuiGraphicsExtractor,
		left: Float,
		top: Float,
		right: Float,
		bottom: Float,
		radius: Float,
		leftColor: Int,
		rightColor: Int,
		fine: Boolean = true,
	) {
		if (right <= left || bottom <= top) return
		val scale = pixelScale(fine)
		val l = left * scale
		val t = top * scale
		val r = right * scale
		val b = bottom * scale
		val spans = scratch.reset()
		spans.roundedRect(l, t, r, b, cornerPixels(radius * scale, l, t, r, b))
		submit(context, scale, leftColor, rightColor, l, r, spans)
	}

	fun roundedRectGradient(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, radius: Int, leftColor: Int, rightColor: Int, fine: Boolean = true) {
		roundedRectGradient(context, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), radius.toFloat(), leftColor, rightColor, fine)
	}

	/** The border of a rounded rectangle, [thickness] GUI pixels wide inside its edge, e.g. a card or window outline. */
	fun roundedFrame(
		context: GuiGraphicsExtractor,
		left: Float,
		top: Float,
		right: Float,
		bottom: Float,
		radius: Float,
		thickness: Float,
		color: Int,
		fine: Boolean = true,
	) {
		if (right <= left || bottom <= top || thickness <= 0f) return
		val scale = pixelScale(fine)
		val l = left * scale
		val t = top * scale
		val r = right * scale
		val b = bottom * scale
		val spans = scratch.reset()
		spans.roundedFrame(l, t, r, b, cornerPixels(radius * scale, l, t, r, b), thickness * scale)
		submit(context, scale, color, color, l, r, spans)
	}

	fun roundedFrame(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, radius: Int, color: Int, thickness: Int = XclipsenUiTokens.BORDER_WIDTH, fine: Boolean = true) {
		roundedFrame(context, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), radius.toFloat(), thickness.toFloat(), color, fine)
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
		submit(context, scale, color, color, 0f, 0f, spans)
	}

	/** A straight stroke of [thickness] GUI pixels with square ends. */
	fun line(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, thickness: Float, color: Int, fine: Boolean = true) {
		val length = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
		if (length <= 0f || thickness <= 0f) return
		val scale = pixelScale(fine)
		val spans = scratch.reset()
		spans.line(x0 * scale, y0 * scale, (x1 - x0) / length, (y1 - y0) / length, thickness * scale / 2f, length * scale)
		submit(context, scale, color, color, 0f, 0f, spans)
	}

	/** The GUI scale for physical-pixel shapes, or 1 to rasterise in GUI pixels when not [fine]. */
	fun pixelScale(fine: Boolean = true): Int = if (fine) Minecraft.getInstance().window.guiScale.coerceAtLeast(1) else 1

	/** Caps a corner so the top and bottom corner rows never meet: an overlap would double translucent rows. */
	private fun cornerPixels(corner: Float, l: Float, t: Float, r: Float, b: Float): Float {
		val width = Math.round(r) - Math.round(l)
		val height = Math.round(b) - Math.round(t)
		return corner.coerceIn(0f, (minOf(width, height) / 2).toFloat().coerceAtLeast(0f))
	}

	/**
	 * Submits the spans of one shape, built in units of 1/[scale] GUI pixel, as a single GUI element. A `fill` per
	 * row would cost a render state, a matrix copy and a node search each, thousands per frame on a full board.
	 */
	private fun submit(
		context: GuiGraphicsExtractor,
		scale: Int,
		leftColor: Int,
		rightColor: Int,
		gradientLeft: Float,
		gradientRight: Float,
		spans: XclipsenShapeSpans,
	) {
		if (spans.count == 0) return
		val pose = Matrix3x2f(context.pose())
		if (scale != 1) pose.scale(1f / scale, 1f / scale)
		val data = spans.copyData()
		val count = spans.count
		val submitted = GuiElementAccess.submit(context, pose, spans.minLeft.toFloat(), spans.minTop.toFloat(), spans.maxRight.toFloat(), spans.maxBottom.toFloat()) { scissor, bounds ->
			SpanShapeRenderState(pose, data, count, leftColor, rightColor, gradientLeft, gradientRight, scissor, bounds)
		}
		if (submitted) return
		// Without access to the render state, the merged spans still go out as ordinary fills (gradients flatten).
		val stack = context.pose()
		stack.pushMatrix()
		stack.set(pose)
		for (index in 0 until count) context.fill(spans.left(index), spans.top(index), spans.right(index), spans.bottom(index), leftColor)
		stack.popMatrix()
	}

	// Shapes are built on the render thread one at a time, so one builder is reused for all of them.
	private val scratch = XclipsenShapeSpans()
}

/**
 * All spans of one shape as one GUI element, with the vertices `fill` would emit for each span: the same pipeline,
 * vertex order and (without a gradient) colour, so the pixels match a fill per span exactly. With a gradient, each
 * vertex takes the colour at its x between [gradientLeft] and [gradientRight].
 */
private class SpanShapeRenderState(
	private val pose: Matrix3x2f,
	private val spans: IntArray,
	private val count: Int,
	private val leftColor: Int,
	private val rightColor: Int,
	private val gradientLeft: Float,
	private val gradientRight: Float,
	private val scissorArea: ScreenRectangle?,
	private val bounds: ScreenRectangle?,
) : GuiElementRenderState {
	override fun buildVertices(consumer: VertexConsumer) {
		val gradient = leftColor != rightColor && gradientRight > gradientLeft
		var offset = 0
		val end = count * 4
		while (offset < end) {
			val left = spans[offset].toFloat()
			val top = spans[offset + 1].toFloat()
			val right = spans[offset + 2].toFloat()
			val bottom = spans[offset + 3].toFloat()
			val leftEdge = if (gradient) colorAt(left) else leftColor
			val rightEdge = if (gradient) colorAt(right) else leftColor
			consumer.addVertexWith2DPose(pose, right, bottom).setColor(rightEdge)
			consumer.addVertexWith2DPose(pose, right, top).setColor(rightEdge)
			consumer.addVertexWith2DPose(pose, left, top).setColor(leftEdge)
			consumer.addVertexWith2DPose(pose, left, bottom).setColor(leftEdge)
			offset += 4
		}
	}

	private fun colorAt(x: Float): Int = XclipsenMotion.lerpColor(leftColor, rightColor, (x - gradientLeft) / (gradientRight - gradientLeft))

	override fun pipeline(): RenderPipeline = RenderPipelines.GUI

	override fun textureSetup(): TextureSetup = TextureSetup.noTexture()

	override fun scissorArea(): ScreenRectangle? = scissorArea

	override fun bounds(): ScreenRectangle? = bounds
}

/**
 * The GUI render state and the active scissor of a [GuiGraphicsExtractor], which keeps both private. The scissor
 * stack's class is package-private, so a mixin accessor cannot name it; method handles are resolved once instead.
 * When a Minecraft update renames them, [submit] reports false and the shapes fall back to plain fills.
 */
private object GuiElementAccess {
	private val LOGGER = LoggerFactory.getLogger("XclipsenShapes")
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
			LOGGER.warn("GUI shapes fall back to one fill per span: the GUI render state is not accessible", exception)
			state = null
		}
		renderState = state
		scissor = peek.takeIf { state != null }
	}

	/**
	 * Adds the element [create] builds for the area from ([left], [top]) to ([right], [bottom]) in [pose]; false when
	 * the render state is not accessible. [create] receives the active scissor and the clipped screen bounds.
	 */
	inline fun submit(
		context: GuiGraphicsExtractor,
		pose: Matrix3x2f,
		left: Float,
		top: Float,
		right: Float,
		bottom: Float,
		create: (ScreenRectangle?, ScreenRectangle?) -> GuiElementRenderState,
	): Boolean {
		val stateHandle = renderState ?: return false
		val scissorHandle = scissor ?: return false
		val state = stateHandle.invoke(context) as GuiRenderState
		val scissorArea = scissorHandle.invoke(context) as ScreenRectangle?
		// The same bounds `fill` computes per rectangle, taken over the whole shape.
		val x = Math.floor(left.toDouble()).toInt()
		val y = Math.floor(top.toDouble()).toInt()
		val area = ScreenRectangle(x, y, Math.ceil(right.toDouble()).toInt() - x, Math.ceil(bottom.toDouble()).toInt() - y).transformMaxBounds(pose)
		val bounds = if (scissorArea != null) scissorArea.intersection(area) else area
		state.addGuiElement(create(scissorArea, bounds))
		return true
	}
}
