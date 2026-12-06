package de.xclipsen.ircbridge.minigame.games.minesweeper

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperMoveKind
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperStatus
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperTile
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.SoloGameScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The Minesweeper screen. Left click opens a cell (or chords on a satisfied number) when the button is released,
 * so a held click shows the cells it would open and can be dragged away; right click, Shift-click or F flags. The
 * keyboard drives a cursor (arrows/WASD, Space/Enter, F). Expert in a small window pans with the wheel or by
 * dragging. The timer only runs while the window is focused, and the field is hidden while it is paused.
 */
internal class MinesweeperScreen(parent: Screen?, controller: MinigameController) : SoloGameScreen(parent, controller, MinesweeperGame) {
	private val layout = MinesweeperLayout(GAP)
	private val painter = MinesweeperPainter()
	private val motion = MinesweeperMotion()
	private var variant = MinesweeperSession.variant
	private lateinit var game: MinesweeperState
	private var resumeChecked = false
	private var centreScroll = false
	private var lastTickAt = 0L

	// The cell the next input applies to: the keyboard cursor while it is active, else the cell under the mouse.
	private var target = -1
	private var targetSince = 0L
	private var cursor = -1
	private var keyboard = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE

	// A held left/middle click; it acts on release, or pans the field once dragged far enough.
	private var pressButton = -1
	private var pressX = 0.0
	private var pressY = 0.0
	private var panScrollX = 0
	private var panScrollY = 0
	private var panning = false
	private var flagOnRelease = false

	// Cells previewed for the target: hidden neighbours of a hovered number, or what a held click would open.
	private var previewMask = BooleanArray(0)
	private val previewCells = IntArray(MAX_PREVIEW)
	private var previewCount = 0
	private var previewPressed = false
	private var previewChord = false
	private var previewTarget = Int.MIN_VALUE
	private var previewMoves = -1

	private var newBest = false
	private var previousBest: Long? = null
	private var overlayTitle = ""
	private var overlaySubtitle = ""
	private var overlayDismissed = false
	private var pausedShown = false
	private var pausedSince = 0L

	// ── SoloGameScreen hooks ─────────────────────────────────────────────────

	override val variants: List<String> = MinesweeperVariant.entries.map { it.label }

	override fun selectedVariant(): Int = variant.ordinal

	/** Picking the current difficulty again keeps the running game; New game (N) restarts it. */
	override fun onVariantSelected(index: Int) {
		val next = MinesweeperVariant.entries.getOrNull(index)
		if (next == null || next == variant) return
		variant = next
		MinesweeperSession.variant = next
		newGame()
	}

	override fun newGame() {
		if (!resumeChecked) {
			resumeChecked = true
			val saved = MinesweeperSession.game
			if (saved != null && saved.status == MinesweeperStatus.PLAYING && saved.grid == variant.grid) {
				start(saved)
				return
			}
		}
		start(MinesweeperState.create(variant, Random.Default))
	}

	override fun layoutBoard(left: Int, top: Int, width: Int, height: Int) = refit()

	override fun tickGame() {
		val now = XclipsenMotion.now()
		if (game.status == MinesweeperStatus.PLAYING && !isPaused()) setGame(game.advanceTime(sinceLastTick(now)))
		lastTickAt = now
	}

	override fun subtitleText(): String = "${variant.label} · ${game.grid.width}×${game.grid.height} · ${game.grid.mines} mines"

	override fun bestValue(): String = best(variant.id)?.let { MinesweeperTexts.time(it, precise = true) } ?: "—"

	override fun timerValue(): String = MinesweeperTexts.time(game.elapsedMillis, precise = game.isWon)

	override fun statusText(): String = MinesweeperTexts.status(game, keyboard, isPaused(), newBest, previousBest)

	// ── Rendering ────────────────────────────────────────────────────────────

	override fun renderBoard(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
		val now = XclipsenMotion.now()
		val paused = isPaused()
		if (paused && !pausedShown) pausedSince = now
		pausedShown = paused
		trackPointer(mouseX, mouseY, now)
		updatePreview()
		drawFrame(context, now)
		// One pixel of slack lets the rings in the gaps reach past edge cells; a panned axis gets none, or cells
		// scrolled half out of view would show a sliver in the frame padding.
		val bleedX = if (layout.maxScrollX > 0) 0 else 1
		val bleedY = if (layout.maxScrollY > 0) 0 else 1
		context.enableScissor(layout.viewLeft - bleedX, layout.viewTop - bleedY, layout.viewRight + bleedX, layout.viewBottom + bleedY)
		// Three passes keep the GUI layering flat: fills, then numbers and mine icons, then the covers fading over them.
		for (pass in PASS_BASE..PASS_COVERS) {
			for (row in layout.firstVisibleRow()..layout.lastVisibleRow()) {
				val top = layout.cellTop(row)
				for (col in layout.firstVisibleCol()..layout.lastVisibleCol()) {
					val index = row * game.grid.width + col
					val left = layout.cellLeft(col)
					when (pass) {
						PASS_BASE -> drawBase(context, index, left, top, now)
						PASS_CONTENT -> drawContent(context, index, left, top, now)
						else -> drawVanishingCover(context, index, left, top, now)
					}
				}
			}
		}
		drawRings(context, now)
		context.disableScissor()
		painter.scrollbars(context, layout)
		// Overlays start a new stratum so they reliably cover the numbers and mine icons.
		if (paused) {
			context.nextStratum()
			context.fill(boardLeft, boardTop, boardLeft + boardWidth, boardTop + boardHeight, BoardPainter.BOARD_BACKGROUND)
			drawOverlay(context, PAUSED_TITLE, PAUSED_SUBTITLE, pausedSince)
		} else if (resultShown(now)) {
			context.nextStratum()
			drawOverlay(context, overlayTitle, overlaySubtitle, motion.overlayAt)
		}
	}

	private fun drawFrame(context: GuiGraphicsExtractor, now: Long) {
		val left = layout.viewLeft - FRAME_PADDING
		val top = layout.viewTop - FRAME_PADDING
		val right = layout.viewRight + FRAME_PADDING
		val bottom = layout.viewBottom + FRAME_PADDING
		BoardPainter.frame(context, left, top, right, bottom)
		val result = when {
			game.isWon -> XclipsenMotion.fade(XclipsenUiTokens.TEXT_SUCCESS, XclipsenMotion.lerp(0.35f, 0.9f, XclipsenMotion.pulse(now)))
			game.isLost -> XclipsenMotion.fade(MinesweeperGame.EXPLODED_COLOR, 0.85f)
			else -> return
		}
		BoardPainter.outline(context, left, top, right, bottom, result)
	}

	/** Cell surfaces and everything drawn with fills: covers, open and pressed cells, flags, the explosion. */
	private fun drawBase(context: GuiGraphicsExtractor, index: Int, left: Int, top: Int, now: Long) {
		when (game.tile(index)) {
			MinesweeperTile.HIDDEN -> {
				if (previewPressed && previewMask[index]) painter.open(context, left, top) else painter.cover(context, left, top, lift(index, now))
			}
			MinesweeperTile.FLAGGED -> {
				painter.cover(context, left, top, lift(index, now))
				painter.flag(context, left, top, pop(motion.flagProgress(index, now)), 1f)
			}
			MinesweeperTile.REVEALED -> painter.open(context, left, top)
			MinesweeperTile.MINE -> {
				if (motion.mineProgress(index, now) <= 0f) painter.cover(context, left, top, 0f) else painter.open(context, left, top)
			}
			MinesweeperTile.EXPLODED -> painter.exploded(context, left, top, motion.explosionProgress(now))
			MinesweeperTile.WRONG_FLAG -> {
				painter.cover(context, left, top, 0f)
				painter.flag(context, left, top, 1f, WRONG_FLAG_ALPHA)
				painter.wrongMark(context, left, top)
			}
		}
	}

	/** Numbers (fading in with the reveal ripple) and mines (popping in one after another after a loss). */
	private fun drawContent(context: GuiGraphicsExtractor, index: Int, left: Int, top: Int, now: Long) {
		when (game.tile(index)) {
			MinesweeperTile.REVEALED -> painter.number(context, font, left, top, game.number(index), motion.revealProgress(index, now))
			MinesweeperTile.MINE -> painter.mine(context, left, top, pop(motion.mineProgress(index, now)))
			MinesweeperTile.EXPLODED -> painter.mine(context, left, top, 1f)
			else -> Unit
		}
	}

	private fun drawVanishingCover(context: GuiGraphicsExtractor, index: Int, left: Int, top: Int, now: Long) {
		val tile = game.tile(index)
		if (tile != MinesweeperTile.REVEALED && tile != MinesweeperTile.EXPLODED) return
		val progress = motion.revealProgress(index, now)
		if (progress < 1f) painter.vanishingCover(context, left, top, progress)
	}

	/** A ring around the 3×3 block of a hovered number (brighter when a click would chord) and the keyboard cursor. */
	private fun drawRings(context: GuiGraphicsExtractor, now: Long) {
		val size = layout.cellSize
		if (target >= 0 && previewCount > 0 && !previewPressed) {
			val grid = game.grid
			val firstCol = (grid.col(target) - 1).coerceAtLeast(0)
			val lastCol = (grid.col(target) + 1).coerceAtMost(grid.width - 1)
			val firstRow = (grid.row(target) - 1).coerceAtLeast(0)
			val lastRow = (grid.row(target) + 1).coerceAtMost(grid.height - 1)
			val alpha = if (previewChord) CHORD_RING_ALPHA else AREA_RING_ALPHA
			painter.ring(context, layout.cellLeft(firstCol), layout.cellTop(firstRow), layout.cellLeft(lastCol) + size, layout.cellTop(lastRow) + size, XclipsenMotion.fade(BoardPainter.MARKER, alpha))
		}
		if (cursorActive()) {
			val left = layout.cellLeftOf(cursor)
			val top = layout.cellTopOf(cursor)
			val alpha = XclipsenMotion.lerp(CURSOR_MIN_ALPHA, 1f, XclipsenMotion.pulse(now))
			painter.ring(context, left, top, left + size, top + size, XclipsenMotion.fade(BoardPainter.MARKER, alpha))
		}
	}

	/** Hover brightening of closed cells: the target fades in quickly; previewed chord cells light up too. */
	private fun lift(index: Int, now: Long): Float {
		if (game.isOver) return 0f
		val hover = if (index == target && pressButton < 0) XclipsenMotion.easeOutCubic(XclipsenMotion.progress(targetSince, XclipsenMotion.FAST_MILLIS, now)) else 0f
		val preview = if (previewMask[index]) (if (previewChord) CHORD_LIFT else AREA_LIFT) else 0f
		return maxOf(hover, preview)
	}

	/** Scale of a flag or mine popping in; exactly 0 before its start, so waiting pieces are not drawn at all. */
	private fun pop(progress: Float): Float = when {
		progress <= 0f -> 0f
		progress >= 1f -> 1f
		else -> XclipsenMotion.easeOutBack(progress)
	}

	private fun trackPointer(mouseX: Int, mouseY: Int, now: Long) {
		if (mouseX != lastMouseX || mouseY != lastMouseY) {
			lastMouseX = mouseX
			lastMouseY = mouseY
			keyboard = false
		}
		val next = when {
			!keyboard -> layout.cellAt(mouseX.toDouble(), mouseY.toDouble())
			cursorActive() -> cursor
			else -> -1
		}
		if (next != target) {
			target = next
			targetSince = now
		}
	}

	private fun updatePreview() {
		val pressed = pressButton >= 0 && !panning && !flagOnRelease
		if (target == previewTarget && game.moveCount == previewMoves && pressed == previewPressed) return
		for (slot in 0 until previewCount) previewMask[previewCells[slot]] = false
		previewCount = 0
		previewChord = false
		previewTarget = target
		previewMoves = game.moveCount
		previewPressed = pressed
		val cell = target
		if (cell < 0 || game.isOver) return
		when (game.tile(cell)) {
			MinesweeperTile.HIDDEN -> if (pressed) addPreview(cell)
			MinesweeperTile.REVEALED -> if (game.number(cell) > 0) {
				for (neighbour in game.grid.neighbours(cell)) if (game.tile(neighbour) == MinesweeperTile.HIDDEN) addPreview(neighbour)
				previewChord = game.canChord(cell)
			}
			else -> Unit
		}
	}

	private fun addPreview(cell: Int) {
		previewCells[previewCount++] = cell
		previewMask[cell] = true
	}

	// ── Input ────────────────────────────────────────────────────────────────

	override fun boardClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
		if (!inBoardArea(mouseX, mouseY)) return false
		if (pausedShown) {
			// The click that focused the window again only resumes; it must not open a cell the player cannot see.
			pausedShown = false
			lastTickAt = XclipsenMotion.now()
			return true
		}
		// Only a veil the player can see is dismissed; clicks during the end animation must not swallow the result.
		if (resultShown(XclipsenMotion.now())) {
			overlayDismissed = true
			return true
		}
		if (!layout.viewContains(mouseX, mouseY)) return false
		keyboard = false
		// A button clicked earlier keeps the focus otherwise, and Space or Enter would press it again ("New game").
		setFocused(null)
		when (button) {
			InputConstants.MOUSE_BUTTON_RIGHT -> {
				val cell = layout.cellAt(mouseX, mouseY)
				if (cell >= 0) applyInput { it.toggleFlag(cell) }
			}
			InputConstants.MOUSE_BUTTON_LEFT, InputConstants.MOUSE_BUTTON_MIDDLE -> {
				pressButton = button
				pressX = mouseX
				pressY = mouseY
				panScrollX = layout.scrollX
				panScrollY = layout.scrollY
				panning = false
				flagOnRelease = button == InputConstants.MOUSE_BUTTON_LEFT && minecraft.hasShiftDown()
			}
			else -> return false
		}
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (pressButton < 0 || click.button() != pressButton) return super.mouseDragged(click, offsetX, offsetY)
		val dx = click.x() - pressX
		val dy = click.y() - pressY
		if (!panning && layout.scrollable && (abs(dx) > DRAG_SLOP || abs(dy) > DRAG_SLOP)) panning = true
		if (panning) layout.scrollTo(panScrollX - dx.roundToInt(), panScrollY - dy.roundToInt())
		return true
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		if (pressButton < 0 || click.button() != pressButton) return super.mouseReleased(click)
		// A release after the window lost focus would act on a field hidden behind the pause veil.
		val cell = if (panning || isPaused()) -1 else layout.cellAt(click.x(), click.y())
		val flag = flagOnRelease
		pressButton = -1
		panning = false
		flagOnRelease = false
		if (cell >= 0) applyInput { if (flag) it.toggleFlag(cell) else it.primaryClick(cell) }
		return true
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (!layout.scrollable || !inBoardArea(mouseX, mouseY)) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		val step = layout.stride * SCROLL_CELLS
		// Without vertical overflow (or with Shift) the wheel pans sideways.
		val sideways = layout.maxScrollY == 0 || minecraft.hasShiftDown()
		val dx = -horizontalAmount - if (sideways) verticalAmount else 0.0
		val dy = if (sideways) 0.0 else -verticalAmount
		layout.scrollBy((dx * step).roundToInt(), (dy * step).roundToInt())
		return true
	}

	override fun boardKeyPressed(keyCode: Int, input: KeyEvent): Boolean = when (keyCode) {
		InputConstants.KEY_UP, InputConstants.KEY_W -> moveCursor(0, -1)
		InputConstants.KEY_DOWN, InputConstants.KEY_S -> moveCursor(0, 1)
		InputConstants.KEY_LEFT, InputConstants.KEY_A -> moveCursor(-1, 0)
		InputConstants.KEY_RIGHT, InputConstants.KEY_D -> moveCursor(1, 0)
		InputConstants.KEY_SPACE, InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> openAtCursor()
		InputConstants.KEY_F -> flagTarget()
		else -> false
	}

	/** The first key only shows the cursor (on the hovered cell, else where it was, else in the middle); later keys move it. */
	private fun moveCursor(dx: Int, dy: Int): Boolean {
		val grid = game.grid
		cursor = when {
			cursorActive() ->
				grid.index((grid.col(cursor) + dx).coerceIn(0, grid.width - 1), (grid.row(cursor) + dy).coerceIn(0, grid.height - 1))
			target >= 0 -> target
			cursor >= 0 -> cursor
			else -> grid.index(grid.width / 2, grid.height / 2)
		}
		keyboard = true
		// Space and Enter now belong to the field, not to a button focused earlier.
		setFocused(null)
		layout.ensureVisible(cursor)
		return true
	}

	/**
	 * Space/Enter act only while the keyboard cursor is shown and no widget holds the focus, so they still press a
	 * button reached with Tab.
	 */
	private fun openAtCursor(): Boolean {
		if (!cursorActive()) return false
		if (resultShown(XclipsenMotion.now())) {
			overlayDismissed = true
			return true
		}
		val cell = cursor
		applyInput { it.primaryClick(cell) }
		return true
	}

	private fun flagTarget(): Boolean {
		val cell = when {
			cursorActive() -> cursor
			keyboard -> -1
			else -> target
		}
		if (cell < 0 || game.isOver) return false
		applyInput { it.toggleFlag(cell) }
		return true
	}

	/** Applies one input to the game with the time up to this moment, then starts its animations and sounds. */
	private inline fun applyInput(input: (MinesweeperState) -> MinesweeperState) {
		val now = XclipsenMotion.now()
		val before = if (game.status == MinesweeperStatus.PLAYING) game.advanceTime(sinceLastTick(now)) else game
		lastTickAt = now
		val after = input(before)
		setGame(after)
		if (after.moveCount == before.moveCount) return
		motion.onMove(before, after, now)
		when {
			after.isWon -> finish(after)
			after.isLost -> {
				play(MinigameSounds.Cue.LOSE)
				finish(after)
			}
			after.lastMove?.kind == MinesweeperMoveKind.FLAG || after.lastMove?.kind == MinesweeperMoveKind.UNFLAG -> play(MinigameSounds.Cue.CLICK)
			else -> play(MinigameSounds.Cue.PLACE)
		}
		refreshTexts()
	}

	private fun finish(ended: MinesweeperState) {
		if (ended.isWon) {
			previousBest = best(variant.id)
			newBest = recordResult(variant.id, ended.elapsedMillis, higherIsBetter = false)
			// recordResult only plays the win sound for a new best.
			if (!newBest) play(MinigameSounds.Cue.WIN)
		}
		overlayTitle = MinesweeperTexts.overlayTitle(ended)
		overlaySubtitle = MinesweeperTexts.overlaySubtitle(ended, newBest, previousBest)
		overlayDismissed = false
	}

	// ── State ────────────────────────────────────────────────────────────────

	/**
	 * Also called when this screen comes back from one opened on top of it (an online match takes over): the time
	 * away must not reach the timer, and the release of a click held back then went to the other screen.
	 */
	override fun added() {
		super.added()
		lastTickAt = XclipsenMotion.now()
		pressButton = -1
		panning = false
		flagOnRelease = false
	}

	private fun start(state: MinesweeperState) {
		val resized = !::game.isInitialized || game.grid != state.grid
		setGame(state)
		motion.reset(state.grid.cells)
		if (previewMask.size != state.grid.cells) previewMask = BooleanArray(state.grid.cells) else previewMask.fill(false)
		previewCount = 0
		previewTarget = Int.MIN_VALUE
		if (resized) {
			cursor = -1
			centreScroll = true
		}
		target = -1
		pressButton = -1
		panning = false
		flagOnRelease = false
		newBest = false
		previousBest = null
		overlayDismissed = false
		lastTickAt = XclipsenMotion.now()
		if (resized && boardWidth > 0) refit()
	}

	private fun setGame(state: MinesweeperState) {
		game = state
		MinesweeperSession.game = state
	}

	/** Fits the field into the board area; a new field size starts panned to its middle. */
	private fun refit() {
		val guiScale = minecraft.window.guiScale.coerceAtLeast(1)
		val minCell = maxOf(MIN_CELL, (MIN_CELL_PIXELS + guiScale - 1) / guiScale)
		layout.fit(game.grid.width, game.grid.height, boardLeft, boardTop, boardWidth, boardHeight, FRAME_PADDING, minCell, MAX_CELL)
		if (centreScroll) {
			centreScroll = false
			layout.scrollTo(layout.maxScrollX / 2, layout.maxScrollY / 2)
		}
		painter.resize(layout.cellSize, guiScale, font)
	}

	private fun isPaused(): Boolean = game.status == MinesweeperStatus.PLAYING && !minecraft.isWindowActive

	/** The keyboard cursor is shown and owns Space, Enter and F; once Tab focuses a button, those keys go to the button. */
	private fun cursorActive(): Boolean = keyboard && cursor >= 0 && focused == null

	/** The result veil is up: the end animations have played and the player has not clicked it away yet. */
	private fun resultShown(now: Long): Boolean = game.isOver && !overlayDismissed && motion.overlayAt > 0L && now >= motion.overlayAt

	/** Time since the last tick, capped so a stalled client does not add a large jump to the timer. */
	private fun sinceLastTick(now: Long): Long = (now - lastTickAt).coerceIn(0L, MAX_TICK_GAP_MILLIS)

	private fun inBoardArea(x: Double, y: Double): Boolean =
		x >= boardLeft && x < boardLeft + boardWidth && y >= boardTop && y < boardTop + boardHeight

	private companion object {
		const val GAP = 1
		const val FRAME_PADDING = 3

		/**
		 * Smallest cells before the field pans: 10 physical pixels still hold a crisp number, so high GUI scales may go
		 * down to [MIN_CELL] GUI pixels (Expert then fits a 1080p screen at GUI scale 4). Beginner tops out at [MAX_CELL].
		 */
		const val MIN_CELL_PIXELS = 10
		const val MIN_CELL = 6
		const val MAX_CELL = 24
		const val MAX_PREVIEW = 9
		const val DRAG_SLOP = 4.0
		const val SCROLL_CELLS = 2
		const val MAX_TICK_GAP_MILLIS = 1_000L

		const val AREA_LIFT = 0.45f
		const val CHORD_LIFT = 1f
		const val AREA_RING_ALPHA = 0.2f
		const val CHORD_RING_ALPHA = 0.5f
		const val CURSOR_MIN_ALPHA = 0.55f
		const val WRONG_FLAG_ALPHA = 0.45f

		const val PASS_BASE = 0
		const val PASS_CONTENT = 1
		const val PASS_COVERS = 2

		const val PAUSED_TITLE = "Paused"
		const val PAUSED_SUBTITLE = "Click to continue"
	}
}
