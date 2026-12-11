package de.xclipsen.ircbridge.automation.island

import java.util.Random

/**
 * Hypixel's player transfer cooldown: for about three seconds after every world or server change a `/warp` fails. The
 * island travel ([IslandTravel]) asks [remainingMs] before each warp and waits until the cooldown (plus a small random
 * margin drawn per world change, so the warps do not leave on a fixed beat) has run out. Pure timing; the caller passes
 * the clock.
 */
internal class TransferCooldown(private val random: Random = Random()) {
	private var readyAtMs = 0L

	/** A world change (or a warp the server turned down) at [nowMs] starts the cooldown again. */
	fun start(nowMs: Long) {
		readyAtMs = nowMs + COOLDOWN_MS + MARGIN_MIN_MS + random.nextInt(MARGIN_SPREAD_MS + 1)
	}

	/** Milliseconds until a warp may be sent, 0 when it may go now. */
	fun remainingMs(nowMs: Long): Long = (readyAtMs - nowMs).coerceAtLeast(0L)

	fun reset() {
		readyAtMs = 0L
	}

	companion object {
		/** Hypixel's transfer cooldown (SkyHanni's TransferCooldown waits the same 3 s). */
		const val COOLDOWN_MS = 3_000L
		/** Random margin on top: 0.25–0.85 s. */
		const val MARGIN_MIN_MS = 250L
		const val MARGIN_SPREAD_MS = 600
	}
}
