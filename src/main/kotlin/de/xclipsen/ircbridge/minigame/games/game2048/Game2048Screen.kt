package de.xclipsen.ircbridge.minigame.games.game2048

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Event
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Slide
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.MinigameUi
import de.xclipsen.ircbridge.minigame.ui.SoloGameScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import kotlin.random.Random

/**
 * The 2048 screen. Arrow keys, WASD or the numpad slide the tiles; with the mouse, a swipe across the board or a
 * click towards one of its edges does the same, and pointing at the board previews that move (the tiles that would
 * slide lean towards the lit wall, pairs that would merge brighten). U, Backspace, Ctrl+Z or the Undo button take
 * back the last move. The game lives in [Game2048Session] while the client runs, the clock only runs while the
 * window is focused, and the best score and biggest tile are recorded when a game ends or restarts and when the
 * screen closes.
 */
internal class Game2048Screen(parent: Screen?, controller: MinigameController) : SoloGameScreen(parent, controller, Game2048Game) {
	private val variant = Game2048Variant.DEFAULT
	private val motion = Game2048Motion(variant.cells)
	private val preview = Game2048Preview(variant.cells)
	private val painter = Game2048Painter()
	private var grid = BoardGrid(variant.size, variant.size)
	private var padding = MIN_GAP
	private lateinit var game: Game2048State
	private var undoButton: XclipsenChipButton? = null
	private var resumeChecked = false
	private var lastTickAt = 0L
	private var savedAt = 0L
	private var confirmAt = 0L
	private var overlayDismissed = false
	private var overSubtitle = ""

	// A held left click: a swipe once dragged far enough, else a click towards the nearest edge on release.
	private var pressing = false
	private var pressX = 0.0
	private var pressY = 0.0

	// After a key press the preview hides until the mouse moves, so a resting cursor does not distract.
	private var pointerIdle = true
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE

	// ── Screen ───────────────────────────────────────────────────────────────

	override fun init() {
		super.init()
		val button = XclipsenChipButton.text("Undo", tooltip = "Take back the last move (U, Backspace or Ctrl+Z).") { undo() }
		// Added after SoloGameScreen's New game and Hub but shown left of them, so Tab must reach it first.
		button.setTabOrderGroup(-1)
		undoButton = addRenderableWidget(button)
		layoutUndo()
		syncUndo()
	}

	override fun repositionElements() {
		super.repositionElements()
		layoutUndo()
	}

	override fun removed() {
		saveBest()
		super.removed()
	}

	// ── SoloGameScreen hooks ─────────────────────────────────────────────────

	override fun newGame() {
		if (!resumeChecked) {
			resumeChecked = true
			val saved = Game2048Session.game
			if (saved != null && saved.variant == variant && !saved.isOver) {
				resume(saved)
				return
			}
		} else {
			val now = XclipsenMotion.now()
			// A long run is one key away from being thrown out, so N and New game need a second press.
			if (needsConfirmation() && !isConfirming(now)) {
				confirmAt = now
				return
			}
			saveBest()
		}
		start(Game2048State.create(variant, Random.Default))
	}

	override fun layoutBoard(left: Int, top: Int, width: Int, height: Int) {
		padding = Math.round(minOf(width, height) * GAP_SHARE).coerceIn(MIN_GAP, MAX_GAP)
		grid = BoardGrid(variant.size, variant.size, padding)
		// The margin keeps the frame inside the clipped area while the board bumps.
		val margin = padding + BUMP_PIXELS
		grid.fit(left + margin, top + margin, width - margin * 2, height - margin * 2, MAX_CELL, MIN_CELL)
		painter.resize(grid.cellSize, minecraft.window.guiScale, font)
	}

	override fun tickGame() {
		val now = XclipsenMotion.now()
		if (game.isTimerRunning && minecraft.isWindowActive) setGame(game.advanceTime(sinceLastTick(now)))
		lastTickAt = now
		// On quit the client persists progress before it removes the open screen, so removed() alone would lose a record run.
		if (now - savedAt >= AUTOSAVE_MILLIS) saveBest()
	}

	override fun subtitleText(): String = Game2048Texts.subtitle(game)

	override fun scoreValue(): String = Game2048Texts.number(game.score.toLong())

	override fun bestValue(): String {
		val best = maxOf(best(Game2048Game.scoreKey(variant)) ?: 0L, Game2048Session.peakScore.toLong())
		return if (best > 0L) Game2048Texts.number(best) else "—"
	}

	override fun timerValue(): String = Game2048Texts.time(game.elapsedMillis)

	override fun statusText(): String = Game2048Texts.status(game, isConfirming(XclipsenMotion.now()), isNewBest())

	// ── Rendering ────────────────────────────────────────────────────────────

	override fun renderBoard(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
		val now = XclipsenMotion.now()
		trackPointer(mouseX, mouseY)
		val pointed = pointedDirection(mouseX, mouseY)
		val settled = motion.slideProgress(now) >= 1f
		preview.update(game, if (settled) pointed else null)
		val bump = motion.bumpProgress(now) * BUMP_PIXELS
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(Math.round(motion.bumpDirection.dx * bump).toFloat(), Math.round(motion.bumpDirection.dy * bump).toFloat())
		painter.frame(context, grid, padding, frameOutline())
		for (index in 0 until grid.cellCount) painter.slot(context, grid.cellLeftOf(index), grid.cellTopOf(index))
		if (pointed != null) painter.wall(context, grid, padding, pointed, wallColor(pointed, now))
		if (settled) drawTiles(context, now) else drawMotion(context, now)
		pose.popMatrix()
		drawGoalBanner(context, now)
		if (game.isOver && !overlayDismissed && motion.overAt in 1L..now) {
			// Numbers are text, which renders above every fill of its stratum; the veil needs the next one.
			context.nextStratum()
			drawOverlay(context, Game2048Texts.OVER_TITLE, overSubtitle, motion.overAt)
		}
	}

	/** The board at rest, with spawn and merge pops and the hover preview. */
	private fun drawTiles(context: GuiGraphicsExtractor, now: Long) {
		val direction = preview.direction?.takeIf { preview.valid }
		val lean = maxOf(1, Math.round(grid.cellSize * LEAN_SHARE))
		val glow = XclipsenMotion.lerp(MERGE_GLOW_MIN, MERGE_GLOW_MAX, XclipsenMotion.pulse(now))
		for (index in 0 until grid.cellCount) {
			val value = game.value(index)
			if (value == 0) continue
			var left = grid.cellLeftOf(index).toFloat()
			var top = grid.cellTopOf(index).toFloat()
			var highlight = 0f
			if (direction != null) {
				if (preview.moves(index)) {
					left += direction.dx * lean
					top += direction.dy * lean
				}
				if (preview.merges(index)) highlight = glow
			}
			painter.tile(context, font, left, top, value, motion.tileScale(index, now), motion.tileAlpha(index, now), highlight)
		}
	}

	/** Tiles in flight: a move's slides, or an undo sliding them back while the spawned tile shrinks away. */
	private fun drawMotion(context: GuiGraphicsExtractor, now: Long) {
		val t = XclipsenMotion.easeOutCubic(motion.slideProgress(now))
		when (val event = motion.event) {
			is Game2048Event.Moved -> drawSlides(context, event.slides, t, reverse = false)
			is Game2048Event.Undone -> {
				val spawn = event.move.spawn
				painter.tile(context, font, grid.cellLeftOf(spawn.index).toFloat(), grid.cellTopOf(spawn.index).toFloat(), spawn.value, 1f - t, 1f - t)
				// A tile sliding back may cross the vanishing spawn; it must cover the spawn's number.
				context.nextStratum()
				drawSlides(context, event.move.slides, t, reverse = true)
			}
			else -> drawTiles(context, now)
		}
	}

	/** Merging pairs overlap, so the second tile of each pair goes to the next stratum to cover its partner's number. */
	private fun drawSlides(context: GuiGraphicsExtractor, slides: List<Game2048Slide>, t: Float, reverse: Boolean) {
		for (layer in 0..1) {
			val upper = layer == 1
			if (upper) {
				if (!motion.hasUpperSlides) return
				context.nextStratum()
			}
			for (k in slides.indices) {
				if (motion.isUpperSlide(k) != upper) continue
				val slide = slides[k]
				val from = if (reverse) slide.to else slide.from
				val to = if (reverse) slide.from else slide.to
				val left = XclipsenMotion.lerp(grid.cellLeftOf(from).toFloat(), grid.cellLeftOf(to).toFloat(), t)
				val top = XclipsenMotion.lerp(grid.cellTopOf(from).toFloat(), grid.cellTopOf(to).toFloat(), t)
				painter.tile(context, font, left, top, slide.value, 1f, 1f)
			}
		}
	}

	/** A ribbon across the board area celebrating the goal tile; it fades out by itself while play goes on. */
	private fun drawGoalBanner(context: GuiGraphicsExtractor, now: Long) {
		val alpha = motion.goalAlpha(now)
		if (alpha <= 0f) return
		context.nextStratum()
		val centerX = (grid.left + grid.right) / 2
		val centerY = (grid.top + grid.bottom) / 2
		val half = font.lineHeight * 2 + XclipsenUiTokens.SPACING_XS / 2
		val left = boardLeft
		val right = boardLeft + boardWidth
		val gold = XclipsenMotion.fade(Game2048Game.GOAL_COLOR, alpha)
		context.fill(left, centerY - half, right, centerY + half, XclipsenMotion.fade(XclipsenUiTokens.SURFACE_EDITOR_OVERLAY, alpha))
		context.fill(left, centerY - half, right, centerY - half + 1, gold)
		context.fill(left, centerY + half - 1, right, centerY + half, gold)
		if (alpha < MIN_TEXT_ALPHA) return
		val scale = GOAL_TITLE_SCALE * XclipsenMotion.lerp(GOAL_POP_FROM, 1f, XclipsenMotion.easeOutBack(motion.goalPop(now)))
		val titleTop = centerY - XclipsenUiTokens.SPACING_XS - Math.round(font.lineHeight * scale / 2f)
		MinigameUi.drawScaledCentered(context, font, Game2048Texts.GOAL_TITLE, centerX, titleTop, scale, gold, shadow = true)
		MinigameUi.drawScaledCentered(context, font, Game2048Texts.GOAL_SUBTITLE, centerX, centerY + XclipsenUiTokens.SPACING_SM, 1f, XclipsenMotion.fade(XclipsenUiTokens.TEXT_PRIMARY, alpha))
	}

	private fun frameOutline(): Int = when {
		game.isOver -> XclipsenMotion.fade(XclipsenUiTokens.TEXT_ERROR, RESULT_OUTLINE_ALPHA)
		game.hasWon -> XclipsenMotion.fade(Game2048Game.GOAL_COLOR, RESULT_OUTLINE_ALPHA)
		else -> 0
	}

	/** The lit wall: bright and breathing when the move is possible, dim when nothing would slide that way. */
	private fun wallColor(direction: Game2048Direction, now: Long): Int =
		if (game.canMove(direction)) {
			XclipsenMotion.fade(BoardPainter.MARKER, XclipsenMotion.lerp(WALL_MIN_ALPHA, 1f, XclipsenMotion.pulse(now)))
		} else {
			XclipsenMotion.fade(XclipsenUiTokens.TEXT_DISABLED, WALL_MIN_ALPHA)
		}

	// ── Input ────────────────────────────────────────────────────────────────

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		// A release lost outside the window must not turn this click (e.g. on Undo) into a swipe from the old press.
		pressing = false
		return super.mouseClicked(click, doubled)
	}

	override fun boardClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
		if (button != InputConstants.MOUSE_BUTTON_LEFT || !inBoardArea(mouseX, mouseY)) return false
		if (game.isOver) {
			// The first click lifts the veil so the final board can be inspected.
			if (motion.overAt in 1L..XclipsenMotion.now()) overlayDismissed = true
			return true
		}
		pressing = true
		pressX = mouseX
		pressY = mouseY
		pointerIdle = false
		return true
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		if (!pressing || click.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseReleased(click)
		pressing = false
		val direction = Game2048Preview.swipeDirection(click.x() - pressX, click.y() - pressY, swipeThreshold())
			?: Game2048Preview.directionAt(grid.left, grid.top, grid.width, pressX, pressY, deadZone())
		if (direction != null) {
			applyMove(direction)
			refreshTexts()
		}
		return true
	}

	override fun boardKeyPressed(keyCode: Int, input: KeyEvent): Boolean {
		// keyCode is the physical key (WASD stays put on every layout); Ctrl+Z follows the layout like vanilla's
		// Ctrl+C and goes first, since on AZERTY its key is the physical W.
		if (keyCode == InputConstants.KEY_U || keyCode == InputConstants.KEY_BACKSPACE ||
			input.shortcutKey() == InputConstants.KEYCODE_Z && input.hasControlDownWithQuirk()
		) {
			undo()
			return true
		}
		val direction = directionForKey(keyCode)
		if (direction != null) {
			pointerIdle = true
			// Enter now belongs to the board (new game after game over), not to a button focused earlier.
			setFocused(null)
			applyMove(direction)
			return true
		}
		val isEnter = keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER
		// After game over Enter plays again, unless a focused button should get it.
		if (isEnter && game.isOver && focused == null) {
			newGame()
			return true
		}
		return false
	}

	private fun directionForKey(keyCode: Int): Game2048Direction? = when (keyCode) {
		InputConstants.KEY_UP, InputConstants.KEY_W, InputConstants.KEY_NUMPAD8 -> Game2048Direction.UP
		InputConstants.KEY_DOWN, InputConstants.KEY_S, InputConstants.KEY_NUMPAD2 -> Game2048Direction.DOWN
		InputConstants.KEY_LEFT, InputConstants.KEY_A, InputConstants.KEY_NUMPAD4 -> Game2048Direction.LEFT
		InputConstants.KEY_RIGHT, InputConstants.KEY_D, InputConstants.KEY_NUMPAD6 -> Game2048Direction.RIGHT
		else -> null
	}

	private fun trackPointer(mouseX: Int, mouseY: Int) {
		if (mouseX == lastMouseX && mouseY == lastMouseY) return
		lastMouseX = mouseX
		lastMouseY = mouseY
		pointerIdle = false
	}

	/** The move a click or the running swipe would make; null while the keyboard is in charge or the game is over. */
	private fun pointedDirection(mouseX: Int, mouseY: Int): Game2048Direction? = when {
		game.isOver -> null
		pressing -> Game2048Preview.swipeDirection(mouseX - pressX, mouseY - pressY, swipeThreshold())
			?: Game2048Preview.directionAt(grid.left, grid.top, grid.width, pressX, pressY, deadZone())
		pointerIdle -> null
		else -> Game2048Preview.directionAt(grid.left, grid.top, grid.width, mouseX.toDouble(), mouseY.toDouble(), deadZone())
	}

	private fun swipeThreshold(): Double = maxOf(SWIPE_MIN_PIXELS, grid.cellSize * SWIPE_CELL_SHARE)

	private fun deadZone(): Double = grid.cellSize * DEAD_ZONE_CELL_SHARE

	private fun inBoardArea(x: Double, y: Double): Boolean =
		x >= boardLeft && x < boardLeft + boardWidth && y >= boardTop && y < boardTop + boardHeight

	// ── Game state ───────────────────────────────────────────────────────────

	private fun applyMove(direction: Game2048Direction) {
		if (game.isOver) return
		val now = XclipsenMotion.now()
		val before = advanced(now)
		val after = before.move(direction)
		setGame(after)
		if (after === before) {
			motion.bump(direction, now)
			return
		}
		confirmAt = 0L
		motion.onChange(after, now)
		val moved = after.lastEvent as? Game2048Event.Moved
		when {
			after.isOver -> finish()
			moved?.reachedGoal == true -> {
				play(MinigameSounds.Cue.WIN)
				saveBest()
			}
			moved != null && moved.merges.isNotEmpty() -> play(MinigameSounds.Cue.PLACE)
		}
		syncUndo()
	}

	private fun undo() {
		val now = XclipsenMotion.now()
		val before = advanced(now)
		val after = before.undo()
		setGame(after)
		if (after === before) return
		confirmAt = 0L
		overlayDismissed = false
		motion.onChange(after, now)
		syncUndo()
		refreshTexts()
	}

	private fun finish() {
		val previousBest = Game2048Session.bestAtStart
		val newBest = isNewBest()
		saveBest()
		play(if (newBest) MinigameSounds.Cue.WIN else MinigameSounds.Cue.LOSE)
		overSubtitle = Game2048Texts.overSubtitle(game.score, newBest, previousBest)
		overlayDismissed = false
	}

	private fun start(state: Game2048State) {
		Game2048Session.peakScore = 0
		Game2048Session.peakTile = 0
		Game2048Session.bestAtStart = best(Game2048Game.scoreKey(variant))
		setGame(state)
		val now = XclipsenMotion.now()
		motion.onChange(state, now)
		resetInput(now)
	}

	private fun resume(state: Game2048State) {
		setGame(state)
		val now = XclipsenMotion.now()
		motion.show(state, now)
		resetInput(now)
	}

	private fun resetInput(now: Long) {
		confirmAt = 0L
		overlayDismissed = false
		pressing = false
		lastTickAt = now
		syncUndo()
	}

	private fun setGame(state: Game2048State) {
		game = state
		Game2048Session.game = state
		if (state.score > Game2048Session.peakScore) Game2048Session.peakScore = state.score
		if (state.maxTile > Game2048Session.peakTile) Game2048Session.peakTile = state.maxTile
	}

	/** The game with the play time up to [now]; the clock stands still while the window is not focused. */
	private fun advanced(now: Long): Game2048State {
		val state = if (game.isTimerRunning && minecraft.isWindowActive) game.advanceTime(sinceLastTick(now)) else game
		lastTickAt = now
		return state
	}

	/** Time since the last tick, capped so a stalled client does not add a large jump to the clock. */
	private fun sinceLastTick(now: Long): Long = (now - lastTickAt).coerceIn(0L, MAX_TICK_GAP_MILLIS)

	/** Records the best score and biggest tile of this game silently; sounds belong to the moment a game ends. */
	private fun saveBest() {
		savedAt = XclipsenMotion.now()
		val score = Game2048Session.peakScore
		if (score <= 0) return
		controller.recordSoloScore(Game2048Game.ID, Game2048Game.scoreKey(variant), score.toLong(), higherIsBetter = true)
		controller.recordSoloScore(Game2048Game.ID, Game2048Game.tileKey(variant), Game2048Session.peakTile.toLong(), higherIsBetter = true)
	}

	/** Beats an earlier game; the very first game has nothing to beat. */
	private fun isNewBest(): Boolean {
		val before = Game2048Session.bestAtStart ?: return false
		return Game2048Session.peakScore > before
	}

	private fun needsConfirmation(): Boolean = !game.isOver && game.moveCount >= CONFIRM_MIN_MOVES

	private fun isConfirming(now: Long): Boolean = confirmAt > 0L && now - confirmAt < CONFIRM_MILLIS

	// ── Undo button ──────────────────────────────────────────────────────────

	/** Undo sits in the footer in front of SoloGameScreen's right-aligned New game and Hub buttons. */
	private fun layoutUndo() {
		val button = undoButton ?: return
		val box = MinigameUi.window(width, height, MinigameUi.HUB_WIDTH, MinigameUi.MATCH_HEIGHT)
		val step = XclipsenScreenChrome.FOOTER_BUTTON_WIDTH + XclipsenScreenChrome.FOOTER_BUTTON_GAP
		val right = box.right - FOOTER_EDGE - step * 2
		val left = maxOf(right - XclipsenScreenChrome.FOOTER_BUTTON_WIDTH, box.left + FOOTER_EDGE)
		button.setRectangle((right - left).coerceAtLeast(0), XclipsenUiTokens.CONTROL_HEIGHT, left, XclipsenScreenChrome.footerButtonY(box.bottom))
		// In a very narrow window the keys still undo.
		button.visible = right - left >= MIN_UNDO_WIDTH
	}

	private fun syncUndo() {
		undoButton?.active = game.canUndo
	}

	private companion object {
		/** Gaps between tiles (and the frame padding) as a share of the board, like the original's proportions. */
		const val GAP_SHARE = 0.025f
		const val MIN_GAP = 3
		const val MAX_GAP = 6
		const val MIN_CELL = 8
		const val MAX_CELL = 72
		const val BUMP_PIXELS = 3

		/** The tiles a pointed move would slide lean this share of a cell towards the wall. */
		const val LEAN_SHARE = 0.07f
		const val MERGE_GLOW_MIN = 0.12f
		const val MERGE_GLOW_MAX = 0.3f
		const val WALL_MIN_ALPHA = 0.55f
		const val RESULT_OUTLINE_ALPHA = 0.7f

		const val SWIPE_MIN_PIXELS = 8.0
		const val SWIPE_CELL_SHARE = 0.35
		const val DEAD_ZONE_CELL_SHARE = 0.45

		const val GOAL_TITLE_SCALE = 2f
		const val GOAL_POP_FROM = 0.7f
		const val MIN_TEXT_ALPHA = 0.06f

		const val CONFIRM_MIN_MOVES = 20
		const val CONFIRM_MILLIS = 3_000L
		const val MAX_TICK_GAP_MILLIS = 1_000L
		const val AUTOSAVE_MILLIS = 30_000L

		/** SoloGameScreen's footer starts this far from the window's right edge (XclipsenScreenChrome.layoutFooter). */
		const val FOOTER_EDGE = 8
		const val MIN_UNDO_WIDTH = 34
	}
}
