package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font.DisplayMode
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import kotlin.math.sqrt

object XclipsenWorldRenderUtils {
	fun drawWorldLabel(context: LevelRenderContext, label: String, location: Vec3, maxDistance: Double = 256.0, color: Int = XclipsenUiTokens.TEXT_WHITE) {
		val client = Minecraft.getInstance()
		val camera = context.gameRenderer().mainCamera
		val cameraPos = context.levelState().cameraRenderState.pos
		val distance = location.distanceTo(cameraPos)
		if (distance < 1.0 || distance > maxDistance) return
		val scale = (0.025f * (distance / 12.0).coerceIn(1.0, 4.0)).toFloat()
		val matrix = Matrix4f()
			.translate((location.x - cameraPos.x).toFloat(), (location.y - cameraPos.y).toFloat(), (location.z - cameraPos.z).toFloat())
			.rotate(camera.rotation())
			.scale(scale, -scale, scale)
		client.font.drawInBatch(
			label, -client.font.width(label) / 2f, 0f, color, true, matrix, context.bufferSource(),
			DisplayMode.SEE_THROUGH, 0, 0xF000F0,
		)
	}

	fun partialTick(client: Minecraft = Minecraft.getInstance()): Float =
		client.deltaTracker.getGameTimeDeltaPartialTick(false)

	fun interpolatedPosition(entity: Entity, partialTick: Float): Vec3 = entity.getPosition(partialTick)

	fun interpolatedBoundingBox(entity: Entity, partialTick: Float): AABB =
		entity.boundingBox.move(interpolatedPosition(entity, partialTick).subtract(entity.position()))

	fun cameraForward(context: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext): Vec3 {
		val forward = context.gameRenderer().mainCamera.forwardVector()
		return Vec3(forward.x().toDouble(), forward.y().toDouble(), forward.z().toDouble())
	}

	fun crosshairStart(
		context: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext,
		cameraPos: Vec3,
		distance: Double,
	): Vec3 = cameraPos.add(cameraForward(context).scale(distance))

	fun drawFilledBox(
		entry: PoseStack.Pose,
		consumer: VertexConsumer,
		minX: Float,
		minY: Float,
		minZ: Float,
		maxX: Float,
		maxY: Float,
		maxZ: Float,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
	) {
		face(consumer, entry, red, green, blue, alpha, minX, minY, minZ, maxX, minY, minZ, maxX, maxY, minZ, minX, maxY, minZ)
		face(consumer, entry, red, green, blue, alpha, maxX, minY, maxZ, minX, minY, maxZ, minX, maxY, maxZ, maxX, maxY, maxZ)
		face(consumer, entry, red, green, blue, alpha, minX, minY, maxZ, minX, minY, minZ, minX, maxY, minZ, minX, maxY, maxZ)
		face(consumer, entry, red, green, blue, alpha, maxX, minY, minZ, maxX, minY, maxZ, maxX, maxY, maxZ, maxX, maxY, minZ)
		face(consumer, entry, red, green, blue, alpha, minX, maxY, minZ, maxX, maxY, minZ, maxX, maxY, maxZ, minX, maxY, maxZ)
		face(consumer, entry, red, green, blue, alpha, minX, minY, maxZ, maxX, minY, maxZ, maxX, minY, minZ, minX, minY, minZ)
	}

	fun drawBox(
		entry: PoseStack.Pose,
		consumer: VertexConsumer,
		box: AABB,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
		lineWidth: Float = 2.0f,
	) {
		val minX = box.minX.toFloat()
		val minY = box.minY.toFloat()
		val minZ = box.minZ.toFloat()
		val maxX = box.maxX.toFloat()
		val maxY = box.maxY.toFloat()
		val maxZ = box.maxZ.toFloat()
		line(consumer, entry, minX, minY, minZ, maxX, minY, minZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, maxX, minY, minZ, maxX, minY, maxZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, maxX, minY, maxZ, minX, minY, maxZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, minX, minY, maxZ, minX, minY, minZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, minX, maxY, minZ, maxX, maxY, minZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, maxX, maxY, minZ, maxX, maxY, maxZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, maxX, maxY, maxZ, minX, maxY, maxZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, minX, maxY, maxZ, minX, maxY, minZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, minX, minY, minZ, minX, maxY, minZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, maxX, minY, minZ, maxX, maxY, minZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, maxX, minY, maxZ, maxX, maxY, maxZ, red, green, blue, alpha, lineWidth)
		line(consumer, entry, minX, minY, maxZ, minX, maxY, maxZ, red, green, blue, alpha, lineWidth)
	}

	fun drawLine(
		entry: PoseStack.Pose,
		consumer: VertexConsumer,
		start: Vec3,
		end: Vec3,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
		lineWidth: Float,
	) {
		line(
			consumer,
			entry,
			start.x.toFloat(),
			start.y.toFloat(),
			start.z.toFloat(),
			end.x.toFloat(),
			end.y.toFloat(),
			end.z.toFloat(),
			red,
			green,
			blue,
			alpha,
			lineWidth,
		)
	}

	/** One prebuilt line segment, for outlines cached as float arrays instead of rebuilt per frame. */
	fun drawSegment(
		entry: PoseStack.Pose,
		consumer: VertexConsumer,
		startX: Float,
		startY: Float,
		startZ: Float,
		endX: Float,
		endY: Float,
		endZ: Float,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
		lineWidth: Float,
	) {
		line(consumer, entry, startX, startY, startZ, endX, endY, endZ, red, green, blue, alpha, lineWidth)
	}

	private fun face(
		consumer: VertexConsumer,
		entry: PoseStack.Pose,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
		vararg xyz: Float,
	) {
		var index = 0
		while (index + 2 < xyz.size) {
			consumer.addVertex(entry, xyz[index], xyz[index + 1], xyz[index + 2]).setColor(red, green, blue, alpha)
			index += 3
		}
	}

	private fun line(
		consumer: VertexConsumer,
		entry: PoseStack.Pose,
		startX: Float,
		startY: Float,
		startZ: Float,
		endX: Float,
		endY: Float,
		endZ: Float,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
		lineWidth: Float,
	) {
		val dx = endX - startX
		val dy = endY - startY
		val dz = endZ - startZ
		val length = sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat().coerceAtLeast(0.0001f)
		val normalX = dx / length
		val normalY = dy / length
		val normalZ = dz / length
		consumer.addVertex(entry, startX, startY, startZ).setColor(red, green, blue, alpha).setNormal(entry, normalX, normalY, normalZ).setLineWidth(lineWidth)
		consumer.addVertex(entry, endX, endY, endZ).setColor(red, green, blue, alpha).setNormal(entry, normalX, normalY, normalZ).setLineWidth(lineWidth)
	}
}
