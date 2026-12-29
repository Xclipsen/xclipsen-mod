package de.xclipsen.ircbridge.fairysouls

import java.util.Locale

/** What a [SoulRun] sees and does in the game ([AutoFairySoulsBot]; a fake one in its tests). */
internal interface SoulBody {
	enum class Trip { RUNNING, ARRIVED, FAILED }

	/** Which places to click a soul from; what comes first needs less. */
	enum class Stand {
		/** Wherever in a cell the way ends. */
		MIDDLE,

		/** An exact spot, reached with small sneaked steps ([step]): beside the middle of a cell, or at its edge. */
		SPOT,

		/** A spot to jump on, with the click in the air. */
		HOP,
	}

	enum class Click {
		/** Still turning to the soul, or something is in front of it. */
		NOT_YET,

		/** The click goes out. */
		SENT,

		/** No soul's armor stand is there. */
		NO_STAND,
	}

	/** Client ticks; only differences count. */
	val tick: Long
	val x: Double
	val y: Double
	val z: Double

	/** The cell the feet are in, as [goToStand] names it; null on none. */
	val cell: Long?

	/** What is known of the island's souls now. */
	fun status(): IslandSouls

	/** Opens the game's menu with the counts; [counts] says how that stands. */
	fun readCounts()

	/** Drops [readCounts], also a menu that is still to come. */
	fun stopReading()
	val counts: SoulCountWalk.Result
	val countsProblem: String

	/** The way there ([goNear], [goToStand]). */
	val trip: Trip
	val tripProblem: String

	/** It failed because no way leads there; one may lead to other places. */
	val hasNoWay: Boolean
	fun goNear(soul: FairySoul)

	/** Whether the soul's armor stand is loaded. */
	fun sees(soul: FairySoul): Boolean

	/** Sets out for the quickest place of the kind [stand] to click [soul] from that is not in one of the cells [without]; false when there is none. */
	fun goToStand(soul: FairySoul, stand: Stand, without: Set<Long>): Boolean

	/** Once the way to a [Stand.SPOT] or [Stand.HOP] is over: a tick of the steps to the spot itself; true when the feet rest there. */
	fun step(soul: FairySoul): Boolean

	/** Turns to [soul] and clicks it as soon as it is under the crosshair. */
	fun click(soul: FairySoul): Click

	/** The last click never went out: something came in front at the last moment. */
	val clickDropped: Boolean

	/** Keys and camera are let go. */
	fun hold()

	/** Alive on the island again after a death, and standing. */
	val isBack: Boolean

	fun say(text: String)

	/** [soul] answered, after so many [clicks] and ticks since it was the goal. */
	fun taken(soul: FairySoul, by: SoulEvidence, clicks: Int, ticks: Long)
}

/**
 * One run of Auto Fairy Souls on one island, soul by soul: the counts from the menu if they are old, then to the next soul
 * ([SoulOrder]), next to it, a click, the answer. A soul that does not work out is left out for this run with the reason and
 * never tried again; after every soul the rest is looked at anew. It ends once nothing is left to find or to try. The rules
 * only: [SoulBody] is the game, and the failsafes are the bot's. Client thread.
 */
internal class SoulRun(private val body: SoulBody, readsCounts: Boolean) {
	enum class State(val label: String) {
		COUNT("Reading the menu"),
		PICK("Choosing a soul"),
		GO("On the way"),
		STAND("Next to a soul"),
		STEP("Stepping to the spot"),
		CLICK("Clicking"),
		ANSWER("Waiting for the answer"),
		RESPAWN("Coming back"),
		DONE("Done"),
	}

	/** A soul this run does not try again. */
	class LeftOut(val soul: FairySoul, val reason: String)

	var state = if (readsCounts) State.COUNT else State.PICK
		private set
	private var stateTick = body.tick

	/** The soul it is after. */
	var current: FairySoul? = null
		private set
	private var currentTick = 0L
	private var clicks = 0
	private var asked = false
	private var arrivedTick = -1L

	/** The feet cells the current soul could not be clicked from, and how often that was so. */
	private val badStands = HashSet<Long>()
	private var tries = 0

	/** The kind of place it goes to or stands at. */
	private var stand = SoulBody.Stand.MIDDLE

	/** When the counts are read again because of an answer that belongs to no soul for sure; -1: not. */
	private var recountTick = -1L
	private val deaths = HashMap<String, Int>()
	private val out = LinkedHashMap<String, LeftOut>()
	private val now = LinkedHashSet<String>()
	private val before = LinkedHashSet<String>()

	/** The menu was open when the player died: it is read once they are back. */
	private var readsAgain = false
	private val order = SoulOrder()

	val leftOut: Collection<LeftOut> get() = out.values
	val foundNow: Int get() = now.size
	val foundBefore: Int get() = before.size
	val isDone: Boolean get() = state == State.DONE

	/** Between two souls: a moment for a break. */
	val isBetween: Boolean get() = state == State.PICK

	fun tick() {
		when (state) {
			State.COUNT -> count()
			State.PICK -> pick()
			State.GO -> go(current ?: return enter(State.PICK))
			State.STAND -> stand(current ?: return enter(State.PICK))
			State.STEP -> step(current ?: return enter(State.PICK))
			State.CLICK -> click(current ?: return enter(State.PICK))
			State.ANSWER -> answer(current ?: return enter(State.PICK))
			State.RESPAWN -> if (body.isBack) goOn()
			State.DONE -> Unit
		}
	}

	private fun goOn() {
		if (readsAgain) {
			readsAgain = false
			return enter(State.COUNT)
		}
		current?.let(::setOut) ?: enter(State.PICK)
	}

	private fun count() {
		if (!asked) {
			asked = true
			return body.readCounts()
		}
		when (body.counts) {
			SoulCountWalk.Result.RUNNING -> return
			SoulCountWalk.Result.READ -> Unit
			else -> body.say("could not read the Fairy Souls Guide (${body.countsProblem.ifEmpty { "interrupted" }}); going on with what is known.")
		}
		enter(State.PICK)
	}

	private fun pick() {
		if (recountTick >= 0 && body.tick >= recountTick) {
			recountTick = -1
			asked = false
			return enter(State.COUNT)
		}
		// One that answered in this run is found, whatever an old or wrong count makes of it.
		val soul = order.plan(body.status(), out.keys + now + before, body.x, body.y, body.z).firstOrNull()
		if (soul == null) {
			// An answer that belongs to no soul for sure may have been the last one: the end waits for the counts.
			if (recountTick < 0) enter(State.DONE)
			return
		}
		current = soul
		currentTick = body.tick
		clicks = 0
		forgetStands()
		setOut(soul)
	}

	private fun forgetStands() {
		badStands.clear()
		tries = 0
	}

	private fun setOut(soul: FairySoul) {
		if (goToStand(soul, SoulBody.Stand.MIDDLE)) return
		body.goNear(soul)
		enter(State.GO)
	}

	private fun goToStand(soul: FairySoul, kind: SoulBody.Stand): Boolean {
		if (!body.sees(soul) || !body.goToStand(soul, kind, badStands)) return false
		stand = kind
		enter(State.STAND)
		return true
	}

	/** To a place of the kind [from], and only without any of that kind to one that needs more. */
	private fun goToAnyStand(soul: FairySoul, from: SoulBody.Stand): Boolean = SoulBody.Stand.entries.any { it >= from && goToStand(soul, it) }

	private fun go(soul: FairySoul) {
		if (isOver(soul)) return
		if (ticks % LOOK_TICKS == 0L && goToStand(soul, SoulBody.Stand.MIDDLE)) return
		when (body.trip) {
			SoulBody.Trip.RUNNING -> arrivedTick = -1
			SoulBody.Trip.FAILED -> leaveOutUnless(soul, SoulBody.Stand.MIDDLE)
			SoulBody.Trip.ARRIVED -> {
				if (arrivedTick < 0) arrivedTick = body.tick
				// As near as it gets, and the middle of no cell will do.
				if (ticks % LOOK_TICKS == 0L && goToAnyStand(soul, SoulBody.Stand.SPOT)) return
				if (body.tick - arrivedTick > SEARCH_TICKS) leaveOut(soul, if (body.sees(soul)) "no place to click it from" else "nothing hangs there")
			}
		}
	}

	private fun stand(soul: FairySoul) {
		if (isOver(soul)) return
		when (body.trip) {
			SoulBody.Trip.RUNNING -> Unit
			SoulBody.Trip.ARRIVED -> {
				if (stand != SoulBody.Stand.MIDDLE) return enter(State.STEP)
				body.hold()
				enter(State.CLICK)
			}
			SoulBody.Trip.FAILED -> leaveOutUnless(soul, SoulBody.Stand.entries.getOrNull(stand.ordinal + 1))
		}
	}

	/** The way failed: without one it goes to a place of another kind, from [next] on, if there is any. */
	private fun leaveOutUnless(soul: FairySoul, next: SoulBody.Stand?) {
		val problem = body.tripProblem
		if (!body.hasNoWay || next == null || !goToAnyStand(soul, next)) leaveOut(soul, problem)
	}

	private fun step(soul: FairySoul) {
		if (isOver(soul)) return
		if (body.step(soul)) return enter(State.CLICK)
		if (ticks > STEP_TICKS) tryElsewhere(soul, "the exact spot to click it from was not reached")
	}

	/** It cannot be clicked from here: the next place, up to [MOST_STANDS] of them. */
	private fun tryElsewhere(soul: FairySoul, reason: String) {
		body.cell?.let(badStands::add)
		if (++tries >= MOST_STANDS || !goToAnyStand(soul, stand)) leaveOut(soul, reason)
	}

	/** Found meanwhile some other way, or it takes too long. */
	private fun isOver(soul: FairySoul): Boolean {
		if (ticks % LOOK_TICKS == 0L) {
			val status = body.status()
			if (status.left == 0 || soul.id in now || soul.id in before || soul !in status.missing && soul !in status.unsure) {
				next()
				return true
			}
		}
		if (body.tick - currentTick <= SOUL_TICKS) return false
		leaveOut(soul, "it took too long")
		return true
	}

	private fun click(soul: FairySoul) {
		when (body.click(soul)) {
			SoulBody.Click.SENT -> {
				clicks++
				return enter(State.ANSWER)
			}
			SoulBody.Click.NO_STAND -> if (ticks > SEARCH_TICKS) return leaveOut(soul, "nothing hangs there")
			SoulBody.Click.NOT_YET -> Unit
		}
		if (ticks <= AIM_TICKS) return
		// Not from here: something is in front of it that the look at the blocks did not show.
		tryElsewhere(soul, "it never came under the crosshair")
	}

	private fun answer(soul: FairySoul) {
		if (body.clickDropped) {
			clicks--
			return enter(State.CLICK)
		}
		if (ticks <= ANSWER_TICKS) return
		if (clicks >= MOST_CLICKS) leaveOut(soul, "no answer to $clicks clicks") else enter(State.CLICK)
	}

	/** The game's answer to a click, also to one of the player's own. [soul] null: it cannot be told which one it was. */
	fun onAnswer(by: SoulEvidence, soul: FairySoul?) {
		if (isDone) return
		if (soul == null) {
			// Only ours is a reason to go on, and the menu may be behind for a moment.
			recountTick = body.tick + RECOUNT_TICKS
			if (clicks > 0 && state != State.RESPAWN) current?.let { leaveOut(it, "which soul answered is not clear") }
			return
		}
		if (by == SoulEvidence.CLICK) now += soul.id else if (soul.id !in now) before += soul.id
		out.remove(soul.id)
		if (soul.id != current?.id) return
		body.taken(soul, by, clicks, body.tick - currentTick)
		if (state != State.RESPAWN) next() else current = null
	}

	/** The player died: they come back somewhere else, and the soul it is after is tried again up to [MOST_DEATHS] times. */
	fun onDeath() {
		if (isDone || state == State.RESPAWN) return
		body.hold()
		current?.let { soul ->
			val count = deaths.merge(soul.id, 1, Int::plus) ?: 1
			if (count >= MOST_DEATHS) leaveOut(soul, "you died there $count times")
		}
		if (state == State.COUNT) {
			// The menu would open on the way.
			body.stopReading()
			asked = false
			readsAgain = true
		}
		forgetStands()
		clicks = 0
		enter(State.RESPAWN)
	}

	private fun leaveOut(soul: FairySoul, reason: String) {
		out[soul.id] = LeftOut(soul, reason.trim().trimEnd('.'))
		next()
	}

	private fun next() {
		current = null
		body.hold()
		enter(State.PICK)
	}

	private val ticks: Long get() = body.tick - stateTick

	private fun enter(next: State) {
		state = next
		stateTick = body.tick
		arrivedTick = -1
	}

	/** For the chat at the end: what was found, what not and why. */
	fun summary(place: String): String {
		val status = body.status()
		val text = StringBuilder("$place: $foundNow found now, $foundBefore already found")
		if (out.isEmpty()) {
			if (status.left == 0) text.append("; every soul with a fixed place here is found")
			return text.append('.').toString()
		}
		text.append(", ${out.size} left out: ")
		out.values.take(MOST_NAMED).joinTo(text) { String.format(Locale.ROOT, "%d %d %d (%s)", it.soul.at.x, it.soul.at.y, it.soul.at.z, it.reason) }
		if (out.size > MOST_NAMED) text.append(" and ${out.size - MOST_NAMED} more")
		return text.append('.').toString()
	}

	companion object {
		private const val LOOK_TICKS = 10L

		/** The armor stand may come a moment after the feet. */
		private const val SEARCH_TICKS = 40L
		private const val AIM_TICKS = 60L

		/** Four seconds of small steps. */
		private const val STEP_TICKS = 80L
		private const val MOST_STANDS = 3
		private const val ANSWER_TICKS = 20L
		private const val MOST_CLICKS = 3
		const val MOST_DEATHS = 3

		/** Longer than [SoulLedger.LAG_MS]: the counts are behind an answer for so long. */
		private const val RECOUNT_TICKS = 220L

		/** Ten minutes for one soul at most, deaths included. */
		private const val SOUL_TICKS = 12_000L
		private const val MOST_NAMED = 5
	}
}
