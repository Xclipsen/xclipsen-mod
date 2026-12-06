package de.xclipsen.ircbridge.minigame.client

import kotlin.math.abs
import kotlin.random.Random

/**
 * Exponential reconnect delays (1 s, 2 s, 4 s … capped at 30 s). The ±[jitter] spread keeps many clients from
 * retrying in lockstep after a backend restart. Not thread-safe; owned by the long-poll thread.
 */
class ReconnectBackoff(
	private val initialMillis: Long = 1_000L,
	private val maxMillis: Long = 30_000L,
	private val jitter: Double = 0.2,
	private val random: Random = Random.Default,
) {
	init {
		require(initialMillis in 1..maxMillis) { "initialMillis must be in 1..maxMillis" }
		require(jitter in 0.0..1.0) { "jitter must be in 0..1" }
	}

	var failures: Int = 0
		private set

	fun nextDelayMillis(): Long {
		val exponent = failures.coerceAtMost(MAX_EXPONENT)
		failures++
		val base = (initialMillis shl exponent).coerceAtMost(maxMillis)
		val spread = (base * jitter * (random.nextDouble() * 2.0 - 1.0)).toLong()
		return (base + spread).coerceIn(1L, maxMillis)
	}

	fun reset() {
		failures = 0
	}

	private companion object {
		/** 2^20 seconds is far beyond any cap; also keeps the shift from overflowing. */
		const val MAX_EXPONENT = 20
	}
}

/**
 * Estimates the offset between the backend clock and the local clock from responses that carry `serverTime`,
 * so turn deadlines can be shown on the local clock. Thread-safe.
 */
class ServerClock(private val localClock: () -> Long = System::currentTimeMillis) {
	private var offset = 0L
	private var samples = 0
	private var minRoundTrip = Long.MAX_VALUE

	/** Offset (server minus local) in milliseconds; 0 until the first sample. */
	@Synchronized
	fun offsetMillis(): Long = offset

	@Synchronized
	fun hasSamples(): Boolean = samples > 0

	/** A short request/response exchange: the server time belongs to the midpoint of the round trip. */
	@Synchronized
	fun recordExchange(serverTime: Long, sentAtMillis: Long, receivedAtMillis: Long) {
		val roundTrip = receivedAtMillis - sentAtMillis
		if (serverTime <= 0L || roundTrip < 0L) return
		if (roundTrip > MAX_EXCHANGE_ROUND_TRIP_MILLIS) {
			recordArrivalLocked(serverTime, receivedAtMillis)
			return
		}
		minRoundTrip = minOf(minRoundTrip, roundTrip)
		accept(serverTime - (sentAtMillis + receivedAtMillis) / 2)
	}

	/**
	 * A response whose request may have waited on the server (long poll): the server time was taken right before
	 * answering, so it belongs to the arrival minus half of the best known round trip.
	 */
	@Synchronized
	fun recordArrival(serverTime: Long, receivedAtMillis: Long) {
		if (serverTime <= 0L) return
		recordArrivalLocked(serverTime, receivedAtMillis)
	}

	/** Converts a server timestamp to the local clock. */
	fun toLocal(serverMillis: Long): Long = serverMillis - offsetMillis()

	fun serverNow(): Long = localClock() + offsetMillis()

	private fun recordArrivalLocked(serverTime: Long, receivedAtMillis: Long) {
		val halfRoundTrip = if (minRoundTrip == Long.MAX_VALUE) 0L else minRoundTrip / 2
		accept(serverTime - (receivedAtMillis - halfRoundTrip))
	}

	private fun accept(sample: Long) {
		// A big jump means the local clock was changed or the backend moved: re-anchor instead of drifting slowly.
		offset = if (samples == 0 || abs(sample - offset) > REANCHOR_THRESHOLD_MILLIS) sample else offset + (sample - offset) / SMOOTHING
		samples++
	}

	private companion object {
		const val MAX_EXCHANGE_ROUND_TRIP_MILLIS = 5_000L
		const val REANCHOR_THRESHOLD_MILLIS = 10_000L
		const val SMOOTHING = 4L
	}
}
