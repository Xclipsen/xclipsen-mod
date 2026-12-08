package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Drawing primitives for game boards. Discs, rings, lines and rounded rectangles come from the shared
 * [XclipsenShapes] renderer (physical-pixel rasterisation, one GUI element per shape); this object adds the board
 * frame, cells and outlines on top.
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
		XclipsenShapes.disc(context, centerX, centerY, radius, color, fine)
	}

	/** A circle outline of [thickness] GUI pixels whose outer edge has [radius]. */
	fun ring(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float, thickness: Float, color: Int, fine: Boolean = true) {
		XclipsenShapes.ring(context, centerX, centerY, radius, thickness, color, fine)
	}

	/** An X of two diagonal strokes inside a square of [halfSize] around the centre. */
	fun cross(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, halfSize: Float, thickness: Float, color: Int, fine: Boolean = true) {
		line(context, centerX - halfSize, centerY - halfSize, centerX + halfSize, centerY + halfSize, thickness, color, fine)
		line(context, centerX + halfSize, centerY - halfSize, centerX - halfSize, centerY + halfSize, thickness, color, fine)
	}

	/** A straight stroke of [thickness] GUI pixels with square ends, e.g. a winning line. */
	fun line(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, thickness: Float, color: Int, fine: Boolean = true) {
		XclipsenShapes.line(context, x0, y0, x1, y1, thickness, color, fine)
	}

	/** A rectangle with rounded corners of [radius] GUI pixels, e.g. a tile or a card. */
	fun roundedRect(context: GuiGraphicsExtractor, left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int, fine: Boolean = true) {
		XclipsenShapes.roundedRect(context, left, top, right, bottom, radius, color, fine)
	}
}
