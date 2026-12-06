package de.xclipsen.ircbridge.minigame.games.snake

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStep
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.SoloGameScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import kotlin.random.Random

/**
 * The Snake screen. Arrow keys or WASD steer (the first one starts the run), Space or P pause, Enter starts or
 * resumes and, after a game, begins the next one; N always starts over. A click on the field starts, resumes or
 * restarts too.
 *
 * Time passes on the [XclipsenMotion] clock every frame and every tick, so the snake glides at an even speed
 * whatever the frame rate (client ticks alone would make it stutter between 50 ms steps). The run pauses when the
 * window loses focus or the screen closes, and an unfinished run survives closing the screen ([SnakeSession]).
 * The apples of a run count for the best score even when it is abandoned (N, New game) or the client quits.
 */
internal class SnakeScreen(parent: Screen?, controller: MinigameController) : SoloGameScreen(parent, controller, SnakeGame) {
	private val variant = SnakeVariant.DEFAULT
	private val painter = SnakePainter()
	private val sidebar = SnakeSidebar()
	private val motion = SnakeMotion()
	private lateinit var game: SnakeState
	private var resumeChecked = false
	private var clockAt = 0L
	private var newBest = false
	private var previousBest: Long? = null
	private var overlayTitle = ""
	private var overlaySubtitle = ""

	/** Space, Enter or P while it is still held down: its key repeat must not flip the pause on and off. */
	private var heldKey = NO_KEY

	// ── SoloGameScreen hooks ─────────────────────────────────────────────────

	override fun newGame() {
		if (!resumeChecked) {
			resumeChecked = true
			val saved = SnakeSession.game
			if (saved != null && !saved.isOver && saved.board == variant.board) {
				start(saved.pause())
				return
			}
		} else if (!game.isOver) {
			saveBest()
		}
		SnakeSession.bestAtStart = best(variant.id)
		start(SnakeState.create(variant, Random.Default))
	}

	override fun layoutBoard(left: Int, top: Int, width: Int, height: Int) {
		painter.layout(left, top, width, height, game.board)
		sidebar.layout(font, left, top, left + width, top + height, painter.grid)
	}

	override fun tickGame() = advanceClock()

	override fun subtitleText(): String = SnakeTexts.subtitle(game)

	override fun scoreValue(): String = game.score.toString()

	/** Includes the running game, so BEST climbs with the score once the record is broken. */
	override fun bestValue(): String {
		val best = maxOf(best(variant.id) ?: 0L, game.score.toLong())
		return if (best > 0L) best.toString() else "—"
	}

	override fun timerValue(): String = SnakeTexts.time(game.elapsedMillis)

	override fun statusText(): String = SnakeTexts.status(game, newBest, previousBest)

	override fun removed() {
		if (::game.isInitialized) {
			setGame(game.pause())
			saveBest()
		}
		super.removed()
	}

	// ── Rendering ────────────────────────────────────────────────────────────

	override fun renderBoard(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
		advanceClock()
		val now = XclipsenMotion.now()
		val pulse = XclipsenMotion.pulse(now)
		val endMix = motion.endMix(now)
		val progress = game.stepProgress()
		val foodScale = motion.foodScale(now)
		painter.prepare(minecraft.window.guiScale)
		painter.drawField(context)
		when {
			game.isWon -> painter.drawFieldOutline(context, XclipsenMotion.fade(SnakeGame.GOLD_COLOR, XclipsenMotion.lerp(WIN_OUTLINE_MIN_ALPHA, 1f, pulse)))
			game.isLost -> painter.drawFieldOutline(context, XclipsenMotion.fade(SnakeGame.CRASH_COLOR, LOST_OUTLINE_ALPHA * endMix))
		}
		painter.drawFoodGlow(context, game.food, foodScale, pulse)
		painter.drawApple(context, game.food, foodScale)
		drawEatenApple(context, progress)
		// Items draw above every fill of their stratum: the snake and the texts go one stratum up, so the head
		// covers the apple it swallows and the start hint covers an apple below it.
		context.nextStratum()
		drawSnake(context, progress, endMix, pulse, now)
		if (game.isLost) painter.drawCrash(context, game, endMix * XclipsenMotion.lerp(CRASH_MIN_ALPHA, 1f, pulse))
		sidebar.render(context, font, game)
		painter.drawBanner(context, font, motion.levelUpText, motion.levelUpScale(now), motion.levelUpAlpha(now))
		if (game.status == SnakeStatus.READY) painter.drawHint(context, font, SnakeTexts.READY_HINT, XclipsenMotion.lerp(HINT_MIN_ALPHA, 1f, pulse))
		drawVeil(context, now)
	}

	private fun drawSnake(context: GuiGraphicsExtractor, progress: Float, endMix: Float, pulse: Float, now: Long) {
		val tint = if (game.isWon) SnakeGame.GOLD_COLOR else SnakeGame.DEAD_COLOR
		val tintAmount = when {
			game.isWon -> endMix * XclipsenMotion.lerp(GOLD_MIN_MIX, GOLD_MAX_MIX, pulse)
			game.isLost -> endMix * DEAD_MIX
			else -> 0f
		}
		val headTintAmount = if (game.isLost) endMix * HEAD_CRASH_MIX else 0f
		val eyes = when {
			game.isLost -> SnakePainter.Eyes.CROSSED
			XclipsenMotion.step(now, BLINK_MILLIS, BLINK_CYCLE) == 0 -> SnakePainter.Eyes.BLINK
			else -> SnakePainter.Eyes.OPEN
		}
		painter.drawSnake(context, game, progress, tint, tintAmount, SnakeGame.CRASH_COLOR, headTintAmount, eyes)
	}

	/** The apple just eaten shrinks away while the head glides into its cell. */
	private fun drawEatenApple(context: GuiGraphicsExtractor, progress: Float) {
		val step = game.lastStep ?: return
		if (!step.ate || progress >= 1f || game.isOver) return
		painter.drawApple(context, step.to, 1f - (progress / EAT_SHARE).coerceAtMost(1f))
	}

	/** The pause veil, or the result veil a moment after the game ended. Both go above the apple item. */
	private fun drawVeil(context: GuiGraphicsExtractor, now: Long) {
		if (game.status == SnakeStatus.PAUSED) {
			context.nextStratum()
			drawOverlay(context, SnakeTexts.PAUSED_TITLE, SnakeTexts.PAUSED_SUBTITLE, motion.pausedAt)
			return
		}
		if (!game.isOver || !motion.overlayVisible(now)) return
		context.nextStratum()
		drawOverlay(context, overlayTitle, overlaySubtitle, motion.overlayAt)
		if (motion.canRestart(now)) {
			val fade = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(motion.overlayAt, XclipsenMotion.STANDARD_MILLIS, now))
			val y = boardTop + boardHeight / 2 + XclipsenUiTokens.SPACING_XS * 2 + font.lineHeight
			context.centeredText(font, SnakeTexts.RESTART_HINT, boardLeft + boardWidth / 2, y, XclipsenMotion.fade(BoardPainter.HINT_TEXT, fade))
		}
	}

	// ── Input ────────────────────────────────────────────────────────────────

	override fun boardKeyPressed(keyCode: Int, input: KeyEvent): Boolean {
		val direction = directionFor(keyCode)
		if (direction != null) {
			// Arrow keys belong to the snake, never to widget focus.
			setFocused(null)
			advanceClock()
			if (!game.isOver) setGame(game.turn(direction))
			return true
		}
		val confirmKey = keyCode == InputConstants.KEY_SPACE || keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER
		if (!confirmKey && keyCode != InputConstants.KEY_P) return false
		if (confirmKey && buttonFocusedByKeyboard()) return false
		// A held key repeats; only its first press counts.
		if (keyCode == heldKey) return true
		heldKey = keyCode
		when (keyCode) {
			InputConstants.KEY_P -> {
				advanceClock()
				setGame(game.togglePause())
			}
			InputConstants.KEY_SPACE -> confirm(pauseWhenRunning = true)
			else -> confirm(pauseWhenRunning = false)
		}
		return true
	}

	override fun keyReleased(input: KeyEvent): Boolean {
		if (input.key() == heldKey) heldKey = NO_KEY
		return super.keyReleased(input)
	}

	override fun boardClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
		if (button != InputConstants.MOUSE_BUTTON_LEFT || !inBoardArea(mouseX, mouseY)) return false
		if (game.status == SnakeStatus.RUNNING) return false
		confirm(pauseWhenRunning = false)
		return true
	}

	/**
	 * Space and Enter still press a button reached with Tab. A button keeps the focus after a mouse click too (e.g.
	 * "New game"); then the keys belong to the snake.
	 */
	private fun buttonFocusedByKeyboard(): Boolean = focused != null && minecraft.lastInputType.isKeyboard

	/** Space, Enter or a click: start or resume, pause (Space only) or begin the next game once this one is over. */
	private fun confirm(pauseWhenRunning: Boolean) {
		setFocused(null)
		advanceClock()
		when (game.status) {
			SnakeStatus.READY, SnakeStatus.PAUSED -> setGame(game.start())
			SnakeStatus.RUNNING -> if (pauseWhenRunning) setGame(game.pause())
			SnakeStatus.LOST, SnakeStatus.WON -> if (motion.canRestart(XclipsenMotion.now())) {
				newGame()
				refreshTexts()
			}
		}
	}

	private fun directionFor(keyCode: Int): SnakeDirection? = when (keyCode) {
		InputConstants.KEY_UP, InputConstants.KEY_W, InputConstants.KEY_NUMPAD8 -> SnakeDirection.UP
		InputConstants.KEY_DOWN, InputConstants.KEY_S, InputConstants.KEY_NUMPAD2 -> SnakeDirection.DOWN
		InputConstants.KEY_LEFT, InputConstants.KEY_A, InputConstants.KEY_NUMPAD4 -> SnakeDirection.LEFT
		InputConstants.KEY_RIGHT, InputConstants.KEY_D, InputConstants.KEY_NUMPAD6 -> SnakeDirection.RIGHT
		else -> null
	}

	// ── State ────────────────────────────────────────────────────────────────

	/** Lets the real time since the last call pass in the game, or pauses it while the window has no focus. */
	private fun advanceClock() {
		val now = XclipsenMotion.now()
		// Capped, so a stalled client slows the snake down instead of jumping it ahead unseen.
		val delta = (now - clockAt).coerceIn(0L, MAX_CLOCK_GAP_MILLIS)
		clockAt = now
		if (game.status != SnakeStatus.RUNNING) return
		setGame(if (minecraft.isWindowActive) game.advance(delta) else game.pause())
	}

	private fun start(state: SnakeState) {
		game = state
		SnakeSession.game = state
		clockAt = XclipsenMotion.now()
		motion.reset(clockAt, paused = state.status == SnakeStatus.PAUSED)
		newBest = false
		previousBest = null
		overlayTitle = ""
		overlaySubtitle = ""
	}

	/** Takes over the next game state and starts the sounds and effects of what changed. */
	private fun setGame(next: SnakeState) {
		if (next === game) return
		val before = game
		game = next
		SnakeSession.game = next
		val now = XclipsenMotion.now()
		val step = next.lastStep
		if (step != null && next.stepCount != before.stepCount) onStep(step, now)
		if (next.status != before.status) onStatusChanged(next.status, now)
	}

	private fun onStep(step: SnakeStep, now: Long) {
		motion.onStep(step, game.level, now)
		when {
			step.levelUp -> play(MinigameSounds.Cue.TURN)
			step.ate -> play(MinigameSounds.Cue.PLACE)
		}
		if (step.ate) refreshTexts()
	}

	private fun onStatusChanged(status: SnakeStatus, now: Long) {
		when (status) {
			SnakeStatus.PAUSED -> motion.onPaused(now)
			SnakeStatus.LOST, SnakeStatus.WON -> finish(now)
			SnakeStatus.READY, SnakeStatus.RUNNING -> Unit
		}
		refreshTexts()
	}

	private fun finish(now: Long) {
		motion.onEnded(now)
		// Compared with the best before this run: closing the screen may already have saved part of it.
		previousBest = SnakeSession.bestAtStart
		newBest = game.score > (previousBest ?: 0L)
		saveBest()
		play(if (newBest || game.isWon) MinigameSounds.Cue.WIN else MinigameSounds.Cue.LOSE)
		overlayTitle = SnakeTexts.overlayTitle(game)
		overlaySubtitle = SnakeTexts.overlaySubtitle(game, newBest, previousBest)
		SnakeSession.game = null
	}

	/** Records the apples of this run silently (a run without any is not worth a best); sounds belong to its end. */
	private fun saveBest() {
		if (game.score > 0) controller.recordSoloScore(SnakeGame.ID, variant.id, game.score.toLong(), higherIsBetter = true)
	}

	private fun inBoardArea(x: Double, y: Double): Boolean =
		x >= boardLeft && x < boardLeft + boardWidth && y >= boardTop && y < boardTop + boardHeight

	private companion object {
		const val MAX_CLOCK_GAP_MILLIS = 250L
		const val NO_KEY = -1

		/** The eaten apple is gone once the head has covered this share of the way into its cell. */
		const val EAT_SHARE = 0.55f

		/** Eyes close for [BLINK_MILLIS] once every [BLINK_CYCLE] such slots (about every 3.5 s). */
		const val BLINK_MILLIS = 140L
		const val BLINK_CYCLE = 25

		const val HINT_MIN_ALPHA = 0.65f
		const val DEAD_MIX = 0.75f
		const val HEAD_CRASH_MIX = 0.6f
		const val GOLD_MIN_MIX = 0.15f
		const val GOLD_MAX_MIX = 0.55f
		const val CRASH_MIN_ALPHA = 0.55f
		const val WIN_OUTLINE_MIN_ALPHA = 0.4f
		const val LOST_OUTLINE_ALPHA = 0.5f
	}
}
