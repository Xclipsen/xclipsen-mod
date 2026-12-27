package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.Traveler.Event
import de.xclipsen.ircbridge.automation.travel.Traveler.Failure
import de.xclipsen.ircbridge.automation.travel.Traveler.Phase
import de.xclipsen.ircbridge.automation.travel.Traveler.Status
import de.xclipsen.ircbridge.automation.travel.Traveler.Trip
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlin.math.abs
import kotlin.math.max

/**
 * What a [Traveler] is about, without the game (pure, unit-tested): the goal, the phase, the trip, and how often a trip
 * may plan again, stall or get no closer before it is given up. [Traveler] moves the body by it. Every change of a trip
 * goes to [emit].
 */
internal class TravelState(
	/** A way that ends on this feet cell leads to the goal. */
	private val reaches: (TravelGoal, Long) -> Boolean = TravelGoal::contains,
	private val emit: (Event) -> Unit = {},
) {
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

	/** The leaps this trip did not get over. */
	val missed = MissedLeaps()

	/** Chunks that were loaded where this trip turned back ([Traveler]): what was seen of the world is forgotten once it is unloaded. */
	val seen = LongOpenHashSet()

	/** Replans, stalls and waits since the trip last got on by [TROUBLE_PROGRESS] blocks ([gotOn]), and how far the goal was then. */
	var replansHere = 0
		private set
	private var stalls = 0
	private var waits = 0
	/** Where another player held the feet up last ([heldUp]). */
	private var heldUpX = Double.NaN
	private var heldUpZ = Double.NaN
	private var troubleAt = 0.0
	/** The closest the trip ever was to the goal (straight distance), and how much way it had behind it then ([isLost]). */
	private var closest = 0.0
	private var wayAtClosest = 0.0
	/** Searches in a row from the same place that led nowhere. */
	private var emptyLegs = 0
	/** The goal was in the loaded world at some time of the trip: a way to it that is not known leads round all of that ([looksOn]). */
	var knowsGoal = false
		private set
	/** What the first way out of the loaded world to such a goal promised to cost from the start of the trip on. */
	private var promised = Double.NaN
	/** Nothing out there leads to the goal: from now on only a known way will do. */
	var looked = false
		private set
	/** Since when the open trip waits ([hold]), -1 while it does not. */
	private var heldSince = -1L

	/**
	 * A new, moved or repeated goal; true when a way to it is to be planned. The goal of the trip under way, reached or
	 * given up, changes nothing, nor does one that still holds at the end of the way under the feet. With [newWay] (a way
	 * to it is known already) it is a new trip in any case. While the feet are [moving] on a way they stay on it until the
	 * new one is there.
	 */
	fun goTo(goal: TravelGoal, label: String, tick: Long, newWay: Boolean = false, moving: Boolean = false): Boolean {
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
			val end = trip?.takeIf { hasOpenTrip && isAtGoal(it.end) }?.end
			if (!waiting && phase != Phase.REPLANNING && phase != Phase.DIVING && end != null && reaches(goal, end)) {
				this.goal = goal
				this.label = label
				return false
			}
		}
		finishTrip("new goal", tick)
		this.goal = goal
		this.label = label
		failure = null
		if (!moving) phase = Phase.REPLANNING
		return true
	}

	private fun isAtGoal(cell: Long): Boolean = goal?.let { reaches(it, cell) } == true

	/** The way ends at the goal, but [cell], beside its end, is none. */
	fun isShortOf(cell: Long): Boolean = trip?.let { isAtGoal(it.end) } == true && !isAtGoal(cell)

	/**
	 * The trip to [goal] begins on [path], or [inLegs]: then [path] is only the cell under the feet and the way is planned
	 * leg by leg. True when the feet are there already; not when the body still [sinks] to it.
	 */
	fun begin(tick: Long, start: Long, spot: Long, path: WalkPath, inLegs: Boolean, distance: Double, sinks: Boolean = false): Boolean {
		val trip = Trip(++tripCount, tick, start, spot, label, inLegs, path)
		this.trip = trip
		banned.clear()
		missed.clear()
		seen.clear()
		replansHere = 0
		stalls = 0
		waits = 0
		heldUpX = Double.NaN
		troubleAt = distance
		closest = distance
		wayAtClosest = 0.0
		emptyLegs = 0
		knowsGoal = false
		promised = Double.NaN
		looked = false
		val here = if (inLegs) isAtGoal(start) else path.cells.size == 1
		if (here && !sinks) {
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
		if (!trip.inLegs || isAtGoal(trip.end)) {
			phase = Phase.ARRIVED
			return finishTrip("arrived", tick)
		}
		phase = Phase.REPLANNING
		emit(Event("LEG_END", trip, "${trip.legs} done, ${Traveler.fmt(distance)} blocks to go"))
	}

	/** The goal is in the loaded world now. */
	fun seesGoal() {
		knowsGoal = true
	}

	/**
	 * The best way to a goal in the loaded world leads out of that, by what is known in [whole] blocks from the start of the trip.
	 * It is worth one look: true until such a way costs clearly more than the first one promised. Then what lay there leads nowhere.
	 */
	fun looksOn(whole: Double): Boolean {
		if (promised.isNaN()) promised = whole
		if (whole > promised + max(LOOK_BLOCKS, promised * LOOK_SHARE)) looked = true
		return !looked
	}

	/** No way leads on from here to the goal, [distance] blocks away. False: the last time, or it [looked]; the world beyond may still have been loading. */
	fun nowhereToGo(tick: Long, distance: Double): Boolean {
		if (!looked && ++emptyLegs < MAX_EMPTY_LEGS) return true
		fail(Failure.NO_WAY, "no way leads closer than ${Traveler.fmt(distance)} blocks to $label", tick)
		return false
	}

	/**
	 * A way was found with [distance] blocks to the goal and [way] blocks behind the trip. True when it only goes round in
	 * circles: what was seen of the world is forgotten once it is unloaded, so a trip may head for the same dead end again. One
	 * that leads [toGoal] may go round as far as it wants.
	 */
	fun isLost(distance: Double, way: Double, toGoal: Boolean): Boolean {
		emptyLegs = 0
		if (toGoal || distance < closest - LEG_PROGRESS) {
			closest = minOf(closest, distance)
			wayAtClosest = way
		}
		return way - wayAtClosest > maxOf(LOST_BLOCKS, LOST_FACTOR * closest)
	}

	/** The next leg is planned, or found while the feet are still on the one before it. */
	fun leg(reason: String) {
		val trip = trip ?: return
		trip.legs++
		emit(Event("LEG", trip, reason))
	}

	/** A long way may have trouble at several places: what counts is how often on the last stretch ([distance] to the goal). */
	private fun gotOn(distance: Double) {
		if (distance > troubleAt - TROUBLE_PROGRESS) return
		troubleAt = distance
		replansHere = 0
		stalls = 0
		waits = 0
	}

	/** The way is planned again for [reason]; false when that happened too often around here and the trip is given up ([rescued]: after a [WalkRescue] step, which has its own end, it does not count). */
	fun replan(reason: String, tick: Long, distance: Double, rescued: Boolean = false): Boolean {
		val trip = trip ?: return false
		gotOn(distance)
		trip.replans++
		if (!rescued) replansHere++
		emit(Event("REPLAN", trip, reason))
		if (replansHere > MAX_REPLANS) {
			fail(Failure.STUCK, "too many replans ($reason)", tick)
			return false
		}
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

	/** One more stall of the trip: how many it has now around here. */
	fun stalled(at: String, distance: Double): Int {
		val trip = trip ?: return 0
		gotOn(distance)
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
		missed.clear()
		seen.clear()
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
		const val TROUBLE_PROGRESS = 16.0
		/** Nearer to the goal than before counts from this many blocks on. */
		const val LEG_PROGRESS = 4.0
		/** Held up by another player within this of the last time (blocks): the same place ([heldUp]). */
		const val SAME_PLACE = 1.0
		const val MAX_EMPTY_LEGS = 3
		/** A look at the world that is not loaded may cost so many blocks more than it promised (a detour round a mob, a stall), or this share of that: a quarter of the ways there do. */
		const val LOOK_BLOCKS = 16.0
		const val LOOK_SHARE = 0.5
		/** So much way without getting nearer is lost: a detour may be long, more so with a far goal. */
		const val LOST_BLOCKS = 1000.0
		const val LOST_FACTOR = 4.0

		/** At [tick] the teleport of the warp click at [clickTick] may still come: none did yet ([landedClickTick]). */
		fun lateWarp(tick: Long, clickTick: Long, landedClickTick: Long): Boolean =
			clickTick >= 0L && clickTick != landedClickTick && tick - clickTick in 0L..LATE_WARP_TICKS

		/** A given-up warp click's teleport may still come this long after the click (ticks). */
		const val LATE_WARP_TICKS = 30L
		/** Ticks after a landing in which a position jump still counts as the warp's (a late correction packet). */
		const val OWN_TELEPORT_GRACE_TICKS = 2L
	}
}
