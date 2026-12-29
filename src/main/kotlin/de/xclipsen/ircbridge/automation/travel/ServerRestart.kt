package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.LocationTracker
import net.minecraft.ChatFormatting

/**
 * Whether Hypixel announced a restart of this server, by its chat line or the sidebar's countdown: the world change after it
 * is everyone being taken off the server, no reason for an alarm. The client feeds one for all bots ([WarpWatch.restart]), also
 * while none runs; the miners' way back has its own. Pure.
 */
internal class ServerRestart(
	/** Seconds left on the sidebar's countdown, negative without one. */
	private val closingSeconds: () -> Int = { LocationTracker.serverClosingSeconds },
	private val log: (String) -> Unit = {},
) {
	private var seenMs = 0L

	/** When the player last came to another world, and whether the announced restart took them there. */
	var worldMs = WarpLimits.NEVER
		private set
	var movedPlayer = false
		private set

	fun reset() {
		seenMs = 0L
		movedPlayer = false
	}

	/** Another world, before the sidebar's countdown is forgotten: an announcement was about the server the player just left. */
	fun onWorldChange(now: Long) {
		worldMs = now
		movedPlayer = isExpected(now)
		seenMs = 0L
	}

	/** Remembers the countdown: the sidebar may be gone before the world changes. */
	fun tick(now: Long) {
		if (closingSeconds() >= 0) seenMs = now
	}

	/** A chat line, not the action bar. */
	fun onMessage(text: String, now: Long) {
		val plain = ChatFormatting.stripFormatting(text).orEmpty().trim()
		if (!plain.startsWith(ANNOUNCEMENT)) return
		if (seenMs == 0L || now - seenMs > WINDOW_MS) log("RESTART announced: '$plain'")
		seenMs = now
	}

	/** Whether it was announced a short while ago. */
	fun isExpected(now: Long): Boolean = closingSeconds() >= 0 || (seenMs > 0L && now - seenMs < WINDOW_MS)

	companion object {
		private const val ANNOUNCEMENT = "[Important] This server will restart soon"
		const val WINDOW_MS = 5 * 60_000L
	}
}
