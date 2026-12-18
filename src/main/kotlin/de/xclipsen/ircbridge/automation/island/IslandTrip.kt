package de.xclipsen.ircbridge.automation.island

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import org.slf4j.Logger
import java.util.Locale
import kotlin.random.Random

/**
 * Island changes for a bot without hop or trip states of its own (the Spot Farming bot): [warpToIsland] and [hopLobby]
 * start one, [tick] runs it, [busy] while it runs, then [status] and [failure]. An [IslandTravel] does the work, with
 * the Hideonleaf bot's sends, waits, retries and timeouts; this class is its host and keeps the phase's tick count.
 *
 * The bot calls [reset] when it starts, [tick] every client tick (nothing happens while idle), [onWorldChange] and
 * [onChat] from its own hooks, [resetHopStreak] on progress (a kill), and [cancel] when it stops. A failed warp or hop
 * names its [failureCause]: [BotStopCause.FAILSAFE] when the warps kept failing or the bot ended up elsewhere,
 * [BotStopCause.END] when Hypixel refused the warp for good (not unlocked). Traces go to [trace]: the `HOP` and `TRAVEL`
 * lines of [IslandTravel] and `ISLAND` lines for the phases.
 */
internal class IslandTrip(
	logName: String,
	logger: Logger,
	private val trace: AutomationDebug.Sink,
	/** The bot's Lobby Hopping option, read while a hop runs: off cancels the hop before its first warp. */
	private val lobbyHopping: () -> Boolean = { true },
	/** Chat lines for the player ("hopping lobby: …"). */
	private val announce: (String) -> Unit = {},
	private val env: IslandTravel.Env = IslandTravel.LiveEnv,
	random: Random = Random.Default,
	transferCooldown: TransferCooldown = TransferCooldown(),
) {
	enum class Status {
		IDLE,
		/** A warp or hop runs ([busy]). */
		RUNNING,
		/** The last one settled in a lobby of its island. */
		ARRIVED,
		/** The last one failed ([failure], [failureCause]). */
		FAILED,
	}

	var status = Status.IDLE
		private set

	/** True while a warp or hop runs: its world changes, loading screens and position jumps are expected. */
	val busy: Boolean
		get() = status == Status.RUNNING

	/** Why the last request was refused, or why the last warp or hop failed or was cancelled; empty otherwise. */
	var failure = ""
		private set

	/** How the last warp or hop failed (see the class comment); null after a refusal, a cancel or an arrival. */
	var failureCause: BotStopCause? = null
		private set

	/** The phase of the running warp or hop, null while idle. */
	val phase: IslandTravel.Phase?
		get() = travel.phase

	/** The server of the lobby the bot is in, "" while unknown. */
	val lobbyServer: String
		get() = travel.lobbyServer

	private var phaseTicks = 0

	private val host: IslandTravel.Host = object : IslandTravel.Host {
		override val phaseTicks: Int
			get() = this@IslandTrip.phaseTicks
		override val lobbyHopping: Boolean
			get() = this@IslandTrip.lobbyHopping()

		override fun onPhase(phase: IslandTravel.Phase, reason: String) {
			log { "ISLAND ${travel.phase ?: "IDLE"} -> $phase after ${this@IslandTrip.phaseTicks}t ($reason)" }
			this@IslandTrip.phaseTicks = 0
			travel.syncPhase(phase)
		}

		override fun stop(reason: String, cause: BotStopCause) {
			finish(Status.FAILED, reason, cause)
		}

		override fun announce(message: String) {
			this@IslandTrip.announce(message)
		}

		override fun onHopCancelled(reason: String) {
			finish(Status.IDLE, reason, null)
		}

		override fun onRevisit(reason: String) {
			travel.beginHop(reason, revisit = true)
		}

		override fun onArrived(server: String, newLobby: Boolean, trip: Boolean) {
			log { "ISLAND on ${travel.target.name} in lobby ${server.ifEmpty { "unknown" }}${if (newLobby) "" else " (same lobby)"}" }
			finish(Status.ARRIVED, "", null)
		}
	}

	private val travel: IslandTravel = IslandTravel(host, logName, logger, trace, IslandWarps.HUB, env, random, transferCooldown)

	/** The bot starts: forgets the lobbies of its last run and any running warp or hop; it starts in the current server. */
	fun reset() {
		travel.stop()
		travel.start(env.server)
		status = Status.IDLE
		failure = ""
		failureCause = null
		phaseTicks = 0
	}

	/** Sends the player to [island] (`/warp`, retried as the Hideonleaf bot's trip); false (with a [failure]) when it cannot. */
	fun warpToIsland(island: IslandType): Boolean {
		val destination = IslandWarps.destination(island)
		val refusal = when {
			busy -> BUSY
			destination == null -> "no /warp is known for ${text(island)}"
			!env.onSkyBlock -> "not in SkyBlock"
			else -> null
		}
		if (refusal != null || destination == null) return refuse(refusal.orEmpty())
		begin()
		travel.beginTrip("warp to ${destination.name}", destination)
		return true
	}

	/**
	 * Changes to another lobby of the current island: out to the via island ([IslandWarps.via]) and back; a lobby left
	 * within the last minutes is left again. False (with a [failure]) when it cannot.
	 */
	fun hopLobby(reason: String): Boolean {
		val island = env.island
		val destination = IslandWarps.destination(island)
		val refusal = when {
			busy -> BUSY
			destination == null -> "no /warp is known for ${text(island)}"
			!destination.publicLobbies -> "${destination.name} has no other lobbies"
			else -> null
		}
		if (refusal != null || destination == null) return refuse(refusal.orEmpty())
		// The lobby the hop leaves is the current server (something else may have moved the bot since the last hop).
		if (env.server.isNotEmpty() && env.server != travel.lobbyServer) travel.adoptLobbyServer()
		begin()
		travel.beginHop(reason, target = destination)
		return true
	}

	/** Every client tick: advances a running warp or hop; nothing while idle. */
	fun tick() {
		if (!busy) return
		phaseTicks++
		travel.tick()
	}

	/** A world change or disconnect, also while idle (the transfer cooldown starts on every world change). */
	fun onWorldChange(disconnect: Boolean) {
		travel.onWorldChange(disconnect)
	}

	/** A chat line: Hypixel's final refusal of a pending warp ends it ([failureCause] [BotStopCause.END]). */
	fun onChat(text: String) {
		if (busy) travel.onChat(text)
	}

	/** Progress (a kill): the next hops go out without a backoff again. */
	fun resetHopStreak() {
		travel.resetHopStreak()
	}

	/** Ends a running warp or hop (the bot stops). */
	fun cancel() {
		if (!busy) return
		finish(Status.IDLE, "cancelled", null)
	}

	/** For the bot's status line. */
	fun statusLine(): String =
		"status=${status.name.lowercase(Locale.ROOT)}, phase=${travel.phase?.name?.lowercase(Locale.ROOT) ?: "none"}, " +
			"island=${travel.target.name}, trip=${travel.tripStatus() ?: "no"}, lobby=${travel.lobbyServer.ifEmpty { "unknown" }}, " +
			"visited=${travel.visitedText()}, hops=${travel.hopAttempts}, hopStreak=${travel.hopStreak}" +
			if (failure.isEmpty()) "" else ", last failure=$failure"

	private fun begin() {
		status = Status.RUNNING
		failure = ""
		failureCause = null
		phaseTicks = 0
	}

	private fun refuse(reason: String): Boolean {
		failure = reason
		failureCause = null
		log { "ISLAND refused: $reason" }
		return false
	}

	private fun finish(end: Status, reason: String, cause: BotStopCause?) {
		log { "ISLAND ${end.name.lowercase(Locale.ROOT)} in ${travel.phase ?: "IDLE"} after ${phaseTicks}t${if (reason.isEmpty()) "" else ": $reason"}" }
		travel.stop()
		status = end
		failure = reason
		failureCause = cause
		phaseTicks = 0
	}

	private inline fun log(message: () -> String) {
		if (trace.enabled) trace.write(message())
	}

	private fun text(island: IslandType): String = island.name.lowercase(Locale.ROOT).replace('_', ' ')

	companion object {
		const val BUSY = "a warp or lobby hop is running"
	}
}
