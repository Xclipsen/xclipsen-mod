package de.xclipsen.ircbridge.minigame.games.ultimatettt

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeView.Companion.BOARDS
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeView.Companion.CELLS
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeView.Companion.DRAWN
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeView.Companion.OPEN
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.floor

/**
 * Ultimate Tic-Tac-Toe's [BoardView]: nine small Tic-Tac-Toe boards in one frame. The board to play in wears an
 * outline in the mover's colour that slides there from the cell that sent the player; on your turn it pulses and
 * every other board dims, while the cell under the cursor shows a ghost of your mark and corner brackets in the
 * opponent's colour mark the board(s) that move would send them to. Won boards turn into one big mark, drawn boards
 * grey out, the newest mark pops in on a tinted cell, and a win strikes through the three boards.
 */
class UltimateTicTacToeBoard : BoardView {
	private val layout = UltimateTicTacToeLayout()
	private val input = UltimateTicTacToeInput()

	// Animation clocks, started in onSnapshotChanged; 0 means idle (finished).
	private var placedIndex = -1
	private var placedAt = 0L
	private val decidedAt = LongArray(BOARDS)
	private var sendFrom = -1
	private var highlightAt = 0L
	private var turnAt = 0L
	private var winAt = 0L

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		layout.fit(left, top, width, height)
		input.invalidateMouse()
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val now = XclipsenMotion.now()
		val view = UltimateTicTacToeView.of(current)
		if (previous == null || previous.round != current.round) {
			// A freshly opened screen shows the position as it is; a rematch fades its first highlight in.
			val start = if (previous == null) 0L else now
			placedIndex = -1
			decidedAt.fill(0L)
			sendFrom = -1
			highlightAt = start
			turnAt = start
			winAt = 0L
			input.reset()
			return
		}
		val before = UltimateTicTacToeView.parse(previous)
		val placed = view.lastMove
		if (placed >= 0 && placed != before.lastMove) {
			// A confirmed online move was already on the board as a ghost, so it does not pop in again.
			if (previous.pendingAction == null || before.pendingIndex != placed) {
				placedIndex = placed
				placedAt = now
			}
			for (board in 0 until BOARDS) {
				if (before.boards[board] == OPEN && view.boards[board] != OPEN) decidedAt[board] = now + DECIDE_DELAY_MILLIS
			}
			sendFrom = if (view.activeBoard >= 0) placed else -1
			highlightAt = now
		}
		if (current.canAct && !previous.canAct) {
			turnAt = now
			input.onTurnStart(view)
		}
		if (previous.result?.highlight == null && current.result?.highlight != null) winAt = now + WIN_DELAY_MILLIS
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = UltimateTicTacToeView.of(snapshot)
		val now = XclipsenMotion.now()
		input.trackMouse(mouseX, mouseY, layout)
		val pointed = input.pointed
		val target = if (snapshot.canAct && view.isLegal(pointed)) pointed else -1
		val active = snapshot.status == MatchStatus.ACTIVE
		BoardPainter.frame(context, layout.left - layout.padding, layout.top - layout.padding, layout.right + layout.padding, layout.bottom + layout.padding)
		drawCells(context, view, target)
		drawMarks(context, view, now)
		if (snapshot.canAct) drawVeil(context, view, now)
		drawDecidedBoards(context, view, now)
		if (target >= 0) drawSendPreview(context, view, target, view.colorOf(snapshot.opponentSeat))
		if (active) drawTurnHighlight(context, snapshot, view, now)
		val myColor = view.colorOf(snapshot.mySeat)
		val myMark = view.markOf(snapshot.mySeat)
		when {
			view.pendingIndex >= 0 -> drawSmallMark(context, view.pendingIndex, myMark, 1f, XclipsenMotion.fade(myColor, PENDING_ALPHA))
			target >= 0 -> drawSmallMark(context, target, myMark, 1f, XclipsenMotion.fade(myColor, GHOST_ALPHA))
		}
		if (active && input.keyboard) drawKeyboardAids(context, font, snapshot, view, target)
		drawRejected(context, now)
		if (view.lineStart >= 0) drawWinningLine(context, view, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		val index = layout.indexAt(floor(mouseX).toInt(), floor(mouseY).toInt())
		if (index < 0) return null
		return actionFor(input.click(index, UltimateTicTacToeView.of(snapshot), snapshot.canAct))
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (snapshot.status != MatchStatus.ACTIVE) return null
		return actionFor(input.key(keyCode, UltimateTicTacToeView.of(snapshot), snapshot.canAct))
	}

	// After the game the keys belong to the footer buttons again.
	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean =
		snapshot.status == MatchStatus.ACTIVE && input.consumes(keyCode, snapshot.canAct)

	override fun hint(snapshot: MatchSnapshot): String {
		val active = UltimateTicTacToeView.of(snapshot).activeBoard
		return when {
			active >= 0 -> if (input.keyboard) KEYBOARD_ACTIVE_HINTS[active] else ACTIVE_HINTS[active]
			input.keyboard && input.boardChosen -> CHOSEN_HINTS[input.cursor / 9]
			input.keyboard -> FREE_KEYBOARD_HINT
			else -> FREE_HINT
		}
	}

	private fun actionFor(index: Int): JsonObject? = if (index < 0) null else jsonObjectOf("board" to index / 9, "cell" to index % 9)

	// ── Cells and marks ─────────────────────────────────────────────────────

	/** The newest mark's cell carries a tint of its colour; the legal cell under the cursor lights up. */
	private fun drawCells(context: GuiGraphicsExtractor, view: UltimateTicTacToeView, target: Int) {
		val size = layout.cellSize
		for (index in 0 until CELLS) {
			val left = layout.cellLeft(index)
			val top = layout.cellTop(index)
			val owner = view.cells[index]
			val color = if (index == view.lastMove && owner >= 0 && view.lineStart < 0) {
				XclipsenMotion.lerpColor(BoardPainter.CELL, view.colorOf(owner), LAST_MOVE_TINT)
			} else {
				BoardPainter.CELL
			}
			context.fill(left, top, left + size, top + size, color)
			if (index == target) context.fill(left, top, left + size, top + size, BoardPainter.CELL_HOVER)
		}
	}

	/** Every mark; those on decided boards fade back so the board's own state reads first. */
	private fun drawMarks(context: GuiGraphicsExtractor, view: UltimateTicTacToeView, now: Long) {
		for (index in 0 until CELLS) {
			val owner = view.cells[index]
			if (owner < 0) continue
			val board = index / 9
			val state = view.boards[board]
			val alpha = if (state == OPEN) {
				1f
			} else {
				val settled = if (state == DRAWN) DRAWN_MARK_ALPHA else WON_MARK_ALPHA
				XclipsenMotion.lerp(1f, settled, XclipsenMotion.easeOutCubic(XclipsenMotion.progress(decidedAt[board], XclipsenMotion.STANDARD_MILLIS, now)))
			}
			drawSmallMark(context, index, view.marks[owner], popScale(index, now), XclipsenMotion.fade(view.colors[owner], alpha))
		}
	}

	/** The newest mark pops in with a slight overshoot; every other mark is drawn at full size. */
	private fun popScale(index: Int, now: Long): Float {
		if (index != placedIndex) return 1f
		val progress = XclipsenMotion.progress(placedAt, XclipsenMotion.STANDARD_MILLIS, now)
		return XclipsenMotion.lerp(POP_START_SCALE, 1f, XclipsenMotion.easeOutBack(progress))
	}

	private fun drawSmallMark(context: GuiGraphicsExtractor, index: Int, mark: String, scale: Float, color: Int) {
		drawMark(context, mark, layout.cellCenterX(index), layout.cellCenterY(index), layout.cellSize.toFloat(), scale, SMALL_STROKE_SHARE, color)
	}

	/** An X or O inside a square of [extent]; the stroke keeps its width while the mark scales. */
	private fun drawMark(context: GuiGraphicsExtractor, mark: String, centerX: Float, centerY: Float, extent: Float, scale: Float, strokeShare: Float, color: Int) {
		if (scale <= 0f) return
		val stroke = (extent * strokeShare).coerceAtLeast(MIN_STROKE)
		if (mark == "O") {
			BoardPainter.ring(context, centerX, centerY, extent * O_RADIUS_SHARE * scale, stroke, color)
		} else {
			BoardPainter.cross(context, centerX, centerY, extent * X_HALF_SHARE * scale, stroke, color)
		}
	}

	// ── Boards ──────────────────────────────────────────────────────────────

	/** On your turn every board you may not play in sinks back, so the playable ones stand out. */
	private fun drawVeil(context: GuiGraphicsExtractor, view: UltimateTicTacToeView, now: Long) {
		val strength = VEIL_ALPHA * XclipsenMotion.easeOutCubic(XclipsenMotion.progress(turnAt, XclipsenMotion.STANDARD_MILLIS, now))
		if (strength <= 0f) return
		val color = XclipsenMotion.fade(VEIL, strength)
		for (board in 0 until BOARDS) if (!view.isPlayable(board)) fillBoard(context, board, color)
	}

	/**
	 * A won board gets a wash of the winner's colour and one big mark that pops in once the deciding mark landed; the
	 * boards of the winning line breathe. A drawn board greys out.
	 */
	private fun drawDecidedBoards(context: GuiGraphicsExtractor, view: UltimateTicTacToeView, now: Long) {
		val breath = XclipsenMotion.pulse(now) * XclipsenMotion.progress(winAt, XclipsenMotion.SLOW_MILLIS, now)
		for (board in 0 until BOARDS) {
			val state = view.boards[board]
			if (state == OPEN) continue
			val appear = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(decidedAt[board], XclipsenMotion.STANDARD_MILLIS, now))
			if (appear <= 0f) continue
			if (state == DRAWN) {
				fillBoard(context, board, XclipsenMotion.fade(VEIL, DRAWN_VEIL_ALPHA * appear))
				continue
			}
			val color = view.colorOf(state)
			val wash = if (view.winningBoards[board]) XclipsenMotion.lerp(WON_WASH_ALPHA, WIN_WASH_ALPHA, breath) else WON_WASH_ALPHA
			fillBoard(context, board, XclipsenMotion.fade(color, wash * appear))
			val pop = XclipsenMotion.progress(decidedAt[board], XclipsenMotion.SLOW_MILLIS, now)
			val scale = XclipsenMotion.lerp(POP_START_SCALE, 1f, XclipsenMotion.easeOutBack(pop))
			drawMark(context, view.marks[state], layout.boardCenterX(board), layout.boardCenterY(board), layout.boardSize.toFloat(), scale, BIG_STROKE_SHARE, color)
		}
	}

	/**
	 * Corner brackets in the opponent's colour on every board the pointed-at move would send them to. Brackets rather
	 * than a wash, which would read like a won board, and inside the board, because its gap holds the turn outline.
	 */
	private fun drawSendPreview(context: GuiGraphicsExtractor, view: UltimateTicTacToeView, target: Int, opponentColor: Int) {
		val mask = view.sendMasks[target]
		val color = XclipsenMotion.fade(opponentColor, SEND_BRACKET_ALPHA)
		val size = layout.boardSize
		val arm = (size * BRACKET_SHARE).toInt().coerceAtLeast(MIN_BRACKET)
		val width = layout.outlineWidth
		for (board in 0 until BOARDS) {
			if (mask and (1 shl board) == 0) continue
			val left = layout.boardLeft(board)
			val top = layout.boardTop(board)
			val right = left + size
			val bottom = top + size
			context.fill(left, top, left + arm, top + width, color)
			context.fill(left, top + width, left + width, top + arm, color)
			context.fill(right - arm, top, right, top + width, color)
			context.fill(right - width, top + width, right, top + arm, color)
			context.fill(left, bottom - width, left + arm, bottom, color)
			context.fill(left, bottom - arm, left + width, bottom - width, color)
			context.fill(right - arm, bottom - width, right, bottom, color)
			context.fill(right - width, bottom - arm, right, bottom - width, color)
		}
	}

	/**
	 * Outlines the board(s) the seat to move may play in, in its colour: pulsing on your turn, calm while you wait.
	 * After a move the outline slides from the marked cell to the board it sends the opponent to; a free choice
	 * fades in around every open board. A rejected input makes the outline flare up.
	 */
	private fun drawTurnHighlight(context: GuiGraphicsExtractor, snapshot: MatchSnapshot, view: UltimateTicTacToeView, now: Long) {
		if (view.turn < 0) return
		val rejected = 1f - XclipsenMotion.progress(input.rejectedAt, XclipsenMotion.SLOW_MILLIS, now)
		val strength = if (snapshot.canAct) XclipsenMotion.lerp(HIGHLIGHT_MIN_ALPHA, 1f, XclipsenMotion.pulse(now)) else HIGHLIGHT_IDLE_ALPHA
		val color = XclipsenMotion.fade(view.colorOf(view.turn), maxOf(strength, rejected))
		val ring = layout.ring
		val active = view.activeBoard
		if (active >= 0) {
			val left = layout.boardLeft(active) - ring
			val top = layout.boardTop(active) - ring
			val reach = layout.boardSize + ring * 2
			if (sendFrom < 0) {
				BoardPainter.outline(context, left, top, left + reach, top + reach, color, layout.outlineWidth)
				return
			}
			// Slides (and grows) from the sending cell's outline to the board's.
			val slide = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(highlightAt, XclipsenMotion.SLOW_MILLIS, now))
			val fromLeft = layout.cellLeft(sendFrom) - ring
			val fromTop = layout.cellTop(sendFrom) - ring
			val fromReach = layout.cellSize + ring * 2
			val l = XclipsenMotion.lerp(fromLeft, left, slide)
			val t = XclipsenMotion.lerp(fromTop, top, slide)
			val r = XclipsenMotion.lerp(fromLeft + fromReach, left + reach, slide)
			val b = XclipsenMotion.lerp(fromTop + fromReach, top + reach, slide)
			BoardPainter.outline(context, l, t, r, b, color, layout.outlineWidth)
			return
		}
		val faded = XclipsenMotion.fade(color, XclipsenMotion.easeOutCubic(XclipsenMotion.progress(highlightAt, XclipsenMotion.SLOW_MILLIS, now)))
		val chosen = if (input.keyboard && input.boardChosen) input.cursor / 9 else -1
		for (board in 0 until BOARDS) {
			if (!view.isPlayable(board)) continue
			outlineBoard(context, board, if (board == chosen) BoardPainter.MARKER else faded)
		}
	}

	/**
	 * The keyboard cursor, plus what the number keys do right now: digits in the free cells of the board they pick
	 * cells in, or on a free choice a numbered badge on every open board.
	 */
	private fun drawKeyboardAids(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: UltimateTicTacToeView, target: Int) {
		outlineCell(context, input.cursor, if (target >= 0) BoardPainter.MARKER else XclipsenMotion.fade(BoardPainter.MARKER, CURSOR_IDLE_ALPHA))
		if (!snapshot.canAct) return
		val board = when {
			view.activeBoard >= 0 -> view.activeBoard
			input.boardChosen -> input.cursor / 9
			else -> -1
		}
		if (board < 0) {
			for (open in 0 until BOARDS) if (view.isPlayable(open)) drawBoardBadge(context, font, open)
			return
		}
		if (layout.cellSize < DIGIT_MIN_CELL) return
		for (cell in 0 until 9) {
			val index = board * 9 + cell
			if (index == target || !view.isLegal(index)) continue
			val text = DIGITS[cell]
			val x = layout.cellLeft(index) + (layout.cellSize - font.width(text) + 1) / 2
			val y = layout.cellTop(index) + (layout.cellSize - font.lineHeight) / 2 + 1
			context.text(font, text, x, y, BoardPainter.HINT_TEXT, false)
		}
	}

	private fun drawBoardBadge(context: GuiGraphicsExtractor, font: Font, board: Int) {
		val text = DIGITS[board]
		// A glyph's advance includes one pixel of spacing on its right, which the badge leaves out.
		val width = font.width(text) - 1 + BADGE_PADDING * 2
		val height = font.lineHeight + BADGE_PADDING
		val left = Math.round(layout.boardCenterX(board) - width / 2f)
		val top = Math.round(layout.boardCenterY(board) - height / 2f)
		context.fill(left, top, left + width, top + height, XclipsenUiTokens.SURFACE_POPUP)
		BoardPainter.outline(context, left, top, left + width, top + height, XclipsenUiTokens.BORDER_SUBTLE)
		context.text(font, text, left + BADGE_PADDING, top + BADGE_PADDING / 2 + 1, XclipsenUiTokens.TEXT_PRIMARY, false)
	}

	/** A short red flash on a cell or board the player tried to use but may not. */
	private fun drawRejected(context: GuiGraphicsExtractor, now: Long) {
		val fade = 1f - XclipsenMotion.progress(input.rejectedAt, XclipsenMotion.SLOW_MILLIS, now)
		if (fade <= 0f) return
		val color = XclipsenMotion.fade(XclipsenUiTokens.TEXT_ERROR, fade)
		if (input.rejectedIndex >= 0) outlineCell(context, input.rejectedIndex, color)
		if (input.rejectedBoard >= 0) outlineBoard(context, input.rejectedBoard, color)
	}

	/**
	 * A strike through the three winning boards that draws itself from the first board to the last, in a lighter shade
	 * of the winner's colour so it stands out over the big marks of the same colour.
	 */
	private fun drawWinningLine(context: GuiGraphicsExtractor, view: UltimateTicTacToeView, now: Long) {
		val reach = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(winAt, XclipsenMotion.SLOW_MILLIS, now))
		if (reach <= 0f) return
		val x0 = layout.boardCenterX(view.lineStart)
		val y0 = layout.boardCenterY(view.lineStart)
		val x1 = XclipsenMotion.lerp(x0, layout.boardCenterX(view.lineEnd), reach)
		val y1 = XclipsenMotion.lerp(y0, layout.boardCenterY(view.lineEnd), reach)
		val color = XclipsenMotion.fade(XclipsenMotion.lerpColor(view.colorOf(view.winnerSeat), XclipsenUiTokens.TEXT_WHITE, LINE_LIGHTEN), LINE_ALPHA)
		BoardPainter.line(context, x0, y0, x1, y1, (layout.boardSize * LINE_SHARE).coerceAtLeast(MIN_STROKE), color)
	}

	private fun fillBoard(context: GuiGraphicsExtractor, board: Int, color: Int) {
		val left = layout.boardLeft(board)
		val top = layout.boardTop(board)
		context.fill(left, top, left + layout.boardSize, top + layout.boardSize, color)
	}

	private fun outlineBoard(context: GuiGraphicsExtractor, board: Int, color: Int) {
		val ring = layout.ring
		val left = layout.boardLeft(board) - ring
		val top = layout.boardTop(board) - ring
		val reach = layout.boardSize + ring * 2
		BoardPainter.outline(context, left, top, left + reach, top + reach, color, layout.outlineWidth)
	}

	/** An outline on the grid lines around a cell. */
	private fun outlineCell(context: GuiGraphicsExtractor, index: Int, color: Int) {
		val gap = UltimateTicTacToeLayout.CELL_GAP
		val left = layout.cellLeft(index) - gap
		val top = layout.cellTop(index) - gap
		val reach = layout.cellSize + gap * 2
		BoardPainter.outline(context, left, top, left + reach, top + reach, color)
	}

	private companion object {
		/** Dims boards you may not play in and greys out drawn ones: the board backdrop laid over them. */
		const val VEIL = BoardPainter.BOARD_BACKGROUND

		const val SMALL_STROKE_SHARE = 0.13f
		const val BIG_STROKE_SHARE = 0.1f
		const val MIN_STROKE = 1.5f
		const val O_RADIUS_SHARE = 0.32f
		const val X_HALF_SHARE = 0.26f
		const val LINE_SHARE = 0.06f
		const val LINE_LIGHTEN = 0.45f
		const val BRACKET_SHARE = 0.22f
		const val MIN_BRACKET = 3
		const val POP_START_SCALE = 0.4f
		const val DIGIT_MIN_CELL = 12
		const val BADGE_PADDING = 3

		const val GHOST_ALPHA = 0.35f
		const val PENDING_ALPHA = 0.6f
		const val LAST_MOVE_TINT = 0.28f
		const val VEIL_ALPHA = 0.55f
		const val DRAWN_VEIL_ALPHA = 0.5f
		const val WON_MARK_ALPHA = 0.2f
		const val DRAWN_MARK_ALPHA = 0.45f
		const val WON_WASH_ALPHA = 0.14f
		const val WIN_WASH_ALPHA = 0.34f
		const val SEND_BRACKET_ALPHA = 0.9f
		const val HIGHLIGHT_MIN_ALPHA = 0.6f
		const val HIGHLIGHT_IDLE_ALPHA = 0.45f
		const val CURSOR_IDLE_ALPHA = 0.45f
		const val LINE_ALPHA = 0.9f

		/** The big mark of a won board waits until the deciding mark has popped in; the winning line until that mark. */
		const val DECIDE_DELAY_MILLIS = XclipsenMotion.FAST_MILLIS
		const val WIN_DELAY_MILLIS = XclipsenMotion.STANDARD_MILLIS

		val DIGITS = Array(9) { (it + 1).toString() }

		/** Board names in reading order, for the hints. */
		val BOARD_NAMES = arrayOf("top-left", "top", "top-right", "left", "middle", "right", "bottom-left", "bottom", "bottom-right")
		val ACTIVE_HINTS = Array(BOARDS) { "play in the ${BOARD_NAMES[it]} board · 1-9 picks a cell" }
		val KEYBOARD_ACTIVE_HINTS = Array(BOARDS) { "${BOARD_NAMES[it]} board · 1-9 or arrows + Enter" }
		val CHOSEN_HINTS = Array(BOARDS) { "${BOARD_NAMES[it]} board · 1-9 picks a cell, Backspace goes back" }
		const val FREE_HINT = "free choice · play in any open board"
		const val FREE_KEYBOARD_HINT = "free choice · 1-9 picks a board"
	}
}
