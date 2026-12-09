package de.xclipsen.ircbridge.minigame.games.memory

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Draws single Memory cards at a cell's top-left corner: violet backs with a framed diamond emblem, pearl faces
 * showing the value's item, and coloured edges. Sizes are derived once per layout in [resize]. Item icons are scaled
 * so every icon texel covers whole physical pixels, which keeps them crisp at every GUI scale.
 */
internal class MemoryCardPainter {
	private var size = 0

	/** Width in GUI pixels of coloured card edges and of the halo around a card. */
	private var edge = 1

	private var radius = 0f
	private var showIcon = false
	private var iconScale = 1f
	private var iconOffset = 0f
	private var trimInset = 0
	private var emblemHalf = 0f
	private var emblemHole = 0f

	fun resize(cellSize: Int, guiScale: Int) {
		size = cellSize
		edge = if (cellSize >= WIDE_EDGE_CELL) 2 else 1
		radius = (cellSize * RADIUS_SHARE).coerceIn(1f, MAX_RADIUS)
		trimInset = if (cellSize >= TRIM_MIN_CELL) (cellSize * TRIM_SHARE).toInt().coerceAtLeast(2) else 0
		emblemHalf = if (cellSize >= EMBLEM_MIN_CELL) cellSize * EMBLEM_SHARE else 0f
		emblemHole = if (cellSize >= EMBLEM_HOLE_MIN_CELL) emblemHalf * EMBLEM_HOLE_SHARE else 0f
		showIcon = cellSize >= ICON_MIN_CELL
		fitIcon(cellSize, guiScale.coerceAtLeast(1))
	}

	/** Picks a whole number of physical pixels per icon texel near [ICON_SHARE] of the card, centred on whole pixels. */
	private fun fitIcon(cellSize: Int, guiScale: Int) {
		val physicalCell = cellSize * guiScale
		val limit = physicalCell * ICON_MAX_SHARE
		var texel = Math.round(cellSize * ICON_SHARE * guiScale / ICON_PIXELS).coerceAtLeast(1)
		while (texel > 1 && ICON_PIXELS * texel > limit) texel--
		// Only tiny cards at GUI scale 1 cannot fit a whole texel; they get a fractional, slightly soft icon.
		val physicalIcon = if (ICON_PIXELS * texel <= limit) (ICON_PIXELS * texel).toFloat() else physicalCell * ICON_SHARE
		iconScale = physicalIcon / (ICON_PIXELS * guiScale)
		iconOffset = floor((physicalCell - physicalIcon) / 2f) / guiScale
	}

	/** A face-down card; [lift] 0..1 brightens it for hover and pending flips. */
	fun back(context: GuiGraphicsExtractor, left: Int, top: Int, lift: Float) {
		val right = left + size
		val bottom = top + size
		val body = if (lift > 0f) XclipsenMotion.lerpColor(MemoryGame.CARD_BACK, MemoryGame.CARD_BACK_HOVER, lift) else MemoryGame.CARD_BACK
		BoardPainter.roundedRect(context, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), radius, body)
		if (trimInset > 0) BoardPainter.outline(context, left + trimInset, top + trimInset, right - trimInset, bottom - trimInset, TRIM_FRAME)
		if (emblemHalf > 0f) {
			val centerX = left + size / 2f
			val centerY = top + size / 2f
			diamond(context, centerX, centerY, emblemHalf, MemoryGame.CARD_BACK_TRIM)
			if (emblemHole > 0f) diamond(context, centerX, centerY, emblemHole, body)
		}
	}

	/** A face-up card showing [value] on [fill]; an [edgeColor] different from [fill] draws a border of [edge] pixels. */
	fun face(context: GuiGraphicsExtractor, left: Int, top: Int, value: Int, fill: Int, edgeColor: Int) {
		val l = left.toFloat()
		val t = top.toFloat()
		val r = l + size
		val b = t + size
		if (edgeColor != fill) {
			BoardPainter.roundedRect(context, l, t, r, b, radius, edgeColor)
			BoardPainter.roundedRect(context, l + edge, t + edge, r - edge, b - edge, (radius - edge).coerceAtLeast(0f), fill)
		} else {
			BoardPainter.roundedRect(context, l, t, r, b, radius, fill)
		}
		symbol(context, left, top, value)
	}

	/** A ring of [edge] pixels around the card; drawn before the card, so only the ring stays visible. */
	fun halo(context: GuiGraphicsExtractor, left: Int, top: Int, color: Int) {
		val width = edge.toFloat()
		BoardPainter.roundedRect(context, left - width, top - width, left + size + width, top + size + width, radius + width, color)
	}

	/** A small dot in the top-right corner, e.g. on the newest pair. */
	fun cornerDot(context: GuiGraphicsExtractor, left: Int, top: Int, color: Int) {
		val inset = size * DOT_INSET_SHARE
		BoardPainter.disc(context, left + size - inset, top + inset, (size * DOT_SHARE).coerceAtLeast(1.5f), color)
	}

	private fun symbol(context: GuiGraphicsExtractor, left: Int, top: Int, value: Int) {
		val stack = MemoryGame.face(value)
		if (showIcon && stack != null) {
			val pose = context.pose()
			pose.pushMatrix()
			pose.translate(left + iconOffset, top + iconOffset)
			pose.scale(iconScale, iconScale)
			context.item(stack, 0, 0)
			pose.popMatrix()
			return
		}
		// Too small for a readable icon: a swatch of the item's main colour still tells the pairs apart.
		val inset = size * SWATCH_INSET_SHARE
		BoardPainter.roundedRect(context, left + inset, top + inset, left + size - inset, top + size - inset, radius / 2f, MemoryGame.faceColor(value))
	}

	/** A filled diamond (a square turned 45°) with half-diagonal [half], drawn as one thick diagonal stroke. */
	private fun diamond(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, half: Float, color: Int) {
		BoardPainter.line(context, centerX - half / 2f, centerY - half / 2f, centerX + half / 2f, centerY + half / 2f, half * SQRT_2, color)
	}

	private companion object {
		const val ICON_PIXELS = 16

		/** Target and maximum icon size as a share of the card. */
		const val ICON_SHARE = 0.6f
		const val ICON_MAX_SHARE = 0.74f
		const val ICON_MIN_CELL = 11

		const val RADIUS_SHARE = 0.1f
		const val MAX_RADIUS = 4f
		const val WIDE_EDGE_CELL = 30
		const val TRIM_MIN_CELL = 16
		const val TRIM_SHARE = 0.12f
		const val EMBLEM_MIN_CELL = 12
		const val EMBLEM_SHARE = 0.17f
		const val EMBLEM_HOLE_MIN_CELL = 22
		const val EMBLEM_HOLE_SHARE = 0.45f
		const val SWATCH_INSET_SHARE = 0.25f
		const val DOT_SHARE = 0.055f
		const val DOT_INSET_SHARE = 0.15f
		const val TRIM_ALPHA = 0.55f

		val SQRT_2 = sqrt(2f)
		val TRIM_FRAME = XclipsenMotion.fade(MemoryGame.CARD_BACK_TRIM, TRIM_ALPHA)
	}
}
