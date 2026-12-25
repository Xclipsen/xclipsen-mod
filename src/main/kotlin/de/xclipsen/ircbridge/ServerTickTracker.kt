package de.xclipsen.ircbridge

import java.util.concurrent.atomic.AtomicLong

object ServerTickTracker {
	private val serverTickCounter = AtomicLong()

	fun onServerTick() {
		serverTickCounter.incrementAndGet()
	}

	fun currentTickCount(): Long = serverTickCounter.get()

	fun reset() {
		serverTickCounter.set(0L)
		samples = 0
		clientTicks = 0
	}

	// One look a second at the counter over the last ten seconds, for [tps]; client thread.
	private const val SAMPLES = 10
	private const val SAMPLE_TICKS = 20
	private const val MIN_SECONDS = 2.0
	private val sampleCounts = LongArray(SAMPLES)
	private val sampleNanos = LongArray(SAMPLES)
	private var samples = 0
	private var clientTicks = 0

	/** End of every client tick. */
	fun onClientTick(nowNanos: Long = System.nanoTime()) {
		if (clientTicks++ % SAMPLE_TICKS != 0) return
		val index = samples++ % SAMPLES
		sampleCounts[index] = currentTickCount()
		sampleNanos[index] = nowNanos
	}

	/**
	 * Server ticks per second over the last seconds, counted by the ping packet Hypixel sends every tick; null in the
	 * first seconds and on a server without such packets. Client thread.
	 */
	fun tps(nowNanos: Long = System.nanoTime()): Double? {
		if (samples == 0) return null
		val oldest = if (samples < SAMPLES) 0 else samples % SAMPLES
		return tps(currentTickCount() - sampleCounts[oldest], (nowNanos - sampleNanos[oldest]) / 1.0E9)
	}

	/** [ticks] counted over [seconds]; null when too short, or so few that the server does not send one per tick. */
	fun tps(ticks: Long, seconds: Double): Double? = if (seconds < MIN_SECONDS || ticks < seconds) null else ticks / seconds
}
