package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeSpeed
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The two narrow columns beside the field: LEVEL (with one pip per apple towards the next speed-up), LENGTH and
 * SPEED on the left, the keys on the right. Each column only appears when it fits next to the field, so small
 * windows show just the field (the status line carries the same information). The value texts are rebuilt only
 * when the game changes.
 */
internal class SnakeSidebar {
	private var infoLeft = 0
	private var keysLeft = 0
	private var top = 0
	private var showInfo = false
	private var showKeys = false

	private var shownLength = -1
	private var levelText = ""
	private var lengthText = ""
	private var speedText = ""
	private var filledPips = 0
	private var topSpeed = false

	fun layout(font: Font, areaLeft: Int, areaTop: Int, areaRight: Int, areaBottom: Int, grid: BoardGrid) {
		val leftSpace = grid.left - SnakePainter.PADDING - areaLeft
		val rightSpace = areaRight - grid.right - SnakePainter.PADDING
		val infoWidth = maxOf(INFO_LABELS.maxOf { font.width(it) }, font.width(WIDEST_VALUE), PIP_ROW_WIDTH)
		val keysWidth = maxOf(KEY_LABELS.maxOf { font.width(it) }, KEY_CAPS.maxOf { keyCapWidth(font, it) })
		// Both columns or neither, so the field never looks lopsided.
		val fits = areaBottom - grid.top >= keysHeight(font) && leftSpace >= infoWidth + MARGIN * 2 && rightSpace >= keysWidth + MARGIN * 2
		showInfo = fits
		showKeys = fits
		infoLeft = areaLeft + (leftSpace - infoWidth) / 2
		keysLeft = grid.right + SnakePainter.PADDING + (rightSpace - keysWidth) / 2
		top = maxOf(grid.top, areaTop)
	}

	fun render(context: GuiGraphicsExtractor, font: Font, game: SnakeState) {
		if (showInfo) {
			update(game)
			drawInfo(context, font)
		}
		if (showKeys) drawKeys(context, font)
	}

	private fun update(game: SnakeState) {
		if (game.length == shownLength) return
		shownLength = game.length
		val toNext = game.applesToNextLevel
		topSpeed = toNext == null
		filledPips = if (toNext == null) SnakeSpeed.LENGTH_PER_LEVEL else SnakeSpeed.LENGTH_PER_LEVEL - toNext
		levelText = if (topSpeed) "${game.level} · max" else game.level.toString()
		lengthText = game.length.toString()
		speedText = SnakeTexts.speed(game.stepIntervalMillis)
	}

	private fun drawInfo(context: GuiGraphicsExtractor, font: Font) {
		var y = top
		y = drawPair(context, font, INFO_LABELS[0], levelText, y)
		val pipColor = if (topSpeed) SnakeGame.GOLD_COLOR else SnakeGame.BODY_COLOR
		for (pip in 0 until SnakeSpeed.LENGTH_PER_LEVEL) {
			val left = infoLeft + pip * (PIP_SIZE + PIP_GAP)
			context.fill(left, y, left + PIP_SIZE, y + PIP_SIZE, if (pip < filledPips) pipColor else BoardPainter.CELL)
			if (pip >= filledPips) BoardPainter.outline(context, left, y, left + PIP_SIZE, y + PIP_SIZE, BoardPainter.GRID_LINE)
		}
		y += PIP_SIZE + GROUP_GAP
		y = drawPair(context, font, INFO_LABELS[1], lengthText, y)
		drawPair(context, font, INFO_LABELS[2], speedText, y)
	}

	/** A muted caption with its value below; returns the top of the next block. */
	private fun drawPair(context: GuiGraphicsExtractor, font: Font, label: String, value: String, top: Int): Int {
		context.text(font, label, infoLeft, top, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		context.text(font, value, infoLeft, top + font.lineHeight + LINE_GAP, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		return top + (font.lineHeight + LINE_GAP) * 2 + LINE_GAP
	}

	private fun drawKeys(context: GuiGraphicsExtractor, font: Font) {
		var y = top
		var cap = 0
		for (group in KEY_GROUPS.indices) {
			context.text(font, KEY_LABELS[group], keysLeft, y, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			y += font.lineHeight + LINE_GAP
			repeat(KEY_GROUPS[group]) {
				drawKeyCap(context, font, KEY_CAPS[cap++], y)
				y += keyCapHeight(font) + LINE_GAP
			}
			y += GROUP_GAP - LINE_GAP
		}
	}

	private fun drawKeyCap(context: GuiGraphicsExtractor, font: Font, key: String, top: Int) {
		val right = keysLeft + keyCapWidth(font, key)
		val bottom = top + keyCapHeight(font)
		XclipsenShapes.roundedRect(context, keysLeft, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_CARD)
		XclipsenShapes.roundedFrame(context, keysLeft, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_BORDER)
		context.text(font, key, keysLeft + KEY_PADDING, top + KEY_PADDING_Y, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
	}

	private fun keyCapWidth(font: Font, key: String): Int = font.width(key) + KEY_PADDING * 2

	private fun keyCapHeight(font: Font): Int = font.lineHeight + KEY_PADDING_Y * 2 - 1

	private fun keysHeight(font: Font): Int =
		KEY_GROUPS.size * (font.lineHeight + LINE_GAP + GROUP_GAP - LINE_GAP) + KEY_CAPS.size * (keyCapHeight(font) + LINE_GAP)

	private companion object {
		val INFO_LABELS = arrayOf("LEVEL", "LENGTH", "SPEED")
		const val WIDEST_VALUE = "10 · max"
		val KEY_LABELS = arrayOf("STEER", "PAUSE", "RESTART")

		/** How many [KEY_CAPS] belong to each of [KEY_LABELS]. */
		val KEY_GROUPS = intArrayOf(2, 1, 1)
		val KEY_CAPS = arrayOf("↑ ← ↓ →", "W A S D", "Space", "N")

		const val PIP_SIZE = 5
		const val PIP_GAP = 2
		val PIP_ROW_WIDTH = SnakeSpeed.LENGTH_PER_LEVEL * (PIP_SIZE + PIP_GAP) - PIP_GAP
		const val LINE_GAP = 2
		const val GROUP_GAP = 7
		const val MARGIN = XclipsenUiTokens.SPACING_SM
		const val KEY_PADDING = 4
		const val KEY_PADDING_Y = 3
	}
}
