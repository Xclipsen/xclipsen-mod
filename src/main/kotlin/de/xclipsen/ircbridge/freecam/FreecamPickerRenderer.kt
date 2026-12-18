package de.xclipsen.ircbridge.freecam

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import de.xclipsen.ircbridge.ClientColor
import de.xclipsen.ircbridge.XclipsenGeometryBuffers
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos

/**
 * Draws the box picker: the picked box (light faces, outline through walls), both corners, the target block and, with
 * one corner set, a preview of the box to the target. The HUD hint is plain text with shadow in the top-left corner.
 * Nothing is allocated per frame: colors are split into channels once, the HUD strings are built per tick by
 * [FreecamBoxPicker].
 */
internal object FreecamPickerRenderer {
	/** First corner: aqua, like the left-click legend in the HUD. */
	const val CORNER_1_COLOR = 0xFF55FFFF.toInt()

	/** Second corner: gold, distinct from the first corner and the neutral box. */
	const val CORNER_2_COLOR = 0xFFFFAA00.toInt()

	/** Air-mode target: yellow, so a target in the air is never mistaken for a block under the crosshair. */
	const val AIR_COLOR = 0xFFFFFF55.toInt()
	const val TITLE_COLOR = XclipsenUiTokens.TEXT_WHITE
	const val TEXT_COLOR = XclipsenUiTokens.TEXT_PRIMARY
	const val MUTED_COLOR = XclipsenUiTokens.TEXT_MUTED
	const val ERROR_COLOR = XclipsenUiTokens.TEXT_ERROR
	private const val BOX_COLOR = XclipsenUiTokens.ACCENT
	private const val TARGET_COLOR = XclipsenUiTokens.TEXT_WHITE

	private val corner1 = Rgb(CORNER_1_COLOR)
	private val corner2 = Rgb(CORNER_2_COLOR)
	private val air = Rgb(AIR_COLOR)
	private val box = Rgb(BOX_COLOR)
	private val target = Rgb(TARGET_COLOR)

	private val geometryBuffers = XclipsenGeometryBuffers()
	private var widestLine = 0

	fun render(context: LevelRenderContext) {
		if (!FreecamBoxPicker.active) return
		val first = FreecamBoxPicker.corner1
		val second = FreecamBoxPicker.corner2
		val hasTarget = FreecamBoxPicker.hasTarget
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		if (first != null && second != null) {
			drawArea(entry, consumers, first.x, first.y, first.z, second.x, second.y, second.z, FILL_ALPHA, OUTLINE_ALPHA)
		} else if (hasTarget && (first ?: second) != null) {
			val corner = first ?: second!!
			drawArea(
				entry, consumers, corner.x, corner.y, corner.z,
				FreecamBoxPicker.targetX, FreecamBoxPicker.targetY, FreecamBoxPicker.targetZ, PREVIEW_FILL_ALPHA, PREVIEW_OUTLINE_ALPHA,
			)
		}
		val cornerLines = if (first != null || second != null) consumers.getBuffer(XclipsenRenderLayers.getXrayLine(CORNER_LINE_WIDTH)) else null
		if (first != null) drawBlock(entry, cornerLines!!, first, CORNER_INSET, corner1, 1.0f, CORNER_LINE_WIDTH)
		if (second != null) drawBlock(entry, cornerLines!!, second, CORNER_INSET, corner2, 1.0f, CORNER_LINE_WIDTH)
		if (hasTarget) {
			val airMode = FreecamBoxPicker.airMode
			val color = if (airMode) air else target
			// A block target is outlined like vanilla's selection (hidden behind other blocks); the air point shows through.
			val layer = if (airMode) XclipsenRenderLayers.getXrayLine(TARGET_LINE_WIDTH) else RenderTypes.lines()
			XclipsenWorldRenderUtils.drawBox(
				entry,
				consumers.getBuffer(layer),
				FreecamBoxPicker.targetX - TARGET_OUTSET,
				FreecamBoxPicker.targetY - TARGET_OUTSET,
				FreecamBoxPicker.targetZ - TARGET_OUTSET,
				FreecamBoxPicker.targetX + 1 + TARGET_OUTSET,
				FreecamBoxPicker.targetY + 1 + TARGET_OUTSET,
				FreecamBoxPicker.targetZ + 1 + TARGET_OUTSET,
				color.red,
				color.green,
				color.blue,
				TARGET_ALPHA,
				TARGET_LINE_WIDTH.toFloat(),
			)
		}
		matrices.popPose()
	}

	fun renderHud(context: GuiGraphicsExtractor) {
		if (!FreecamBoxPicker.active) return
		val client = Minecraft.getInstance()
		val lines = FreecamBoxPicker.hudLines
		if (!client.options.cameraType.isFirstPerson) drawCrosshair(context)
		if (lines.isEmpty()) return
		val font = client.font
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val available = (context.guiWidth() - 2 * margin).coerceAtLeast(1)
		val scale = if (widestLine > available) available.toFloat() / widestLine else 1.0f
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(margin.toFloat(), margin.toFloat())
		pose.scale(scale)
		var y = 0
		for (line in lines) {
			context.text(font, line.text, 0, y, line.color, true)
			y += font.lineHeight + LINE_GAP
		}
		pose.popMatrix()
	}

	/** Caches the widest line after the picker rebuilt its lines, so the HUD does not measure per frame. */
	fun measure(client: Minecraft, lines: List<FreecamBoxPicker.HudLine>) {
		var widest = 0
		for (line in lines) widest = maxOf(widest, client.font.width(line.text))
		widestLine = widest
	}

	private fun drawArea(
		entry: PoseStack.Pose,
		consumers: XclipsenGeometryBuffers,
		ax: Int,
		ay: Int,
		az: Int,
		bx: Int,
		by: Int,
		bz: Int,
		fillAlpha: Float,
		outlineAlpha: Float,
	) {
		val minX = minOf(ax, bx) - AREA_OUTSET
		val minY = minOf(ay, by) - AREA_OUTSET
		val minZ = minOf(az, bz) - AREA_OUTSET
		val maxX = maxOf(ax, bx) + 1 + AREA_OUTSET
		val maxY = maxOf(ay, by) + 1 + AREA_OUTSET
		val maxZ = maxOf(az, bz) + 1 + AREA_OUTSET
		XclipsenWorldRenderUtils.drawFilledBox(
			entry, consumers.getBuffer(RenderTypes.debugFilledBox()), minX, minY, minZ, maxX, maxY, maxZ, box.red, box.green, box.blue, fillAlpha,
		)
		XclipsenWorldRenderUtils.drawBox(
			entry,
			consumers.getBuffer(XclipsenRenderLayers.getXrayLine(BOX_LINE_WIDTH)),
			minX, minY, minZ, maxX, maxY, maxZ,
			box.red, box.green, box.blue, outlineAlpha, BOX_LINE_WIDTH.toFloat(),
		)
	}

	private fun drawBlock(
		entry: PoseStack.Pose,
		consumer: VertexConsumer,
		pos: BlockPos,
		inset: Float,
		color: Rgb,
		alpha: Float,
		width: Double,
	) {
		XclipsenWorldRenderUtils.drawBox(
			entry, consumer,
			pos.x + inset, pos.y + inset, pos.z + inset, pos.x + 1 - inset, pos.y + 1 - inset, pos.z + 1 - inset,
			color.red, color.green, color.blue, alpha, width.toFloat(),
		)
	}

	/** Without a first-person view vanilla draws no crosshair; the picker still needs one to aim. */
	private fun drawCrosshair(context: GuiGraphicsExtractor) {
		val centerX = context.guiWidth() / 2
		val centerY = context.guiHeight() / 2
		context.fill(centerX - CROSSHAIR_ARM, centerY, centerX + CROSSHAIR_ARM + 1, centerY + 1, TARGET_COLOR)
		context.fill(centerX, centerY - CROSSHAIR_ARM, centerX + 1, centerY + CROSSHAIR_ARM + 1, TARGET_COLOR)
	}

	private class Rgb(argb: Int) {
		val red: Float
		val green: Float
		val blue: Float

		init {
			val channels = ClientColor.rgbFloatChannels(argb)
			red = channels.red
			green = channels.green
			blue = channels.blue
		}
	}

	private const val FILL_ALPHA = 0.12f
	private const val PREVIEW_FILL_ALPHA = 0.06f
	private const val OUTLINE_ALPHA = 0.95f
	private const val PREVIEW_OUTLINE_ALPHA = 0.5f
	private const val TARGET_ALPHA = 0.9f
	private const val BOX_LINE_WIDTH = 2.0
	private const val CORNER_LINE_WIDTH = 3.0
	private const val TARGET_LINE_WIDTH = 2.0

	/** The area box sits just outside its blocks, so its faces never z-fight with the block faces. */
	private const val AREA_OUTSET = 0.005f

	/** Corners sit just inside the area box, so both outlines stay visible. */
	private const val CORNER_INSET = 0.02f
	private const val TARGET_OUTSET = 0.002f
	private const val LINE_GAP = 1
	private const val CROSSHAIR_ARM = 4
}
