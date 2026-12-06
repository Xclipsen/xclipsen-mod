package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Event
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Slide
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State

/**
 * Start times of the 2048 animations, set once per state change so rendering only reads progress values. A move
 * slides every tile, then merged tiles pop and the new tile grows in; an undo slides the tiles back while the
 * spawned tile shrinks away. A refused move bumps the board, the first 2048 shows a short banner, and the
 * game-over veil waits until the last tile has landed. A new event cuts the running one short, so held keys stay
 * responsive.
 */
internal class Game2048Motion(cells: Int) {
	/** The event being animated; null after a resume, which shows the board as it is. */
	var event: Game2048Event? = null
		private set

	/** When the game-over veil starts fading in; 0 while the game runs. */
	var overAt: Long = 0L
		private set

	/** Direction of the refused move the board bumps towards; meaningful while [bumpProgress] runs. */
	var bumpDirection: Game2048Direction = Game2048Direction.LEFT
		private set

	private var eventAt = 0L
	private var bumpAt = 0L
	private var goalAt = 0L
	private val popAt = LongArray(cells)
	private val appearAt = LongArray(cells)

	/** Per slide of [event]: the second tile of a merging pair, drawn above its partner while they meet. */
	private val upperSlide = BooleanArray(cells)

	/** Whether [event] merged anything, i.e. whether any slide is drawn in the upper layer. */
	var hasUpperSlides: Boolean = false
		private set

	/** Shows [game] without animation, e.g. a game resumed from the session. */
	fun show(game: Game2048State, now: Long) {
		clear()
		overAt = if (game.isOver) now else 0L
	}

	/** Schedules the animations of [game]'s latest event, which happened at [now]. */
	fun onChange(game: Game2048State, now: Long) {
		clear()
		val change = game.lastEvent
		event = change
		eventAt = now
		when (change) {
			is Game2048Event.Started -> change.spawns.forEachIndexed { order, spawn -> appearAt[spawn.index] = now + order * SPAWN_STAGGER_MILLIS }
			is Game2048Event.Moved -> {
				val landed = now + SLIDE_MILLIS
				for (merge in change.merges) popAt[merge.index] = landed
				appearAt[change.spawn.index] = landed
				markUpperSlides(change.slides)
				if (change.reachedGoal) goalAt = landed
				if (game.isOver) overAt = landed + XclipsenMotion.STANDARD_MILLIS + OVER_PAUSE_MILLIS
			}
			is Game2048Event.Undone -> markUpperSlides(change.move.slides)
		}
	}

	/** A refused move towards [direction]. */
	fun bump(direction: Game2048Direction, now: Long) {
		bumpDirection = direction
		bumpAt = now
	}

	/** 0..1 through the slide of a move or an undo; 1 when no slide runs. */
	fun slideProgress(now: Long): Float = when (event) {
		is Game2048Event.Moved, is Game2048Event.Undone -> XclipsenMotion.progress(eventAt, SLIDE_MILLIS, now)
		else -> 1f
	}

	fun isUpperSlide(slide: Int): Boolean = upperSlide.getOrElse(slide) { false }

	/** Size factor of the settled tile on [index]: growing in after a spawn, briefly swelling after a merge. */
	fun tileScale(index: Int, now: Long): Float {
		val appear = XclipsenMotion.progress(appearAt[index], XclipsenMotion.STANDARD_MILLIS, now)
		if (appear <= 0f) return 0f
		if (appear < 1f) return XclipsenMotion.easeOutBack(appear).coerceAtLeast(0f)
		return 1f + POP_GROWTH * swell(popAt[index], POP_MILLIS, now)
	}

	fun tileAlpha(index: Int, now: Long): Float =
		XclipsenMotion.easeOutCubic(XclipsenMotion.progress(appearAt[index], XclipsenMotion.STANDARD_MILLIS, now))

	/** 0 → 1 → 0 over a bump: how far the board leans towards [bumpDirection]. */
	fun bumpProgress(now: Long): Float = swell(bumpAt, BUMP_MILLIS, now)

	/** Opacity of the "2048!" banner: fades in after the merge, holds, then fades out on its own. */
	fun goalAlpha(now: Long): Float {
		if (goalAt <= 0L || now < goalAt || now >= goalAt + GOAL_BANNER_MILLIS) return 0f
		val fadeIn = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(goalAt, XclipsenMotion.STANDARD_MILLIS, now))
		val fadeOut = 1f - XclipsenMotion.progress(goalAt + GOAL_BANNER_MILLIS - XclipsenMotion.SLOW_MILLIS, XclipsenMotion.SLOW_MILLIS, now)
		return minOf(fadeIn, fadeOut)
	}

	/** 0..1 of the banner title's pop-in. */
	fun goalPop(now: Long): Float = XclipsenMotion.progress(goalAt, XclipsenMotion.STANDARD_MILLIS, now)

	private fun clear() {
		event = null
		eventAt = 0L
		bumpAt = 0L
		goalAt = 0L
		overAt = 0L
		popAt.fill(0L)
		appearAt.fill(0L)
		upperSlide.fill(false)
		hasUpperSlides = false
	}

	/** Both tiles of a merge slide onto the same cell; the one listed second is drawn on top of its partner. */
	private fun markUpperSlides(slides: List<Game2048Slide>) {
		for (k in slides.indices) {
			if (k >= upperSlide.size || !slides[k].merged) continue
			for (j in 0 until k) {
				if (slides[j].merged && slides[j].to == slides[k].to) {
					upperSlide[k] = true
					hasUpperSlides = true
					break
				}
			}
		}
	}

	/** One period of the shared pulse wave from [startMillis]: a smooth 0 → 1 → 0 swell, 0 before and after it. */
	private fun swell(startMillis: Long, durationMillis: Long, now: Long): Float =
		if (now >= startMillis && XclipsenMotion.isRunning(startMillis, durationMillis, now)) XclipsenMotion.pulse(now - startMillis, durationMillis) else 0f

	companion object {
		/** Tiles travel fast, as in the original game, so quick key presses never feel delayed. */
		const val SLIDE_MILLIS = XclipsenMotion.FAST_MILLIS
		const val POP_MILLIS = XclipsenMotion.STANDARD_MILLIS
		const val BUMP_MILLIS = XclipsenMotion.STANDARD_MILLIS
		const val SPAWN_STAGGER_MILLIS = 70L
		const val OVER_PAUSE_MILLIS = 250L
		const val GOAL_BANNER_MILLIS = 2_200L

		/** A merged tile swells by this share of its size at the peak of its pop. */
		const val POP_GROWTH = 0.12f
	}
}
