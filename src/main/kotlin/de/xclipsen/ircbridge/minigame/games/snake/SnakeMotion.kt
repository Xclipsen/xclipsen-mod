package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStep

/**
 * Start times of the Snake screen's short effects, all on the [XclipsenMotion] clock (0 = idle): the apple popping
 * in, the "Faster!" label, the crash or win and the pause veil. The snake's own sliding comes from the game
 * ([de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState.stepProgress]), not from here.
 */
internal class SnakeMotion {
	var foodAt = 0L
		private set
	var levelUpAt = 0L
		private set
	var levelUpText = ""
		private set
	var endedAt = 0L
		private set
	var pausedAt = 0L
		private set

	fun reset(now: Long, paused: Boolean) {
		foodAt = now
		levelUpAt = 0L
		endedAt = 0L
		pausedAt = if (paused) now else 0L
	}

	fun onStep(step: SnakeStep, level: Int, now: Long) {
		if (step.spawnedFood >= 0) foodAt = now
		if (step.levelUp) {
			levelUpAt = now
			levelUpText = SnakeTexts.levelUp(level)
		}
	}

	fun onPaused(now: Long) {
		pausedAt = now
	}

	fun onEnded(now: Long) {
		endedAt = now
		levelUpAt = 0L
	}

	/** Scale of the current apple: it pops in with a slight overshoot after it spawned. */
	fun foodScale(now: Long): Float {
		val progress = XclipsenMotion.progress(foodAt, XclipsenMotion.STANDARD_MILLIS, now)
		return if (progress >= 1f) 1f else XclipsenMotion.easeOutBack(progress).coerceAtLeast(0f)
	}

	/** Opacity of the "Faster!" label: quick fade in, a short hold, then a slow fade out. */
	fun levelUpAlpha(now: Long): Float {
		if (levelUpAt <= 0L) return 0f
		val appear = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(levelUpAt, XclipsenMotion.FAST_MILLIS, now))
		val vanish = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(levelUpAt + LEVEL_UP_HOLD_MILLIS, XclipsenMotion.SLOW_MILLIS, now))
		return appear * (1f - vanish)
	}

	fun levelUpScale(now: Long): Float =
		XclipsenMotion.lerp(LABEL_POP_START, 1f, XclipsenMotion.easeOutBack(XclipsenMotion.progress(levelUpAt, XclipsenMotion.STANDARD_MILLIS, now)))

	/** 0 → 1 as the crashed snake greys out (or the winning one starts to shimmer). */
	fun endMix(now: Long): Float =
		if (endedAt <= 0L) 0f else XclipsenMotion.easeOutCubic(XclipsenMotion.progress(endedAt, XclipsenMotion.SLOW_MILLIS, now))

	/** When the result veil starts; it waits a moment so the crash itself is seen first. */
	val overlayAt: Long get() = if (endedAt <= 0L) 0L else endedAt + OVERLAY_DELAY_MILLIS

	fun overlayVisible(now: Long): Boolean = endedAt > 0L && now >= overlayAt

	/** Keys or clicks that were meant for the snake right before it crashed must not start the next game at once. */
	fun canRestart(now: Long): Boolean = endedAt <= 0L || now - endedAt >= RESTART_GUARD_MILLIS

	private companion object {
		const val LEVEL_UP_HOLD_MILLIS = 700L
		const val OVERLAY_DELAY_MILLIS = 450L
		const val RESTART_GUARD_MILLIS = 600L
		const val LABEL_POP_START = 0.7f
	}
}
