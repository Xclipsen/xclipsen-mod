package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip.Failure
import de.xclipsen.ircbridge.automation.travel.IslandTrip.State
import de.xclipsen.ircbridge.automation.travel.IslandTrip.Target

/** The way on foot to a portal and onto it, in the game or in a test. */
internal interface PortalBody {
	enum class Walk { RUNNING, ARRIVED, FAILED }

	/** Sets out for a place right beside [pad], outside of what [PadGuard] closes; [walk] says how that stands. */
	fun walkTo(pad: TravelPad)
	val walk: Walk
	val walkProblem: String

	/** Turns to [pad] and walks straight on; once per tick. */
	fun board(pad: TravelPad)

	/** The keys are let go. */
	fun release()
}

/** Which portals lead to an island: listed exits ([PadKind.EXIT]) whose blocks are on the maps. Pure. */
internal object PortalRoutes {
	/**
	 * The exits to take one after another to get to [target], the fewest; the part of the island where the first one is
	 * [opens] to a trip by `/warp`. Empty when there is no such way. [closed]: exits that did not work. Without a place on the
	 * island any part of it will do.
	 */
	fun to(target: Target, closed: Set<TravelPad>, opens: (Target) -> Boolean): List<TravelPad> {
		var ends = listOf(emptyList<TravelPad>() to target)
		val seen = hashSetOf(target.island to target.pocket)
		repeat(MOST_PORTALS) {
			val next = ArrayList<Pair<List<TravelPad>, Target>>()
			for ((rest, end) in ends) for (pad in exits) {
				if (pad in closed || pad.to != end.island) continue
				val lands = lands(pad) ?: continue
				if (end.place != null && lands.pocket !== end.pocket) continue
				val start = at(pad)
				if (opens(start)) return listOf(pad) + rest
				if (seen.add(start.island to start.pocket)) next += (listOf(pad) + rest) to start
			}
			ends = next
		}
		return emptyList()
	}

	/** The place of [pad]. */
	fun at(pad: TravelPad) = Target(pad.island, WarpPlace((pad.minX + pad.maxX + 1) / 2.0, pad.minY + 1.0, (pad.minZ + pad.maxZ + 1) / 2.0))

	/** Where [pad] comes out: beside the portal that leads back. Null when nobody knows. */
	private fun lands(pad: TravelPad): Target? = exits.firstOrNull { it.island == pad.to && it.to == pad.island }?.let(::at)

	/** Without the doors and ships that only the island graphs know, and without the Rift, where a visit costs something. */
	private val exits: List<TravelPad> by lazy {
		IslandType.entries.filter { it != IslandType.THE_RIFT }.flatMap { TravelPads.on(it).orEmpty() }
			.filter { it.kind == PadKind.EXIT && "terrain" in it.sure && it.to != IslandType.THE_RIFT }
	}
	private const val MOST_PORTALS = 3
}

/**
 * An [IslandTrip] that also gets to islands no unlocked `/warp` leads to: by the best warp to the first of the
 * [PortalRoutes], there on foot beside the portal, straight onto it, and from the next island on. The loop guard counts the
 * whole way for its target, and where it hits the trip waits instead of failing. Used, and kept off the failsafes, like an
 * [IslandTrip]; the bot has to walk while [State.GOING] unless [expectsMove]. Client thread.
 */
internal class PortalTrip(
	private val trip: IslandTrip,
	private val body: PortalBody,
	/** A line for the player. */
	private val say: (String) -> Unit = {},
	private val log: (String) -> Unit = {},
) {
	private enum class Phase {
		/** [trip] leads to the island of the next portal, or to the target itself. */
		WARP,

		/** Up to the portal. */
		WALK,

		/** Straight onto it. */
		BOARD,

		/** Nothing came of it so far; the world may still change. */
		WAIT,

		/** The player died and is not back yet. */
		AWAY,

		/** Warped to the target too often already ([Failure.TOO_OFTEN]): until the loop guard takes the next one. */
		REST,
	}

	var state = State.IDLE
		private set
	var failure: Failure? = null
		private set
	var failureText = ""
		private set
	private var target: Target? = null
	private var phase = Phase.WARP
	private var portals: List<TravelPad> = emptyList()

	/** The portal that was taken last on this way. */
	private var taken: TravelPad? = null

	/** Exits that did not take the player along, or not to where they should, or that no way led to, in this game. */
	private val closed = HashSet<TravelPad>()
	private var clock = 0L
	private var boardMs = 0L
	private var boardings = 0

	/** Until then a world change is still the portal's. */
	private var moveUntilMs = WarpLimits.NEVER

	/** How often the way began anew after the player was taken off it. */
	private var restarts = 0

	/** It was planned once more already, as a warp or a portal turned out not to work. */
	private var isReplanned = false
	private var restUntilMs = WarpLimits.NEVER

	val expectsMove: Boolean get() = trip.expectsMove || isBoarding || clock < moveUntilMs
	val skipsGuards: Boolean get() = trip.skipsGuards
	private val isBoarding: Boolean get() = state == State.GOING && phase == Phase.BOARD

	/** It walks, by the bot's keys and camera: a screen of the player's own stops the bot then. Otherwise it only waits. */
	val steers: Boolean get() = state == State.GOING && (phase == Phase.WALK || phase == Phase.BOARD)

	/** As [IslandTrip.heldBy]. */
	val heldBy: String? get() = if (state == State.GOING && phase == Phase.WARP) trip.heldBy else null

	/** The minutes it still waits for the loop guard, for the player; null: it does not. */
	val restMinutes: Int? get() = if (state == State.GOING && phase == Phase.REST) ((restUntilMs - clock + 59_999L) / 60_000L).toInt().coerceAtLeast(1) else null

	/** Why neither a warp nor a portal leads to [target], or null. */
	fun blocker(target: Target, now: Long): String? = trip.noWay(target, now)?.takeIf { route(target, now).isEmpty() }

	private fun route(target: Target, now: Long): List<TravelPad> = PortalRoutes.to(target, closed) { trip.noWay(it, now) == null }

	fun start(target: Target, now: Long) {
		restarts = 0
		isReplanned = false
		restUntilMs = WarpLimits.NEVER
		begin(target, now)
	}

	private fun begin(target: Target, now: Long) {
		this.target = target
		clock = now
		portals = if (trip.noWay(target, now) == null) emptyList() else route(target, now)
		if (portals.isNotEmpty()) log("PORTAL TRIP to ${target.label} by ${portals.joinToString()}")
		taken = null
		failure = null
		failureText = ""
		state = State.GOING
		nextLeg(now)
	}

	/** To the next portal, or without one to the target itself; that is no command where the player is there already. */
	private fun nextLeg(now: Long) {
		val goal = target ?: return
		phase = Phase.WARP
		boardings = 0
		trip.start(portals.firstOrNull()?.let(PortalRoutes::at) ?: goal, now, goal)
	}

	fun stop() {
		if (isBoarding) body.release()
		state = State.IDLE
		failure = null
		failureText = ""
		trip.stop()
	}

	/** Once per client tick, also while no player is there. */
	fun tick(now: Long): State {
		clock = now
		val leg = trip.tick(now)
		if (state != State.GOING) return state
		when (phase) {
			Phase.WARP -> when (leg) {
				State.ARRIVED -> {
					// From here on a new world is somebody else's.
					moveUntilMs = now
					portals.firstOrNull()?.let(::walk) ?: run { state = State.ARRIVED }
				}
				State.FAILED -> when (val why = trip.failure ?: Failure.NO_WARP) {
					Failure.TOO_OFTEN -> rest(now)
					else -> {
						// It came out somewhere else, and no warp helps on.
						if (why == Failure.NO_WARP) taken?.let(closed::add)
						fail(why, trip.failureText)
					}
				}
				else -> Unit
			}
			Phase.WALK -> when (body.walk) {
				PortalBody.Walk.RUNNING -> Unit
				PortalBody.Walk.ARRIVED -> {
					phase = Phase.BOARD
					boardMs = now
				}
				PortalBody.Walk.FAILED -> broken("no way to the portal to ${name()} (${body.walkProblem})")
			}
			Phase.BOARD -> board(now)
			Phase.WAIT -> if (now >= moveUntilMs) {
				if (++boardings < MOST_BOARDINGS) walk(portals.first()) else broken("the portal to ${name()} did not take you along")
			}
			Phase.AWAY -> Unit
			Phase.REST -> if (now >= restUntilMs) target?.let { begin(it, now) }
		}
		return state
	}

	private fun rest(now: Long) {
		val target = target ?: return
		val until = now + trip.loopWaitMs(target, now)
		val isNew = until != restUntilMs
		restUntilMs = until
		phase = Phase.REST
		if (isNew) say("${trip.failureText}: the next warp there is in $restMinutes min.")
	}

	private fun walk(pad: TravelPad) {
		phase = Phase.WALK
		body.walkTo(pad)
	}

	private fun board(now: Long) {
		val pad = portals.first()
		if (now - boardMs <= BOARD_MS) return body.board(pad)
		body.release()
		moveUntilMs = now + LATE_MS
		phase = Phase.WAIT
	}

	private fun name(): String = portals.first().to?.displayName.orEmpty()

	private fun broken(reason: String) {
		closed += portals.first()
		fail(Failure.NO_WARP, reason)
	}

	private fun fail(failure: Failure, text: String) {
		if (portals.isNotEmpty()) log("PORTAL TRIP failed (${failure.name.lowercase()}): $text")
		// What is locked or does nothing is known by now: once more, by what else leads there.
		if (failure == Failure.NO_WARP && !isReplanned) target?.takeIf { blocker(it, clock) == null }?.let {
			isReplanned = true
			log("PORTAL TRIP planned again: $text")
			return begin(it, clock)
		}
		this.failure = failure
		failureText = text
		state = State.FAILED
	}

	fun onMessage(text: String, now: Long) = trip.onMessage(text, now)

	/** As [IslandTrip.onWorldChange]. */
	fun onWorldChange(now: Long) {
		clock = now
		trip.onWorldChange(now)
		if (state != State.GOING) return
		if (phase == Phase.BOARD || phase == Phase.WAIT) {
			body.release()
			moveUntilMs = now + LATE_MS
			taken = portals.first()
			portals = portals.drop(1)
			return nextLeg(now)
		}
		if (!trip.expectsMove) return
		// An announced restart, on the way to the portal or while it rests: maybe onto the very island.
		if (phase == Phase.WALK) again(now) else if (phase == Phase.REST) target?.let { begin(it, now) }
	}

	/** The player died: nothing is pressed until [onBack]. A `/warp` does not mind. */
	fun onAway() {
		if (state != State.GOING || phase == Phase.WARP || phase == Phase.REST) return
		if (isBoarding) body.release()
		phase = Phase.AWAY
	}

	/** They stand on an island again: the way to the portal begins anew from there, and maybe it is the target itself. */
	fun onBack(now: Long) {
		if (state != State.GOING) return
		if (phase == Phase.AWAY) again(now) else if (phase == Phase.REST) target?.let { begin(it, now) }
	}

	private fun again(now: Long) {
		val target = target ?: return
		if (++restarts > MOST_RESTARTS) return broken("taken off the way to the portal to ${name()} $restarts times")
		begin(target, now)
	}

	fun statusLine(): String =
		if (portals.isEmpty() && restMinutes == null) trip.statusLine() else "portals=${portals.joinToString().ifEmpty { "-" }}, phase=$phase${restMinutes?.let { " ($it min)" }.orEmpty()}, state=${state.name.lowercase()}, failure=${failureText.ifEmpty { "-" }} | ${trip.statusLine()}"

	private companion object {
		/** Straight on for so long: a few blocks. */
		const val BOARD_MS = 3_000L

		/** The world may change so long after the keys are up. */
		const val LATE_MS = 5_000L
		const val MOST_BOARDINGS = 2
		const val MOST_RESTARTS = 3
	}
}
