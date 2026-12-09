package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs
import kotlin.math.floor

/**
 * Draws single Minesweeper cells at their top-left corner: raised covers with a bevel, flat open cells, numbers,
 * flags and mines. Sizes are derived once per layout in [resize]. Numbers, flags and mine icons are placed on whole
 * physical pixels with whole-pixel scales, so the field stays crisp at every GUI scale and cell size.
 */
internal class MinesweeperPainter {
	var size: Int = 1
		private set

	private var guiScale = 1
	private var bevel = false
	private var digitScale = 1f
	private var digitOffsetY = 0f
	private val digitOffsetX = FloatArray(DIGITS.size)
	private var iconScale = 0f
	private var iconOffset = 0f

	fun resize(cellSize: Int, guiScale: Int, font: Font) {
		size = cellSize.coerceAtLeast(1)
		this.guiScale = guiScale.coerceAtLeast(1)
		val scale = this.guiScale
		val physical = size * scale
		bevel = size >= BEVEL_MIN_CELL
		// Whole physical pixels per font pixel, about 60 % of the cell tall and never touching its edges.
		var pixels = Math.round(physical * DIGIT_SHARE / DIGIT_HEIGHT).coerceAtLeast(1)
		while (pixels > 1 && pixels * DIGIT_HEIGHT > physical - 2 * scale) pixels--
		digitScale = pixels.toFloat() / scale
		digitOffsetY = floor((physical - DIGIT_HEIGHT * pixels) / 2f) / scale
		for (number in 1 until DIGITS.size) {
			val glyphWidth = font.width(DIGITS[number]) - 1
			digitOffsetX[number] = floor((physical - glyphWidth * pixels) / 2f) / scale
		}
		// Whole physical pixels per icon texel; cells too small for a 16-pixel icon get a drawn mine instead.
		val texel = floor(physical * ICON_SHARE / ICON_PIXELS).toInt()
		iconScale = if (texel >= 1) texel.toFloat() / scale else 0f
		iconOffset = floor((physical - ICON_PIXELS * texel) / 2f) / scale
	}

	/** A closed cell; [lift] 0..1 brightens it for hover. */
	fun cover(context: GuiGraphicsExtractor, left: Int, top: Int, lift: Float) {
		val right = left + size
		val bottom = top + size
		context.fill(left, top, right, bottom, COVER)
		if (lift > 0f) context.fill(left, top, right, bottom, XclipsenMotion.fade(BoardPainter.CELL_HOVER, lift))
		if (!bevel) return
		context.fill(left, top, right, top + 1, BEVEL_LIGHT)
		context.fill(left, top + 1, left + 1, bottom, BEVEL_LIGHT)
		context.fill(left + 1, bottom - 1, right, bottom, BEVEL_SHADE)
		context.fill(right - 1, top + 1, right, bottom - 1, BEVEL_SHADE)
	}

	/** The cover of a cell that was just opened, shrinking towards the centre and fading as [progress] runs to 1. */
	fun vanishingCover(context: GuiGraphicsExtractor, left: Int, top: Int, progress: Float) {
		val eased = XclipsenMotion.easeOutCubic(progress)
		val inset = Math.round(size * 0.5f * eased)
		if (inset * 2 >= size) return
		context.fill(left + inset, top + inset, left + size - inset, top + size - inset, XclipsenMotion.fade(COVER, 1f - eased))
	}

	/** An open cell; also the "pressed" look of a closed cell under a held click. */
	fun open(context: GuiGraphicsExtractor, left: Int, top: Int) {
		context.fill(left, top, left + size, top + size, BoardPainter.CELL)
	}

	fun exploded(context: GuiGraphicsExtractor, left: Int, top: Int, flash: Float) {
		val color = XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, MinesweeperGame.EXPLODED_COLOR, XclipsenMotion.easeOutCubic(flash))
		context.fill(left, top, left + size, top + size, color)
	}

	fun number(context: GuiGraphicsExtractor, font: Font, left: Int, top: Int, number: Int, alpha: Float) {
		if (number !in 1 until DIGITS.size || alpha < MIN_TEXT_ALPHA) return
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(left + digitOffsetX[number], top + digitOffsetY)
		pose.scale(digitScale, digitScale)
		context.text(font, DIGITS[number], 0, 0, XclipsenMotion.fade(MinesweeperGame.numberColor(number), alpha), false)
		pose.popMatrix()
	}

	/**
	 * A red pennant on a light pole with a foot, drawn row by row in physical pixels. [scale] grows it from the foot
	 * (pop-in), [alpha] fades it (a wrong flag after a loss).
	 */
	fun flag(context: GuiGraphicsExtractor, left: Int, top: Int, scale: Float, alpha: Float) {
		if (scale <= 0f || alpha <= 0f) return
		val cell = size * guiScale
		val poleWidth = Math.round(cell * 0.09f).coerceAtLeast(1)
		val poleRight = Math.round(cell * 0.62f)
		val poleLeft = poleRight - poleWidth
		val poleTop = Math.round(cell * 0.17f)
		val footTop = Math.round(cell * 0.74f)
		val footBottom = footTop + Math.round(cell * 0.09f).coerceAtLeast(1)
		val footHalf = Math.round(cell * 0.22f)
		val pennantBottom = Math.round(cell * 0.52f)
		val tip = Math.round(cell * 0.20f)
		val pivotX = poleLeft + poleWidth / 2
		val poleColor = XclipsenMotion.fade(MinesweeperGame.MINE_COLOR, alpha)
		val flagColor = XclipsenMotion.fade(MinesweeperGame.FLAG_COLOR, alpha)
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(left + pivotX.toFloat() / guiScale, top + footBottom.toFloat() / guiScale)
		pose.scale(scale / guiScale, scale / guiScale)
		// Coordinates below are physical pixels relative to the pivot at the middle of the foot.
		context.fill(poleLeft - pivotX, poleTop - footBottom, poleRight - pivotX, footTop - footBottom, poleColor)
		context.fill(-footHalf, footTop - footBottom, footHalf + poleWidth % 2, 0, poleColor)
		val middle = (poleTop + pennantBottom) / 2f
		val half = (pennantBottom - poleTop) / 2f
		for (row in poleTop until pennantBottom) {
			val width = Math.round((1f - abs(row + 0.5f - middle) / half) * (poleLeft - tip))
			if (width > 0) context.fill(poleLeft - width - pivotX, row - footBottom, poleLeft - pivotX, row + 1 - footBottom, flagColor)
		}
		pose.popMatrix()
	}

	/** A mine growing in with [scale]: the TNT item when the cell fits a crisp icon, else a drawn spiked ball. */
	fun mine(context: GuiGraphicsExtractor, left: Int, top: Int, scale: Float) {
		if (scale <= 0f) return
		if (iconScale > 0f) {
			val half = ICON_PIXELS / 2f * iconScale
			val pose = context.pose()
			pose.pushMatrix()
			pose.translate(left + iconOffset + half, top + iconOffset + half)
			pose.scale(iconScale * scale, iconScale * scale)
			context.item(MinesweeperGame.mineIcon, -ICON_PIXELS / 2, -ICON_PIXELS / 2)
			pose.popMatrix()
			return
		}
		val centerX = left + size / 2f
		val centerY = top + size / 2f
		val stroke = (size * 0.1f).coerceAtLeast(1f) * scale
		val spike = size * 0.36f * scale
		BoardPainter.line(context, centerX - spike, centerY, centerX + spike, centerY, stroke, MinesweeperGame.MINE_COLOR)
		BoardPainter.line(context, centerX, centerY - spike, centerX, centerY + spike, stroke, MinesweeperGame.MINE_COLOR)
		BoardPainter.cross(context, centerX, centerY, size * 0.24f * scale, stroke, MinesweeperGame.MINE_COLOR)
		BoardPainter.disc(context, centerX, centerY, size * 0.25f * scale, MinesweeperGame.MINE_COLOR)
	}

	/** The cross over a wrong flag. */
	fun wrongMark(context: GuiGraphicsExtractor, left: Int, top: Int) {
		val stroke = (size * 0.1f).coerceAtLeast(1.5f)
		BoardPainter.cross(context, left + size / 2f, top + size / 2f, size * 0.3f, stroke, MinesweeperGame.WRONG_FLAG_COLOR)
	}

	/** A ring around a cell (keyboard cursor) or around a block of cells (chord area), drawn in the gaps. */
	fun ring(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, color: Int) {
		BoardPainter.outline(context, left - 1, top - 1, right + 1, bottom + 1, color)
	}

	/** Thin scroll indicators along the bottom and right edge of the viewport, inside the frame padding. */
	fun scrollbars(context: GuiGraphicsExtractor, layout: MinesweeperLayout) {
		if (layout.maxScrollX > 0) {
			val length = (layout.viewWidth.toLong() * layout.viewWidth / layout.contentWidth).toInt().coerceAtLeast(SCROLL_THUMB_MIN)
			val start = layout.viewLeft + ((layout.viewWidth - length).toLong() * layout.scrollX / layout.maxScrollX).toInt()
			context.fill(start, layout.viewBottom + 1, start + length, layout.viewBottom + 2, SCROLL_THUMB)
		}
		if (layout.maxScrollY > 0) {
			val length = (layout.viewHeight.toLong() * layout.viewHeight / layout.contentHeight).toInt().coerceAtLeast(SCROLL_THUMB_MIN)
			val start = layout.viewTop + ((layout.viewHeight - length).toLong() * layout.scrollY / layout.maxScrollY).toInt()
			context.fill(layout.viewRight + 1, start, layout.viewRight + 2, start + length, SCROLL_THUMB)
		}
	}

	private companion object {
		val DIGITS = Array(9) { it.toString() }

		/** Closed cells are a raised Purple Sky violet tile, clearly lighter than the faint open cells on the dark well. */
		const val COVER = 0xFF342A5C.toInt()
		val BEVEL_LIGHT = XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, 0.12f)
		val BEVEL_SHADE = XclipsenMotion.fade(BoardPainter.VEIL, 0.65f)

		/** The scroll thumbs follow the configured accent. */
		val SCROLL_THUMB: Int get() = XclipsenMotion.fade(BoardPainter.MARKER, 0.55f)

		const val BEVEL_MIN_CELL = 6
		const val DIGIT_HEIGHT = 7
		const val DIGIT_SHARE = 0.6f
		const val ICON_PIXELS = 16
		const val ICON_SHARE = 0.9f
		const val MIN_TEXT_ALPHA = 0.05f
		const val SCROLL_THUMB_MIN = 6
	}
}
