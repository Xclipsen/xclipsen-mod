package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.phys.Vec3
import java.util.UUID

object ShulkerTracerRenderer {
	private val completedShulkerIds = LinkedHashSet<UUID>()
	private var lastWorld: ClientLevel? = null
	private var cachedShulkers: List<Shulker> = emptyList()
	private var scanCountdown = 0
	/** Nearest-neighbour order from the camera, rebuilt once per tick; frames only interpolate these entities. */
	private val orderedPath = ArrayList<Shulker>()
	private val remainingScratch = ArrayList<Shulker>()
	private var cachedColorHex: String? = null
	private var cachedColor = DEFAULT_LINE_COLOR

	/** Finds shulkers on a bounded tick interval so the frame callback only interpolates the cached entities. */
	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val world = client.level
		val lineMode = config?.shulkerTracerLineMode?.coerceIn(0, 3) ?: 0
		if (config == null || world == null || !config.hideonleafHelperEnabled || lineMode == 0) {
			cachedShulkers = emptyList()
			orderedPath.clear()
			scanCountdown = 0
			return
		}
		if (scanCountdown-- <= 0) {
			scanCountdown = SCAN_INTERVAL_TICKS - 1
			cachedShulkers = world.entitiesForRendering().filterIsInstance<Shulker>()
		}
		rebuildPath(world, client.gameRenderer.mainCamera.position(), lineMode)
	}

	fun onWorldChange() {
		cachedShulkers = emptyList()
		orderedPath.clear()
		scanCountdown = 0
	}

	fun render(context: LevelRenderContext) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val lineMode = config.shulkerTracerLineMode.coerceIn(0, 3)
		if (!config.hideonleafHelperEnabled || lineMode == 0 || orderedPath.isEmpty()) {
			return
		}

		val client = Minecraft.getInstance()
		val world = client.level ?: return
		if (client.player == null || client.options.hideGui) {
			return
		}

		val cameraPos = context.levelState().cameraRenderState.pos
		val partialTick = XclipsenWorldRenderUtils.partialTick(client)
		val color = lineColor(config.shulkerTracerLineColorHex)
		val (red, green, blue) = ClientColor.rgbChannels(color)
		val start = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, CROSSHAIR_OFFSET)
		val lineWidth = config.shulkerTracerLineWidth.coerceIn(1.0f, 8.0f)
		val matrices = context.poseStack()
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val renderLayer = XclipsenRenderLayers.getXrayLine(lineWidth.toDouble())
		val consumer = context.bufferSource().getBuffer(renderLayer)
		var previous = start
		for (shulker in orderedPath) {
			if (!shulker.isAlive || shulker.isRemoved || shulker.level() !== world) continue
			val center = XclipsenWorldRenderUtils.interpolatedBoundingBox(shulker, partialTick).center
			addLine(consumer, entry, previous, center, red, green, blue, lineWidth)
			previous = center
		}
		context.bufferSource().endBatch(renderLayer)
		matrices.popPose()
	}

	fun markCurrentTargetCompleted() {
		val client = Minecraft.getInstance()
		val world = client.level ?: return
		// Refresh first so a kill reported between ticks still marks the shulker nearest to the camera right now.
		val lineMode = XclipsenIrcBridgeClient.instance?.config()?.shulkerTracerLineMode?.coerceIn(0, 3) ?: 0
		if (lineMode == 0) return
		rebuildPath(world, client.gameRenderer.mainCamera.position(), lineMode)
		val nextTarget = orderedPath.firstOrNull() ?: return
		completedShulkerIds += nextTarget.uuid
		rebuildPath(world, client.gameRenderer.mainCamera.position(), lineMode)
	}

	private fun lineColor(hex: String): Int {
		if (hex != cachedColorHex) {
			cachedColorHex = hex
			cachedColor = ClientColor.parseRgb(hex) ?: DEFAULT_LINE_COLOR
		}
		return cachedColor
	}

	private fun rebuildPath(world: ClientLevel, origin: Vec3, maxCount: Int) {
		if (world !== lastWorld) {
			completedShulkerIds.clear()
			lastWorld = world
		}

		remainingScratch.clear()
		for (shulker in cachedShulkers) {
			if (shulker.isAlive && !shulker.isRemoved && shulker.level() === world && shulker.uuid !in completedShulkerIds) {
				remainingScratch += shulker
			}
		}
		orderedPath.clear()
		var currentOrigin = origin
		while (orderedPath.size < maxCount && remainingScratch.isNotEmpty()) {
			var nearestIndex = 0
			var nearestDistance = Double.MAX_VALUE
			for (index in remainingScratch.indices) {
				val distance = remainingScratch[index].boundingBox.center.distanceToSqr(currentOrigin)
				if (distance < nearestDistance) {
					nearestDistance = distance
					nearestIndex = index
				}
			}
			val next = remainingScratch.removeAt(nearestIndex)
			orderedPath += next
			currentOrigin = next.boundingBox.center
		}
	}

	private fun addLine(
		consumer: VertexConsumer,
		entry: PoseStack.Pose,
		start: Vec3,
		end: Vec3,
		red: Int,
		green: Int,
		blue: Int,
		width: Float,
	) {
		val delta = end.subtract(start)
		val lengthSquared = delta.lengthSqr()
		if (!delta.x.isFinite() || !delta.y.isFinite() || !delta.z.isFinite() || lengthSquared < 0.0001) {
			return
		}
		val length = kotlin.math.sqrt(lengthSquared)
		val normalX = (delta.x / length).toFloat()
		val normalY = (delta.y / length).toFloat()
		val normalZ = (delta.z / length).toFloat()
		val alpha = 230

		consumer.addVertex(entry, start.x.toFloat(), start.y.toFloat(), start.z.toFloat())
			.setColor(red, green, blue, alpha)
			.setNormal(entry, normalX, normalY, normalZ)
			.setLineWidth(width)
		consumer.addVertex(entry, end.x.toFloat(), end.y.toFloat(), end.z.toFloat())
			.setColor(red, green, blue, alpha)
			.setNormal(entry, normalX, normalY, normalZ)
			.setLineWidth(width)
	}

	private fun Double.isFinite(): Boolean = !isNaN() && kotlin.math.abs(this) != Double.POSITIVE_INFINITY

	private const val CROSSHAIR_OFFSET = 2.0
	private const val SCAN_INTERVAL_TICKS = 5
	private const val DEFAULT_LINE_COLOR = 0x36C5F0
}
