package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.SoundCatalog
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.DisconnectedScreen

/**
 * The failsafe alert of a bot (a stop whose [BotStopCause.alerts] is set, or a disconnect): a sound that waits until the
 * world or connection change that caused the stop has finished. Completing a disconnect or a world change stops every
 * sound, so an alert played at the stop itself would be cut at once. One instance per bot: [request] it from the bot's
 * stop (on whichever thread stopped it), [tick] it every client tick, also while the bot is stopped.
 *
 * [sound] is read when the alert plays: the bot's configured sound, or null while its alert is switched off.
 */
internal class BotFailsafeAlert(private val sound: () -> Sound?) {
	/** A configured alert sound, as the bot's settings store it; [SoundCatalog.playMaster] normalizes and clamps it. */
	class Sound(val id: String, val volume: Float, val pitch: Float)

	/** The time of the request, 0 when none waits; written on whichever thread stopped the bot. */
	@Volatile
	private var requestedMs = 0L
	/** The waiting alert is for a disconnect: it plays only on the disconnect screen (a kick or a lost connection). */
	@Volatile
	private var needsDisconnectScreen = false
	private var settledTicks = 0

	/** Whether a requested alert still waits for a settled client. */
	val pending: Boolean
		get() = requestedMs != 0L

	/** Asks for the alert; [tick] plays it. [disconnect]: the stop is a disconnect (see [isSettled]). */
	fun request(disconnect: Boolean) {
		needsDisconnectScreen = disconnect
		requestedMs = System.currentTimeMillis()
	}

	/**
	 * Plays a requested alert once the client has settled ([isSettled]) for [SETTLE_TICKS] ticks in a row; at the latest
	 * [MAX_WAIT_MS] after the request it is decided anyway. A disconnect's alert plays only on the disconnect screen, which
	 * a kick or a lost connection shows; the player's own Disconnect ends on the title screen or the server list and stays
	 * silent. Call it every client tick, also while the bot is stopped.
	 */
	fun tick(client: Minecraft) {
		val requested = requestedMs
		if (requested == 0L) return
		val screen = client.gui.screen()
		val disconnect = needsDisconnectScreen
		val changing = screen != null && BotScreenPolicy.isChanging(screen)
		val settled = isSettled(changing, screen != null, client.level == null, disconnect)
		settledTicks = if (settled) settledTicks + 1 else 0
		if (!isDue(settledTicks, System.currentTimeMillis() - requested)) return
		requestedMs = 0L
		settledTicks = 0
		if (disconnect && screen !is DisconnectedScreen) return
		val alert = sound() ?: return
		SoundCatalog.playMaster(alert.id, alert.pitch, alert.volume)
	}

	companion object {
		/** An alert plays after this many settled ticks in a row. */
		const val SETTLE_TICKS = 2
		/** Longest wait for a settled client before an alert plays anyway (a disconnect's is dropped then). */
		const val MAX_WAIT_MS = 15_000L

		/**
		 * Settled: no loading or connecting screen ([changing]), and in a world, or out of any world on a menu. A
		 * disconnect's alert waits until the disconnect has finished: out of the world, on a screen.
		 */
		fun isSettled(changing: Boolean, screenOpen: Boolean, outOfWorld: Boolean, disconnect: Boolean): Boolean =
			!changing && (if (disconnect) outOfWorld && screenOpen else !outOfWorld || screenOpen)

		/** Whether a requested alert is decided: settled long enough, or waited too long. */
		fun isDue(settledTicks: Int, waitedMs: Long): Boolean = settledTicks >= SETTLE_TICKS || waitedMs >= MAX_WAIT_MS
	}
}
