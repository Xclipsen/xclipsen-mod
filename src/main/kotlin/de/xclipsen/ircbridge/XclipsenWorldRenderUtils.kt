package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font.DisplayMode
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import kotlin.math.sqrt

object XclipsenWorldRenderUtils {
	fun drawWorldLabel(context: LevelRenderContext, label: String, location: Vec3, maxDistance: Double = 256.0, color: Int = XclipsenUiTokens.TEXT_WHITE) {
		val client = Minecraft.getInstance()
		val camera = context.gameRenderer().mainCamera()
		val cameraPos = context.levelState().cameraRenderState.pos
		val distance = location.distanceTo(cameraPos)
		if (distance < 1.0 || distance > maxDistance) return
		val scale = (0.025f * (distance / 12.0).coerceIn(1.0, 4.0)).toFloat()
		val matrix = Matrix4f()
			.translate((location.x - cameraPos.x).toFloat(), (location.y - cameraPos.y).toFloat(), (location.z - cameraPos.z).toFloat())
			.rotate(camera.rotation())
			.scale(scale, -scale, scale)
		submitText(context, matrix, label, -client.font.width(label) / 2f, 0f, color, true, DisplayMode.SEE_THROUGH, 0, 0xF000F0)
	}

	/** Submits [text] transformed by [matrix] relative to the level pose; replaces Font.drawInBatch, removed in 26.3. */
	fun submitText(
		context: LevelRenderContext,
		matrix: Matrix4fc,
		text: String,
		x: Float,
		y: Float,
		color: Int,
		dropShadow: Boolean,
		displayMode: DisplayMode,
		backgroundColor: Int,
		light: Int,
	) {
		val poseStack = context.poseStack()
		poseStack.pushPose()
		poseStack.mulPose(matrix)
		context.submitNodeCollector().submitText(
			poseStack, x, y, FormattedCharSequence.forward(text, Style.EMPTY), dropShadow, displayMode, light, color, backgroundColor, 0,
		)
		poseStack.popPose()
	}

	fun partialTick(client: Minecraft = Minecraft.getInstance()): Float =
		client.deltaTracker.getGameTimeDeltaPartialTick(false)

	fun interpolatedPosition(entity: Entity, partialTick: Float): Vec3 = entity.getPosition(partialTick)

	fun interpolatedBoundingBox(entity: Entity, partialTick: Float): AABB =
		entity.boundingBox.move(interpolatedPosition(entity, partialTick).subtract(entity.position()))

	fun cameraForward(context: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext): Vec3 {
		val forward = context.gameRenderer().mainCamera().forwardVector()
		return Vec3(forward.x().toDouble(), forward.y().toDouble(), forward.z().toDouble())
	}

	fun crosshairStart(
		context: net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext,
		cameraPos: Vec3,
		distance: Double,
	): Vec3 = cameraPos.add(cameraForward(context).scale(distance))

	/** Open faces of [pos] as bits (+x, -x, +y, -y, +z, -z): faces whose neighbour is not a full collision block. */
	fun openFaceMask(level: net.minecraft.world.level.BlockGetter, pos: net.minecraft.core.BlockPos): Int {
		var mask = 0
		val cursor = net.minecraft.core.BlockPos.MutableBlockPos()
		for ((index, offset) in FACE_OFFSETS.withIndex()) {
			cursor.setWithOffset(pos, offset[0], offset[1], offset[2])
			if (!level.getBlockState(cursor).isCollisionShapeFullBlock(level, cursor)) mask = mask or (1 shl index)
		}
		return mask
	}

	/**
	 * Thin filled slabs on the faces in [faceMask] (see [openFaceMask]), just outside the block. Drawn with a
	 * depth-tested layer, only the part of each face the player can actually see shows up.
	 */
	fun drawFaceOverlay(
		entry: PoseStack.Pose,
		consumer: VertexConsumer,
		pos: net.minecraft.core.BlockPos,
		faceMask: Int,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
	) {
		val x = pos.x.toFloat()
		val y = pos.y.toFloat()
		val z = pos.z.toFloat()
		val e = FACE_OVERLAY_OFFSET
		if (faceMask and 1 != 0) drawFilledBox(entry, consumer, x + 1, y, z, x + 1 + e, y + 1, z + 1, red, green, blue, alpha)
		if (faceMask and 2 != 0) drawFilledBox(entry, consumer, x - e, y, z, x, y + 1, z + 1, red, green, blue, alpha)
		if (faceMask and 4 != 0) drawFilledBox(entry, consumer, x, y + 1, z, x + 1, y + 1 + e, z + 1, red, green, blue, alpha)
		if (faceMask and 8 != 0) drawFilledBox(entry, consumer, x, y - e, z, x + 1, y, z + 1, red, green, blue, alpha)
		if (faceMask and 16 != 0) drawFilledBox(entry, consumer, x, y, z + 1, x + 1, y + 1, z + 1 + e, red, green, blue, alpha)
		if (faceMask and 32 != 0) drawFilledBox(entry, consumer, x, y, z - e, x + 1, y + 1, z, red, green, blue, alpha)
	}

	private val FACE_OFFSETS = arrayOf(intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(0, -1, 0), intArrayOf(0, 0, 1), intArrayOf(0, 0, -1))
	private const val FACE_OVERLAY_OFFSET = 0.003f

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
		drawBox(
			entry,
			consumer,
			box.minX.toFloat(),
			box.minY.toFloat(),
			box.minZ.toFloat(),
			box.maxX.toFloat(),
			box.maxY.toFloat(),
			box.maxZ.toFloat(),
			red,
			green,
			blue,
			alpha,
			lineWidth,
		)
	}

	/** The 12 edges of a box given by its corners; for callers that draw every frame without building an [AABB]. */
	fun drawBox(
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
		lineWidth: Float = 2.0f,
	) {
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

	/** One quad of four corners; explicit parameters instead of a vararg, so filled boxes allocate nothing per frame. */
	private fun face(
		consumer: VertexConsumer,
		entry: PoseStack.Pose,
		red: Float,
		green: Float,
		blue: Float,
		alpha: Float,
		x1: Float,
		y1: Float,
		z1: Float,
		x2: Float,
		y2: Float,
		z2: Float,
		x3: Float,
		y3: Float,
		z3: Float,
		x4: Float,
		y4: Float,
		z4: Float,
	) {
		consumer.addVertex(entry, x1, y1, z1).setColor(red, green, blue, alpha)
		consumer.addVertex(entry, x2, y2, z2).setColor(red, green, blue, alpha)
		consumer.addVertex(entry, x3, y3, z3).setColor(red, green, blue, alpha)
		consumer.addVertex(entry, x4, y4, z4).setColor(red, green, blue, alpha)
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
