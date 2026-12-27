package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import java.util.Locale
import java.util.Random
import kotlin.math.hypot

/**
 * The `/warp` of a trip, one instance per traveler: chosen once when the trip starts ([begin]), sent while the player
 * walks on the normal way, so a slow or refused warp costs nothing, and once more as the last way out when the trip is
 * stuck for good ([stuck]). The caller ticks it before it moves the player and does what [Step] says; docs/travel-warps.md
 * has the few lines. It holds the rules of a trip; [WarpChoice] picks, [WarpLimits] says when, [WarpCommand] sends and
 * reads the answers, [WarpFlight] watches the arrival. Nothing is sent outside a trip. Client thread.
 */
internal class TripWarp(
	private val world: WarpWorld = ClientWarpWorld,
	private val memory: WarpMemory = WarpWatch.memory,
	private val limits: WarpLimits = WarpWatch.limits,
	private val random: Random = Random(),
	private val log: (String) -> Unit = {},
) {
	enum class Step {
		/** Nothing to do: walk on. */
		WALK,

		/**
		 * Keys up and no planning: the teleport just came, it comes in a moment and lands beside a pad, or the player is
		 * stuck and the warp is on its way. [WALK] after it: no teleport came, go on with the trip.
		 */
		STAND,

		/** Once after a warp: plan the way from the feet, for the same trip. */
		LANDED,

		/** Once: the warp led somewhere else, or it was the last way out and did not come ([failure]). Stop with the alarm. */
		FAILED,
	}

	/** Why it is [Step.FAILED], for the player. */
	var failure = ""
		private set
	/** At [Step.LANDED]: the island is the same but the server is another one, so what was found there is gone. */
	var lobbyChanged = false
		private set

	private var goal: TravelGoal? = null
	private var ticksPerBlock = 0.0
	private var wayTicks = 0.0
	/** Ticks since [begin]: what the way alone would be shorter by now. */
	private var walked = 0

	private var chosen: WarpChoice.Candidate? = null
	/** The last command's teleport, also when the trip gave it up and it may still come ([lateUntilMs]). */
	private var flight: WarpFlight? = null
	private var lateUntilMs = 0L
	/** The warp is the way out of being stuck: until this time, then the alarm. */
	private var stuckUntilMs = 0L
	private val isStuck: Boolean get() = stuckUntilMs > 0L
	private var tookWayOut = false
	/** The warp that set this trip's feet down: stuck after it, it leads nowhere. */
	private var took: Warp? = null
	/** Which landings may be the way out ([stuck]). */
	private var leadsOut: (WarpPlace) -> Boolean = { true }
	/** Ticks left of the drawn pause before the command. */
	private var pause = 0
	/** The caller is in a teleport of its own, on a climb or in a leap: no warp into that. */
	private var hopping = false

	private val command = WarpCommand(WarpCommand.Rules.TRIP, world, ::gate, log)

	/** A warp is out and its teleport to be expected: start no other one. */
	val isSent: Boolean get() = (chosen != null && command.isSent) || flight?.let { it.accepted && it.state == WarpFlight.State.WAITING } ?: false

	/**
	 * A new trip to [goal]. [ticksPerBlock] is the player's pace on it and [wayTicks] the time of the planned way alone, null
	 * when it is not known to the end (then it is guessed). Not to be called again for the same trip, nor when the module
	 * does not want warps.
	 */
	fun begin(goal: TravelGoal, ticksPerBlock: Double, wayTicks: Double? = null, now: Long = System.currentTimeMillis()) {
		cancel()
		tookWayOut = false
		took = null
		walked = 0
		this.goal = goal
		this.ticksPerBlock = ticksPerBlock
		expire(now)
		val view = world.view()
		if (view == null || flight?.resume(view) == false) flight = null
		view ?: return
		this.wayTicks = wayTicks ?: guess(goal, view.island, view.x, view.y, view.z)
		choose(now)
	}

	/**
	 * The trip is stuck for good: true when a warp gets the player out (then keep calling [tick]), false for the alarm at
	 * once: no usable warp here whose landing [leadsOut] (any other one when the trip's own warp led into this or no way on
	 * foot leads to the goal), the way out was already taken on this trip or in the last
	 * [STUCK_AGAIN_MS], or the limits would not let one go in time. [urgent]: something hurts there, it goes at once or not at all.
	 */
	fun stuck(now: Long = System.currentTimeMillis(), urgent: Boolean = false, leadsOut: (WarpPlace) -> Boolean = { true }): Boolean {
		if (isStuck) return true
		if (tookWayOut || now < limits.lastStuckMs + STUCK_AGAIN_MS) return false
		this.leadsOut = leadsOut
		val wait = if (urgent) URGENT_WAIT_MS else STUCK_WAIT_MS
		if (!isSent && (limits.waitMs(now, WarpLimits.Kind.STUCK) > wait || !chooseWayOut(now))) return false
		if (urgent) pause = 0
		tookWayOut = true
		stuckUntilMs = now + wait
		return true
	}

	/** Once per client tick, before the caller moves the player; [hopping] while a teleport of the caller is in flight, or it climbs or leaps. */
	fun tick(hopping: Boolean = false, now: Long = System.currentTimeMillis()): Step {
		this.hopping = hopping
		walked++
		if (flight?.changingServer == true && now >= lateUntilMs) return fail("the warp changed the server and never arrived")
		expire(now)
		if (chosen == null && flight == null) return if (isStuck) fail("the warp never arrived") else Step.WALK
		val view = world.view()
		flight?.let { flying ->
			when (flying.tick(view)) {
				WarpFlight.State.SETTLING -> return Step.STAND
				WarpFlight.State.READY -> return landed(flying, now)
				WarpFlight.State.LOST -> return fail("the warp led to another island")
				WarpFlight.State.WAITING -> Unit
			}
			// Whoever arrives running slides on, onto a pad or into a corner; steps before the teleport lead nowhere anyway.
			if (flying.isSure) return Step.STAND
		}
		val target = chosen ?: return if (isStuck) Step.STAND else Step.WALK
		if (!command.isSent) {
			if (isStuck) {
				if (now >= stuckUntilMs) return fail("no warp out of here because of ${command.waitingFor.ifEmpty { "no answer" }}")
			} else {
				if (view != null && view.islandKnown && view.island != target.warp.island) return drop("another island")
				if (!WarpChoice.pays(wayTicks - walked, target.ticks)) return drop("no longer worth it")
			}
		}
		val sends = command.sends
		val result = command.tick(now)
		if (command.sends > sends) {
			lateUntilMs = now + LATE_MS
			if (flight == null && view != null) flight = WarpFlight(target.warp, memory.landing(target.warp), view, draw(LOOK_TICKS))
		}
		if (result is WarpCommand.Result.Failed) return turnedDown(target, result, now)
		return if (isStuck) Step.STAND else Step.WALK
	}

	/** The time is over in which its teleport can come: a later jump is not this warp's. */
	private fun expire(now: Long) {
		if (now >= lateUntilMs && flight?.state == WarpFlight.State.WAITING) flight = null
	}

	/** A chat line: Hypixel's answers to the warp. */
	fun onMessage(text: String, now: Long = System.currentTimeMillis()) {
		val flying = flight ?: return
		val sends = command.sends
		command.onMessage(text, now)
		if (sends > 0 && command.sends == 0) {
			// Turned down for the cooldown: no teleport comes.
			flight = null
		} else if (!flying.accepted && WarpReply.of(text) == WarpReply.Accepted) {
			flying.accepted = true
			lateUntilMs = now + LATE_MS
			limits.onTripWarp(now)
		}
	}

	/** Whether feet that suddenly are at ([x], [y], [z]) got there by this warp, for the caller's teleport check. */
	fun ownTeleport(x: Double, y: Double, z: Double, now: Long = System.currentTimeMillis()): Boolean {
		expire(now)
		return flight?.explains(x, y, z) ?: false
	}

	/**
	 * The trip ended, or the player moves themselves: nothing more is sent. A teleport still under way is known for a
	 * while ([LATE_MS]), one that came is over.
	 */
	fun cancel() {
		chosen = null
		if (flight?.landed != null) flight = null
		stuckUntilMs = 0L
		lobbyChanged = false
		failure = ""
	}

	fun statusLine(): String =
		if (chosen == null) "none" else "${if (isStuck) "way out " else ""}${command.statusLine()}"

	// ── Choosing ────────────────────────────────────────────────────────

	/**
	 * Ticks from ([x], [y], [z]), a landing or where the feet are, to the [goal] without a map; infinite when no way on foot
	 * leads there because one of the two is in a pocket of the island ([Warps.pocket]). Once the trip's own warp led nowhere,
	 * the pockets are in doubt too.
	 */
	private fun guess(goal: TravelGoal, island: IslandType, x: Double, y: Double, z: Double): Double {
		val cell = goal.nearest(x, y, z)
		val gx = BlockPos.getX(cell) + 0.5
		val gy = BlockPos.getY(cell).toDouble()
		val gz = BlockPos.getZ(cell) + 0.5
		if (took == null && Warps.pocket(island, x, y, z) !== Warps.pocket(island, gx, gy, gz)) return Double.POSITIVE_INFINITY
		val around = if (Warps.leadsAround(island, x, y, z, gx, gy, gz)) WarpChoice.AROUND_BLOCKS else 0.0
		return WarpChoice.estimate(hypot(gx - x, gz - z) + around, gy - y, ticksPerBlock)
	}

	private fun candidates(now: Long, leadsOut: (WarpPlace) -> Boolean = { true }): List<WarpChoice.Candidate> {
		val island = world.view()?.island ?: return emptyList()
		val goal = goal ?: return emptyList()
		return memory.usable(island, now).mapNotNull { warp ->
			val at = memory.landing(warp)?.takeIf { warp !== took && leadsOut(it) } ?: return@mapNotNull null
			val onward = guess(goal, island, at.x, at.y, at.z).takeIf(Double::isFinite) ?: return@mapNotNull null
			WarpChoice.Candidate(warp, memory.warpTicks(warp), onward * WarpChoice.ONWARD_FACTOR)
		}
	}

	private fun choose(now: Long) {
		val decision = WarpChoice.choose(wayTicks - walked, candidates(now))
		decided(decision)
		decision.chosen?.let { take(it, now) }
	}

	private fun chooseWayOut(now: Long): Boolean {
		val candidates = if (took == null && wayTicks.isFinite()) candidates(now, leadsOut) else candidates(now)
		val best = WarpChoice.shortest(candidates)
		decided(WarpChoice.Decision(best, wayTicks, candidates, if (best == null) "stuck, no usable warp here" else "stuck, /warp ${best.warp.id} is the way out"))
		take(best ?: return false, now)
		return true
	}

	private fun take(candidate: WarpChoice.Candidate, now: Long) {
		chosen = candidate
		pause = draw(PAUSE_TICKS)
		command.begin(candidate.warp.id, candidate.warp.id, now) { false }
	}

	/** What holds the command back now; the drawn pause runs in the ticks nothing else does. */
	private fun gate(now: Long, retry: Boolean): String? {
		if (hopping) return "another teleport"
		if (flight != null && command.sends == 0) return "the last warp"
		val kind = if (retry) WarpLimits.Kind.RETRY else if (isStuck) WarpLimits.Kind.STUCK else WarpLimits.Kind.TRIP
		return limits.blocker(now, kind, world::situation) ?: if (!retry && pause-- > 0) "a short pause" else null
	}

	private fun draw(ticks: IntRange): Int = ticks.first + random.nextInt(ticks.last - ticks.first + 1)

	// ── Ends ────────────────────────────────────────────────────────────

	private fun landed(flying: WarpFlight, now: Long): Step {
		note("arrived after ${flying.ticks}t, slid ${String.format(Locale.ROOT, "%.1f", flying.slid)}${if (flying.elsewhere) ", not where it should land" else ""}${if (flying.lobbyChanged == true) ", another server" else ""}")
		// Also without a "Warping..." line (another mod may hide it).
		limits.onTripWarp(now)
		if (isStuck) limits.onStuckWarp(now)
		took = flying.warp
		cancel()
		flight = null
		lobbyChanged = flying.lobbyChanged == true
		return Step.LANDED
	}

	/** Walk on without this warp. */
	private fun drop(why: String): Step {
		note("dropped, $why")
		chosen = null
		return Step.WALK
	}

	private fun fail(reason: String): Step {
		note("failed, $reason")
		cancel()
		flight = null
		failure = reason
		return Step.FAILED
	}

	private fun turnedDown(target: WarpChoice.Candidate, result: WarpCommand.Result.Failed, now: Long): Step {
		note(result.reason)
		chosen = null
		// Without an answer the teleport may still come late.
		if (result.cause != WarpCommand.Cause.NO_ANSWER) flight = null
		when (result.cause) {
			WarpCommand.Cause.LOCKED -> memory.lock(target.warp, now)
			WarpCommand.Cause.UNKNOWN -> memory.switchOff(target.warp)
			else -> {
				limits.pause(now)
				return if (isStuck) fail(result.reason) else Step.WALK
			}
		}
		if (isStuck) return if (chooseWayOut(now)) Step.STAND else fail(result.reason)
		choose(now)
		return Step.WALK
	}

	private fun decided(decision: WarpChoice.Decision) {
		log("TRIP WARP $decision")
		WarpWatch.lastDecision = decision.toString()
	}

	private fun note(line: String) {
		log("TRIP WARP $line")
		WarpWatch.lastDecision += " | $line"
	}

	companion object {
		private val PAUSE_TICKS = 6..18
		/** Ticks to stand at the landing before the feet go on. */
		private val LOOK_TICKS = 4..10
		const val MEAN_LOOK_TICKS = 7.0
		const val STUCK_AGAIN_MS = 60_000L
		/** How long a stuck player waits for the limits to let the warp go: longer than the 5 s and a fight just over. */
		const val STUCK_WAIT_MS = 15_000L
		/** The same in lava, where five seconds are the whole health: long enough for the gap after the last command. */
		const val URGENT_WAIT_MS = 2_000L
		/** So long after the command its teleport may still come. */
		private const val LATE_MS = 10_000L
	}
}
