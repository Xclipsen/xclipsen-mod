package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.SentCommands
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft

/**
 * `/warp camp` to the Dwarven Base Camp (Hypixel's travel scroll; also `/warp base`, `/warp glacite`) for a run that
 * travels into the Glacite Tunnels but starts somewhere else: elsewhere in the Dwarven Mines (a teleport on the same
 * server) or on another island (a server change). Sends at most [MAX_SENDS] times, each [SentCommands.GAP_MS] after any
 * command and after Hypixel's warp cooldown ("Please wait N seconds between SkyBlock warps!"), never with a screen open,
 * and waits for the caller's [atDestination] (the camp or the tunnels) to hold for [SETTLE_TICKS] with no screen; a
 * return to warm up ([begin] with `campOnly`) waits for [atCamp] instead, since the tunnels are where it comes from.
 * "You haven't unlocked this fast travel destination!" ends it at once. Client thread; the caller ticks it, keeps its
 * own failsafes off the move and reports a [Result.Failed] in chat.
 */
internal class CampWarp(
	private val atDestination: () -> Boolean,
	private val atCamp: () -> Boolean = atDestination,
	private val log: (String) -> Unit = {},
) {
	sealed interface Result {
		data object Running : Result

		data object Arrived : Result

		class Failed(val reason: String) : Result
	}

	var sends = 0
		private set
	private var sentMs = 0L
	private var notBeforeMs = 0L
	private var accepted = false
	private var settledTicks = 0
	private var failure: String? = null
	private var campOnly = false

	/** What the warp waits for right now, for the status line. */
	var waitingFor = ""
		private set

	/** A new warp; [campOnly]: only the Base Camp counts as there ([atCamp]), not the tunnels too. */
	fun begin(nowMs: Long, campOnly: Boolean = false) {
		this.campOnly = campOnly
		sends = 0
		sentMs = 0L
		notBeforeMs = nowMs
		accepted = false
		settledTicks = 0
		failure = null
		waitingFor = "the first send"
	}

	/** A chat line: the warp's acceptance, Hypixel's warp cooldown, or a locked destination. */
	fun onMessage(text: String, nowMs: Long) {
		val plain = ChatFormatting.stripFormatting(text).orEmpty().trim()
		when {
			plain.startsWith(WARPING, ignoreCase = true) -> if (sends > 0) accepted = true
			else -> cooldownSeconds(plain)?.let { seconds ->
				// Turned down for the cooldown: try again once it passed, without counting this send.
				notBeforeMs = nowMs + seconds * 1000L + COOLDOWN_MARGIN_MS
				if (sends > 0 && !accepted) {
					sends--
					sentMs = 0L
				}
				log("CAMP WARP cooldown ${seconds}s")
			} ?: run { if (isLocked(plain) && sends > 0) failure = "you haven't unlocked the Dwarven Base Camp warp (/warp camp)" }
		}
	}

	fun tick(client: Minecraft, nowMs: Long): Result {
		failure?.let { return Result.Failed(it) }
		val screen = client.gui.screen()
		val player = client.player
		if (player != null && client.level != null && screen == null && (if (campOnly) atCamp() else atDestination())) {
			waitingFor = "settling in"
			if (++settledTicks >= SETTLE_TICKS) return Result.Arrived
			return Result.Running
		}
		settledTicks = 0
		val connection = player?.connection
		if (sentMs > 0L) {
			val timeout = if (accepted) ACCEPTED_TIMEOUT_MS else ANSWER_TIMEOUT_MS
			if (nowMs - sentMs < timeout) {
				waitingFor = if (accepted) "the arrival" else "Hypixel's answer"
				return Result.Running
			}
			log("CAMP WARP no arrival ${nowMs - sentMs} ms after send $sends (accepted=$accepted)")
			if (sends >= MAX_SENDS) return Result.Failed("no arrival at the Dwarven Base Camp after $sends × /warp camp")
			sentMs = 0L
		}
		waitingFor = when {
			connection == null -> "the world to load"
			screen != null -> "the open screen"
			nowMs < notBeforeMs -> "the warp cooldown"
			!SentCommands.maySend(nowMs) -> "a gap after the last command"
			else -> ""
		}
		if (waitingFor.isNotEmpty() || connection == null) return Result.Running
		connection.sendCommand(COMMAND)
		SentCommands.onSent(nowMs)
		sends++
		sentMs = nowMs
		accepted = false
		waitingFor = "Hypixel's answer"
		log("CAMP WARP sent /$COMMAND ($sends/$MAX_SENDS)")
		return Result.Running
	}

	fun statusLine(): String = "sends=$sends/$MAX_SENDS accepted=$accepted${if (campOnly) " campOnly" else ""} waiting=${waitingFor.ifEmpty { "-" }}"

	companion object {
		const val COMMAND = "warp camp"
		const val MAX_SENDS = 3
		/** Ticks at the destination (no screen) before the run goes on: the sidebar and chunks catch up. */
		const val SETTLE_TICKS = 20
		/** Without "Warping..." the command was lost or ignored; with it a server change may take a while. */
		const val ANSWER_TIMEOUT_MS = 6_000L
		const val ACCEPTED_TIMEOUT_MS = 20_000L
		const val COOLDOWN_MARGIN_MS = 500L
		private const val WARPING = "Warping"
		private val COOLDOWN = Regex("Please wait (\\d+) seconds? between SkyBlock warps", RegexOption.IGNORE_CASE)
		private val LOCKED = listOf("haven't unlocked this fast travel", "have not unlocked this fast travel", "Unknown destination")

		/** Seconds of Hypixel's warp cooldown in [text] ("Please wait 5 seconds between SkyBlock warps!"), or null. */
		fun cooldownSeconds(text: String): Int? = COOLDOWN.find(text)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 60)

		/** Hypixel's answer to a warp the player has not unlocked. */
		fun isLocked(text: String): Boolean = LOCKED.any { text.contains(it, ignoreCase = true) }
	}
}
