package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.fabricmc.fabric.api.event.Event
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier

/**
 * Minecraft 26.3 removed [LevelRenderContext]'s buffer source: world geometry is submitted as custom geometry and
 * built later by the feature renderer. This keeps the batched `getBuffer` structure of the world renderers: vertices
 * are recorded per render type while the render callback runs, and each render type is submitted once per frame as a
 * single custom-geometry node that replays them. Positions and normals are recorded already transformed, exactly as
 * they were written into the old buffers.
 *
 * Instances are reused every frame, so no buffers are allocated after warm-up. Call [begin] before [getBuffer]; it clears
 * the previous frame's vertices on the first call of a frame and is a no-op afterwards, so one instance can be shared
 * by several callers or called in a loop like the old shared buffer source.
 */
class XclipsenGeometryBuffers {
	private val layers = ArrayList<Layer>(4)
	private var activeLayers = 0
	private var context: LevelRenderContext? = null
	private var frame = -1L

	fun begin(context: LevelRenderContext): XclipsenGeometryBuffers {
		this.context = context
		if (frame != currentFrame) {
			frame = currentFrame
			for (index in 0 until activeLayers) layers[index].reset()
			activeLayers = 0
		}
		return this
	}

	fun getBuffer(renderType: RenderType): VertexConsumer {
		for (index in 0 until activeLayers) {
			val layer = layers[index]
			if (layer.renderType === renderType) return layer
		}
		val layer = if (activeLayers < layers.size) layers[activeLayers] else Layer().also(layers::add)
		activeLayers++
		layer.renderType = renderType
		val context = checkNotNull(context) { "begin() must be called before getBuffer()" }
		context.submitNodeCollector().submitCustomGeometry(context.poseStack(), renderType, layer)
		return layer
	}

	private class Layer : VertexConsumer, SubmitNodeCollector.CustomGeometryRenderer {
		var renderType: RenderType? = null
		private var floats = FloatArray(INITIAL_VERTICES * FLOAT_STRIDE)
		private var ints = IntArray(INITIAL_VERTICES * INT_STRIDE)
		private var vertexCount = 0

		fun reset() {
			vertexCount = 0
			renderType = null
		}

		override fun render(pose: PoseStack.Pose, buffer: VertexConsumer) {
			for (vertex in 0 until vertexCount) {
				val f = vertex * FLOAT_STRIDE
				val i = vertex * INT_STRIDE
				val flags = ints[i + 1]
				buffer.addVertex(floats[f], floats[f + 1], floats[f + 2])
				if (flags and HAS_COLOR != 0) buffer.setColor(ints[i])
				if (flags and HAS_NORMAL != 0) buffer.setNormal(floats[f + 3], floats[f + 4], floats[f + 5])
				if (flags and HAS_LINE_WIDTH != 0) buffer.setLineWidth(floats[f + 6])
			}
		}

		override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
			if ((vertexCount + 1) * FLOAT_STRIDE > floats.size) {
				floats = floats.copyOf(floats.size * 2)
				ints = ints.copyOf(ints.size * 2)
			}
			val f = vertexCount * FLOAT_STRIDE
			floats[f] = x
			floats[f + 1] = y
			floats[f + 2] = z
			ints[vertexCount * INT_STRIDE + 1] = 0
			vertexCount++
			return this
		}

		override fun setColor(r: Int, g: Int, b: Int, a: Int): VertexConsumer =
			setColor((a and 0xFF shl 24) or (r and 0xFF shl 16) or (g and 0xFF shl 8) or (b and 0xFF))

		override fun setColor(color: Int): VertexConsumer {
			val i = (vertexCount - 1) * INT_STRIDE
			ints[i] = color
			ints[i + 1] = ints[i + 1] or HAS_COLOR
			return this
		}

		override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer {
			val f = (vertexCount - 1) * FLOAT_STRIDE
			floats[f + 3] = x
			floats[f + 4] = y
			floats[f + 5] = z
			val i = (vertexCount - 1) * INT_STRIDE + 1
			ints[i] = ints[i] or HAS_NORMAL
			return this
		}

		override fun setLineWidth(width: Float): VertexConsumer {
			floats[(vertexCount - 1) * FLOAT_STRIDE + 6] = width
			val i = (vertexCount - 1) * INT_STRIDE + 1
			ints[i] = ints[i] or HAS_LINE_WIDTH
			return this
		}

		// The xray, line and debug-fill render types used by the world renderers have no texture, overlay or light.
		override fun setUv(u: Float, v: Float): VertexConsumer = this

		override fun setUv1(u: Int, v: Int): VertexConsumer = this

		override fun setUv2(u: Int, v: Int): VertexConsumer = this

		override fun setUv3(u: Float, v: Float): VertexConsumer = this
	}

	companion object {
		private val FRAME_PHASE = Identifier.fromNamespaceAndPath("xclipsen", "geometry_frame")
		private var currentFrame = 0L

		/** Advances the frame before any world render callback runs; the previous frame's submits are built by then. */
		fun registerFrameCounter() {
			LevelRenderEvents.COLLECT_SUBMITS.addPhaseOrdering(FRAME_PHASE, Event.DEFAULT_PHASE)
			LevelRenderEvents.COLLECT_SUBMITS.register(FRAME_PHASE) { currentFrame++ }
		}

		private const val INITIAL_VERTICES = 256
		private const val FLOAT_STRIDE = 7
		private const val INT_STRIDE = 2
		private const val HAS_COLOR = 1
		private const val HAS_NORMAL = 2
		private const val HAS_LINE_WIDTH = 4
	}
}
