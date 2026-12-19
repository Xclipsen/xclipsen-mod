package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.HotbarSwapGuard

/**
 * Held-slot changes the server forced (`ClientboundSetHeldSlotPacket`): a bot that lets the player swap slots
 * themselves ([BotFailsafe.Options.playerSlotChanges]) still stops on these. Fed by `ClientPacketListenerMixin` once the
 * client thread has applied the packet. Observes only. Client thread only.
 */
internal object ServerHeldSlots {
	/** [HotbarSwapGuard] tick of the last held-slot packet, or [NEVER]. */
	var lastPacketTick = NEVER
		private set

	fun onPacket() {
		lastPacketTick = HotbarSwapGuard.currentTick()
	}

	/** A held-slot packet came in this tick or within [ticks] before it. */
	fun within(tick: Long, ticks: Long): Boolean = tick - lastPacketTick <= ticks

	private const val NEVER = Long.MIN_VALUE / 2
}
