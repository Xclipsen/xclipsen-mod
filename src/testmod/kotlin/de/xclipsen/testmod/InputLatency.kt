package de.xclipsen.testmod

import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.util.UUID
import kotlin.random.Random

/**
 * Simulated client→server latency for the inputs the bot's timing depends on: AOTV clicks, bullet right-clicks and the
 * dig actions of the mining sim.
 * The server sees each input [SimSettings.INPUT_LATENCY] (+ up to [SimSettings.INPUT_JITTER]) ticks late, like on
 * Hypixel. Inputs of one player keep their order, as on a real TCP connection. Server thread only.
 */
object InputLatency {
	private class Pending(val playerId: UUID, val submitTick: Int, val dueTick: Int, val label: String, val action: (ServerPlayer, Int) -> Unit)

	private val pending = ArrayList<Pending>()
	private val lastDue = HashMap<UUID, Int>()
	private var random = Random(TestWorld.SEED)

	/**
	 * Runs [action] with the player and the applied delay in ticks, right now when there is no latency, otherwise on
	 * the due tick (dropped if the player left by then). [trace] false keeps frequent inputs (digging) out of the log.
	 */
	fun submit(player: ServerPlayer, label: String, trace: Boolean = true, action: (ServerPlayer, Int) -> Unit) {
		val now = player.level().server.tickCount
		val latency = SimSettings.INPUT_LATENCY.value
		val jitter = SimSettings.INPUT_JITTER.value
		val delay = latency + if (jitter > 0) random.nextInt(jitter + 1) else 0
		val due = maxOf(now + delay, lastDue[player.uuid] ?: Int.MIN_VALUE)
		if (due <= now && pending.none { it.playerId == player.uuid }) {
			action(player, 0)
			return
		}
		lastDue[player.uuid] = due
		pending.add(Pending(player.uuid, now, due, label, action))
		if (trace && SimSettings.VERBOSE_LOG.value) {
			TestWorld.LOGGER.info("[HideonleafSim] {} input '{}' delayed {} ticks", player.plainTextName, label, due - now)
		}
	}

	/** Applies every due input in submission order; call before the fight tick so it acts like a packet. */
	fun tick(server: MinecraftServer) {
		if (pending.isEmpty()) return
		val now = server.tickCount
		val iterator = pending.iterator()
		while (iterator.hasNext()) {
			val input = iterator.next()
			if (input.dueTick > now) continue
			iterator.remove()
			val player = server.playerList.getPlayer(input.playerId) ?: continue
			input.action(player, now - input.submitTick)
		}
		if (pending.isEmpty()) lastDue.clear()
	}

	fun pendingCount(): Int = pending.size

	fun reset(seed: Long = TestWorld.SEED) {
		pending.clear()
		lastDue.clear()
		random = Random(seed)
	}
}
