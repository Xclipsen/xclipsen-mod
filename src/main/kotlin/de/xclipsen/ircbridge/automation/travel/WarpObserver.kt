package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.safety.BotChat
import org.slf4j.LoggerFactory

/**
 * Follows the last warp command of anyone from the send to Hypixel's answer or the arrival and tells [memory] and
 * [limits] what it saw. Sends nothing.
 */
internal class WarpObserver(private val world: WarpWorld, private val memory: WarpMemory, private val limits: WarpLimits) {
	private var watched: Warp? = null
	/** The command used the destination's id: only then "Unknown destination" is about the list. */
	private var byId = false
	private var flight: WarpFlight? = null
	private var sentMs = 0L

	/** A command leaves the client, without its slash. */
	fun onCommand(command: String, now: Long) {
		if (!isWarp(command)) return
		limits.onWarpCommand(now)
		// Whatever this one leads to, the next answer is not about the one before.
		forget()
		val name = destination(command) ?: return
		val warp = Warps.byName(name) ?: return
		val from = world.view() ?: return
		watched = warp
		byId = name == warp.id
		flight = WarpFlight(warp, memory.landing(warp), from)
		sentMs = now
	}

	fun onMessage(text: String, now: Long) {
		val warp = watched ?: return
		when (WarpReply.of(text)) {
			null -> return
			WarpReply.Accepted -> flight?.accepted = true
			WarpReply.Locked -> {
				memory.lock(warp, now)
				limits.onNoWarp(now)
			}
			WarpReply.Unknown -> {
				if (byId) {
					LOGGER.warn("Hypixel knows no /warp {}", warp.id)
					memory.switchOff(warp)
				}
				limits.onNoWarp(now)
			}
			is WarpReply.Cooldown, WarpReply.TryLater -> Unit
			// Its wording in a fight is not known yet.
			is WarpReply.Refused -> if (now - sentMs <= WarpCommand.REFUSAL_WINDOW_MS) LOGGER.info("After /warp {}: {}", warp.id, BotChat.plain(text)) else return
		}
		if (flight?.accepted != true) forget()
	}

	fun onTick(now: Long) {
		val flying = flight ?: return
		if (now - sentMs >= WATCH_MS) return forget()
		when (flying.tick(world.view())) {
			WarpFlight.State.READY -> {
				flying.landed?.let { memory.arrived(flying.warp, it, flying.ticks, flying.lobbyChanged) }
				forget()
			}
			WarpFlight.State.LOST -> forget()
			else -> Unit
		}
	}

	fun forget() {
		watched = null
		flight = null
	}

	companion object {
		private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/warps")
		private val WARP_COMMANDS = setOf("warp", "travel", "warpforge", "hub", "is", "island", "home", "visit", "garden", "skyblock", "sb", "play", "lobby", "l")
		/** A server change may take this long. */
		private const val WATCH_MS = 20_000L

		/** Whether [command] may move the player to another place or server: a bot's warp keeps its distance to it. */
		fun isWarp(command: String): Boolean = command.substringBefore(' ').lowercase() in WARP_COMMANDS

		/** The destination named in a `/warp` or `/travel` [command], or null. */
		fun destination(command: String): String? {
			val words = command.trim().lowercase().split(' ').filter { it.isNotEmpty() }
			return words.getOrNull(1)?.takeIf { words.size == 2 && (words[0] == "warp" || words[0] == "travel") }
		}
	}
}
