package de.xclipsen.ircbridge.minigame.games.checkers

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersView.Companion.isKing
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersView.Companion.jumpedBetween
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersView.Companion.ownerOf
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The Checkers [BoardView]: an 8×8 two-tone board seen from the local seat (White plays from the bottom too), with
 * 3D-looking pieces and crowned kings. On your turn movable pieces glow (pulsing when a capture is mandatory); a
 * selected piece lifts, its landing squares show dots, and hovering one previews the move as a ghost with a trail
 * and crosses on the pieces it would capture. Moves slide or hop into place, captured pieces fade and land in the
 * trays beside the board. Mouse: left click selects and moves, right click steps back. Keyboard: arrows/WASD move a
 * cursor, Enter/Space click, Backspace steps back.
 */
class CheckersBoard : BoardView {
	private val grid = BoardGrid(SIZE, SIZE, gap = 0)
	private val input = CheckersMoveInput()
	private val animation = CheckersMoveAnimation()
	private val trays = CheckersTrays()

	/** Per-square marks of the current frame ([MARK_ORIGIN], [MARK_CAPTURED]); reused so render never allocates. */
	private val marks = ByteArray(CELLS)

	private var shown: CheckersView? = null
	private var flipped = false
	private var areaLeft = 0
	private var areaRight = 0

	/** Keyboard cursor as a screen cell; hidden again as soon as the mouse moves. */
	private var cursor = -1
	private var cursorVisible = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE

	private var selectionVersion = -1
	private var selectedAt = 0L
	private var resultAt = 0L

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		areaLeft = left
		areaRight = left + width
		grid.fit(left + FRAME_PADDING, top + FRAME_PADDING, width - FRAME_PADDING * 2, height - FRAME_PADDING * 2, MAX_CELL, MIN_CELL)
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val now = XclipsenMotion.now()
		val next = CheckersView.of(current)
		val before = shown.takeIf { previous != null && previous.round == current.round }
		shown = next
		flipped = current.mySeat == 1
		syncInput(current)
		if (previous == null || before == null) {
			animation.stop()
			resultAt = 0L
			trays.update(next, current, animate = false, arrivalMillis = 0L)
			return
		}
		if (!before.lastPath.contentEquals(next.lastPath)) startMove(before, next, previous, current, now)
		if (!previous.finished && current.finished) resultAt = now
		trays.update(next, current, animate = true, arrivalMillis = maxOf(now, animation.arrivalMillis()))
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = CheckersView.of(snapshot)
		val now = XclipsenMotion.now()
		trackMouse(mouseX, mouseY)
		if (input.version != selectionVersion) {
			selectionVersion = input.version
			selectedAt = now
		}
		val hoverCell = if (cursorVisible) cursor else grid.cellAt(mouseX, mouseY)
		val hover = if (snapshot.canAct && hoverCell >= 0) flip(hoverCell) else -1
		val preview = if (hover >= 0) input.preview(hover) else null
		val travelling = animation.running(now) && animation.travelling(now)
		val radius = grid.cellSize * PIECE_SHARE
		markPieces(view, preview)

		drawSquares(context)
		drawLastMove(context, view, radius)
		drawGuides(context, view, hover, preview, snapshot.canAct, now)
		drawTrails(context, view, preview, snapshot.mySeat)
		drawResultHalos(context, view, snapshot, radius, now)
		drawPieces(context, view, snapshot, radius, travelling, now)
		drawFadingCaptures(context, view, radius, now)
		drawTargets(context, preview, now)
		drawGhosts(context, view, preview, snapshot.mySeat, radius)
		if (travelling) drawMovingPiece(context, radius, now)
		drawCursor(context, snapshot)
		trays.render(context, font, grid, FRAME_PADDING, areaLeft, areaRight, snapshot.mySeat, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct) return null
		syncInput(snapshot)
		cursorVisible = false
		return when (button) {
			InputConstants.MOUSE_BUTTON_LEFT -> input.click(grid.cellAt(mouseX, mouseY).let { if (it < 0) -1 else flip(it) })?.let(::actionOf)
			InputConstants.MOUSE_BUTTON_RIGHT -> {
				input.back()
				null
			}
			else -> null
		}
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (snapshot.status != MatchStatus.ACTIVE) return null
		val dx = horizontal(keyCode)
		val dy = vertical(keyCode)
		when {
			dx != 0 || dy != 0 -> moveCursor(dx, dy)
			isConfirm(keyCode) && cursorVisible && snapshot.canAct -> {
				syncInput(snapshot)
				return input.click(flip(cursor))?.let(::actionOf)
			}
			keyCode == InputConstants.KEY_BACKSPACE -> input.back()
		}
		return null
	}

	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean {
		if (snapshot.status != MatchStatus.ACTIVE) return false
		return horizontal(keyCode) != 0 || vertical(keyCode) != 0 || keyCode == InputConstants.KEY_BACKSPACE ||
			(isConfirm(keyCode) && cursorVisible && snapshot.canAct)
	}

	override fun hint(snapshot: MatchSnapshot): String? {
		if (!snapshot.isMyTurn) return null
		val view = CheckersView.of(snapshot)
		val instruction = when {
			input.ambiguous -> "several routes end there, click the squares in between"
			input.size >= 2 -> "keep jumping · right-click steps back"
			input.size == 1 && view.captureRequired -> "jump to a marked square"
			input.size == 1 -> "move to a marked square"
			view.captureRequired -> "you must capture · select a piece"
			else -> "select a piece"
		}
		val remaining = CheckersRules.QUIET_PLY_LIMIT - view.quietPlies
		if (remaining > QUIET_HINT_MOVES) return instruction
		return "$instruction · draw in $remaining ${if (remaining == 1) "move" else "moves"}"
	}

	private fun syncInput(snapshot: MatchSnapshot) {
		input.update(if (snapshot.canAct) CheckersView.of(snapshot).legal else CheckersMoveInput.NO_PATHS)
	}

	private fun startMove(before: CheckersView, after: CheckersView, previous: MatchSnapshot, current: MatchSnapshot, now: Long) {
		val path = after.lastPath
		val mover = if (path == null) CheckersRules.EMPTY else before.board[path[0]]
		val landed = if (path == null) CheckersRules.EMPTY else after.board[path[path.size - 1]]
		// The own move was already shown as a ghost on its destination; sliding it again would look like a jump back.
		val confirmed = previous.pendingAction != null && before.pendingPath.contentEquals(path)
		if (path == null || mover < 0 || landed < 0 || ownerOf(mover) != ownerOf(landed) || confirmed) {
			animation.stop()
			return
		}
		val capturedPieces = IntArray(after.lastJumped.size) { before.board[after.lastJumped[it]] }
		animation.start(path, mover, after.lastJumped, capturedPieces, crowned = !isKing(mover) && isKing(landed), now, ownMove = ownerOf(mover) == current.mySeat)
	}

	private fun markPieces(view: CheckersView, preview: IntArray?) {
		marks.fill(MARK_NONE)
		val pending = view.pendingPath
		if (pending != null) {
			if (pending[pending.size - 1] != pending[0]) marks[pending[0]] = MARK_ORIGIN
			for (index in 1 until pending.size) markCaptured(pending[index - 1], pending[index])
			return
		}
		if (input.size >= 2) {
			marks[input.piece] = MARK_ORIGIN
			for (index in 1 until input.size) markCaptured(input.squareAt(index - 1), input.squareAt(index))
		}
		if (preview != null) for (index in 1 until preview.size) markCaptured(preview[index - 1], preview[index])
	}

	private fun markCaptured(from: Int, to: Int) {
		val jumped = jumpedBetween(from, to)
		if (jumped >= 0) marks[jumped] = MARK_CAPTURED
	}

	private fun drawSquares(context: GuiGraphicsExtractor) {
		BoardPainter.frame(context, grid, FRAME_PADDING)
		context.fill(grid.left, grid.top, grid.right, grid.bottom, CheckersPainter.LIGHT_SQUARE)
		for (cell in 0 until CELLS) {
			if ((cell / SIZE + cell % SIZE) % 2 == 1) BoardPainter.cell(context, grid, cell, CheckersPainter.DARK_SQUARE)
		}
	}

	/** Tints the squares of the last move and leaves a faint ring where it captured. */
	private fun drawLastMove(context: GuiGraphicsExtractor, view: CheckersView, radius: Float) {
		val path = view.lastPath ?: return
		for (square in path) BoardPainter.cell(context, grid, flip(square), LAST_MOVE_TINT)
		val mover = view.board[path[path.size - 1]]
		if (mover < 0) return
		val ringColor = XclipsenMotion.fade(CheckersGame.seatColor(1 - ownerOf(mover)), CAPTURE_TRACE_ALPHA)
		for (square in view.lastJumped) {
			if (view.board[square] < 0) BoardPainter.ring(context, centerX(square), centerY(square), radius * CAPTURE_TRACE_SHARE, 1f, ringColor)
		}
	}

	private fun drawGuides(context: GuiGraphicsExtractor, view: CheckersView, hover: Int, preview: IntArray?, canAct: Boolean, now: Long) {
		if (!canAct) return
		if (input.size == 0) {
			val strength = if (view.captureRequired) XclipsenMotion.lerp(MOVABLE_ALPHA, CAPTURE_PULSE_ALPHA, XclipsenMotion.pulse(now)) else MOVABLE_ALPHA
			val tint = XclipsenMotion.fade(BoardPainter.MARKER, strength)
			for (square in 0 until CELLS) if (input.isMovable(square)) BoardPainter.cell(context, grid, flip(square), tint)
		} else {
			BoardPainter.cell(context, grid, flip(input.piece), BoardPainter.CELL_SELECTED)
			for (index in 1 until input.size) BoardPainter.cell(context, grid, flip(input.squareAt(index)), SELECTION_PATH_TINT)
		}
		if (hover >= 0 && (input.isMovable(hover) || input.isTarget(hover) || preview != null)) {
			BoardPainter.cell(context, grid, flip(hover), BoardPainter.CELL_HOVER)
		}
	}

	/** The route of the pending move, the previewed move or the jumps entered so far, behind the pieces. */
	private fun drawTrails(context: GuiGraphicsExtractor, view: CheckersView, preview: IntArray?, mySeat: Int) {
		val color = XclipsenMotion.fade(CheckersGame.seatColor(mySeat.coerceIn(0, 1)), TRAIL_ALPHA)
		val path = view.pendingPath ?: preview
		if (path != null) {
			for (index in 1 until path.size) trail(context, path[index - 1], path[index], color)
		} else {
			for (index in 1 until input.size) trail(context, input.squareAt(index - 1), input.squareAt(index), color)
		}
	}

	private fun trail(context: GuiGraphicsExtractor, from: Int, to: Int, color: Int) {
		val thickness = (grid.cellSize * TRAIL_SHARE).coerceAtLeast(1.5f)
		BoardPainter.line(context, centerX(from), centerY(from), centerX(to), centerY(to), thickness, color)
	}

	/** After a win the winner's pieces get a softly pulsing halo. */
	private fun drawResultHalos(context: GuiGraphicsExtractor, view: CheckersView, snapshot: MatchSnapshot, radius: Float, now: Long) {
		val winner = snapshot.result?.winnerSeat?.takeIf { snapshot.status == MatchStatus.FINISHED } ?: return
		val appear = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(resultAt, XclipsenMotion.SLOW_MILLIS, now))
		val color = XclipsenMotion.fade(BoardPainter.MARKER, appear * XclipsenMotion.lerp(HALO_MIN_ALPHA, HALO_MAX_ALPHA, XclipsenMotion.pulse(now)))
		val haloRadius = radius + CheckersPainter.depth(radius) / 2f + HALO_GAP
		for (square in 0 until CELLS) {
			val piece = view.board[square]
			if (piece >= 0 && ownerOf(piece) == winner) BoardPainter.ring(context, centerX(square), centerY(square), haloRadius, HALO_STROKE, color)
		}
	}

	private fun drawPieces(context: GuiGraphicsExtractor, view: CheckersView, snapshot: MatchSnapshot, radius: Float, travelling: Boolean, now: Long) {
		val result = snapshot.result?.takeIf { snapshot.status == MatchStatus.FINISHED && !it.draw }
		val loser = result?.winnerSeat?.let { 1 - it } ?: -1
		val loserDim = XclipsenMotion.lerp(1f, LOSER_DIM, XclipsenMotion.easeOutCubic(XclipsenMotion.progress(resultAt, XclipsenMotion.SLOW_MILLIS, now)))
		val hidden = if (travelling) animation.destination else -1
		val lift = radius * LIFT_SHARE * XclipsenMotion.easeOutCubic(XclipsenMotion.progress(selectedAt, XclipsenMotion.FAST_MILLIS, now))
		for (square in 0 until CELLS) {
			val piece = view.board[square]
			if (piece < 0 || square == hidden) continue
			val seat = ownerOf(piece)
			var dim = if (seat == loser) loserDim else 1f
			when (marks[square]) {
				MARK_ORIGIN -> dim *= ORIGIN_DIM
				MARK_CAPTURED -> dim *= CAPTURED_DIM
			}
			val pieceLift = if (input.size == 1 && square == input.piece) lift else 0f
			val crownScale = if (square == animation.destination) animation.crownScale(now) else 1f
			CheckersPainter.piece(context, centerX(square), centerY(square), radius, seat, isKing(piece), dim, pieceLift, crownScale)
			if (marks[square] == MARK_CAPTURED) CheckersPainter.captureMark(context, centerX(square), centerY(square), radius)
		}
	}

	/** Pieces jumped by the animated move shrink and fade once the mover has passed over them. */
	private fun drawFadingCaptures(context: GuiGraphicsExtractor, view: CheckersView, radius: Float, now: Long) {
		val captured = animation.captured
		for (index in captured.indices) {
			val piece = animation.capturedPieces[index]
			val square = captured[index]
			if (piece < 0 || view.board[square] >= 0) continue
			val visible = animation.captureVisibility(index, now)
			if (visible <= 0f) continue
			val size = radius * XclipsenMotion.lerp(CAPTURE_END_SCALE, 1f, visible)
			CheckersPainter.piece(context, centerX(square), centerY(square), size, ownerOf(piece), isKing(piece), dim = visible)
		}
	}

	/** Dots on the squares that continue the selection; they pop in when the selection changes. */
	private fun drawTargets(context: GuiGraphicsExtractor, preview: IntArray?, now: Long) {
		if (input.size == 0) return
		val pop = XclipsenMotion.easeOutBack(XclipsenMotion.progress(selectedAt, XclipsenMotion.FAST_MILLIS, now))
		val dot = (grid.cellSize * TARGET_SHARE).coerceAtLeast(TARGET_MIN_RADIUS) * pop
		val ghostAt = preview?.let { it[it.size - 1] } ?: -1
		for (square in 0 until CELLS) {
			if (input.isTarget(square) && square != ghostAt) BoardPainter.disc(context, centerX(square), centerY(square), dot, TARGET_COLOR)
		}
	}

	private fun drawGhosts(context: GuiGraphicsExtractor, view: CheckersView, preview: IntArray?, mySeat: Int, radius: Float) {
		val pending = view.pendingPath
		when {
			pending != null -> ghost(context, view, pending[0], pending[pending.size - 1], mySeat, radius, PENDING_ALPHA)
			preview != null -> ghost(context, view, preview[0], preview[preview.size - 1], mySeat, radius, GHOST_ALPHA)
			input.size >= 2 -> ghost(context, view, input.piece, input.last, mySeat, radius, SELECTION_GHOST_ALPHA)
		}
	}

	/** The piece from [origin] shown on [destination], already crowned when the move would crown it. */
	private fun ghost(context: GuiGraphicsExtractor, view: CheckersView, origin: Int, destination: Int, mySeat: Int, radius: Float, alpha: Float) {
		val piece = view.board[origin]
		val seat = if (piece >= 0) ownerOf(piece) else mySeat.coerceIn(0, 1)
		val king = (piece >= 0 && isKing(piece)) || destination / SIZE == CheckersRules.crownRow(seat)
		CheckersPainter.ghost(context, centerX(destination), centerY(destination), radius, seat, king, alpha)
	}

	/** The last move's piece slides one square, or hops from landing to landing with a little lift per jump. */
	private fun drawMovingPiece(context: GuiGraphicsExtractor, radius: Float, now: Long) {
		val path = animation.path
		val segment = animation.segment(now)
		val from = path[segment]
		val to = path[segment + 1]
		val progress = animation.segmentProgress(now)
		val jump = jumpedBetween(from, to) >= 0
		val eased = if (jump) XclipsenMotion.easeInOutQuad(progress) else XclipsenMotion.easeOutCubic(progress)
		val hop = if (jump) 4f * progress * (1f - progress) else 0f
		val piece = animation.piece
		CheckersPainter.piece(
			context,
			XclipsenMotion.lerp(centerX(from), centerX(to), eased),
			XclipsenMotion.lerp(centerY(from), centerY(to), eased),
			radius * (1f + HOP_GROWTH * hop),
			ownerOf(piece),
			isKing(piece),
			lift = radius * HOP_LIFT_SHARE * hop,
		)
	}

	private fun drawCursor(context: GuiGraphicsExtractor, snapshot: MatchSnapshot) {
		if (!cursorVisible || cursor < 0 || snapshot.status != MatchStatus.ACTIVE) return
		val left = grid.cellLeftOf(cursor)
		val top = grid.cellTopOf(cursor)
		val thickness = if (grid.cellSize >= THICK_CURSOR_CELL) 2 else 1
		BoardPainter.outline(context, left, top, left + grid.cellSize, top + grid.cellSize, BoardPainter.MARKER, thickness)
	}

	private fun trackMouse(mouseX: Int, mouseY: Int) {
		if (mouseX == lastMouseX && mouseY == lastMouseY) return
		if (lastMouseX != Int.MIN_VALUE) cursorVisible = false
		lastMouseX = mouseX
		lastMouseY = mouseY
	}

	/** The first key press only shows the cursor (under the mouse, on the selection or on a movable piece). */
	private fun moveCursor(dx: Int, dy: Int) {
		if (!cursorVisible) {
			cursorVisible = true
			cursor = startCursor()
			return
		}
		val row = (cursor / SIZE + dy).coerceIn(0, SIZE - 1)
		val col = (cursor % SIZE + dx).coerceIn(0, SIZE - 1)
		cursor = row * SIZE + col
	}

	private fun startCursor(): Int {
		val underMouse = grid.cellAt(lastMouseX, lastMouseY)
		if (underMouse >= 0) return underMouse
		if (input.size > 0) return flip(input.last)
		if (cursor >= 0) return cursor
		for (row in SIZE - 1 downTo 0) {
			for (col in 0 until SIZE) if (input.isMovable(flip(row * SIZE + col))) return row * SIZE + col
		}
		return (SIZE - 1) * SIZE
	}

	/** Maps a board index to a screen cell and back: the board is turned for seat 1 so every player sits at the bottom. */
	private fun flip(index: Int): Int = if (flipped) CELLS - 1 - index else index

	private fun centerX(square: Int): Float = grid.cellLeftOf(flip(square)) + grid.cellSize / 2f

	private fun centerY(square: Int): Float = grid.cellTopOf(flip(square)) + grid.cellSize / 2f

	private fun actionOf(path: IntArray): JsonObject = jsonObjectOf("path" to path)

	private fun horizontal(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_LEFT, InputConstants.KEY_A -> -1
		InputConstants.KEY_RIGHT, InputConstants.KEY_D -> 1
		else -> 0
	}

	private fun vertical(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_UP, InputConstants.KEY_W -> -1
		InputConstants.KEY_DOWN, InputConstants.KEY_S -> 1
		else -> 0
	}

	private fun isConfirm(keyCode: Int): Boolean =
		keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER || keyCode == InputConstants.KEY_SPACE

	private companion object {
		const val SIZE = CheckersRules.SIZE
		const val CELLS = CheckersRules.CELLS
		const val MAX_CELL = 32

		// Small enough that the whole board fits the smallest match window instead of being clipped; kings keep their crown.
		const val MIN_CELL = 6
		const val FRAME_PADDING = 3
		const val THICK_CURSOR_CELL = 20

		const val MARK_NONE: Byte = 0
		const val MARK_ORIGIN: Byte = 1
		const val MARK_CAPTURED: Byte = 2

		const val PIECE_SHARE = 0.38f
		const val LIFT_SHARE = 0.2f
		const val HOP_GROWTH = 0.12f
		const val HOP_LIFT_SHARE = 0.35f
		const val ORIGIN_DIM = 0.4f
		const val CAPTURED_DIM = 0.7f
		const val LOSER_DIM = 0.55f
		const val CAPTURE_END_SCALE = 0.55f
		const val CAPTURE_TRACE_SHARE = 0.55f
		const val CAPTURE_TRACE_ALPHA = 0.35f
		const val MOVABLE_ALPHA = 0.07f
		const val CAPTURE_PULSE_ALPHA = 0.2f
		const val TARGET_SHARE = 0.13f
		const val TARGET_MIN_RADIUS = 2f
		const val TRAIL_SHARE = 0.08f
		const val TRAIL_ALPHA = 0.55f
		const val GHOST_ALPHA = 0.45f
		const val PENDING_ALPHA = 0.7f
		const val SELECTION_GHOST_ALPHA = 0.8f
		const val HALO_GAP = 1.5f
		const val HALO_STROKE = 1.5f
		const val HALO_MIN_ALPHA = 0.25f
		const val HALO_MAX_ALPHA = 0.7f

		/** The hint warns about the 40-move draw for its last few moves; the side column counts down earlier. */
		const val QUIET_HINT_MOVES = 6

		// Accent-derived, so read per use (cheap integer maths) to follow a changed accent colour.
		val LAST_MOVE_TINT: Int get() = XclipsenMotion.fade(BoardPainter.MARKER, 0.12f)
		val SELECTION_PATH_TINT: Int get() = XclipsenMotion.fade(BoardPainter.MARKER, 0.1f)
		val TARGET_COLOR: Int get() = XclipsenMotion.fade(BoardPainter.MARKER, 0.55f)
	}
}
