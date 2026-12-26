package de.xclipsen.ircbridge.automation.travel

/**
 * How long the air of a body under water lasts (pure, unit-tested): by how the player's air value really falls, so Respiration,
 * Water Breathing, a Conduit and whatever the server does by itself all count without being known by name.
 */
internal class AirGauge {
	/** Ticks until the air is used up with the eyes under water from now on. */
	var ticks = Double.MAX_VALUE
		private set

	private val values = IntArray(WINDOW)
	private var count = 0

	/** Every tick: the air [value] as the server last told it (300 is full) and whether the eyes are under water. */
	fun sample(value: Int, eyesUnder: Boolean) {
		if (!eyesUnder) count = 0
		val before = values[count % WINDOW]
		values[count % WINDOW] = value
		// Without the measurement it falls by one a tick, as in vanilla without any help.
		val rate = if (count < WINDOW) 1.0 else (before - value + 1).coerceAtLeast(1) / WINDOW.toDouble()
		count++
		ticks = value.coerceAtLeast(0) / rate
	}

	private companion object {
		/** The last two seconds count: help that ends is noticed as soon as that. */
		const val WINDOW = 40
	}
}
