package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.mixin.MultiPlayerGameModeAccessor
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import org.slf4j.LoggerFactory

/**
 * Zero-tick swap guard: drops an outgoing held-slot packet when a different slot was already sent in the same client
 * tick, and rewinds the game mode's carried index so the selection is sent again on the next tick. Features gate their
 * own slot changes (at most one per tick, never together with a use click), so this should practically never fire.
 */
object HotbarSwapGuard {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/swap-guard")

	private var tick = 0L
	private var lastTick = -1L
	private var lastSlot = -1
	var cancelledCount = 0
		private set

	fun onStartTick() {
		tick++
	}

	/** Called from the client packet send path; true cancels the packet. */
	@JvmStatic
	fun shouldCancel(packet: ServerboundSetCarriedItemPacket): Boolean {
		val client = Minecraft.getInstance()
		if (!client.isSameThread) return false
		val slot = packet.slot
		if (lastTick == tick && lastSlot >= 0 && slot != lastSlot) {
			cancelledCount++
			LOGGER.warn("Cancelled a second held-slot change in one tick ({} -> {}); it is sent again next tick", lastSlot, slot)
			de.xclipsen.ircbridge.hideonleaf.HideonleafDebug.log { "SWAPGUARD cancelled second slot change ${lastSlot + 1} -> ${slot + 1} in one tick" }
			(client.gameMode as? MultiPlayerGameModeAccessor)?.xclipsenSetCarriedIndex(lastSlot)
			return true
		}
		lastTick = tick
		lastSlot = slot
		return false
	}

	fun currentTick(): Long = tick

	/** The tick in which the last held-slot packet went out. */
	fun lastSlotPacketTick(): Long = lastTick
}
