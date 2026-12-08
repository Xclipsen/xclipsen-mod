package de.xclipsen.ircbridge.automation.island

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.minecraft.client.Minecraft
import org.slf4j.Logger
import java.util.Locale
import kotlin.random.Random

/**
 * A bot's island changes, with the Hideonleaf bot's send, wait and retry logic: lobby hops (out to the via island and
 * back to the target, which lands in another lobby; [IslandWarps.via]) and trips (`/warp <target>` from elsewhere in
 * SkyBlock). Each warp waits for Hypixel's transfer cooldown ([TransferCooldown]); fruitless hops in a row wait a
 * growing backoff; a warp without any world change is sent again; every wait has a timeout; each arrival settles for a
 * randomised time; a hop that lands in a lobby left a few minutes ago hops on ([LobbyVisits]). Only `/warp` commands are
 * sent, as normal chat commands.
 *
 * One instance per bot, driven like the travel layer's executor: the [Host] has a state for each [Phase], counts its
 * ticks ([Host.phaseTicks]), enters the state for [Host.onPhase] and reports each of its state changes through
 * [syncPhase]. While it is in a phase it calls [tick] every client tick. [onWorldChange] comes from its world change
 * hook, also while it is stopped; [onChat] from its chat hook. A bot without such states uses [IslandTrip].
 *
 * Traces go to [trace] (`HOP …` and `TRAVEL …` lines); a hop start and a skipped lobby are logged to [logger] as
 * "<logName> hopping lobby (…)" and "<logName> landed in recently visited lobby …".
 */
internal class IslandTravel(
	private val host: Host,
	/** How the log lines name the bot: "Hideonleaf bot" logs "Hideonleaf bot hopping lobby (…)". */
	private val logName: String,
	private val logger: Logger,
	private val trace: AutomationDebug.Sink,
	/** The island the bot works on: where a hop returns to and where a trip goes ([beginTrip] and [beginHop] may change it). */
	target: IslandWarps.Destination,
	private val env: Env = LiveEnv,
	private val random: Random = Random.Default,
	private val transferCooldown: TransferCooldown = TransferCooldown(),
) {
	enum class Phase {
		/** Hop: `/warp <via>` once no screen is open and the backoff, the transfer cooldown and [Host.holdsHop] allow it. */
		HOP_SEND_VIA,
		/** Hop: on the via island, settle, then `/warp <target>`; a warp without effect goes back to [HOP_SEND_VIA]. */
		HOP_WAIT_VIA,
		/** Hop, trip or external move: on the target, settle until no screen is open, then the lobby ([Host.onArrived]). */
		WAIT_TARGET,
		/** Trip: `/warp <target>` after the start pause or retry backoff and the transfer cooldown. */
		TRIP_SEND,
		/** Trip: the sent warp lands on the target ([WAIT_TARGET]), or failed ([IslandWarps.waitVerdict]). */
		TRIP_WAIT,
	}

	/** The bot's side: its states, stops, chat and what it does in a new lobby. */
	interface Host {
		/** Ticks since the host's last state change, counted by the host every client tick. */
		val phaseTicks: Int

		/** The bot's Lobby Hopping option: off cancels a hop before its first warp and accepts any landing lobby. */
		val lobbyHopping: Boolean

		/** Enter the host state for [phase] (trace it, reset [phaseTicks]) and call [syncPhase]. */
		fun onPhase(phase: Phase, reason: String)

		/** The hop or trip failed or was refused for good: stop (or end the trip) for [reason]. */
		fun stop(reason: String, cause: BotStopCause)

		/** A line for the player ("hopping lobby: …"). */
		fun announce(message: String)

		/** Lobby Hopping was switched off before the hop's first warp: the bot stays in its lobby ([reason] for its trace). */
		fun onHopCancelled(reason: String)

		/** A hop that counts (no revisit) begins: the bot's run statistics. */
		fun onHopCounted(reason: String) {}

		/** Last check before the hop's first warp leaves the lobby: true holds it this tick (the host traces why). */
		fun holdsHop(): Boolean = false

		/** Before each send of a trip: a stop reason (a [BotStopCause.USER] stop) when it may not go on, else null. */
		fun tripCancelReason(): String? = null

		/** A trip settled on the target with no screen open: why the bot cannot work here (its items), or null. */
		fun tripArrivalProblem(): String? = null

		/** The landing lobby was visited recently: hop on ([beginHop] with revisit = true, after the host's own cleanup). */
		fun onRevisit(reason: String)

		/** Settled in a lobby of the target. [newLobby]: another server than before; [trip]: the end of a trip. */
		fun onArrived(server: String, newLobby: Boolean, trip: Boolean)
	}

	enum class ScreenState { NONE, LOADING, OPEN }

	/** What the travel reads from and sends to the game; [LiveEnv] in the client, a fake in tests. */
	interface Env {
		val connected: Boolean
		val island: IslandType
		/** The server name from the tab list, "" while unknown. */
		val server: String
		/** In SkyBlock, or in the testmod's dev world (its location override counts as SkyBlock). */
		val onSkyBlock: Boolean
		val screen: ScreenState
		val nowMs: Long

		/** Sends [command] (without the slash) through the normal chat command path. */
		fun sendCommand(command: String)
	}

	/** The client: [LocationTracker], the open screen ([BotScreenPolicy.isLoading]), the connection and the wall clock. */
	object LiveEnv : Env {
		override val connected: Boolean
			get() = Minecraft.getInstance().connection != null
		override val island: IslandType
			get() = LocationTracker.currentIsland
		override val server: String
			get() = LocationTracker.currentServerName
		override val onSkyBlock: Boolean
			get() = LocationTracker.isOnHypixelSkyBlock || LocationTracker.currentIslandSource == DEV_WORLD_SOURCE
		override val screen: ScreenState
			get() {
				val screen = Minecraft.getInstance().gui.screen() ?: return ScreenState.NONE
				return if (BotScreenPolicy.isLoading(screen)) ScreenState.LOADING else ScreenState.OPEN
			}
		override val nowMs: Long
			get() = System.currentTimeMillis()

		override fun sendCommand(command: String) {
			Minecraft.getInstance().connection?.sendCommand(command)
		}
	}

	var target = target
		private set
	private val via: IslandWarps.Destination
		get() = IslandWarps.via(target)

	/** The host's current phase ([syncPhase]), null in its other states. */
	var phase: Phase? = null
		private set

	private val visits = LobbyVisits()

	// Lobby hops.
	var hopAttempts = 0
		private set
	/** Hops since the last progress ([resetHopStreak]: a fight); drives the backoff between hops. */
	var hopStreak = 0
		private set
	private var hopBackoffTicks = 0
	/** `/warp <via>` sends of the running hop. */
	private var hopSends = 0
	/** `/warp <target>` sends of the running hop (a turned-down warp is sent again). */
	private var targetSends = 0
	/** A world change happened since the last warp was sent (false: the warp has not taken effect yet). */
	private var worldChanged = true
	/** Ticks on the island of the current wait (via island or target). */
	var arrivalTicks = 0
		private set
	/** Randomised settle time of the current wait (via island or target). */
	private var settleTicks = 0
	/** Moved to the current wait by something else (server restart, kick): no warp is resent, no lobby skipped. */
	private var externalArrival = false

	// Trips: `/warp <target>` from elsewhere in SkyBlock.
	/** A trip is still on its way: [Phase.TRIP_SEND], [Phase.TRIP_WAIT] and the arrival [Phase.WAIT_TARGET]. */
	var tripping = false
		private set
	/** `/warp <target>` sends of the trip. */
	var tripSends = 0
		private set
	/** [Phase.TRIP_SEND] waits this long (start pause or retry backoff) before sending. */
	private var tripDelayTicks = 0
	/** Island reported last during the trip and for how many ticks unchanged (a landing elsewhere must hold). */
	private var tripIsland = IslandType.NONE
	private var tripIslandTicks = 0
	/** What [Phase.TRIP_SEND] waited for last tick and why the last send failed (status line). */
	private var tripWait = ""
	/** Ticks [Phase.TRIP_SEND] has seen a loading screen in a row; one open longer than [TIMEOUT_TICKS] is stuck. */
	private var tripLoadingTicks = 0
	private var tripLastFailure = ""

	/** The server of the lobby the bot is in, "" while unknown. */
	val lobbyServer: String
		get() = visits.lobby

	/** Remembered lobbies of the run. */
	val visitedCount: Int
		get() = visits.size

	/** Remembered lobbies for the status line ("a/b/c" or "none"). */
	fun visitedText(): String = visits.text()

	/** The bot starts: forgets the lobbies and counters. [lobby]: the server it starts in ("" when a trip comes first). */
	fun start(lobby: String) {
		visits.reset(lobby)
		externalArrival = false
		tripping = false
		tripSends = 0
		tripLoadingTicks = 0
		tripWait = ""
		tripLastFailure = ""
		hopAttempts = 0
		hopStreak = 0
	}

	/** The bot stopped: no trip runs any more. */
	fun stop() {
		tripping = false
		phase = null
	}

	/** A world change or disconnect, also while the bot is stopped (a start right after one waits out the cooldown too). */
	fun onWorldChange(disconnect: Boolean) {
		if (disconnect) transferCooldown.reset() else transferCooldown.start(env.nowMs)
		worldChanged = true
		arrivalTicks = 0
		tripIslandTicks = 0
	}

	/** Progress (a fight began): the next hops go out without a backoff again. */
	fun resetHopStreak() {
		hopStreak = 0
	}

	/** A lobby entered without a known server name, or a move by something else: takes the server the tab list reports. */
	fun adoptLobbyServer() {
		val server = env.server
		if (server.isEmpty()) return
		visits.adopt(server, env.nowMs)
		log { "LOBBY server name now known: $server" }
	}

	/**
	 * Leaves the lobby: out to the via island, then back to [target]. [revisit]: the landing lobby was visited recently
	 * and is left again at once; that is no fruitless hop (no streak, no hop count). Hopping never gives up on its own:
	 * after [HOP_FREE_STREAK] fruitless hops it only slows down (warp rate limits).
	 */
	fun beginHop(reason: String, revisit: Boolean = false, target: IslandWarps.Destination = this.target) {
		this.target = target
		// Remember when this lobby was left; it may be revisited once LobbyVisits.TTL_MS has passed.
		visits.leave(env.nowMs)
		hopAttempts++
		if (!revisit) hopStreak++
		hopSends = 0
		targetSends = 0
		externalArrival = false
		hopBackoffTicks = if (hopStreak <= HOP_FREE_STREAK) 0 else minOf(HOP_BACKOFF_MAX_TICKS, HOP_BACKOFF_STEP_TICKS * (hopStreak - HOP_FREE_STREAK))
		logger.info("{} hopping lobby ({}), hop {} ({} since the last fight)", logName, reason, hopAttempts, hopStreak)
		if (!revisit) host.onHopCounted(reason)
		log { "HOP #$hopAttempts streak=$hopStreak backoff=${hopBackoffTicks}t${if (revisit) " (revisit, not counted)" else ""}: $reason" }
		host.announce("hopping lobby: $reason${if (hopBackoffTicks > 0) " (waiting ${hopBackoffTicks / 20} s first)" else ""}")
		host.onPhase(Phase.HOP_SEND_VIA, "hop: $reason")
	}

	/** A trip to [target] begins, after a short randomised pause; [reason] for the host's state trace. */
	fun beginTrip(reason: String, target: IslandWarps.Destination = this.target) {
		this.target = target
		// The lobbies of the island it leaves cannot be landed in again (a run that starts with a trip remembers none either).
		if (env.island != target.island) visits.reset("")
		tripping = true
		tripSends = 0
		tripLoadingTicks = 0
		tripWait = ""
		tripLastFailure = ""
		targetSends = 0
		tripIsland = env.island
		tripIslandTicks = 0
		tripDelayTicks = jitter(TRIP_START_MIN_TICKS, TRIP_START_MAX_TICKS)
		host.onPhase(Phase.TRIP_SEND, reason)
	}

	/** Moved to another world by something else (server restart, kick to another lobby): wait for the target, no re-hop. */
	fun awaitTarget(reason: String) {
		externalArrival = true
		host.onPhase(Phase.WAIT_TARGET, reason)
	}

	/** The host entered a new state: its [Phase], or null for any other state. Call it from every state change. */
	fun syncPhase(next: Phase?) {
		phase = next
		if (next == Phase.HOP_WAIT_VIA || next == Phase.WAIT_TARGET) {
			arrivalTicks = 0
			settleTicks = if (next == Phase.HOP_WAIT_VIA) jitter(VIA_SETTLE_MIN_TICKS, VIA_SETTLE_MAX_TICKS) else jitter(ARRIVAL_SETTLE_MIN_TICKS, ARRIVAL_SETTLE_MAX_TICKS)
			log { "HOP settle ${settleTicks}t after arriving (randomised)" }
		}
	}

	/** Every client tick while the host is in a [Phase]. */
	fun tick() {
		if (!env.connected) return
		when (phase) {
			Phase.HOP_SEND_VIA -> tickHopSend()
			Phase.HOP_WAIT_VIA -> tickHopWaitVia()
			Phase.WAIT_TARGET -> tickWaitTarget()
			Phase.TRIP_SEND -> tickTripSend()
			Phase.TRIP_WAIT -> tickTripWait()
			null -> Unit
		}
	}

	/**
	 * A chat line: while a trip's warp is pending, Hypixel's final refusal (not unlocked, unknown destination) ends the
	 * trip as a normal end ([BotStopCause.END]). True when it did.
	 */
	fun onChat(text: String): Boolean {
		if (phase != Phase.TRIP_WAIT) return false
		val reply = IslandWarps.reply(text, target) ?: return false
		log { "TRAVEL /warp ${target.warp} refused ($reply): $text" }
		// A clear answer from Hypixel about a missing unlock: a normal end of the run, nothing unexpected happened.
		host.stop(
			when (reply) {
				IslandWarps.Reply.LOCKED -> "${target.name} is not unlocked as a fast travel destination (/warp ${target.warp} refused)"
				IslandWarps.Reply.UNKNOWN_DESTINATION -> "Hypixel does not know the /warp ${target.warp} destination"
			},
			BotStopCause.END,
		)
		return true
	}

	/** The trip for the status line, or null while none runs. */
	fun tripStatus(): String? {
		if (!tripping) return null
		val max = IslandWarps.MAX_SENDS
		val text = when (phase) {
			Phase.TRIP_SEND -> "send ${tripSends + 1}/$max${if (tripWait.isEmpty()) "" else " waits for $tripWait"}"
			Phase.TRIP_WAIT -> "sent ${tripSends}/$max ${host.phaseTicks / 20} s ago (world changed=$worldChanged, island=${env.island})"
			else -> "on ${target.name}, settling in (${arrivalTicks}/${settleTicks}t)"
		}
		return if (tripLastFailure.isEmpty()) text else "$text, last failure: $tripLastFailure"
	}

	private fun tickHopSend() {
		// Lobby Hopping switched off before the first warp went out: the bot is still in its lobby, stay there.
		if (!host.lobbyHopping && hopSends == 0 && !tripping && env.island == target.island) {
			visits.stay()
			host.onHopCancelled("lobby hopping switched off: hop cancelled")
			return
		}
		if (env.screen != ScreenState.NONE) return
		if (host.phaseTicks < hopBackoffTicks || transferCooldownWait("/warp ${via.warp}")) return
		if (host.holdsHop()) return
		send(via)
		hopSends++
		worldChanged = false
		host.onPhase(Phase.HOP_WAIT_VIA, "sent /warp ${via.warp}")
	}

	private fun tickHopWaitVia() {
		if (env.island == via.island) {
			if (++arrivalTicks >= settleTicks && env.screen == ScreenState.NONE && !transferCooldownWait("/warp ${target.warp}")) {
				send(target)
				targetSends = 1
				worldChanged = false
				arrivalTicks = 0
				host.onPhase(Phase.WAIT_TARGET, "sent /warp ${target.warp} from ${via.warp} ${env.server.ifEmpty { "unknown" }}")
			}
			return
		}
		arrivalTicks = 0
		// The warp left no world change at all: the server turned it down (transfer cooldown, rate limit), so send it
		// again instead of waiting out the whole timeout.
		if (!worldChanged && host.phaseTicks > WARP_RETRY_TICKS && hopSends < MAX_WARP_SENDS) {
			hopBackoffTicks = 0
			host.onPhase(Phase.HOP_SEND_VIA, "/warp ${via.warp} had no effect after ${host.phaseTicks}t")
			return
		}
		if (host.phaseTicks > TIMEOUT_TICKS) {
			if (hopSends < MAX_WARP_SENDS) {
				hopBackoffTicks = 0
				host.onPhase(Phase.HOP_SEND_VIA, "${via.warp} timeout")
			} else {
				host.stop("could not reach the ${via.name}", BotStopCause.FAILSAFE)
			}
		}
	}

	private fun tickWaitTarget() {
		val island = env.island
		if (island != target.island) {
			arrivalTicks = 0
			// Off the target again before the trip settled in: judge it as a sent warp again (elsewhere is retried).
			if (tripping) {
				host.onPhase(Phase.TRIP_WAIT, "travel: off ${target.name} again while settling in ($island)")
				return
			}
			if (!externalArrival && targetSends in 1 until MAX_WARP_SENDS && !worldChanged && host.phaseTicks > WARP_RETRY_TICKS &&
				island == via.island && env.screen == ScreenState.NONE && !transferCooldownWait("/warp ${target.warp}")
			) {
				send(target)
				targetSends++
				host.onPhase(Phase.WAIT_TARGET, "resent /warp ${target.warp} (${targetSends}x): the last one had no effect after ${host.phaseTicks}t")
				return
			}
			if (host.phaseTicks > TIMEOUT_TICKS) {
				host.stop(if (externalArrival) "left ${target.name}" else "could not return to ${target.name}", BotStopCause.FAILSAFE)
			}
			return
		}
		arrivalTicks++
		val server = env.server
		if (arrivalTicks < settleTicks || (server.isEmpty() && arrivalTicks < ARRIVAL_SERVER_WAIT_TICKS)) return
		// Every arrival waits for a slow world load's loading screen (outside a hop it would be a failsafe), at most
		// TIMEOUT_TICKS on the target; the trip also for a screen the player opened. The bot starts once it is closed.
		val screen = env.screen
		if (screen != ScreenState.NONE) {
			val loading = screen == ScreenState.LOADING
			if (loading && arrivalTicks > TIMEOUT_TICKS) {
				host.stop("the loading screen did not close within ${TIMEOUT_TICKS / 20} s of arriving on ${target.name}", BotStopCause.FAILSAFE)
				return
			}
			throttled("arrivalScreen", 40) { "HOP on ${target.name}: the hunt waits for the open ${if (loading) "loading" else "player"} screen to close" }
			return
		}
		// The trip let the player use their own screens (the inventory too): the host checks what its start checked.
		if (tripping) {
			host.tripArrivalProblem()?.let { problem ->
				host.stop(problem, BotStopCause.USER)
				return
			}
		}
		val newLobby = server.isEmpty() || server != visits.lobby
		// Only after a bot hop (never with Lobby Hopping off; a hop begun before it was switched off stays in this lobby).
		if (host.lobbyHopping && !externalArrival && server.isNotEmpty() && visits.shouldSkip(server, env.nowMs)) {
			visits.reject()
			logger.info("{} landed in recently visited lobby {}", logName, server)
			visits.clearLobby()
			host.onRevisit("lobby $server was visited ${visits.leftAgoMs(server, env.nowMs) / 1000} s ago")
			return
		}
		visits.arrive(server)
		externalArrival = false
		val trip = tripping
		tripping = false
		host.onArrived(server, newLobby, trip)
	}

	/**
	 * [Phase.TRIP_SEND]: `/warp <target>` once no screen is open and the start pause or retry backoff and Hypixel's
	 * transfer cooldown have passed. Already on the target (a late warp, or the player warped): settle in right away.
	 */
	private fun tickTripSend() {
		trackTripIsland()
		if (env.island == target.island) {
			host.onPhase(Phase.WAIT_TARGET, "travel: on ${target.name} before the next /warp ${target.warp}")
			return
		}
		// The bot's option switched off on the way: no further warp (like Lobby Hopping cancels a pending hop).
		host.tripCancelReason()?.let { reason ->
			host.stop(reason, BotStopCause.USER)
			return
		}
		// The player's own screens pause the trip for as long as they are open; a loading screen that never closes is stuck.
		val screen = env.screen
		tripLoadingTicks = if (screen == ScreenState.LOADING) tripLoadingTicks + 1 else 0
		if (tripLoadingTicks > TIMEOUT_TICKS) {
			host.stop("a loading screen stayed open for ${TIMEOUT_TICKS / 20} s on the way to ${target.name}", BotStopCause.FAILSAFE)
			return
		}
		tripWait = when {
			screen != ScreenState.NONE -> "the open screen"
			host.phaseTicks < tripDelayTicks -> if (tripSends == 0) "the start pause" else "the retry backoff"
			transferCooldownWait("/warp ${target.warp}") -> "the transfer cooldown"
			!env.onSkyBlock -> "the SkyBlock location"
			else -> ""
		}
		if (tripWait.isNotEmpty()) {
			throttled("travelWait", 40) { "TRAVEL /warp ${target.warp} waits for $tripWait" }
			// Out of SkyBlock (lobby, limbo) the warp cannot work; after a world change the location is read within a second.
			if (!env.onSkyBlock && tripIslandTicks > IslandWarps.LOCATION_TIMEOUT_TICKS) {
				host.stop("left SkyBlock on the way to ${target.name}", BotStopCause.FAILSAFE)
			}
			return
		}
		send(target)
		tripSends++
		worldChanged = false
		host.onPhase(
			Phase.TRIP_WAIT,
			"sent /warp ${target.warp} ($tripSends/${IslandWarps.MAX_SENDS}) from ${env.island} " + env.server.ifEmpty { "unknown" },
		)
	}

	/** [Phase.TRIP_WAIT]: the sent warp lands on the target (settle in like after a hop), or failed. */
	private fun tickTripWait() {
		trackTripIsland()
		val island = env.island
		val verdict = IslandWarps.waitVerdict(target.island, island, env.onSkyBlock, worldChanged, host.phaseTicks, tripIslandTicks)
		when (verdict) {
			IslandWarps.Wait.WAIT -> Unit
			IslandWarps.Wait.ARRIVED -> host.onPhase(Phase.WAIT_TARGET, "travel: on ${target.name} ${host.phaseTicks}t after /warp ${target.warp} $tripSends")
			IslandWarps.Wait.NO_EFFECT -> tripFailed(verdict, "had no effect after ${host.phaseTicks / 20} s")
			IslandWarps.Wait.WRONG_ISLAND -> tripFailed(verdict, "landed on ${island.name.lowercase(Locale.ROOT).replace('_', ' ')} instead")
			IslandWarps.Wait.UNKNOWN_ISLAND -> tripFailed(verdict, "landed on an unknown island")
			IslandWarps.Wait.LEFT_SKYBLOCK -> host.stop("left SkyBlock on the way to ${target.name}", BotStopCause.FAILSAFE)
		}
	}

	/** A warp of the trip failed: send it again after a growing backoff, or stop after the last one. */
	private fun tripFailed(verdict: IslandWarps.Wait, why: String) {
		tripLastFailure = why
		val delay = IslandWarps.retryDelayTicks(tripSends, random)
		if (delay == null) {
			val hint = if (verdict == IslandWarps.Wait.NO_EFFECT) "; is ${target.name} unlocked as a fast travel destination?" else ""
			host.stop("could not warp to ${target.name}: /warp ${target.warp} $why ($tripSends tries$hint)", BotStopCause.FAILSAFE)
			return
		}
		tripDelayTicks = delay
		host.onPhase(Phase.TRIP_SEND, "travel: /warp ${target.warp} $why; try ${tripSends + 1}/${IslandWarps.MAX_SENDS} in ${delay}t")
	}

	/** Ticks the reported island has held (the location is reset on every world change and read again). */
	private fun trackTripIsland() {
		val island = env.island
		if (island != tripIsland) {
			tripIsland = island
			tripIslandTicks = 0
		} else {
			tripIslandTicks++
		}
	}

	/** True (and traced, throttled) while the transfer cooldown still blocks [warp]. */
	private fun transferCooldownWait(warp: String): Boolean {
		val remaining = transferCooldown.remainingMs(env.nowMs)
		if (remaining <= 0L) return false
		throttled("hopTransferCooldown", 10) { "HOP $warp waits ${remaining} ms for the transfer cooldown" }
		return true
	}

	private fun send(destination: IslandWarps.Destination) {
		env.sendCommand("warp ${destination.warp}")
	}

	/** Uniform random tick count in [min]..[max], so waits do not repeat to the tick. */
	private fun jitter(min: Int, max: Int): Int = random.nextInt(min, max + 1)

	private inline fun log(message: () -> String) {
		if (trace.enabled) trace.write(message())
	}

	private inline fun throttled(key: String, interval: Int, message: () -> String) {
		if (trace.enabled && trace.isDue(key, interval)) trace.writeThrottled(key, interval, message())
	}

	companion object {
		/** Fruitless hops in a row that go out immediately; later ones wait a growing backoff. */
		const val HOP_FREE_STREAK = 3
		const val HOP_BACKOFF_STEP_TICKS = 5 * 20
		const val HOP_BACKOFF_MAX_TICKS = 30 * 20
		/** Longest wait for an island of a hop, and for a loading screen of an arrival or a trip. */
		const val TIMEOUT_TICKS = 20 * 20
		/** A hop warp without any world change this long after it was sent counts as turned down and is sent again. */
		const val WARP_RETRY_TICKS = 8 * 20
		/** Most sends of each of a hop's two warps. */
		const val MAX_WARP_SENDS = 3
		/** Randomised waits after arriving on the via island / on the target (both at least a second). */
		const val VIA_SETTLE_MIN_TICKS = 22
		const val VIA_SETTLE_MAX_TICKS = 28
		const val ARRIVAL_SETTLE_MIN_TICKS = 24
		const val ARRIVAL_SETTLE_MAX_TICKS = 32
		/** Randomised pause between a trip's start and its first warp (the start line shows first). */
		const val TRIP_START_MIN_TICKS = 10
		const val TRIP_START_MAX_TICKS = 20
		/** An arrival waits this long for the tab list to name the server (a revisit is judged by it). */
		const val ARRIVAL_SERVER_WAIT_TICKS = 60
		/** [LocationTracker.currentIslandSource] in the testmod's dev world. */
		const val DEV_WORLD_SOURCE = "dev-override"
	}
}
