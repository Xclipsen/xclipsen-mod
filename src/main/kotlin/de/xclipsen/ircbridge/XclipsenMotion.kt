package de.xclipsen.ircbridge

import kotlin.math.PI
import kotlin.math.cos

/**
 * The shared animation helper: standard durations, clock-based progress and easing curves. Features never
 * interpolate with their own timers; they store a start time (e.g. when a snapshot changed) and derive every
 * frame's state from [progress] and an easing function, so animations stay frame-rate independent and cheap.
 * Everything here is pure (no Minecraft classes) and allocation-free.
 */
object XclipsenMotion {
	/** Hover and press feedback. */
	const val FAST_MILLIS = 120L

	/** Pieces appearing, panels sliding, most state changes. */
	const val STANDARD_MILLIS = 220L

	/** Larger reveals, e.g. a result banner. */
	const val SLOW_MILLIS = 400L

	/** One full cycle of a highlight [pulse]. */
	const val PULSE_PERIOD_MILLIS = 1_200L

	/** Wall-clock time used for every animation, the same clock as match deadlines. */
	fun now(): Long = System.currentTimeMillis()

	/**
	 * Linear progress in 0..1 of an animation that started at [startMillis]. A start of 0 or less means
	 * "never started" and counts as finished, so callers can keep `0L` as the idle value.
	 */
	fun progress(startMillis: Long, durationMillis: Long, nowMillis: Long = now()): Float {
		if (startMillis <= 0L || durationMillis <= 0L) return 1f
		val elapsed = nowMillis - startMillis
		return when {
			elapsed <= 0L -> 0f
			elapsed >= durationMillis -> 1f
			else -> elapsed.toFloat() / durationMillis
		}
	}

	fun isRunning(startMillis: Long, durationMillis: Long, nowMillis: Long = now()): Boolean =
		progress(startMillis, durationMillis, nowMillis) < 1f

	fun easeOutCubic(t: Float): Float {
		val inverse = 1f - t.coerceIn(0f, 1f)
		return 1f - inverse * inverse * inverse
	}

	fun easeInOutQuad(t: Float): Float {
		val x = t.coerceIn(0f, 1f)
		return if (x < 0.5f) 2f * x * x else 1f - (-2f * x + 2f).let { it * it } / 2f
	}

	/** Overshoots slightly (about 10 %) before settling at 1; good for pieces popping in. */
	fun easeOutBack(t: Float): Float {
		val x = t.coerceIn(0f, 1f) - 1f
		return 1f + BACK_C3 * x * x * x + BACK_C1 * x * x
	}

	/** A smooth 0 → 1 → 0 wave with [periodMillis], for gently pulsing highlights. */
	fun pulse(nowMillis: Long = now(), periodMillis: Long = PULSE_PERIOD_MILLIS): Float {
		if (periodMillis <= 0L) return 1f
		val phase = Math.floorMod(nowMillis, periodMillis).toDouble() / periodMillis
		return ((1.0 - cos(phase * 2.0 * PI)) / 2.0).toFloat()
	}

	/** Which of [count] steps is active at [nowMillis] when each lasts [stepMillis], e.g. for "Thinking…" dots. */
	fun step(nowMillis: Long, stepMillis: Long, count: Int): Int {
		if (stepMillis <= 0L || count <= 0) return 0
		return Math.floorMod(nowMillis / stepMillis, count.toLong()).toInt()
	}

	fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

	fun lerp(from: Int, to: Int, t: Float): Int = from + Math.round((to - from) * t)

	/** Interpolates every ARGB channel, including alpha. */
	fun lerpColor(from: Int, to: Int, t: Float): Int {
		val x = t.coerceIn(0f, 1f)
		val alpha = lerp(from ushr 24 and 0xFF, to ushr 24 and 0xFF, x)
		val red = lerp(from ushr 16 and 0xFF, to ushr 16 and 0xFF, x)
		val green = lerp(from ushr 8 and 0xFF, to ushr 8 and 0xFF, x)
		val blue = lerp(from and 0xFF, to and 0xFF, x)
		return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
	}

	/** [color] with its alpha multiplied by [factor] (0..1), e.g. to fade a piece in. */
	fun fade(color: Int, factor: Float): Int {
		val alpha = Math.round((color ushr 24 and 0xFF) * factor.coerceIn(0f, 1f))
		return (alpha shl 24) or (color and 0xFFFFFF)
	}

	private const val BACK_C1 = 1.70158f
	private const val BACK_C3 = BACK_C1 + 1f
}

/**
 * One animation keyed by its target, e.g. the hovered row or the switch toggled last: the Nebula screens keep one slot
 * per kind instead of their own start-time fields. A start of 0 (animations off) counts as finished, so [amount] is then
 * 1 for the target at once. Allocation-free; targets are compared with `equals`.
 */
class XclipsenMotionSlot(private val durationMillis: Long) {
	var target: Any? = null
		private set
	private var start = 0L

	/** Restarts the animation for [target]; [animate] false (animations off) makes it finish at once. */
	fun start(target: Any?, animate: Boolean) {
		this.target = target
		start = if (animate) XclipsenMotion.now() else 0L
	}

	/** Hover-style: restarts only when the target changed. */
	fun track(target: Any?, animate: Boolean) {
		if (target !== this.target) start(target, animate)
	}

	fun clear() {
		target = null
		start = 0L
	}

	/** The eased progress (0..1) for [target]; 0 for any other target. */
	fun amount(target: Any): Float {
		if (target != this.target) return 0f
		return XclipsenMotion.easeOutCubic(XclipsenMotion.progress(start, durationMillis))
	}

	fun isRunning(target: Any): Boolean = target == this.target && XclipsenMotion.isRunning(start, durationMillis)

	/** The knob position of a switch (0 off, 1 on), sliding while [target] is the slot's running target. */
	fun knob(target: Any, on: Boolean): Float {
		val end = if (on) 1f else 0f
		if (!isRunning(target)) return end
		val progress = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(start, durationMillis))
		return if (on) progress else 1f - progress
	}
}
