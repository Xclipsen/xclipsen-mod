package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenAccentPalette
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Drawing primitives and the shared Purple Sky surfaces of game boards. Discs, rings, lines and rounded rectangles
 * come from the shared [XclipsenShapes] renderer (physical-pixel rasterisation, one GUI element per shape); this
 * object adds the board frame, cells, panels and outlines on top.
 *
 * Board surfaces (well, cells, grid lines, hover, selection, markers) come from the Nebula tokens and the configured
 * accent ([accent]); pieces and seat colours are named constants in each game's file and stay fixed, so the two
 * players never depend on the accent.
 */
object BoardPainter {
	/** The board well behind the cells: the Nebula inset surface, darker than the window, so cells and pieces stand out. */
	const val BOARD_BACKGROUND = XclipsenUiTokens.NEBULA_INPUT
	/** An empty cell: a faint white lift over the well (the hovered-card surface). */
	const val CELL = XclipsenUiTokens.NEBULA_CARD_HOVER
	/** Grid lines and board frames: the violet hairline of the Nebula window. */
	const val GRID_LINE = XclipsenUiTokens.NEBULA_BORDER
	/** A stronger frame, e.g. around an active part of the board. */
	const val GRID_LINE_STRONG = XclipsenUiTokens.NEBULA_BORDER_STRONG
	/** Hints on empty cells (key digits, coordinates). */
	const val HINT_TEXT = XclipsenUiTokens.NEBULA_TEXT_DISABLED
	/** The veil that dims a finished board behind its result panel: the Purple Sky wash. */
	const val VEIL = XclipsenUiTokens.NEBULA_BACKDROP
	/** Result panels and banners drawn over a board: the opaque popup surface, so a busy board never shows through. */
	const val PANEL = XclipsenUiTokens.NEBULA_POPUP
	/** Corner radius of board frames and panels. */
	const val FRAME_RADIUS = XclipsenUiTokens.RADIUS_CONTROL

	/** The accent palette of the configured `uiAccentColor`; cached by [XclipsenUiTokens.accentPalette], safe per frame. */
	fun accent(): XclipsenAccentPalette = XclipsenUiTokens.accentPalette(XclipsenIrcBridgeClient.instance?.config()?.uiAccentColor)

	/** A hovered playable cell: the accent's selected surface. */
	val CELL_HOVER: Int get() = accent().selectedSurface

	/** A selected cell (e.g. the square of a picked-up piece): the accent's selection border colour. */
	val CELL_SELECTED: Int get() = accent().selectedBorder

	/** Markers (last move, keyboard cursor, active area): the light accent, readable on the dark well. */
	val MARKER: Int get() = accent().hover

	/** The backdrop behind a [BoardGrid]: the rounded well with a violet hairline, [padding] GUI pixels around the cells. */
	fun frame(context: GuiGraphicsExtractor, grid: BoardGrid, padding: Int = 3) {
		frame(context, grid.left - padding, grid.top - padding, grid.right + padding, grid.bottom + padding)
	}

	fun frame(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int) {
		XclipsenShapes.roundedRect(context, left, top, right, bottom, FRAME_RADIUS, BOARD_BACKGROUND)
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, FRAME_RADIUS, GRID_LINE)
	}

	/** A rounded [PANEL] with a hairline, faded by [alpha] (0..1), e.g. a result banner over the board. */
	fun panel(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, alpha: Float = 1f) {
		XclipsenShapes.roundedRect(context, left, top, right, bottom, FRAME_RADIUS, XclipsenMotion.fade(PANEL, alpha))
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, FRAME_RADIUS, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_BORDER_STRONG, alpha))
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
