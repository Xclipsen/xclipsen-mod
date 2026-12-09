package de.xclipsen.ircbridge.minigame.games.connectfour

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.connectfour.ConnectFourView.Companion.CELLS
import de.xclipsen.ircbridge.minigame.games.connectfour.ConnectFourView.Companion.COLS
import de.xclipsen.ircbridge.minigame.games.connectfour.ConnectFourView.Companion.ROWS
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Connect Four's [BoardView]: an indigo rack of 7 × 6 holes with a drop lane above it. On your turn the column under the
 * cursor lights up, your disc hovers in the lane and a ghost shows where it would land. Discs fall with gravity and a
 * small bounce, the newest disc wears a halo, and a win dims every other disc while the winning ones light up along
 * their line. Keys: 1-7 drop into a column; arrows or A/D aim, then Enter, Space, Down or S drop.
 */
class ConnectFourBoard : BoardView {
	private val grid = BoardGrid(COLS, ROWS, gap = 0)
	private var rackLeft = 0
	private var rackTop = 0
	private var rackRight = 0
	private var rackBottom = 0
	private var laneTop = 0
	private var laneCenterY = 0f
	private var showLane = false

	// The column the lane disc hovers over; it follows the mouse or the keyboard, whichever moved last.
	private var cursorColumn = -1
	private var keyboardAim = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE
	private var laneFromX = 0f
	private var laneMovedAt = 0L
	private var laneShownAt = 0L

	// The newest disc, or the pending online move, falling into its cell.
	private var dropCell = -1
	private var dropSeat = -1
	private var dropRows = 0
	private var dropAt = 0L
	private var dropMillis = 0L
	private var winAt = 0L

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		val laneCell = fitCell(width, height, lane = true)
		showLane = laneCell >= LANE_MIN_CELL
		val cell = if (showLane) laneCell else fitCell(width, height, lane = false)
		val padding = padding(cell)
		val laneHeight = laneHeight(cell, showLane)
		laneTop = top + (height - laneHeight - ROWS * cell - padding * 2) / 2
		rackTop = laneTop + laneHeight
		grid.fit(left, rackTop + padding, width, ROWS * cell, maxCell = cell, minCell = cell)
		rackLeft = grid.left - padding
		rackRight = grid.right + padding
		rackBottom = grid.bottom + padding
		laneCenterY = if (showLane) laneTop + cell / 2f else rackTop - cell / 2f
		laneMovedAt = 0L
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val now = XclipsenMotion.now()
		if (previous == null || previous.round != current.round) {
			dropCell = -1
			winAt = 0L
			laneShownAt = 0L
			return
		}
		val before = ConnectFourView.of(previous)
		val after = ConnectFourView.of(current)
		if (current.pendingAction != null && previous.pendingAction == null && after.pendingCell >= 0) {
			startDrop(after.pendingCell, current.mySeat, now)
		}
		val placed = after.lastMove
		if (placed >= 0 && placed != before.lastMove) {
			val owner = after.board[placed]
			// A confirmed online move already fell while it was pending.
			val confirmed = previous.pendingAction != null && placed == dropCell && owner == dropSeat
			if (!confirmed) startDrop(placed, owner, now)
		}
		val dropping = isDropping(now)
		// Your disc appears in the lane once the opponent's has left it, the win lights up once the last disc settled.
		if (current.canAct && !previous.canAct) laneShownAt = if (dropping) dropAt + dropMillis else now
		if (current.result?.highlight != null && previous.result?.highlight == null) {
			winAt = if (dropping) dropAt + dropMillis + BOUNCE_MILLIS else now
		}
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = ConnectFourView.of(snapshot)
		val now = XclipsenMotion.now()
		trackMouse(mouseX, mouseY, now)
		val aimColumn = if (snapshot.canAct) cursorColumn else -1
		val shown = XclipsenMotion.progress(laneShownAt, XclipsenMotion.STANDARD_MILLIS, now)
		val aimAlpha = XclipsenMotion.easeOutCubic(shown)
		val ghostCell = if (aimColumn >= 0 && shown > 0f) view.landing[aimColumn] else -1
		val litColumn = if (ghostCell >= 0) aimColumn else -1
		val dropping = isDropping(now)
		drawRack(context, litColumn, aimAlpha)
		drawCells(context, view, litColumn, aimAlpha, dropping, now)
		if (ghostCell >= 0) drawDisc(context, centerX(ghostCell), centerY(ghostCell), discRadius(), snapshot.mySeat, GHOST_ALPHA * aimAlpha)
		drawFalling(context, snapshot, view, dropping, now)
		if (showLane && snapshot.canAct) drawLane(context, font, snapshot, view, aimColumn, shown, now)
		val winRank = view.winRank
		if (winRank != null) drawWin(context, winRank, now) else drawLastMove(context, view, dropping)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		val column = columnAt(floor(mouseX).toInt(), floor(mouseY).toInt())
		if (column < 0) return null
		keyboardAim = false
		moveCursor(column, XclipsenMotion.now())
		return dropAction(column, snapshot)
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct) return null
		val number = numberColumn(keyCode)
		if (number >= 0) {
			keyboardAim = true
			moveCursor(number, XclipsenMotion.now())
			return dropAction(number, snapshot)
		}
		when (keyCode) {
			InputConstants.KEY_LEFT, InputConstants.KEY_A -> aim(snapshot, -1)
			InputConstants.KEY_RIGHT, InputConstants.KEY_D -> aim(snapshot, 1)
			InputConstants.KEY_DOWN, InputConstants.KEY_S -> if (keyboardAim) return dropAction(cursorColumn, snapshot) else aim(snapshot, 0)
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> if (keyboardAim) return dropAction(cursorColumn, snapshot)
		}
		return null
	}

	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean {
		if (snapshot.status != MatchStatus.ACTIVE) return false
		return when (keyCode) {
			InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT, InputConstants.KEY_DOWN, InputConstants.KEY_A, InputConstants.KEY_D, InputConstants.KEY_S -> true
			// Enter and Space only belong to the board while aiming with the keyboard (the match screen gives them to a
			// footer button only while that button shows the keyboard focus).
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> keyboardAim && snapshot.canAct
			else -> numberColumn(keyCode) >= 0
		}
	}

	override fun hint(snapshot: MatchSnapshot): String = if (keyboardAim) KEYBOARD_HINT else MOUSE_HINT

	private fun dropAction(column: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct || !ConnectFourView.of(snapshot).isPlayable(column)) return null
		return jsonObjectOf("column" to column)
	}

	/** Moves the keyboard cursor by [direction] columns, skipping full ones; 0 starts aiming where the cursor is. */
	private fun aim(snapshot: MatchSnapshot, direction: Int) {
		val view = ConnectFourView.of(snapshot)
		val now = XclipsenMotion.now()
		keyboardAim = true
		if (cursorColumn < 0 || direction == 0) {
			moveCursor(nearestPlayable(view, if (cursorColumn >= 0) cursorColumn else CENTER_COLUMN), now)
			return
		}
		var column = cursorColumn + direction
		while (column in 0 until COLS && !view.isPlayable(column)) column += direction
		if (column in 0 until COLS) moveCursor(column, now)
	}

	private fun numberColumn(keyCode: Int): Int = when (keyCode) {
		in InputConstants.KEY_1..InputConstants.KEY_7 -> keyCode - InputConstants.KEY_1
		in InputConstants.KEY_NUMPAD1..InputConstants.KEY_NUMPAD7 -> keyCode - InputConstants.KEY_NUMPAD1
		else -> -1
	}

	private fun nearestPlayable(view: ConnectFourView, from: Int): Int {
		for (offset in 0 until COLS) {
			if (view.isPlayable(from - offset)) return from - offset
			if (view.isPlayable(from + offset)) return from + offset
		}
		return from
	}

	/** The mouse takes over aiming as soon as it moves; render is the only place that sees its position. */
	private fun trackMouse(mouseX: Int, mouseY: Int, now: Long) {
		if (mouseX == lastMouseX && mouseY == lastMouseY) return
		lastMouseX = mouseX
		lastMouseY = mouseY
		keyboardAim = false
		moveCursor(columnAt(mouseX, mouseY), now)
	}

	private fun moveCursor(column: Int, now: Long) {
		if (column == cursorColumn) return
		if (column >= 0 && cursorColumn >= 0) {
			laneFromX = laneX(now)
			laneMovedAt = now
		} else {
			laneMovedAt = 0L
		}
		cursorColumn = column
	}

	/** The column under the cursor anywhere over the rack or the lane above it, -1 elsewhere. */
	private fun columnAt(mouseX: Int, mouseY: Int): Int {
		if (grid.cellSize <= 0 || mouseX < rackLeft || mouseX >= rackRight || mouseY < laneTop || mouseY >= rackBottom) return -1
		return Math.floorDiv(mouseX - grid.left, grid.cellSize).coerceIn(0, COLS - 1)
	}

	private fun startDrop(cell: Int, seat: Int, now: Long) {
		dropCell = cell
		dropSeat = seat
		dropRows = cell / COLS + 1
		dropAt = now
		// Falling time grows with the square root of the distance, like a real drop; a full column takes the standard duration.
		dropMillis = Math.round(XclipsenMotion.STANDARD_MILLIS * sqrt(dropRows / ROWS.toFloat())).toLong()
	}

	private fun isDropping(now: Long): Boolean = dropCell >= 0 && now - dropAt < dropMillis + BOUNCE_MILLIS

	/** The falling disc's centre: accelerating down from the lane, then a small hop that scales with the fall height. */
	private fun dropY(now: Long): Float {
		val target = centerY(dropCell)
		val elapsed = now - dropAt
		if (elapsed < dropMillis) {
			// The shared ease-out curve mirrored into an ease-in, so the disc speeds up as it falls.
			val fall = 1f - XclipsenMotion.easeOutCubic(1f - XclipsenMotion.progress(dropAt, dropMillis, now))
			return XclipsenMotion.lerp(laneCenterY, target, fall)
		}
		val hop = XclipsenMotion.pulse(elapsed - dropMillis, BOUNCE_MILLIS)
		return target - grid.cellSize * BOUNCE_SHARE * dropRows / ROWS * hop
	}

	private fun laneX(now: Long): Float {
		val slide = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(laneMovedAt, XclipsenMotion.FAST_MILLIS, now))
		return XclipsenMotion.lerp(laneFromX, columnCenterX(cursorColumn), slide)
	}

	private fun drawRack(context: GuiGraphicsExtractor, litColumn: Int, aimAlpha: Float) {
		val radius = (rackBottom - grid.bottom).toFloat()
		BoardPainter.roundedRect(context, rackLeft.toFloat(), rackTop.toFloat(), rackRight.toFloat(), rackBottom.toFloat(), radius, RACK_EDGE)
		BoardPainter.roundedRect(context, rackLeft + 1f, rackTop + 1f, rackRight - 1f, rackBottom - 1f, radius - 1f, RACK)
		if (litColumn >= 0) {
			val left = grid.cellLeft(litColumn)
			context.fill(left, rackTop + 1, left + grid.cellSize, rackBottom - 1, XclipsenMotion.fade(COLUMN_LIGHT, aimAlpha))
		}
	}

	private fun drawCells(context: GuiGraphicsExtractor, view: ConnectFourView, litColumn: Int, aimAlpha: Float, dropping: Boolean, now: Long) {
		val radius = discRadius()
		val winRank = view.winRank
		val dim = if (winRank == null) 0f else DIM * XclipsenMotion.easeOutCubic(XclipsenMotion.progress(winAt, XclipsenMotion.STANDARD_MILLIS, now))
		val litHole = XclipsenMotion.lerpColor(HOLE, HOLE_LIT, aimAlpha)
		for (cell in 0 until CELLS) {
			val owner = view.board[cell]
			val falling = dropping && cell == dropCell && owner == dropSeat
			if (owner < 0 || falling) {
				BoardPainter.disc(context, centerX(cell), centerY(cell), radius, if (cell % COLS == litColumn) litHole else HOLE)
			} else {
				val faded = winRank != null && winRank[cell] < 0
				drawDisc(context, centerX(cell), centerY(cell), radius, owner, 1f, if (faded) dim else 0f)
			}
		}
	}

	private fun drawFalling(context: GuiGraphicsExtractor, snapshot: MatchSnapshot, view: ConnectFourView, dropping: Boolean, now: Long) {
		val radius = discRadius()
		val pending = view.pendingCell
		if (pending >= 0) {
			val y = if (dropping && dropCell == pending) dropY(now) else centerY(pending)
			drawDisc(context, centerX(pending), y, radius, snapshot.mySeat, PENDING_ALPHA)
		}
		if (dropping && dropCell != pending && view.board[dropCell] == dropSeat) {
			drawDisc(context, centerX(dropCell), dropY(now), radius, dropSeat, 1f)
		}
	}

	/**
	 * Column numbers for the 1-7 keys, and your disc hovering over the aimed column (faded over a full one). Both wait
	 * until the opponent's disc has left the lane.
	 */
	private fun drawLane(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: ConnectFourView, aimColumn: Int, shown: Float, now: Long) {
		if (shown <= 0f) return
		if (grid.cellSize >= DIGIT_MIN_CELL) {
			val textY = Math.round(laneCenterY) - font.lineHeight / 2
			for (column in 0 until COLS) {
				if (column == aimColumn || !view.isPlayable(column)) continue
				context.centeredText(font, DIGITS[column], Math.round(columnCenterX(column)), textY, BoardPainter.HINT_TEXT)
			}
		}
		if (aimColumn < 0) return
		val scale = XclipsenMotion.lerp(LANE_POP_START, 1f, XclipsenMotion.easeOutBack(shown))
		val alpha = if (view.isPlayable(aimColumn)) 1f else DISABLED_ALPHA
		drawDisc(context, laneX(now), laneCenterY, discRadius() * scale, snapshot.mySeat, alpha)
	}

	private fun drawLastMove(context: GuiGraphicsExtractor, view: ConnectFourView, dropping: Boolean) {
		val cell = view.lastMove
		if (cell < 0 || (dropping && cell == dropCell)) return
		BoardPainter.ring(context, centerX(cell), centerY(cell), discRadius() + haloGap(), haloWidth(), LAST_MOVE_HALO)
	}

	/** Every winning disc gets a halo that pops in one after another along its line, then breathes gently. */
	private fun drawWin(context: GuiGraphicsExtractor, winRank: IntArray, now: Long) {
		val outer = discRadius() + haloGap()
		val width = haloWidth() * WIN_HALO_WIDTH
		val glow = XclipsenMotion.lerp(WIN_GLOW_MIN, 1f, XclipsenMotion.pulse(now))
		for (cell in 0 until CELLS) {
			val rank = winRank[cell]
			if (rank < 0) continue
			val appear = XclipsenMotion.progress(winAt + rank * WIN_STAGGER_MILLIS, XclipsenMotion.STANDARD_MILLIS, now)
			if (appear <= 0f) continue
			val scale = XclipsenMotion.lerp(WIN_POP_START, 1f, XclipsenMotion.easeOutBack(appear))
			BoardPainter.ring(context, centerX(cell), centerY(cell), outer * scale, width, XclipsenMotion.fade(WIN_HALO, glow * appear))
		}
	}

	/**
	 * A two-tone disc: the seat colour with a darker face, which reads as a real coin even at small sizes. Translucent
	 * discs (ghost, pending) stay flat, because stacked translucent layers would show the face as a darker blot.
	 */
	private fun drawDisc(context: GuiGraphicsExtractor, x: Float, y: Float, radius: Float, seat: Int, alpha: Float, dim: Float = 0f) {
		val index = seat.coerceIn(0, 1)
		val rim = ConnectFourGame.seatColor(index)
		if (alpha < 1f) {
			BoardPainter.disc(context, x, y, radius, XclipsenMotion.fade(rim, alpha))
			return
		}
		BoardPainter.disc(context, x, y, radius, XclipsenMotion.lerpColor(rim, HOLE, dim))
		if (grid.cellSize >= FACE_MIN_CELL) BoardPainter.disc(context, x, y, radius * FACE_SHARE, XclipsenMotion.lerpColor(FACES[index], HOLE, dim))
	}

	private fun centerX(cell: Int): Float = columnCenterX(cell % COLS)

	private fun centerY(cell: Int): Float = grid.cellTopOf(cell) + grid.cellSize / 2f

	private fun columnCenterX(column: Int): Float = grid.cellLeft(column) + grid.cellSize / 2f

	private fun discRadius(): Float = grid.cellSize * HOLE_SHARE

	private fun haloGap(): Float = (grid.cellSize * HALO_GAP_SHARE).coerceAtLeast(1.5f)

	private fun haloWidth(): Float = (grid.cellSize * HALO_WIDTH_SHARE).coerceAtLeast(1f)

	private companion object {
		/** The classic rack in Purple Sky indigo, so the red and yellow discs glow on it; its edge is a shade lighter. */
		const val RACK = 0xFF2A2060.toInt()
		const val RACK_EDGE = 0xFF4A3B94.toInt()

		/** Empty holes are night-black with a hint of the rack's indigo, as if looking through the board. */
		const val HOLE = 0xFF0C0818.toInt()

		/** Holes of the aimed column, a little lighter so the landing path reads at a glance. */
		const val HOLE_LIT = 0xFF1F1747.toInt()

		/** The aimed column's glow on the rack: the accent's selected surface (follows the configured accent). */
		val COLUMN_LIGHT: Int get() = BoardPainter.CELL_HOVER
		const val WIN_HALO = XclipsenUiTokens.NEBULA_TEXT_PRIMARY
		val LAST_MOVE_HALO: Int get() = XclipsenMotion.fade(BoardPainter.MARKER, 0.75f)

		/** The darker face of each seat's disc. */
		val FACES = intArrayOf(shade(ConnectFourGame.RED), shade(ConnectFourGame.YELLOW))

		const val MIN_CELL = 6
		const val MAX_CELL = 40
		const val LANE_MIN_CELL = 12
		const val LANE_GAP = 2
		const val PADDING_SHARE = 0.12f
		const val MIN_PADDING = 2
		const val HOLE_SHARE = 0.39f
		const val FACE_SHARE = 0.7f
		const val FACE_MIN_CELL = 12
		const val FACE_SHADE = 0.16f
		const val HALO_GAP_SHARE = 0.08f
		const val HALO_WIDTH_SHARE = 0.05f
		const val WIN_HALO_WIDTH = 1.6f
		const val DIGIT_MIN_CELL = 14
		const val CENTER_COLUMN = COLS / 2

		const val GHOST_ALPHA = 0.35f
		const val PENDING_ALPHA = 0.6f
		const val DISABLED_ALPHA = 0.3f
		const val DIM = 0.55f
		const val WIN_GLOW_MIN = 0.45f
		const val WIN_POP_START = 0.6f
		const val LANE_POP_START = 0.5f
		const val BOUNCE_SHARE = 0.16f
		const val BOUNCE_MILLIS = XclipsenMotion.FAST_MILLIS
		const val WIN_STAGGER_MILLIS = 70L

		const val MOUSE_HINT = "click a column or press 1-7"
		const val KEYBOARD_HINT = "Enter drops the disc · arrows aim"
		val DIGITS = Array(COLS) { (it + 1).toString() }

		fun shade(color: Int): Int = XclipsenMotion.lerpColor(color, 0xFF000000.toInt(), FACE_SHADE)

		fun padding(cell: Int): Int = Math.round(cell * PADDING_SHARE).coerceAtLeast(MIN_PADDING)

		fun laneHeight(cell: Int, lane: Boolean): Int = if (lane) cell + LANE_GAP else 0

		/** The largest cell size whose rack (and lane) fits the area exactly, clamped to the readable range. */
		fun fitCell(width: Int, height: Int, lane: Boolean): Int {
			var cell = MAX_CELL
			while (cell > MIN_CELL && (COLS * cell + padding(cell) * 2 > width || ROWS * cell + padding(cell) * 2 + laneHeight(cell, lane) > height)) cell--
			return cell
		}
	}
}
