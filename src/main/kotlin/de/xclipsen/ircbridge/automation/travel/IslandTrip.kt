package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType

/**
 * Brings the player to another island by `/warp`, one instance per bot: the usable destination with the shortest guessed way
 * to where the bot wants to go there ([Target]), the next one when Hypixel says it is locked, until the player stands on the
 * island. A lobby change, the slow tab list and an announced restart ([ServerRestart]) are part of it. It only sends the
 * command ([WarpCommand]), at most three times in a row; it presses no key and opens no menu, so an island no unlocked warp
 * leads to is [Failure.NO_WARP].
 *
 * The bot calls [tick], [onMessage] and [onWorldChange] all the time it runs, and keeps its failsafes off the move by
 * [expectsMove] and [skipsGuards]: docs/travel-warps.md, "To another island", has the lines. Client thread.
 */
internal class IslandTrip(
	private val world: WarpWorld = ClientWarpWorld,
	private val memory: WarpMemory = WarpWatch.memory,
	private val limits: WarpLimits = WarpWatch.limits,
	/** Fed by the client, not by the trip. */
	private val restart: ServerRestart = WarpWatch.restart,
	private val log: (String) -> Unit = {},
) {
	/** An [island], and the [place] on it the bot goes to next: it decides which warp is the best one, and which can lead there at all. */
	class Target(val island: IslandType, val place: WarpPlace? = null) {
		/** The closed part of the island [place] is in, null in its main part. */
		val pocket: WarpPocket? = place?.let { Warps.pocket(island, it.x, it.y, it.z) }
		/** For the player: "The Park", "Howling Cave, The Park". */
		val label: String = listOfNotNull(pocket?.name, island.displayName).joinToString()

		/** Feet at [view] are on the island and, with a [place], in its part of it. */
		fun isAt(view: WarpView): Boolean =
			view.island == island && (place == null || Warps.pocket(island, view.x, view.y, view.z) === pocket)
	}

	enum class State { IDLE, GOING, ARRIVED, FAILED }

	enum class Failure(
		/** Something went wrong: stop with the alarm. Otherwise the bot may do without this target. */
		val isFailsafe: Boolean,
	) {
		/** No unlocked destination leads there. */
		NO_WARP(false),

		/** The player is where a warp would end something for good ([STAYS]). */
		NOT_FROM_HERE(false),

		/** Hypixel turned the command down or did not answer, twice [WarpCommand.Rules.MODULE]'s sends. */
		REFUSED(false),

		/** A fight (or another thing the player is in) held the command back for [BLOCKED_MS]: go somewhere quiet first. */
		BLOCKED(false),

		/** Warped there [MAX_TRIPS] times in [LOOP_MS] already. */
		TOO_OFTEN(false),

		/** "Warping...", but the player never got there. */
		NO_ARRIVAL(true),

		/** In a lobby or limbo for [OFF_SKYBLOCK_MS]. */
		LEFT_SKYBLOCK(true),
	}

	var state = State.IDLE
		private set
	/** Why it is [State.FAILED]. */
	var failure: Failure? = null
		private set
	/** The same for the player. */
	var failureText = ""
		private set
	/** What it waits for right now, for the status line. */
	var waitingFor = ""
		private set

	/** What the player is in or does that holds the command back right now, or null: nobody but them can end that. */
	var heldBy: String? = null
		private set

	private var target: Target? = null

	/** What the way of this trip leads to in the end: the loop guard counts it for that. */
	private var goal: Target? = null
	private var chosen: Warp? = null
	/** The time of the last call. */
	private var clock = 0L
	private var startedMs = 0L
	private var worldMs = WarpLimits.NEVER
	private var onSkyBlockMs = 0L
	private var offSkyBlock = false
	/** Until then a teleport or a world change is this trip's. */
	private var moveUntilMs = WarpLimits.NEVER
	/** Commands of this trip, whatever warp they were for, and when the last one went out. */
	private var sends = 0
	private var lastSendMs = WarpLimits.NEVER
	/** Rounds of sends without an answer. */
	private var rounds = 0
	/** Hypixel's words when it turned the last command down. */
	private var refusal = ""
	/** This trip is in [trips]. */
	private var counted = false
	/** From when until when only what the player is in held the command back. */
	private var heldSinceMs = 0L
	private var heldUntilMs = WarpLimits.NEVER
	/** When Hypixel took the player along on the last trips, by the [Target.label] of their goal. */
	private val trips = HashMap<String, ArrayDeque<Long>>()

	private val command = WarpCommand(WarpCommand.Rules.MODULE, world, { now, _ -> gate(now) }, log)

	/**
	 * A teleport and a world change are this trip's now, or an announced restart's: from a command until the arrival, for
	 * [UNANSWERED_MS] when Hypixel does not answer it (also when the trip has given up by then). False while the trip only waits,
	 * so that a move somebody else makes is still noticed.
	 */
	val expectsMove: Boolean get() = clock < moveUntilMs

	/** The world changed just now: the tab list may still name the old island, and the inventory may still be empty. */
	private val isSettling: Boolean get() = clock - worldMs < SETTLE_MS

	/**
	 * The bot leaves its whole `BotFailsafe.check` out now: the world has just changed, or the trip waits in a lobby or limbo,
	 * where the hotbar holds other items or none, for SkyBlock or [Failure.LEFT_SKYBLOCK].
	 */
	val skipsGuards: Boolean get() = isSettling || (offSkyBlock && (state == State.GOING || failure == Failure.LEFT_SKYBLOCK))

	/**
	 * Why no trip can lead to [target] now, for the player, or null. For a bot that says before it starts which islands it
	 * leaves out. What is locked is known once the Fast Travel menu was open or a warp there was tried.
	 */
	fun blocker(target: Target, now: Long): String? = noWay(target, now) ?: if (isThere(target)) null else tooOften(target, now)

	/** The same without the loop guard, which only takes patience ([loopWaitMs]). */
	fun noWay(target: Target, now: Long): String? = if (isThere(target)) null else notFromHere(world.view()) ?: noWarp(target, now)

	private fun isThere(target: Target): Boolean = world.view()?.let(target::isAt) == true

	/** So long the loop guard ([Failure.TOO_OFTEN]) still takes no `/warp` on the way to [goal]; 0: it does. */
	fun loopWaitMs(goal: Target, now: Long): Long {
		val last = trips[goal.label] ?: return 0L
		while (last.isNotEmpty() && now - last.first() >= LOOP_MS) last.removeFirst()
		return if (last.size < MAX_TRIPS) 0L else last[last.size - MAX_TRIPS] + LOOP_MS - now
	}

	/**
	 * A new trip, instead of the one under way; at the target already it has [State.ARRIVED] at once. The command goes out in the
	 * first tick nothing holds it back. [goal]: where a way of several trips leads in the end, for the loop guard.
	 */
	fun start(target: Target, now: Long, goal: Target = target) {
		this.target = target
		this.goal = goal
		clock = now
		startedMs = now
		worldMs = maxOf(worldMs, restart.worldMs)
		onSkyBlockMs = now
		offSkyBlock = false
		chosen = null
		sends = 0
		rounds = 0
		refusal = ""
		counted = false
		failure = null
		failureText = ""
		waitingFor = ""
		state = State.GOING
	}

	/** Also what a failed one left behind: the next run's guards must not rest because of it ([skipsGuards]). */
	fun stop() {
		state = State.IDLE
		waitingFor = ""
		failure = null
		failureText = ""
		offSkyBlock = false
	}

	/** Once per client tick, also while no player is there. */
	fun tick(now: Long): State {
		clock = now
		heldBy = null
		val target = target
		if (state != State.GOING || target == null) return state
		val view = world.view()
		offSkyBlock = view == null || view.island == IslandType.NONE
		if (!offSkyBlock) onSkyBlockMs = now
		if (now - onSkyBlockMs >= OFF_SKYBLOCK_MS) return fail(Failure.LEFT_SKYBLOCK, "not back on SkyBlock after ${OFF_SKYBLOCK_MS / 1000} s on the way to ${target.label}")
		if (chosen == null) {
			waitingFor = unknownPlace(view).orEmpty()
			if (view == null || waitingFor.isNotEmpty()) return state
			if (target.isAt(view)) {
				// An earlier trip's command may still take the player away.
				if (!expectsMove || worldMs > lastSendMs) return arrived()
				waitingFor = "the last warp"
				return state
			}
			if (!choose(target, now)) return state
		}
		val before = command.sends
		val result = command.tick(now)
		waitingFor = command.waitingFor
		if (command.sends > before) sent(now)
		return when (result) {
			WarpCommand.Result.Arrived -> arrived()
			is WarpCommand.Result.Failed -> turnedDown(target, result, now)
			WarpCommand.Result.Running ->
				if (heldUntilMs == now && now - heldSinceMs >= BLOCKED_MS) fail(Failure.BLOCKED, "no warp to ${target.label} for ${BLOCKED_MS / 1000} s because of $waitingFor") else state
		}
	}

	/** A chat line, not the action bar. */
	fun onMessage(text: String, now: Long) {
		clock = now
		if (state != State.GOING) return
		val before = command.sends
		command.onMessage(text, now)
		when (val reply = WarpReply.of(text)) {
			WarpReply.Accepted -> if (expectsMove) {
				moveUntilMs = now + MOVE_MS
				count(now)
			}
			// Turned down: no teleport comes.
			is WarpReply.Cooldown -> if (before > 0 && command.sends == 0) moveUntilMs = now
			WarpReply.Locked, WarpReply.Unknown -> if (before > 0) moveUntilMs = now
			WarpReply.TryLater -> if (before > 0) refusal = "Couldn't warp you!"
			is WarpReply.Refused -> if (now - lastSendMs <= WarpCommand.REFUSAL_WINDOW_MS) refusal = reply.line
			null -> Unit
		}
	}

	/**
	 * Another world, not a disconnect; after the client told [restart]. [expectsMove] says after this whether it was the trip's own
	 * warp or an announced restart; without a trip under way it was the restart, and the bot [start]s one back.
	 */
	fun onWorldChange(now: Long) {
		clock = now
		worldMs = now
		if (expectsMove || restart.movedPlayer) moveUntilMs = now + MOVE_MS
	}

	fun statusLine(): String =
		"state=${state.name.lowercase()}, to=${target?.label ?: "-"}, warp=${chosen?.id ?: "-"}, sends=$sends, expectsMove=$expectsMove, skipsGuards=$skipsGuards, " +
			"waiting=${waitingFor.ifEmpty { "-" }}, failure=${failure?.let { "${it.name.lowercase()} ($failureText)" } ?: "-"}"

	// ── Choosing ────────────────────────────────────────────────────────

	/** Blocks of the guessed way from where [warp] lands to the target's place: infinite when none leads there on foot. */
	private fun way(target: Target, warp: Warp): Double {
		val at = memory.landing(warp) ?: return Double.POSITIVE_INFINITY
		return WarpChoice.guess(target.island, at, target.place ?: return 0.0, ticksPerBlock = 1.0)
	}

	/** Every destination that leads to [target], also the locked ones. */
	private fun leading(target: Target): List<WarpChoice.Candidate> = Warps.on(target.island).filter { it.usable }
		.map { WarpChoice.Candidate(it, memory.warpTicks(it), way(target, it)) }.filter { it.onwardTicks.isFinite() }

	private fun notFromHere(view: WarpView?): String? =
		view?.island?.takeIf { it in STAYS }?.let { "a warp would end your visit to ${it.displayName}" }

	private fun noWarp(target: Target, now: Long): String? {
		if (Warps.on(target.island).none { it.usable }) return "no warp a bot takes leads to ${target.island.displayName}"
		val leading = leading(target).map { it.warp }
		return when {
			leading.isEmpty() && target.pocket == null -> "no warp leads to that part of ${target.label}"
			leading.isEmpty() -> "no warp leads to ${target.label}"
			leading.any { memory.isOpen(it, now) } -> null
			else -> "no unlocked warp leads to ${target.label} (${leading.joinToString { "/warp ${it.id}" }})"
		}
	}

	private fun tooOften(goal: Target, now: Long): String? =
		if (loopWaitMs(goal, now) == 0L) null else "warped to ${goal.label} $MAX_TRIPS times in ${LOOP_MS / 60_000} minutes already"

	/** Takes the destination with the shortest way, without a place the island's first one; false: there is none, the trip failed. */
	private fun choose(target: Target, now: Long): Boolean {
		notFromHere(world.view())?.let {
			fail(Failure.NOT_FROM_HERE, it)
			return false
		}
		noWarp(target, now)?.let {
			fail(Failure.NO_WARP, it)
			return false
		}
		if (!counted) tooOften(goal ?: target, now)?.let {
			fail(Failure.TOO_OFTEN, it)
			return false
		}
		val open = leading(target).filter { memory.isOpen(it.warp, now) }
		val best = checkNotNull(WarpChoice.shortest(open)).warp
		log("ISLAND TRIP to ${target.label}: ${open.sortedBy { it.onwardTicks }.joinToString { "${it.warp.id} ${it.onwardTicks.toInt()}" }}")
		chosen = best
		heldUntilMs = WarpLimits.NEVER
		command.begin(best.id, target.label, now) { world.view()?.let { unknownPlace(it) == null && target.isAt(it) } == true }
		return true
	}

	// ── Sending ─────────────────────────────────────────────────────────

	/** Why nobody can say yet where the player is, or null. */
	private fun unknownPlace(view: WarpView?): String? = when {
		view == null -> "the world to load"
		view.island == IslandType.NONE -> "SkyBlock"
		isSettling || (!view.islandKnown && clock - maxOf(startedMs, worldMs) < UNKNOWN_MS) -> "the island to show"
		else -> null
	}

	/** What holds the command back now. */
	private fun gate(now: Long): String? {
		unknownPlace(world.view())?.let { return it }
		// With a gap, a screen or a cooldown in between it starts over.
		val held = if (now - heldUntilMs <= HELD_GAP_MS) now - heldSinceMs else 0L
		val why = limits.blocker(now, WarpLimits.Kind.ISLAND, held, world::situation) ?: return null
		if (limits.waitMs(now, WarpLimits.Kind.ISLAND) == 0L) {
			if (held == 0L) heldSinceMs = now
			heldUntilMs = now
			heldBy = why
		}
		return why
	}

	private fun sent(now: Long) {
		sends++
		refusal = ""
		lastSendMs = now
		moveUntilMs = now + UNANSWERED_MS
		heldUntilMs = WarpLimits.NEVER
	}

	/** Hypixel takes the player along: one of the [MAX_TRIPS]. A refused or locked warp is none. */
	private fun count(now: Long) {
		if (!counted) goal?.let { trips.getOrPut(it.label) { ArrayDeque() } += now }
		counted = true
	}

	// ── Ends ────────────────────────────────────────────────────────────

	private fun turnedDown(target: Target, result: WarpCommand.Result.Failed, now: Long): State {
		log("ISLAND TRIP ${result.reason}")
		val warp = chosen ?: return state
		when (result.cause) {
			WarpCommand.Cause.LOCKED -> memory.lock(warp, now)
			WarpCommand.Cause.UNKNOWN -> memory.switchOff(warp)
			WarpCommand.Cause.NO_ARRIVAL -> return fail(Failure.NO_ARRIVAL, "never got to ${target.label} by /warp ${warp.id}")
			WarpCommand.Cause.NO_ANSWER, WarpCommand.Cause.REFUSED -> {
				limits.pause(now)
				if (++rounds >= ROUNDS) {
					val said = if (refusal.isEmpty()) "Hypixel did not answer" else "Hypixel said: $refusal"
					return fail(Failure.REFUSED, "no warp to ${target.label} after $sends tries, the last one /warp ${warp.id} ($said)")
				}
			}
		}
		choose(target, now)
		return state
	}

	private fun arrived(): State {
		log("ISLAND TRIP arrived at ${target?.label} after $sends send(s)")
		// Another mod may hide the "Warping..." line.
		if (sends > 0) count(clock)
		moveUntilMs = clock
		waitingFor = ""
		state = State.ARRIVED
		return state
	}

	private fun fail(failure: Failure, text: String): State {
		log("ISLAND TRIP failed (${failure.name.lowercase()}): $text")
		this.failure = failure
		failureText = text
		waitingFor = ""
		state = State.FAILED
		return state
	}

	companion object {
		/** Left by a warp they are over: the shaft closes, the run is lost, the Rift Time is spent. */
		private val STAYS = setOf(IslandType.MINESHAFT, IslandType.CATACOMBS, IslandType.KUUDRA_ARENA, IslandType.THE_RIFT)
		/** After a world change: the tab list, the sidebar and the inventory of the new server take this long. */
		const val SETTLE_MS = 3_000L
		/** SkyBlock, but an island nobody knows: leave it anyway after this. */
		private const val UNKNOWN_MS = 10_000L
		const val OFF_SKYBLOCK_MS = 20_000L
		/** A teleport may follow a command Hypixel did not answer for this long. */
		const val UNANSWERED_MS = 10_000L
		/** From "Warping..." or the world change to standing there. */
		private const val MOVE_MS = 20_000L
		private const val ROUNDS = 2
		const val BLOCKED_MS = 60_000L
		/** Longer than this without being held back starts [BLOCKED_MS] over. */
		private const val HELD_GAP_MS = 1_000L
		const val MAX_TRIPS = 3
		const val LOOP_MS = 10 * 60_000L
	}
}
