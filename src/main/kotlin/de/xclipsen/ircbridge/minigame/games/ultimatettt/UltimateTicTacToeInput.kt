package de.xclipsen.ircbridge.minigame.games.ultimatettt

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion

/**
 * Mouse and keyboard state of the board. The mouse hovers cells; the keyboard moves a cursor over the 9×9 cells
 * (arrows or WASD, Enter or Space places) or uses number keys in reading order: 1-9 pick a cell of the board you
 * must play in, and on a free choice the first number picks the board, the second the cell (Backspace goes back).
 * The mouse takes over as soon as it moves; any board key brings the cursor back.
 */
internal class UltimateTicTacToeInput {
	/** The keyboard cursor, an engine index. */
	var cursor = HOME_INDEX
		private set

	/** The keyboard cursor is shown and the hint explains the keys. */
	var keyboard = false
		private set

	/** On a free choice: a board was picked with a number key, so the next number picks a cell of [cursor]'s board. */
	var boardChosen = false
		private set

	var hovered = -1
		private set

	/** The last rejected input, a cell or (for a number key on a closed board) a whole board, faded by the board. */
	var rejectedIndex = -1
		private set
	var rejectedBoard = -1
		private set
	var rejectedAt = 0L
		private set

	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE

	/** The cell the player points at: the keyboard cursor or the hovered cell. */
	val pointed: Int get() = if (keyboard) cursor else hovered

	/** Render is the only place that sees the mouse; moving it hands control back from the keyboard. */
	fun trackMouse(mouseX: Int, mouseY: Int, layout: UltimateTicTacToeLayout) {
		if (mouseX == lastMouseX && mouseY == lastMouseY) return
		lastMouseX = mouseX
		lastMouseY = mouseY
		keyboard = false
		boardChosen = false
		hovered = layout.indexAt(mouseX, mouseY)
	}

	/** The layout changed; hit-test the mouse again on the next frame. */
	fun invalidateMouse() {
		lastMouseX = Int.MIN_VALUE
	}

	fun reset() {
		boardChosen = false
		rejectedIndex = -1
		rejectedBoard = -1
		rejectedAt = 0L
	}

	/** A new turn of the local player: a board picked last turn no longer applies, and the cursor moves to a playable board. */
	fun onTurnStart(view: UltimateTicTacToeView) {
		boardChosen = false
		if (keyboard && !view.isPlayable(cursor / 9)) cursor = home(view)
	}

	/** Returns the cell to mark, or -1. */
	fun click(index: Int, view: UltimateTicTacToeView, canAct: Boolean): Int {
		keyboard = false
		boardChosen = false
		hovered = index
		return place(index, view, canAct)
	}

	/** Handles a board key; returns the cell to mark, or -1. */
	fun key(keyCode: Int, view: UltimateTicTacToeView, canAct: Boolean): Int {
		val digit = digitFor(keyCode)
		if (digit >= 0) return number(digit, view, canAct)
		val dx = stepX(keyCode)
		val dy = stepY(keyCode)
		if (dx != 0 || dy != 0) {
			move(dx, dy, view)
			return -1
		}
		if (isPlaceKey(keyCode) && keyboard) return place(cursor, view, canAct)
		if (keyCode == InputConstants.KEY_BACKSPACE && boardChosen) boardChosen = false
		return -1
	}

	/**
	 * Keys the board keeps from the screen's focus navigation. Enter and Space only while the cursor is shown (the
	 * screen gives them to a footer button only while it shows the keyboard focus). The screen asks after [key] ran,
	 * so the answer must not depend on state that [key] just changed (Backspace clears [boardChosen]).
	 */
	fun consumes(keyCode: Int, canAct: Boolean): Boolean = when {
		digitFor(keyCode) >= 0 || stepX(keyCode) != 0 || stepY(keyCode) != 0 -> true
		isPlaceKey(keyCode) -> keyboard && canAct
		keyCode == InputConstants.KEY_BACKSPACE -> keyboard
		else -> false
	}

	private fun number(digit: Int, view: UltimateTicTacToeView, canAct: Boolean): Int {
		if (!canAct) return -1
		keyboard = true
		val board = when {
			view.activeBoard >= 0 -> view.activeBoard
			boardChosen -> cursor / 9
			else -> {
				chooseBoard(digit, view)
				return -1
			}
		}
		cursor = board * 9 + digit
		return place(cursor, view, canAct = true)
	}

	private fun chooseBoard(board: Int, view: UltimateTicTacToeView) {
		if (!view.isPlayable(board)) {
			reject(-1, board)
			return
		}
		cursor = home(view, board)
		boardChosen = true
	}

	/**
	 * The first arrow press only shows the cursor, on the hovered cell when the mouse points at one, else on a playable
	 * board; later presses move it one cell.
	 */
	private fun move(dx: Int, dy: Int, view: UltimateTicTacToeView) {
		if (!keyboard) {
			keyboard = true
			if (hovered >= 0) cursor = hovered
			if (view.turn >= 0 && !view.isPlayable(cursor / 9)) cursor = home(view)
			return
		}
		val column = (UltimateTicTacToeLayout.COLUMN[cursor] + dx).coerceIn(0, 8)
		val row = (UltimateTicTacToeLayout.ROW[cursor] + dy).coerceIn(0, 8)
		cursor = UltimateTicTacToeLayout.indexOf(column, row)
		if (!view.isPlayable(cursor / 9)) boardChosen = false
	}

	private fun place(index: Int, view: UltimateTicTacToeView, canAct: Boolean): Int {
		if (!canAct || index < 0) return -1
		if (!view.isLegal(index)) {
			reject(index, -1)
			return -1
		}
		// The move uses up this turn's board pick; kept, it would mark that board during the opponent's free choice.
		boardChosen = false
		return index
	}

	private fun reject(index: Int, board: Int) {
		rejectedIndex = index
		rejectedBoard = board
		rejectedAt = XclipsenMotion.now()
	}

	/** A sensible cursor start: the middle (or another free) cell of [board], by default the board to play in. */
	private fun home(view: UltimateTicTacToeView, board: Int = homeBoard(view)): Int {
		if (board < 0) return cursor
		for (cell in HOME_ORDER) {
			val index = board * 9 + cell
			if (view.isLegal(index)) return index
		}
		return board * 9 + MIDDLE
	}

	private fun homeBoard(view: UltimateTicTacToeView): Int = when {
		view.activeBoard >= 0 -> view.activeBoard
		view.isPlayable(cursor / 9) -> cursor / 9
		view.isPlayable(MIDDLE) -> MIDDLE
		else -> (0 until UltimateTicTacToeView.BOARDS).firstOrNull(view::isPlayable) ?: -1
	}

	private companion object {
		const val MIDDLE = 4
		const val HOME_INDEX = MIDDLE * 9 + MIDDLE

		/** Middle first, then edges, then corners. */
		val HOME_ORDER = intArrayOf(4, 1, 3, 5, 7, 0, 2, 6, 8)

		fun digitFor(keyCode: Int): Int = when (keyCode) {
			in InputConstants.KEY_1..InputConstants.KEY_9 -> keyCode - InputConstants.KEY_1
			in InputConstants.KEY_NUMPAD1..InputConstants.KEY_NUMPAD9 -> keyCode - InputConstants.KEY_NUMPAD1
			else -> -1
		}

		fun stepX(keyCode: Int): Int = when (keyCode) {
			InputConstants.KEY_LEFT, InputConstants.KEY_A -> -1
			InputConstants.KEY_RIGHT, InputConstants.KEY_D -> 1
			else -> 0
		}

		fun stepY(keyCode: Int): Int = when (keyCode) {
			InputConstants.KEY_UP, InputConstants.KEY_W -> -1
			InputConstants.KEY_DOWN, InputConstants.KEY_S -> 1
			else -> 0
		}

		fun isPlaceKey(keyCode: Int): Boolean =
			keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER || keyCode == InputConstants.KEY_SPACE
	}
}
