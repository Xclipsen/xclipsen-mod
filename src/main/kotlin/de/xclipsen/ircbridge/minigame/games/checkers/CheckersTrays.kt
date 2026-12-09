package de.xclipsen.ircbridge.minigame.games.checkers

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The space beside the board, used like a real table: captured pieces are set aside in two trays (yours on the
 * left next to your player card, stacked up from your side; the opponent's on the right, from theirs), and the
 * right column counts down to the 40-move draw once it is near. Hidden when the board leaves no room beside it.
 */
internal class CheckersTrays {
	private val counts = IntArray(2)
	private val newFrom = IntArray(2)
	private val newAt = LongArray(2)
	private var quietLines: Array<String>? = null
	private var quietColor = XclipsenUiTokens.NEBULA_TEXT_MUTED

	/**
	 * Takes the captured counts of [view]. New trophies pop in at [arrivalMillis] (when the capture has visibly
	 * happened on the board); without [animate] they simply appear, e.g. when a match opens.
	 */
	fun update(view: CheckersView, snapshot: MatchSnapshot, animate: Boolean, arrivalMillis: Long) {
		for (capturer in 0..1) {
			val count = (CheckersView.PIECES_PER_SIDE - view.pieceCounts[1 - capturer]).coerceIn(0, CheckersView.PIECES_PER_SIDE)
			if (animate && count > counts[capturer]) {
				newFrom[capturer] = counts[capturer]
				newAt[capturer] = arrivalMillis
			} else if (!animate || count < counts[capturer]) {
				newFrom[capturer] = count
				newAt[capturer] = 0L
			}
			counts[capturer] = count
		}
		val remaining = CheckersRules.QUIET_PLY_LIMIT - view.quietPlies
		quietLines = if (snapshot.status == MatchStatus.ACTIVE && view.quietPlies >= QUIET_WARNING_PLIES) {
			arrayOf("Draw in", if (remaining == 1) "1 move" else "$remaining moves")
		} else {
			null
		}
		quietColor = if (remaining <= QUIET_URGENT_MOVES) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
	}

	/** Draws both trays around [grid] inside the area [areaLeft]..[areaRight]; [framePadding] is the board frame. */
	fun render(context: GuiGraphicsExtractor, font: Font, grid: BoardGrid, framePadding: Int, areaLeft: Int, areaRight: Int, mySeat: Int, nowMillis: Long) {
		if (grid.cellSize < MIN_CELL) return
		val radius = grid.cellSize * DISC_SHARE
		val step = radius * 2f + DISC_GAP
		val trayWidth = step * COLUMNS
		val leftX = grid.left - framePadding - MARGIN - trayWidth
		if (leftX < areaLeft) return
		val rightX = (grid.right + framePadding + MARGIN).toFloat()
		val me = mySeat.coerceIn(0, 1)
		drawTray(context, me, leftX, fromBottom = true, grid, radius, step, nowMillis)
		drawTray(context, 1 - me, rightX, fromBottom = false, grid, radius, step, nowMillis)
		drawQuietCountdown(context, font, rightX.toInt(), (rightX + trayWidth / 2f).toInt(), grid.bottom, areaRight)
	}

	private fun drawTray(context: GuiGraphicsExtractor, capturer: Int, left: Float, fromBottom: Boolean, grid: BoardGrid, radius: Float, step: Float, nowMillis: Long) {
		val pop = XclipsenMotion.easeOutBack(XclipsenMotion.progress(newAt[capturer], XclipsenMotion.STANDARD_MILLIS, nowMillis))
		for (index in 0 until counts[capturer]) {
			val scale = if (index >= newFrom[capturer]) pop else 1f
			if (scale <= 0f) continue
			val x = left + (index % COLUMNS + 0.5f) * step
			val offset = (index / COLUMNS + 0.5f) * step
			val y = if (fromBottom) grid.bottom - offset else grid.top + offset
			CheckersPainter.piece(context, x, y, radius * scale, 1 - capturer, king = false)
		}
	}

	/**
	 * Centred under the right tray, but never left of the tray column: the text is wider than the tray at most cell
	 * sizes and would otherwise run into the board frame.
	 */
	private fun drawQuietCountdown(context: GuiGraphicsExtractor, font: Font, columnLeft: Int, trayCenter: Int, bottom: Int, areaRight: Int) {
		val lines = quietLines ?: return
		val lineHeight = font.lineHeight + 1
		val halfWidth = (maxOf(font.width(lines[0]), font.width(lines[1])) + 1) / 2
		val centerX = maxOf(trayCenter, columnLeft + halfWidth)
		if (centerX + halfWidth > areaRight) return
		var y = bottom - lines.size * lineHeight
		for (line in lines) {
			context.centeredText(font, line, centerX, y, quietColor)
			y += lineHeight
		}
	}

	private companion object {
		const val MIN_CELL = 12
		const val DISC_SHARE = 0.24f
		const val DISC_GAP = 2f
		const val COLUMNS = 2
		const val MARGIN = 8

		/** The countdown appears for the last 10 of the 40 quiet moves and turns red for the last few. */
		const val QUIET_WARNING_PLIES = CheckersRules.QUIET_PLY_LIMIT - 10
		const val QUIET_URGENT_MOVES = 4
	}
}
