package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.item.ItemStack
import kotlin.math.floor

/**
 * Draws the pieces of a Dots and Boxes board at the positions of a [DotsAndBoxesLayout]: box tiles, pencil guides,
 * inked lines with their halos, dots, the gems in claimed boxes and veils. Strokes are drawn in physical pixels so a
 * line growing in stays smooth; everything at rest lands on whole GUI pixels.
 */
internal class DotsAndBoxesPainter(private val layout: DotsAndBoxesLayout) {
	private var preparedTile = -1
	private var preparedScale = -1
	private var guiScale = 1
	private var tileRadius = 0f

	var dotRadius = 0f
		private set

	/** Gems are only drawn when a box can show them at a readable size. */
	var showIcons = false
		private set
	private var iconSize = 0f

	/** Derives sizes from the layout; cheap when nothing changed, so it runs every frame. */
	fun prepare(guiScale: Int) {
		val tile = layout.tileSize
		val scale = guiScale.coerceAtLeast(1)
		if (tile == preparedTile && scale == preparedScale) return
		preparedTile = tile
		preparedScale = scale
		this.guiScale = scale
		tileRadius = if (tile >= ROUND_TILE_MIN) (tile * TILE_RADIUS_SHARE).coerceIn(1f, MAX_TILE_RADIUS) else 0f
		dotRadius = layout.stroke * DOT_SHARE + DOT_EXTRA
		showIcons = tile >= ICON_MIN_TILE
		iconSize = fitIcon(tile, scale)
	}

	fun frame(context: GuiGraphicsExtractor) {
		BoardPainter.frame(context, layout.frameLeft, layout.frameTop, layout.frameRight, layout.frameBottom)
	}

	/** Box tile [box] in [color], scaled around its centre by [scale] (1 = exactly between its lines). */
	fun tile(context: GuiGraphicsExtractor, box: Int, color: Int, scale: Float = 1f) {
		val half = layout.tileSize / 2f
		val centerX = layout.tileLeft(box) + half
		val centerY = layout.tileTop(box) + half
		val extent = half * scale
		if (extent <= 0f) return
		BoardPainter.roundedRect(context, centerX - extent, centerY - extent, centerX + extent, centerY + extent, tileRadius * scale.coerceAtMost(1f), color)
	}

	/** A one-pixel pencil guide through the middle of an undrawn line's gap. */
	fun guide(context: GuiGraphicsExtractor, line: Int, color: Int) {
		val geometry = layout.geometry
		if (geometry.isHorizontal(line)) {
			val y = layout.strokeTop(line) + layout.stroke / 2
			context.fill(layout.gapLeft(line), y, layout.gapRight(line), y + 1, color)
		} else {
			val x = layout.strokeLeft(line) + layout.stroke / 2
			context.fill(x, layout.gapTop(line), x + 1, layout.gapBottom(line), color)
		}
	}

	/** Line [line] in [color]; [reach] below 1 draws only that share of it, growing out from the middle. */
	fun stroke(context: GuiGraphicsExtractor, line: Int, color: Int, reach: Float = 1f) {
		val left = layout.strokeLeft(line).toFloat()
		val top = layout.strokeTop(line).toFloat()
		val right = layout.strokeRight(line).toFloat()
		val bottom = layout.strokeBottom(line).toFloat()
		if (reach >= 1f) {
			context.fill(left.toInt(), top.toInt(), right.toInt(), bottom.toInt(), color)
			return
		}
		if (reach <= 0f) return
		if (layout.geometry.isHorizontal(line)) {
			val half = (right - left) / 2f * reach
			val middle = (left + right) / 2f
			BoardPainter.roundedRect(context, middle - half, top, middle + half, bottom, 0f, color)
		} else {
			val half = (bottom - top) / 2f * reach
			val middle = (top + bottom) / 2f
			BoardPainter.roundedRect(context, left, middle - half, right, middle + half, 0f, color)
		}
	}

	/** A soft frame of [width] pixels around line [line], e.g. marking the newest moves. */
	fun halo(context: GuiGraphicsExtractor, line: Int, color: Int, width: Int) {
		context.fill(layout.strokeLeft(line) - width, layout.strokeTop(line) - width, layout.strokeRight(line) + width, layout.strokeBottom(line) + width, color)
	}

	/** Dot (row, col), [grow] times its normal size. */
	fun dot(context: GuiGraphicsExtractor, row: Int, col: Int, color: Int, grow: Float = 1f) {
		BoardPainter.disc(context, layout.dotCenterX(col), layout.dotCenterY(row), dotRadius * grow, color)
	}

	/** The claiming seat's gem in the middle of [box], [scale] times its normal size. */
	fun icon(context: GuiGraphicsExtractor, box: Int, stack: ItemStack, scale: Float) {
		val size = iconSize * scale
		if (!showIcons || size < MIN_ICON) return
		val half = layout.tileSize / 2f
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(snap(layout.tileLeft(box) + half - size / 2f), snap(layout.tileTop(box) + half - size / 2f))
		pose.scale(size / ITEM_PIXELS, size / ITEM_PIXELS)
		context.item(stack, 0, 0)
		pose.popMatrix()
	}

	/**
	 * Covers [box] (tile and gem) with [color]. Items always land above the fills of their stratum, so call
	 * [GuiGraphicsExtractor.nextStratum] once before the first veil.
	 */
	fun veil(context: GuiGraphicsExtractor, box: Int, color: Int) {
		val left = layout.tileLeft(box).toFloat()
		val top = layout.tileTop(box).toFloat()
		val size = layout.tileSize
		BoardPainter.roundedRect(context, left, top, left + size, top + size, tileRadius, color)
	}

	/**
	 * The gem size in GUI pixels near [ICON_SHARE] of a tile, made of whole physical pixels per texel so the icon stays
	 * crisp. Only tiny tiles at GUI scale 1 fall back to a slightly soft fractional size.
	 */
	private fun fitIcon(tile: Int, scale: Int): Float {
		val limit = tile * scale * ICON_MAX_SHARE
		var texel = Math.round(tile * ICON_SHARE * scale / ITEM_PIXELS).coerceAtLeast(1)
		while (texel > 1 && ITEM_PIXELS * texel > limit) texel--
		return if (ITEM_PIXELS * texel <= limit) ITEM_PIXELS * texel / scale else tile * ICON_SHARE
	}

	private fun snap(value: Float): Float = floor(value * guiScale + 0.5f) / guiScale

	private companion object {
		const val ITEM_PIXELS = 16f
		const val ICON_SHARE = 0.56f
		const val ICON_MAX_SHARE = 0.72f
		const val ICON_MIN_TILE = 11
		const val MIN_ICON = 2f
		const val ROUND_TILE_MIN = 8
		const val TILE_RADIUS_SHARE = 0.1f
		const val MAX_TILE_RADIUS = 3f

		/** Dots stay wider than the lines so every line ends in a round cap. */
		const val DOT_SHARE = 0.85f
		const val DOT_EXTRA = 0.75f
	}
}
