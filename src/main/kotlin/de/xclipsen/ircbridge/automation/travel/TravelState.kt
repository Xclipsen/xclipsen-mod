package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.Traveler.Event
import de.xclipsen.ircbridge.automation.travel.Traveler.Failure
import de.xclipsen.ircbridge.automation.travel.Traveler.Phase
import de.xclipsen.ircbridge.automation.travel.Traveler.Status
import de.xclipsen.ircbridge.automation.travel.Traveler.Trip
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlin.math.abs

/**
 * What a [Traveler] is about, without the game (pure, unit-tested): the goal, the phase, the trip, and how often a trip
 * may plan again, stall or get no closer before it is given up. [Traveler] moves the body by it. Every change of a trip
 * goes to [emit].
 */
internal class TravelState(private val emit: (Event) -> Unit = {}) {
	var phase = Phase.IDLE
	val status: Status get() = phase.status

	var goal: TravelGoal? = null
		private set
	var label = ""
		private set

	/** The last trip (running or finished), null before the first. */
	var trip: Trip? = null
		private set
	var tripCount = 0
		private set

	/** Why the last goal was given up, null while none was. */
	var failure: Failure? = null
		private set
	var failureText = ""
		private set

	/** A trip is under way (also while it waits, [Phase.HOLDING]). */
	val hasOpenTrip: Boolean get() = trip?.outcome?.isEmpty() == true

	/**
	 * The steps ([WalkSearch.edgeKey]) this trip stalled on: its next plans go around them, and so does a survey for the
	 * next trip; that one then starts without them (a mob that stood there is long gone).
	 */
	val banned = LongOpenHashSet()

	private var stalls = 0
	private var waits = 0
	/** Where another player held the feet up last ([heldUp]). */
	private var heldUpX = Double.NaN
	private var heldUpZ = Double.NaN
	/** The plans [MAX_REPLANS] is for: those after a [WalkRescue] step have their own end. */
	private var surprises = 0
	/** The closest straight distance to the goal after a leg so far, and the legs in a row without getting closer. */
	private var closest = 0.0
	private var stuckLegs = 0
	/** Since when the open trip waits ([hold]), -1 while it does not. */
	private var heldSince = -1L

	/**
	 * A new, moved or repeated goal; true when a way to it is to be planned. The goal of the trip under way, reached or
	 * given up, changes nothing, nor does one that still holds at the end of the way under the feet. With [newWay] (a way
	 * to it is known already) it is a new trip in any case.
	 */
	fun goTo(goal: TravelGoal, label: String, tick: Long, newWay: Boolean = false): Boolean {
		val waiting = phase == Phase.IDLE || phase == Phase.PAUSED || phase == Phase.HOLDING || phase == Phase.SURVEYING
		if (!newWay) {
			if (goal == this.goal) {
				if (!waiting) return false
				failure = null
				if (heldSince >= 0) trip?.let { it.heldTicks += tick - heldSince }
				heldSince = -1L
				phase = Phase.REPLANNING
				return true
			}
			val end = trip?.takeIf { hasOpenTrip && this.goal?.contains(it.end) == true }?.end
			if (!waiting && phase != Phase.REPLANNING && end != null && goal.contains(end)) {
				this.goal = goal
				this.label = label
				return false
			}
		}
		finishTrip("new goal", tick)
		this.goal = goal
		this.label = label
		failure = null
		phase = Phase.REPLANNING
		return true
	}

	/**
	 * The trip to [goal] begins on [path], or [inLegs]: then [path] is only the cell under the feet and the way is planned
	 * leg by leg. True when the feet are there already.
	 */
	fun begin(tick: Long, start: Long, spot: Long, path: WalkPath, inLegs: Boolean, distance: Double): Boolean {
		val trip = Trip(++tripCount, tick, start, spot, label, inLegs, path)
		this.trip = trip
		banned.clear()
		stalls = 0
		waits = 0
		heldUpX = Double.NaN
		surprises = 0
		closest = distance
		stuckLegs = 0
		val here = if (inLegs) goal?.contains(start) == true else path.cells.size == 1
		if (here) {
			trip.endTick = tick
			trip.outcome = "here"
			phase = Phase.ARRIVED
			emit(Event("TRIP", trip, "here"))
			return true
		}
		emit(Event("TRIP", trip, "start"))
		return false
	}

	/**
	 * The feet reached the end of the way: the goal, or the end of a leg, where the next one is planned. A listener may
	 * [hold] the trip on the LEG_END event first.
	 */
	fun endOfWay(tick: Long, distance: Double) {
		val trip = trip ?: return
		if (!trip.inLegs || goal?.contains(trip.end) == true) {
			phase = Phase.ARRIVED
			return finishTrip("arrived", tick)
		}
		stuckLegs = if (distance > closest - LEG_PROGRESS) stuckLegs + 1 else 0
		closest = minOf(closest, distance)
		if (stuckLegs >= MAX_STUCK_LEGS || trip.legs >= MAX_LEGS) {
			return fail(Failure.NO_WAY, "$label stays ${Traveler.fmt(distance)} blocks away", tick)
		}
		phase = Phase.REPLANNING
		emit(Event("LEG_END", trip, "${trip.legs} done, ${Traveler.fmt(distance)} blocks to go"))
	}

	/** The next leg is planned. */
	fun leg(reason: String) {
		val trip = trip ?: return
		trip.legs++
		phase = Phase.REPLANNING
		emit(Event("LEG", trip, reason))
	}

	/** The way is planned again for [reason]; false when that happened too often and the trip is given up ([rescued]: does not count). */
	fun replan(reason: String, tick: Long, rescued: Boolean = false): Boolean {
		val trip = trip ?: return false
		trip.replans++
		if (!rescued) surprises++
		emit(Event("REPLAN", trip, reason))
		if (surprises > MAX_REPLANS) {
			fail(Failure.STUCK, "too many replans ($reason)", tick)
			return false
		}
		phase = Phase.REPLANNING
		return true
	}

	/** No plan can start here (the feet stand on no walkable cell): false when that lasted too long. */
	fun waitForGround(): Boolean = ++waits <= MAX_WAITS

	/** Another player holds the feet up at ([x], [z]): false when one just did here, so the way around them led nowhere. */
	fun heldUp(x: Double, z: Double): Boolean {
		val again = abs(x - heldUpX) < SAME_PLACE && abs(z - heldUpZ) < SAME_PLACE
		heldUpX = x
		heldUpZ = z
		return !again
	}

	/** One more stall of the trip: how many it has now. */
	fun stalled(at: String): Int {
		val trip = trip ?: return 0
		trip.stalls++
		stalls++
		emit(Event("STALL", trip, "$stalls $at"))
		return stalls
	}

	/** The goal is given up. The same goal again does nothing until [stop] or another one. */
	fun fail(failure: Failure, text: String, tick: Long, outcome: String = "gave up") {
		this.failure = failure
		failureText = text
		phase = Phase.FAILED
		finishTrip(outcome, tick)
	}

	/** The trip waits where it is, which is no travel time ([Trip.heldTicks]); its goal again goes on with it, another one ends it. */
	fun hold(tick: Long) {
		if (hasOpenTrip && heldSince < 0) heldSince = tick
		phase = Phase.HOLDING
	}

	fun pause(tick: Long, outcome: String = "paused") {
		finishTrip(outcome, tick)
		phase = Phase.PAUSED
	}

	fun stop(tick: Long) {
		finishTrip("stopped", tick)
		banned.clear()
		goal = null
		failure = null
		phase = Phase.IDLE
	}

	private fun finishTrip(outcome: String, tick: Long) {
		heldSince = -1L
		val trip = trip ?: return
		if (!hasOpenTrip) return
		trip.endTick = tick
		trip.outcome = outcome
		emit(Event("TRIP", trip, "end"))
	}

	companion object {
		const val MAX_REPLANS = 6
		const val MAX_WAITS = 8
		/** A leg must bring the feet this much closer (blocks); this many in a row that do not, or this many in all, end the trip. */
		const val LEG_PROGRESS = 4.0
		const val MAX_STUCK_LEGS = 2
		const val MAX_LEGS = 24
		/** Held up by another player within this of the last time (blocks): the same place ([heldUp]). */
		const val SAME_PLACE = 1.0

		/** At [tick] the teleport of the warp click at [clickTick] may still come: none did yet ([landedClickTick]). */
		fun lateWarp(tick: Long, clickTick: Long, landedClickTick: Long): Boolean =
			clickTick >= 0L && clickTick != landedClickTick && tick - clickTick in 0L..LATE_WARP_TICKS

		/** A given-up warp click's teleport may still come this long after the click (ticks). */
		const val LATE_WARP_TICKS = 30L
		/** Ticks after a landing in which a position jump still counts as the warp's (a late correction packet). */
		const val OWN_TELEPORT_GRACE_TICKS = 2L
	}
}
