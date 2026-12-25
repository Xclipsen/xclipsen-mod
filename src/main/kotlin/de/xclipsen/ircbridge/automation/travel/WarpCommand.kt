package de.xclipsen.ircbridge.automation.travel

/**
 * One `/warp <destination>` (Hypixel's travel scrolls) from the command to Hypixel's answer and the arrival: a module's
 * own way to its start, such as the Commission Macro's `/warp camp` ([Rules.MODULE]), or the warp of a trip
 * ([Rules.TRIP], run by [TripWarp]). It is sent at most [Rules.sends] times, each at the usual distance to any other
 * command and after Hypixel's warp cooldown, never with a screen open and only when [gate] has nothing against it.
 * A locked destination ends it at once. Nothing else is ever sent. Client thread; the caller ticks it, keeps its own
 * failsafes off the move and tells the player about a [Result.Failed].
 */
internal class WarpCommand(
	private val rules: Rules,
	private val world: WarpWorld = ClientWarpWorld,
	/** What else holds the next send back at a time, or null; `retry` when the last send got no answer. */
	private val gate: (now: Long, retry: Boolean) -> String? = { _, _ -> null },
	private val log: (String) -> Unit = {},
) {
	class Rules(
		val sends: Int,
		/** Without "Warping..." the command was lost or ignored; with it a server change may take a while. */
		val answerMs: Long,
		val acceptedMs: Long,
		/** Also sent again when Hypixel turned it down or accepted it and nothing came; a trip walks on instead. */
		val insists: Boolean,
	) {
		companion object {
			val MODULE = Rules(sends = 3, answerMs = 6_000L, acceptedMs = 20_000L, insists = true)
			val TRIP = Rules(sends = 2, answerMs = 3_000L, acceptedMs = 10_000L, insists = false)
		}
	}

	enum class Cause { LOCKED, UNKNOWN, REFUSED, NO_ANSWER, NO_ARRIVAL }

	sealed interface Result {
		data object Running : Result

		data object Arrived : Result

		class Failed(val cause: Cause, val reason: String) : Result
	}

	private var destination = ""
	private var place = ""
	private var arrived: () -> Boolean = { false }
	var sends = 0
		private set
	private var sentMs = 0L
	private var notBeforeMs = 0L
	private var retry = false
	private var settledTicks = 0
	private var failure: Result.Failed? = null

	/** Hypixel said "Warping..." to the last send. */
	var accepted = false
		private set
	/** A command is out and neither turned down nor given up. */
	val isSent: Boolean get() = sentMs > 0L

	/** What the warp waits for right now, for the status line. */
	var waitingFor = ""
		private set

	/**
	 * A new warp to [destination], called [place] in messages. It is there once [arrived] holds for [SETTLE_TICKS] with no
	 * screen open.
	 */
	fun begin(destination: String, place: String, now: Long, arrived: () -> Boolean) {
		require(DESTINATION.matches(destination)) { "bad warp destination" }
		this.destination = destination
		this.place = place
		this.arrived = arrived
		sends = 0
		sentMs = 0L
		notBeforeMs = now
		retry = false
		accepted = false
		settledTicks = 0
		failure = null
		waitingFor = "the first send"
	}

	/** A chat line: Hypixel's answer to the warp ([WarpReply]). */
	fun onMessage(text: String, now: Long) {
		val reply = WarpReply.of(text) ?: return
		if (reply is WarpReply.Cooldown) {
			// Turned down for the cooldown: try again once it passed, without counting this send.
			notBeforeMs = now + reply.seconds * 1000L + COOLDOWN_MARGIN_MS
			if (isSent && !accepted) {
				sends--
				sentMs = 0L
				retry = false
			}
			log("WARP $destination cooldown ${reply.seconds}s")
			return
		}
		if (sends == 0 || failure != null) return
		when (reply) {
			WarpReply.Accepted -> {
				accepted = true
				// It came after the answer timeout: the teleport is on its way, no second command.
				if (!isSent) sentMs = now
			}
			WarpReply.Locked -> fail(Cause.LOCKED, "you haven't unlocked the $place warp (/warp $destination)")
			WarpReply.Unknown -> fail(Cause.UNKNOWN, "Hypixel knows no /warp $destination")
			WarpReply.TryLater -> if (!rules.insists) fail(Cause.REFUSED, "Hypixel couldn't warp you")
			is WarpReply.Refused -> if (!rules.insists && isSent && now - sentMs <= REFUSAL_WINDOW_MS) fail(Cause.REFUSED, "Hypixel said: ${reply.line}")
			is WarpReply.Cooldown -> Unit
		}
	}

	private fun fail(cause: Cause, reason: String): Result.Failed {
		sentMs = 0L
		return Result.Failed(cause, reason).also { failure = it }
	}

	fun tick(now: Long): Result {
		failure?.let { return it }
		val inWorld = world.view() != null
		if (inWorld && !world.screenOpen && arrived()) {
			waitingFor = "settling in"
			return if (++settledTicks >= SETTLE_TICKS) Result.Arrived else Result.Running
		}
		settledTicks = 0
		if (isSent) {
			if (now - sentMs < if (accepted) rules.acceptedMs else rules.answerMs) {
				waitingFor = if (accepted) "the arrival" else "Hypixel's answer"
				return Result.Running
			}
			log("WARP $destination no arrival ${now - sentMs} ms after send $sends (accepted=$accepted)")
			if (sends >= rules.sends || (accepted && !rules.insists)) {
				return fail(if (accepted) Cause.NO_ARRIVAL else Cause.NO_ANSWER, "no arrival at the $place after $sends × /warp $destination")
			}
			retry = !accepted
			sentMs = 0L
		}
		waitingFor = when {
			!inWorld -> "the world to load"
			world.screenOpen -> "the open screen"
			now < notBeforeMs -> "the warp cooldown"
			!world.maySend(now) -> "a gap after the last command"
			else -> gate(now, retry).orEmpty()
		}
		if (waitingFor.isNotEmpty()) return Result.Running
		world.send("warp $destination", now)
		sends++
		sentMs = now
		accepted = false
		waitingFor = "Hypixel's answer"
		log("WARP sent /warp $destination ($sends/${rules.sends})")
		return Result.Running
	}

	fun statusLine(): String = "destination=${destination.ifEmpty { "-" }} sends=$sends/${rules.sends} accepted=$accepted waiting=${waitingFor.ifEmpty { "-" }}"

	companion object {
		/** Ticks at the destination (no screen) before the run goes on: the sidebar and chunks catch up. */
		const val SETTLE_TICKS = 20
		const val COOLDOWN_MARGIN_MS = 500L
		/** A "You can't …" line this soon after the command answers it. */
		const val REFUSAL_WINDOW_MS = 2_000L
		private val DESTINATION = Regex("[a-z_]{1,24}")
	}
}
