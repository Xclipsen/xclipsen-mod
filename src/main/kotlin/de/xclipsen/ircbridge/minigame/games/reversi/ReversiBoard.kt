package de.xclipsen.ircbridge.minigame.games.reversi

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.MatchPresentation
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import kotlin.math.abs

/**
 * The Reversi [BoardView]: an 8×8 felt board with flat black and white discs. On your turn every legal square
 * carries a dot; pointing at one (mouse or keyboard cursor) shows a ghost disc with the number of discs it turns
 * and marks each of them. Placed discs pop in and turned discs flip over in a wave; passes and an early end are
 * announced in a short banner, and the winner's discs glow once the game is decided on the board.
 */
class ReversiBoard : BoardView {
	private val grid = BoardGrid(ReversiView.SIZE, ReversiView.SIZE, gap = LINE)
	private val motion = ReversiDiscMotion()
	private var discRadius = 0f

	// Keyboard cursor; it hides as soon as the mouse moves and then follows the hovered cell.
	private var cursor = START_CURSOR
	private var cursorVisible = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE
	private var rejectedCell = -1
	private var rejectedAt = 0L

	private var banner: String? = null
	private var bannerFitted: String? = null
	private var bannerAt = 0L

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		val inset = FRAME_PADDING + LINE
		grid.fit(left + inset, top + inset, width - inset * 2, height - inset * 2, maxCell = MAX_CELL, minCell = MIN_CELL)
		discRadius = grid.cellSize * DISC_SHARE
		bannerFitted = null
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val now = XclipsenMotion.now()
		val view = ReversiView.of(current)
		if (previous == null || previous.round != current.round) {
			motion.clear()
			showBanner(null, 0L)
			rejectedCell = -1
			if (view.lastMove < 0 && current.status == MatchStatus.ACTIVE) motion.popIn(view.board, now)
			return
		}
		val before = ReversiView.parse(previous)
		var settled = now
		if (!before.board.contentEquals(view.board)) {
			val placed = view.lastMove
			if (placed >= 0 && before.board[placed] < 0 && view.board[placed] >= 0) {
				// A confirmed online move already stood there as the pending ghost, so only its flips animate.
				settled = motion.startMove(placed, view.flipped, now, pop = placed != before.pendingCell)
			} else {
				// Several moves at once (e.g. after a resync): show the new position without animating a stale move.
				motion.clear()
			}
			// Every move replaces an older pass note, which would otherwise still claim a turn that has moved on.
			val passNote = if (view.passed >= 0 && current.status == MatchStatus.ACTIVE) passText(current, view.passed) else null
			showBanner(passNote, settled)
		}
		val decidedOnBoard = current.result?.reason == MatchResult.REASON_WIN || current.result?.reason == MatchResult.REASON_DRAW
		if (previous.status == MatchStatus.ACTIVE && current.status == MatchStatus.FINISHED && decidedOnBoard && view.emptyCells > 0) {
			showBanner(NO_MOVES_TEXT, settled)
		}
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = ReversiView.of(snapshot)
		val now = XclipsenMotion.now()
		trackMouse(mouseX, mouseY)
		val mySeat = snapshot.mySeat.coerceIn(0, 1)
		val target = targetCell(snapshot, view)
		drawFelt(context)
		drawCellHighlights(context, snapshot, view, target, now)
		drawStarPoints(context)
		if (snapshot.canAct) drawLegalDots(context, view, target)
		drawDiscs(context, view, now)
		drawLastMove(context, view, now)
		when {
			view.pendingCell >= 0 -> drawPreview(context, font, view, view.pendingCell, mySeat, PENDING_ALPHA, showCount = false)
			target >= 0 -> drawPreview(context, font, view, target, mySeat, GHOST_ALPHA, showCount = true)
		}
		drawCursor(context, snapshot, now)
		drawBanner(context, font, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		val cell = grid.cellAt(mouseX, mouseY)
		if (cell < 0) return null
		cursor = cell
		cursorVisible = false
		return actionFor(cell, snapshot)
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (snapshot.status != MatchStatus.ACTIVE) return null
		val step = stepFor(keyCode)
		if (step != NO_STEP) {
			moveCursor(step)
			// Steering the board takes the keyboard back from a footer button reached with Tab, so Enter places again.
			releaseWidgetFocus()
			return null
		}
		return if (ownsPlaceKey(keyCode)) actionFor(cursor, snapshot) else null
	}

	// Arrows only steer the board while a game runs; afterwards they move focus between the footer buttons again.
	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean =
		snapshot.status == MatchStatus.ACTIVE && (stepFor(keyCode) != NO_STEP || ownsPlaceKey(keyCode))

	override fun hint(snapshot: MatchSnapshot): String {
		val view = ReversiView.of(snapshot)
		return if (view.passed == snapshot.opponentSeat) {
			"${MatchPresentation.opponentName(snapshot)} has no move, so you go again"
		} else {
			"click a dotted square, or arrows + Enter"
		}
	}

	private fun actionFor(cell: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct) return null
		if (!ReversiView.of(snapshot).isLegal(cell)) {
			rejectedCell = cell
			rejectedAt = XclipsenMotion.now()
			return null
		}
		return jsonObjectOf("cell" to cell)
	}

	// ── Input state ──────────────────────────────────────────────────────────

	private fun trackMouse(mouseX: Int, mouseY: Int) {
		if (mouseX == lastMouseX && mouseY == lastMouseY) return
		lastMouseX = mouseX
		lastMouseY = mouseY
		cursorVisible = false
		val hovered = grid.cellAt(mouseX, mouseY)
		if (hovered >= 0) cursor = hovered
	}

	/** The legal cell the player points at (keyboard cursor or mouse) while they may move, else -1. */
	private fun targetCell(snapshot: MatchSnapshot, view: ReversiView): Int {
		if (!snapshot.canAct) return -1
		val cell = if (cursorVisible) cursor else grid.cellAt(lastMouseX, lastMouseY)
		return if (view.isLegal(cell)) cell else -1
	}

	/** The first press only reveals the cursor where the mouse last was; later presses move it, clamped to the board. */
	private fun moveCursor(step: Int) {
		if (!cursorVisible) {
			cursorVisible = true
			return
		}
		val size = ReversiView.SIZE
		val col = (cursor % size + stepCol(step)).coerceIn(0, size - 1)
		val row = (cursor / size + stepRow(step)).coerceIn(0, size - 1)
		cursor = row * size + col
	}

	private fun stepFor(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_LEFT, InputConstants.KEY_A -> STEP_LEFT
		InputConstants.KEY_RIGHT, InputConstants.KEY_D -> STEP_RIGHT
		InputConstants.KEY_UP, InputConstants.KEY_W -> STEP_UP
		InputConstants.KEY_DOWN, InputConstants.KEY_S -> STEP_DOWN
		else -> NO_STEP
	}

	private fun stepCol(step: Int): Int = when (step) {
		STEP_LEFT -> -1
		STEP_RIGHT -> 1
		else -> 0
	}

	private fun stepRow(step: Int): Int = when (step) {
		STEP_UP -> -1
		STEP_DOWN -> 1
		else -> 0
	}

	private fun isPlaceKey(keyCode: Int): Boolean =
		keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER || keyCode == InputConstants.KEY_SPACE

	/** Enter and Space place a disc only while the cursor is shown and no footer button holds the keyboard focus. */
	private fun ownsPlaceKey(keyCode: Int): Boolean = isPlaceKey(keyCode) && cursorVisible && !widgetFocused()

	private fun widgetFocused(): Boolean {
		val focused = Minecraft.getInstance().gui.screen()?.focused as? AbstractWidget ?: return false
		return focused.visible && focused.active
	}

	private fun releaseWidgetFocus() {
		Minecraft.getInstance().gui.screen()?.focused = null
	}

	// ── Drawing ──────────────────────────────────────────────────────────────

	private fun centerX(cell: Int): Float = grid.cellLeftOf(cell) + grid.cellSize / 2f

	private fun centerY(cell: Int): Float = grid.cellTopOf(cell) + grid.cellSize / 2f

	/** A dark tray around green felt with grid lines; the cell gaps of the [grid] are the lines. */
	private fun drawFelt(context: GuiGraphicsExtractor) {
		BoardPainter.frame(context, grid, padding = FRAME_PADDING + LINE)
		context.fill(grid.left - LINE, grid.top - LINE, grid.right + LINE, grid.bottom + LINE, ReversiGame.FELT_LINE)
		context.fill(grid.left, grid.top, grid.right, grid.bottom, ReversiGame.FELT)
		for (index in 1 until ReversiView.SIZE) {
			val x = grid.cellLeft(index) - LINE
			context.fill(x, grid.top, x + LINE, grid.bottom, ReversiGame.FELT_LINE)
			val y = grid.cellTop(index) - LINE
			context.fill(grid.left, y, grid.right, y + LINE, ReversiGame.FELT_LINE)
		}
	}

	/** The pointed-at legal cell lights up; after a game decided on the board the winner's cells breathe. */
	private fun drawCellHighlights(context: GuiGraphicsExtractor, snapshot: MatchSnapshot, view: ReversiView, target: Int, now: Long) {
		val result = snapshot.result
		val winner = result?.winnerSeat?.takeIf { snapshot.status == MatchStatus.FINISHED && result.reason == MatchResult.REASON_WIN } ?: -1
		if (winner >= 0) {
			val glow = XclipsenMotion.fade(BoardPainter.MARKER, XclipsenMotion.lerp(GLOW_MIN_ALPHA, GLOW_MAX_ALPHA, XclipsenMotion.pulse(now)))
			for (cell in 0 until ReversiView.CELLS) {
				if (view.board[cell] == winner) BoardPainter.cell(context, grid, cell, glow)
			}
		}
		if (target >= 0) BoardPainter.cell(context, grid, target, BoardPainter.CELL_HOVER)
	}

	/** The four dots of a real board, on the corners between the second and third lines from each edge. */
	private fun drawStarPoints(context: GuiGraphicsExtractor) {
		val radius = (grid.cellSize * STAR_SHARE).coerceAtLeast(1f)
		for (col in STAR_LINES) {
			for (row in STAR_LINES) {
				val x = grid.cellLeft(col) - LINE / 2f
				val y = grid.cellTop(row) - LINE / 2f
				BoardPainter.disc(context, x, y, radius, ReversiGame.FELT_LINE)
			}
		}
	}

	/** Light dots for both colours: a dark dot would blend into the felt and look like a star point. */
	private fun drawLegalDots(context: GuiGraphicsExtractor, view: ReversiView, target: Int) {
		val color = XclipsenMotion.fade(BoardPainter.MARKER, LEGAL_DOT_ALPHA)
		val radius = (grid.cellSize * LEGAL_DOT_SHARE).coerceAtLeast(1f)
		var remaining = view.legal
		while (remaining != 0L) {
			val cell = remaining.countTrailingZeroBits()
			remaining = remaining and (remaining - 1)
			if (cell != target && cell != view.pendingCell) BoardPainter.disc(context, centerX(cell), centerY(cell), radius, color)
		}
	}

	private fun drawDiscs(context: GuiGraphicsExtractor, view: ReversiView, now: Long) {
		for (cell in 0 until ReversiView.CELLS) {
			val owner = view.board[cell]
			if (owner < 0) continue
			val flip = motion.flipProgress(cell, now)
			if (flip < 1f) {
				drawFlippingDisc(context, cell, owner, flip)
			} else {
				val radius = discRadius * motion.placeScale(cell, now)
				if (radius > 0f) BoardPainter.disc(context, centerX(cell), centerY(cell), radius, ReversiGame.discColor(owner))
			}
		}
	}

	/**
	 * A disc turning about its vertical axis: it narrows to its edge showing the old colour, then widens showing
	 * the new one, rising slightly at the turning point.
	 */
	private fun drawFlippingDisc(context: GuiGraphicsExtractor, cell: Int, owner: Int, flip: Float) {
		val facing = abs(1f - 2f * flip)
		val shown = if (flip < 0.5f) 1 - owner else owner
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(centerX(cell), centerY(cell))
		pose.scale(facing.coerceAtLeast(MIN_SQUASH), 1f)
		BoardPainter.disc(context, 0f, 0f, discRadius * (1f + FLIP_LIFT * (1f - facing)), ReversiGame.discColor(shown))
		pose.popMatrix()
	}

	private fun drawLastMove(context: GuiGraphicsExtractor, view: ReversiView, now: Long) {
		val cell = view.lastMove
		if (cell < 0 || view.board[cell] < 0) return
		val radius = (grid.cellSize * LAST_MOVE_SHARE).coerceAtLeast(1f) * motion.placeScale(cell, now)
		if (radius > 0f) BoardPainter.disc(context, centerX(cell), centerY(cell), radius, ReversiGame.LAST_MOVE_MARK)
	}

	/** A ghost disc on [cell], a dot of the mover's colour on every disc it would turn and, if room, their count. */
	private fun drawPreview(context: GuiGraphicsExtractor, font: Font, view: ReversiView, cell: Int, seat: Int, alpha: Float, showCount: Boolean) {
		val color = ReversiGame.discColor(seat)
		BoardPainter.disc(context, centerX(cell), centerY(cell), discRadius, XclipsenMotion.fade(color, alpha))
		val flips = view.flips[cell]
		val dotColor = XclipsenMotion.fade(color, PREVIEW_DOT_ALPHA)
		val dotRadius = (grid.cellSize * PREVIEW_DOT_SHARE).coerceAtLeast(1f)
		var remaining = flips
		while (remaining != 0L) {
			val target = remaining.countTrailingZeroBits()
			remaining = remaining and (remaining - 1)
			BoardPainter.disc(context, centerX(target), centerY(target), dotRadius, dotColor)
		}
		if (showCount && flips != 0L && grid.cellSize >= COUNT_MIN_CELL) {
			val text = COUNT_TEXTS[flips.countOneBits()]
			val textColor = if (seat == 0) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_ON_ACCENT
			val x = grid.cellLeftOf(cell) + (grid.cellSize - font.width(text) + 1) / 2
			val y = grid.cellTopOf(cell) + (grid.cellSize - font.lineHeight) / 2 + 1
			context.text(font, text, x, y, textColor, false)
		}
	}

	private fun drawCursor(context: GuiGraphicsExtractor, snapshot: MatchSnapshot, now: Long) {
		if (cursorVisible && snapshot.status == MatchStatus.ACTIVE) outlineCell(context, cursor, BoardPainter.MARKER)
		val rejected = XclipsenMotion.progress(rejectedAt, XclipsenMotion.SLOW_MILLIS, now)
		if (rejectedCell >= 0 && rejected < 1f) outlineCell(context, rejectedCell, XclipsenMotion.fade(XclipsenUiTokens.TEXT_ERROR, 1f - rejected))
	}

	/** An outline on the grid lines around [cell]. */
	private fun outlineCell(context: GuiGraphicsExtractor, cell: Int, color: Int) {
		val left = grid.cellLeftOf(cell)
		val top = grid.cellTopOf(cell)
		BoardPainter.outline(context, left - LINE, top - LINE, left + grid.cellSize + LINE, top + grid.cellSize + LINE, color, LINE)
	}

	// ── Banner ───────────────────────────────────────────────────────────────

	private fun showBanner(text: String?, atMillis: Long) {
		banner = text
		bannerFitted = null
		bannerAt = atMillis
	}

	private fun passText(snapshot: MatchSnapshot, passedSeat: Int): String {
		val opponent = MatchPresentation.opponentName(snapshot)
		return if (passedSeat == snapshot.mySeat) "No move for you · $opponent plays again" else "$opponent has no move · your turn again"
	}

	/** A short-lived note centred on the board: it fades in quickly, holds, then fades out. */
	private fun drawBanner(context: GuiGraphicsExtractor, font: Font, now: Long) {
		val text = banner ?: return
		if (now < bannerAt) return
		if (now - bannerAt >= BANNER_MILLIS) {
			showBanner(null, 0L)
			return
		}
		val fadeIn = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(bannerAt, XclipsenMotion.FAST_MILLIS, now))
		val fadeOut = 1f - XclipsenMotion.progress(bannerAt + BANNER_MILLIS - XclipsenMotion.STANDARD_MILLIS, XclipsenMotion.STANDARD_MILLIS, now)
		val alpha = minOf(fadeIn, fadeOut)
		if (alpha < MIN_TEXT_ALPHA) return
		val fitted = bannerFitted ?: XclipsenControlRenderer.trimToWidth(font, text, grid.width - BANNER_PADDING_X * 2).also { bannerFitted = it }
		val width = font.width(fitted) + BANNER_PADDING_X * 2
		val height = font.lineHeight + BANNER_PADDING_Y * 2
		val left = (grid.left + grid.right - width) / 2
		val top = (grid.top + grid.bottom - height) / 2
		context.fill(left, top, left + width, top + height, XclipsenMotion.fade(XclipsenUiTokens.SURFACE_POPUP, alpha))
		BoardPainter.outline(context, left, top, left + width, top + height, XclipsenMotion.fade(XclipsenUiTokens.BORDER_SUBTLE, alpha))
		context.text(font, fitted, left + BANNER_PADDING_X, top + BANNER_PADDING_Y + 1, XclipsenMotion.fade(XclipsenUiTokens.TEXT_PRIMARY, alpha), false)
	}

	private companion object {
		/** Grid lines and the felt border are one GUI pixel, the classic thin lines of a real board. */
		const val LINE = 1
		const val FRAME_PADDING = 3
		const val MAX_CELL = 40
		const val MIN_CELL = 6
		const val START_CURSOR = 27

		const val DISC_SHARE = 0.4f
		const val STAR_SHARE = 0.065f
		const val LEGAL_DOT_SHARE = 0.11f
		const val PREVIEW_DOT_SHARE = 0.15f
		const val LAST_MOVE_SHARE = 0.09f
		const val LEGAL_DOT_ALPHA = 0.35f
		const val GHOST_ALPHA = 0.4f
		const val PENDING_ALPHA = 0.75f
		const val PREVIEW_DOT_ALPHA = 0.85f
		const val GLOW_MIN_ALPHA = 0.06f
		const val GLOW_MAX_ALPHA = 0.18f
		const val COUNT_MIN_CELL = 18

		/** Narrowest width of a turning disc, so its edge stays visible. */
		const val MIN_SQUASH = 0.06f
		const val FLIP_LIFT = 0.12f

		const val BANNER_MILLIS = 1_800L
		const val BANNER_PADDING_X = 8
		const val BANNER_PADDING_Y = 4
		const val MIN_TEXT_ALPHA = 0.05f
		const val NO_MOVES_TEXT = "Neither side can move · game over"

		const val NO_STEP = 0
		const val STEP_LEFT = 1
		const val STEP_RIGHT = 2
		const val STEP_UP = 3
		const val STEP_DOWN = 4

		val STAR_LINES = intArrayOf(2, 6)
		val COUNT_TEXTS = Array(ReversiView.CELLS + 1) { it.toString() }
	}
}
