package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import kotlin.math.floor

/**
 * The Dots and Boxes [BoardView]: a dark board of box tiles with light dots at their corners and faint pencil guides
 * where lines can go. On your turn the line under the pointer shows as a ghost in your colour, its dots light up and
 * any box it would close is tinted. New lines ink in from the middle, claimed boxes pop in with the seat's gem
 * (lapis or redstone), and every line of the latest turn wears a halo, so a whole chain of captures stays readable.
 * Once the game is won, the winner's boxes glow in a wave and the loser's are veiled.
 * Keys: arrows or WASD move a line cursor, R turns it between horizontal and vertical, Enter or Space draws.
 */
class DotsAndBoxesBoard internal constructor(
	/** The screen whose footer buttons share the keyboard with the board; tests, which run without a game, pass none. */
	private val screen: () -> Screen? = { Minecraft.getInstance().gui.screen() },
) : BoardView {
	private val layout = DotsAndBoxesLayout()
	private val painter = DotsAndBoxesPainter(layout)
	private val cursor = DotsAndBoxesCursor()
	private var areaLeft = 0
	private var areaTop = 0
	private var areaWidth = 0
	private var areaHeight = 0

	// The keyboard cursor shows after the first key press and hides as soon as the mouse moves.
	private var keyboardAim = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE
	private var hoverLine = -1
	private val selectionFrom = FloatArray(4)
	private val selectionShown = FloatArray(4)
	private var selectionMovedAt = 0L

	// The newest line inking in, when each box was claimed, and the lines of the latest turn.
	private var inkLine = -1
	private var inkAt = 0L
	private val claimedAt = LongArray(MAX_BOXES)
	private var winAt = 0L
	private var turnLines = 0L
	private var turnSeat = -1

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		areaLeft = left
		areaTop = top
		areaWidth = width
		areaHeight = height
		refit(layout.geometry)
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val now = XclipsenMotion.now()
		val after = DotsAndBoxesView.of(current)
		if (after.geometry !== layout.geometry) refit(after.geometry)
		val before = previous?.let(DotsAndBoxesView::parse)
		if (previous == null || before == null || previous.round != current.round || before.geometry !== after.geometry) {
			resetMotion(after)
			return
		}
		var added = 0L
		for (line in after.lines.indices) if (before.lines[line] < 0 && after.lines[line] >= 0) added = added or bit(line)
		var inking = false
		if (added != 0L) {
			val newest = if (after.lastLine >= 0 && added and bit(after.lastLine) != 0L) after.lastLine else java.lang.Long.numberOfTrailingZeros(added)
			val seat = after.lines[newest]
			// A confirmed online move was already on screen as a ghost, so it settles without inking in again.
			if (!(before.pendingLine == newest && seat == current.mySeat)) {
				inkLine = newest
				inkAt = now
				inking = true
			}
			var bySeat = 0L
			for (line in after.lines.indices) if (added and bit(line) != 0L && after.lines[line] == seat) bySeat = bySeat or bit(line)
			turnLines = if (seat == turnSeat) turnLines or bySeat else bySeat
			turnSeat = seat
		}
		val claimStart = if (inking) now + CLAIM_DELAY_MILLIS else now
		for (box in after.boxes.indices) if (before.boxes[box] < 0 && after.boxes[box] >= 0) claimedAt[box] = claimStart
		if (before.winning == null && after.winning != null) winAt = if (inking) claimStart + XclipsenMotion.STANDARD_MILLIS else now
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = DotsAndBoxesView.of(snapshot)
		if (view.geometry !== layout.geometry) refit(view.geometry)
		val now = XclipsenMotion.now()
		trackMouse(mouseX, mouseY, view)
		painter.prepare(Minecraft.getInstance().window.guiScale)
		val active = snapshot.status == MatchStatus.ACTIVE
		val pointed = if (!active) -1 else if (keyboardAim) cursor.line else hoverLine
		val target = if (snapshot.canAct && view.isOpen(pointed)) pointed else -1
		val myColor = DotsAndBoxesGame.seatColor(snapshot.mySeat.coerceIn(0, 1))
		val pulse = XclipsenMotion.pulse(now)
		painter.frame(context)
		drawTiles(context, view, target, myColor, pulse, now)
		drawLines(context, view, now)
		if (view.pendingLine >= 0) painter.stroke(context, view.pendingLine, XclipsenMotion.fade(myColor, PENDING_ALPHA))
		if (target >= 0) painter.stroke(context, target, XclipsenMotion.fade(myColor, XclipsenMotion.lerp(GHOST_MIN_ALPHA, GHOST_MAX_ALPHA, pulse)))
		if (keyboardAim && active) drawSelection(context, snapshot, view, now)
		drawDots(context, view, target)
		drawGems(context, view, now)
		drawVeils(context, view, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		val view = DotsAndBoxesView.of(snapshot)
		keyboardAim = false
		return actionFor(pointerLine(floor(mouseX).toInt(), floor(mouseY).toInt(), view), snapshot)
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (snapshot.status != MatchStatus.ACTIVE) return null
		val geometry = DotsAndBoxesView.of(snapshot).geometry
		when (keyCode) {
			InputConstants.KEY_LEFT, InputConstants.KEY_A -> steer(geometry) { cursor.move(geometry, -1, 0) }
			InputConstants.KEY_RIGHT, InputConstants.KEY_D -> steer(geometry) { cursor.move(geometry, 1, 0) }
			InputConstants.KEY_UP, InputConstants.KEY_W -> steer(geometry) { cursor.move(geometry, 0, -1) }
			InputConstants.KEY_DOWN, InputConstants.KEY_S -> steer(geometry) { cursor.move(geometry, 0, 1) }
			InputConstants.KEY_R -> steer(geometry) { cursor.rotate(geometry) }
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> if (ownsDrawKey()) return actionFor(cursor.line, snapshot)
		}
		return null
	}

	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean {
		if (snapshot.status != MatchStatus.ACTIVE) return false
		return when (keyCode) {
			InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT, InputConstants.KEY_UP, InputConstants.KEY_DOWN,
			InputConstants.KEY_A, InputConstants.KEY_D, InputConstants.KEY_W, InputConstants.KEY_S, InputConstants.KEY_R,
			-> true
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> ownsDrawKey()
			else -> false
		}
	}

	override fun hint(snapshot: MatchSnapshot): String {
		val view = DotsAndBoxesView.of(snapshot)
		val closedByMe = view.lastClosed > 0 && view.lines[view.lastLine] == snapshot.mySeat
		return when {
			closedByMe && view.lastClosed > 1 -> TWO_BOXES_HINT
			closedByMe -> BOX_HINT
			keyboardAim -> KEYBOARD_HINT
			else -> MOUSE_HINT
		}
	}

	private fun actionFor(line: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct || !DotsAndBoxesView.of(snapshot).isOpen(line)) return null
		return jsonObjectOf("line" to line)
	}

	/** Mouse and clicks share this, so the ghost under the pointer is exactly the line a click draws. */
	private fun pointerLine(mouseX: Int, mouseY: Int, view: DotsAndBoxesView): Int = layout.lineAt(mouseX + 0.5, mouseY + 0.5, view)

	/**
	 * Enter and Space draw while the keyboard cursor is out and no footer button holds the focus, also during the
	 * opponent's turn, so an early Enter never presses a button such as Resign. A button reached with Tab keeps them.
	 */
	private fun ownsDrawKey(): Boolean = keyboardAim && !widgetFocused()

	private fun widgetFocused(): Boolean {
		val focused = screen()?.focused as? AbstractWidget ?: return false
		return focused.visible && focused.active
	}

	/** The first key only brings the cursor out (where the mouse pointed, else where it was); later keys move it. */
	private inline fun steer(geometry: DotsAndBoxesGeometry, change: () -> Unit) {
		// Steering takes the keyboard back from a footer button reached with Tab, so Enter draws again.
		screen()?.focused = null
		val now = XclipsenMotion.now()
		if (!keyboardAim) {
			keyboardAim = true
			if (hoverLine >= 0) cursor.place(hoverLine) else cursor.ensureOn(geometry)
			selectionMovedAt = 0L
			return
		}
		cursor.ensureOn(geometry)
		currentSelection(now)
		selectionShown.copyInto(selectionFrom)
		change()
		selectionMovedAt = now
	}

	private fun trackMouse(mouseX: Int, mouseY: Int, view: DotsAndBoxesView) {
		if (mouseX != lastMouseX || mouseY != lastMouseY) {
			lastMouseX = mouseX
			lastMouseY = mouseY
			keyboardAim = false
		}
		// Recomputed every frame (it is cheap), because the line under a resting pointer may just have been drawn.
		hoverLine = pointerLine(mouseX, mouseY, view)
	}

	private fun refit(geometry: DotsAndBoxesGeometry) {
		layout.fit(areaLeft, areaTop, areaWidth, areaHeight, geometry)
		cursor.ensureOn(geometry)
		selectionMovedAt = 0L
	}

	private fun resetMotion(view: DotsAndBoxesView) {
		inkLine = -1
		inkAt = 0L
		claimedAt.fill(0L)
		winAt = 0L
		turnLines = if (view.lastLine >= 0) bit(view.lastLine) else 0L
		turnSeat = if (view.lastLine >= 0) view.lines[view.lastLine] else -1
	}

	/** Open tiles stay neutral (tinted when the aimed or sent line would close them); claimed tiles pop in, tinted. */
	private fun drawTiles(context: GuiGraphicsExtractor, view: DotsAndBoxesView, target: Int, myColor: Int, pulse: Float, now: Long) {
		for (box in view.boxes.indices) {
			val owner = view.boxes[box]
			if (owner < 0) {
				val color = when {
					target >= 0 && view.closes(target, box) -> XclipsenMotion.lerpColor(TILE, myColor, XclipsenMotion.lerp(PREVIEW_MIN_MIX, PREVIEW_MAX_MIX, pulse))
					view.pendingLine >= 0 && view.closes(view.pendingLine, box) -> XclipsenMotion.lerpColor(TILE, myColor, PREVIEW_MAX_MIX)
					else -> TILE
				}
				painter.tile(context, box, color)
				continue
			}
			val claim = XclipsenMotion.progress(claimedAt[box], XclipsenMotion.STANDARD_MILLIS, now)
			val glow = if (view.winning?.get(box) == true) resultShare(box, now) * XclipsenMotion.lerp(WIN_GLOW_MIN, 1f, pulse) else 0f
			val color = XclipsenMotion.lerpColor(TILE, DotsAndBoxesGame.seatColor(owner), XclipsenMotion.lerp(CLAIM_MIX, WIN_MIX, glow))
			if (claim < 1f) painter.tile(context, box, TILE)
			if (claim > 0f) painter.tile(context, box, color, XclipsenMotion.lerp(CLAIM_POP_START, 1f, XclipsenMotion.easeOutBack(claim)))
		}
	}

	/** Guides and halos first, then the inked lines on top; the newest line grows out from its middle. */
	private fun drawLines(context: GuiGraphicsExtractor, view: DotsAndBoxesView, now: Long) {
		val ink = if (inkLine >= 0 && view.lines.getOrElse(inkLine) { -1 } >= 0) {
			XclipsenMotion.easeOutCubic(XclipsenMotion.progress(inkAt, XclipsenMotion.STANDARD_MILLIS, now))
		} else {
			1f
		}
		val haloWidth = (layout.stroke / 3).coerceAtLeast(1)
		for (line in view.lines.indices) {
			val owner = view.lines[line]
			if (owner < 0) {
				if (line != view.pendingLine) painter.guide(context, line, GUIDE)
			} else if (owner == turnSeat && turnLines and bit(line) != 0L && !(line == inkLine && ink < 1f)) {
				painter.halo(context, line, if (line == view.lastLine) LAST_HALO else TURN_HALO, haloWidth)
			}
		}
		for (line in view.lines.indices) {
			val owner = view.lines[line]
			if (owner >= 0) painter.stroke(context, line, DotsAndBoxesGame.seatColor(owner), if (line == inkLine) ink else 1f)
		}
	}

	/** The keyboard cursor: a frame around the gap of its line that slides to each new position. */
	private fun drawSelection(context: GuiGraphicsExtractor, snapshot: MatchSnapshot, view: DotsAndBoxesView, now: Long) {
		currentSelection(now)
		val color = if (snapshot.canAct && view.isOpen(cursor.line)) SELECTION else XclipsenMotion.fade(SELECTION, SELECTION_IDLE_ALPHA)
		BoardPainter.outline(
			context,
			Math.round(selectionShown[0]), Math.round(selectionShown[1]), Math.round(selectionShown[2]), Math.round(selectionShown[3]),
			color,
		)
	}

	/** Writes the cursor frame as shown at [now] (mid-slide or settled) into [selectionShown]. */
	private fun currentSelection(now: Long) {
		val line = cursor.line.takeIf { it in 0 until layout.geometry.lineCount } ?: return
		val geometry = layout.geometry
		val row = geometry.lineRow(line)
		val col = geometry.lineCol(line)
		// Along the line the frame stops short of the (lit) dots; across it, it stands a little off the stroke.
		val clear = minOf(painter.dotRadius * DOT_LIT_GROW + 1f, layout.pitch * SELECTION_MAX_CLEAR)
		val pad = layout.stroke / 2f + SELECTION_PAD
		val left: Float
		val top: Float
		val right: Float
		val bottom: Float
		if (geometry.isHorizontal(line)) {
			left = layout.dotCenterX(col) + clear
			right = layout.dotCenterX(col + 1) - clear
			top = layout.dotCenterY(row) - pad
			bottom = layout.dotCenterY(row) + pad
		} else {
			left = layout.dotCenterX(col) - pad
			right = layout.dotCenterX(col) + pad
			top = layout.dotCenterY(row) + clear
			bottom = layout.dotCenterY(row + 1) - clear
		}
		val slide = if (selectionMovedAt == 0L) 1f else XclipsenMotion.easeOutCubic(XclipsenMotion.progress(selectionMovedAt, XclipsenMotion.FAST_MILLIS, now))
		selectionShown[0] = XclipsenMotion.lerp(selectionFrom[0], left, slide)
		selectionShown[1] = XclipsenMotion.lerp(selectionFrom[1], top, slide)
		selectionShown[2] = XclipsenMotion.lerp(selectionFrom[2], right, slide)
		selectionShown[3] = XclipsenMotion.lerp(selectionFrom[3], bottom, slide)
	}

	/** Every dot, then the two dots of the aimed line a little larger and brighter. */
	private fun drawDots(context: GuiGraphicsExtractor, view: DotsAndBoxesView, target: Int) {
		val size = view.size
		for (row in 0..size) for (col in 0..size) painter.dot(context, row, col, DOT)
		if (target < 0) return
		val row = view.geometry.lineRow(target)
		val col = view.geometry.lineCol(target)
		painter.dot(context, row, col, DOT_LIT, DOT_LIT_GROW)
		if (view.geometry.isHorizontal(target)) painter.dot(context, row, col + 1, DOT_LIT, DOT_LIT_GROW) else painter.dot(context, row + 1, col, DOT_LIT, DOT_LIT_GROW)
	}

	private fun drawGems(context: GuiGraphicsExtractor, view: DotsAndBoxesView, now: Long) {
		if (!painter.showIcons) return
		for (box in view.boxes.indices) {
			val owner = view.boxes[box]
			if (owner < 0) continue
			val claim = XclipsenMotion.progress(claimedAt[box], XclipsenMotion.STANDARD_MILLIS, now)
			if (claim <= 0f) continue
			painter.icon(context, box, DotsAndBoxesGame.claimIcon(owner), XclipsenMotion.lerp(GEM_POP_START, 1f, XclipsenMotion.easeOutBack(claim)))
		}
	}

	/** After a win, the loser's boxes (tile and gem) sink under a veil in the same wave as the winner's glow. */
	private fun drawVeils(context: GuiGraphicsExtractor, view: DotsAndBoxesView, now: Long) {
		val winning = view.winning ?: return
		var veiling = false
		for (box in view.boxes.indices) {
			if (view.boxes[box] < 0 || winning[box]) continue
			val share = resultShare(box, now)
			if (share <= 0f) continue
			if (!veiling) {
				context.nextStratum()
				veiling = true
			}
			painter.veil(context, box, XclipsenMotion.fade(VEIL, LOSER_VEIL_ALPHA * share))
		}
	}

	/** How far the result has reached [box]: a diagonal wave from the top-left corner. */
	private fun resultShare(box: Int, now: Long): Float {
		val size = layout.size
		val delay = (box / size + box % size) * RESULT_WAVE_MILLIS
		return XclipsenMotion.easeOutCubic(XclipsenMotion.progress(if (winAt > 0L) winAt + delay else 0L, XclipsenMotion.SLOW_MILLIS, now))
	}

	private companion object {
		val MAX_BOXES = DotsAndBoxesGeometry.SIZES.max().let { it * it }

		/** Open boxes and pencil guides use the shared board tokens; dots sit between muted and accent grey. */
		const val TILE = BoardPainter.CELL
		const val GUIDE = BoardPainter.GRID_LINE
		val DOT = XclipsenMotion.lerpColor(XclipsenUiTokens.TEXT_MUTED, XclipsenUiTokens.ACCENT, 0.5f)
		const val DOT_LIT = XclipsenUiTokens.TEXT_WHITE
		const val SELECTION = BoardPainter.MARKER
		val LAST_HALO = XclipsenMotion.fade(XclipsenUiTokens.TEXT_WHITE, 0.55f)
		val TURN_HALO = XclipsenMotion.fade(XclipsenUiTokens.TEXT_WHITE, 0.22f)

		/** The board's near-black, opaque, to veil the loser's boxes. */
		const val VEIL = BoardPainter.BOARD_BACKGROUND or (0xFF shl 24)

		const val CLAIM_MIX = 0.36f
		const val WIN_MIX = 0.62f
		const val WIN_GLOW_MIN = 0.55f
		const val PREVIEW_MIN_MIX = 0.12f
		const val PREVIEW_MAX_MIX = 0.26f
		const val GHOST_MIN_ALPHA = 0.38f
		const val GHOST_MAX_ALPHA = 0.6f
		const val PENDING_ALPHA = 0.65f
		const val SELECTION_IDLE_ALPHA = 0.4f
		const val LOSER_VEIL_ALPHA = 0.55f
		const val CLAIM_POP_START = 0.55f
		const val GEM_POP_START = 0.3f
		const val DOT_LIT_GROW = 1.25f
		const val SELECTION_PAD = 2
		const val SELECTION_MAX_CLEAR = 0.3f

		/** Boxes pop in once the closing line is mostly inked. */
		const val CLAIM_DELAY_MILLIS = XclipsenMotion.STANDARD_MILLIS * 3 / 5
		const val RESULT_WAVE_MILLIS = 45L

		const val MOUSE_HINT = "click between two dots"
		const val KEYBOARD_HINT = "Enter draws · arrows move · R turns"
		const val BOX_HINT = "box closed, draw again"
		const val TWO_BOXES_HINT = "two boxes closed, draw again"

		fun bit(line: Int): Long = 1L shl line
	}
}
