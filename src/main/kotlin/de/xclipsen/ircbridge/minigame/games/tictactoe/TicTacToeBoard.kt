package de.xclipsen.ircbridge.minigame.games.tictactoe

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The parsed Tic-Tac-Toe view (docs/minigames.md, section 5): `board` holds the seat owning each cell (-1 empty),
 * `marks[seat]` is "X" or "O", [winning] the highlighted line once the game is won.
 */
internal class TicTacToeView(val board: IntArray, val marks: Array<String>, val winning: IntArray?, val winnerSeat: Int?, val pendingCell: Int) {
	companion object {
		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): TicTacToeView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): TicTacToeView {
			val marks = ViewJson.strings(snapshot.view, "marks")?.takeIf { it.size == 2 } ?: arrayOf("X", "O")
			val cells = ViewJson.strings(snapshot.view, "board").orEmpty()
			val board = IntArray(CELLS) { index -> marks.indexOf(cells.getOrNull(index)) }
			val winning = ViewJson.ints(snapshot.result?.highlight)?.filter { it in 0 until CELLS }?.toIntArray()?.takeIf { it.size == 3 }
			val pending = snapshot.pendingAction?.let { ViewJson.int(it, "cell") } ?: -1
			return TicTacToeView(board, marks, winning, snapshot.result?.winnerSeat, pending)
		}

		const val CELLS = 9
	}
}

/**
 * Reference [BoardView]: a 3×3 grid with filled X/O marks that pop in, a ghost of your mark under the cursor, the
 * pending online move, the last move underlined and a pulsing winning line. Keys 1-9 pick a cell in reading order.
 */
class TicTacToeBoard : BoardView {
	private val grid = BoardGrid(3, 3, gap = CELL_GAP)
	private var placedCell = -1
	private var placedAt = 0L
	private var lineAt = 0L

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		grid.fit(left, top, width, height, maxCell = MAX_CELL, minCell = MIN_CELL)
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val now = XclipsenMotion.now()
		if (previous == null || previous.round != current.round) {
			placedCell = -1
			lineAt = 0L
			return
		}
		val before = TicTacToeView.parse(previous).board
		val after = TicTacToeView.of(current).board
		val placed = after.indices.firstOrNull { after[it] >= 0 && before[it] < 0 }
		if (placed != null) {
			placedCell = placed
			placedAt = now
		}
		if (previous.result?.highlight == null && current.result?.highlight != null) lineAt = now
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = TicTacToeView.of(snapshot)
		val now = XclipsenMotion.now()
		val myMark = view.marks[snapshot.mySeat.coerceIn(0, 1)]
		val hovered = if (snapshot.canAct) grid.cellAt(mouseX, mouseY).takeIf { it >= 0 && view.board[it] < 0 } ?: -1 else -1
		val winning = view.winning
		val winColor = view.winnerSeat?.let { TicTacToeGame.markColor(view.marks[it.coerceIn(0, 1)]) } ?: BoardPainter.MARKER
		val pulse = XclipsenMotion.pulse(now)
		BoardPainter.frame(context, grid, padding = FRAME_PADDING)
		for (cell in 0 until TicTacToeView.CELLS) {
			val inLine = winning != null && cell in winning
			val background = if (inLine) XclipsenMotion.lerpColor(BoardPainter.CELL, winColor, XclipsenMotion.lerp(0.18f, 0.38f, pulse)) else BoardPainter.CELL
			BoardPainter.cell(context, grid, cell, background)
			if (cell == hovered) BoardPainter.cell(context, grid, cell, BoardPainter.CELL_HOVER)
			val owner = view.board[cell]
			when {
				owner >= 0 -> drawMark(context, cell, view.marks[owner], markScale(cell, now), 1f)
				cell == view.pendingCell -> drawMark(context, cell, myMark, 1f, PENDING_ALPHA)
				cell == hovered -> drawMark(context, cell, myMark, 1f, GHOST_ALPHA)
				snapshot.canAct && grid.cellSize >= DIGIT_MIN_CELL -> context.text(font, DIGITS[cell], grid.cellLeftOf(cell) + 3, grid.cellTopOf(cell) + 3, BoardPainter.HINT_TEXT, false)
			}
		}
		lastMoveCell(snapshot)?.takeIf { winning == null }?.let { cell ->
			val left = grid.cellLeftOf(cell) + grid.cellSize / 4
			val bottom = grid.cellTopOf(cell) + grid.cellSize - 3
			context.fill(left, bottom - 2, left + grid.cellSize / 2, bottom, XclipsenMotion.fade(BoardPainter.MARKER, LAST_MOVE_ALPHA))
		}
		if (winning != null) drawWinningLine(context, winning, winColor, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		return actionFor(grid.cellAt(mouseX, mouseY), snapshot)
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? = actionFor(cellForKey(keyCode), snapshot)

	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean = cellForKey(keyCode) >= 0

	override fun hint(snapshot: MatchSnapshot): String = "click a square or press 1-9"

	private fun actionFor(cell: Int, snapshot: MatchSnapshot): JsonObject? {
		if (cell < 0 || !snapshot.canAct || TicTacToeView.of(snapshot).board[cell] >= 0) return null
		return jsonObjectOf("cell" to cell)
	}

	private fun cellForKey(keyCode: Int): Int = when (keyCode) {
		in InputConstants.KEY_1..InputConstants.KEY_9 -> keyCode - InputConstants.KEY_1
		in InputConstants.KEY_NUMPAD1..InputConstants.KEY_NUMPAD9 -> keyCode - InputConstants.KEY_NUMPAD1
		else -> -1
	}

	private fun lastMoveCell(snapshot: MatchSnapshot): Int? = snapshot.lastAction?.let { ViewJson.int(it, "cell") }?.takeIf { it in 0 until TicTacToeView.CELLS }

	/** The newest mark pops in with a slight overshoot; every other mark is drawn at full size. */
	private fun markScale(cell: Int, now: Long): Float {
		if (cell != placedCell) return 1f
		val progress = XclipsenMotion.progress(placedAt, XclipsenMotion.STANDARD_MILLIS, now)
		return XclipsenMotion.lerp(POP_START_SCALE, 1f, XclipsenMotion.easeOutBack(progress))
	}

	private fun drawMark(context: GuiGraphicsExtractor, cell: Int, mark: String, scale: Float, alpha: Float) {
		val size = grid.cellSize
		val centerX = grid.cellLeftOf(cell) + size / 2f
		val centerY = grid.cellTopOf(cell) + size / 2f
		val color = XclipsenMotion.fade(TicTacToeGame.markColor(mark), alpha)
		val stroke = (size * STROKE_SHARE).coerceAtLeast(2f)
		if (mark == "O") {
			BoardPainter.ring(context, centerX, centerY, size * O_RADIUS_SHARE * scale, stroke, color)
		} else {
			BoardPainter.cross(context, centerX, centerY, size * X_HALF_SHARE * scale, stroke, color)
		}
	}

	/** A strike through the three winning cells that draws itself from the first cell to the last. */
	private fun drawWinningLine(context: GuiGraphicsExtractor, winning: IntArray, color: Int, now: Long) {
		val first = winning.min()
		val last = winning.max()
		val reach = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(lineAt, XclipsenMotion.SLOW_MILLIS, now))
		val x0 = grid.centerXOf(first).toFloat()
		val y0 = grid.centerYOf(first).toFloat()
		val x1 = XclipsenMotion.lerp(x0, grid.centerXOf(last).toFloat(), reach)
		val y1 = XclipsenMotion.lerp(y0, grid.centerYOf(last).toFloat(), reach)
		BoardPainter.line(context, x0, y0, x1, y1, (grid.cellSize * LINE_SHARE).coerceAtLeast(2f), XclipsenMotion.fade(color, LINE_ALPHA))
	}

	private companion object {
		const val CELL_GAP = 3
		const val MAX_CELL = 56
		const val MIN_CELL = 14
		const val FRAME_PADDING = 4
		const val DIGIT_MIN_CELL = 26
		const val STROKE_SHARE = 0.11f
		const val O_RADIUS_SHARE = 0.32f
		const val X_HALF_SHARE = 0.26f
		const val LINE_SHARE = 0.07f
		const val POP_START_SCALE = 0.4f
		const val GHOST_ALPHA = 0.3f
		const val PENDING_ALPHA = 0.6f
		const val LAST_MOVE_ALPHA = 0.55f
		const val LINE_ALPHA = 0.9f
		val DIGITS = Array(TicTacToeView.CELLS) { (it + 1).toString() }
	}
}
