package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.player.LocalPlayer

/**
 * Watches for the teleport of one AOTV click: [click] when it is queued, then [moved] once the player is more than 1.5
 * blocks from there or a server position packet was applied since (an etherwarp onto nearly the same spot moves the player
 * by a packet only).
 */
internal class TeleportWatch {
	/** Tick the watched click was queued in ([de.xclipsen.ircbridge.HotbarSwapGuard.currentTick]). */
	var clickTick = 0L
		private set
	private var x = 0.0
	private var y = 0.0
	private var z = 0.0
	private var packets = 0

	/** The click was queued in [tick]: watch for its teleport from the current position. */
	fun click(player: LocalPlayer, tick: Long) {
		record(player)
		clickTick = tick
	}

	/** Watches from the current position again (a position correction that was no teleport). */
	fun record(player: LocalPlayer) {
		x = player.x
		y = player.y
		z = player.z
		packets = positionPackets
	}

	/** The player left the watched position, or the server set its position since. */
	fun moved(player: LocalPlayer): Boolean {
		val dx = player.x - x
		val dy = player.y - y
		val dz = player.z - z
		return dx * dx + dy * dy + dz * dz > MOVE_THRESHOLD_SQR || positionPackets != packets
	}

	/**
	 * The watched click was dropped when vanilla consumed it ([AutomationInput.lastDroppedUseClickTick]: by then a player
	 * or NPC lay under the fresh crosshair). It never went out: there is no teleport to wait for and no failure to count.
	 */
	fun dropped(): Boolean = AutomationInput.lastDroppedUseClickTick == clickTick

	companion object {
		private const val MOVE_THRESHOLD_SQR = 1.5 * 1.5

		/**
		 * Server position packets the client thread has applied ([onServerPositionApplied]). A teleport counts as observed
		 * only once its position is on the player: the network thread reads a packet up to a frame before the client
		 * applies it, and a count taken there let a landing check see the old position as the landing.
		 */
		var positionPackets = 0
			private set

		/** Client thread, right after a server position packet moved the player (`ClientPacketListener.handleMovePlayer`). */
		fun onServerPositionApplied() {
			positionPackets++
		}
	}
}
