package de.xclipsen.ircbridge.fairysouls

import java.util.Locale

/** What a [SoulRun] sees and does in the game. */
internal interface SoulBody : CountBody, WalkBody {
	enum class Trip { RUNNING, ARRIVED, FAILED }

	/**
	 * Which places to click a soul from; what comes first needs less, or is more likely to get an answer: Hypixel gave none to clicks
	 * on a soul of which only a strip beside a block was to be seen, so the places with a free look at its head come first ([isClear]).
	 */
	enum class Stand(val isClear: Boolean, val isExact: Boolean) {
		/** Wherever in a cell the way ends. */
		MIDDLE(true, false),

		/** An exact spot, reached with small sneaked steps ([step]): beside the middle of a cell, or at its edge. */
		SPOT(true, true),

		/** A spot to jump on, with the click in the air. */
		HOP(true, true),

		/** The same three, from where any part of it is to be seen. */
		PART_MIDDLE(false, false),
		PART_SPOT(false, true),
		PART_HOP(false, true),
	}

	enum class Exit {
		RUNNING,

		/** At an open place of the island. */
		OUT,

		/** No usable `/warp` leads anywhere else. */
		NO_WARP,
		FAILED,
	}

	enum class Click {
		/** Still turning to the soul, or something is in front of it. */
		NOT_YET,

		/** The click goes out. */
		SENT,

		/** No soul's armor stand is there. */
		NO_STAND,

		/** It is there, but no look from here meets it. */
		NO_SIGHT,
	}

	val x: Double
	val y: Double
	val z: Double

	/** What is known of the island's souls now. */
	fun status(): IslandSouls

	fun goNear(soul: FairySoul)

	/** Sets out for any place [soul] may be clicked from: no way leads next to it, but one may lead to the other side of a gap or a fence. */
	fun goInReach(soul: FairySoul)

	/** Whether the soul's armor stand is loaded. */
	fun sees(soul: FairySoul): Boolean

	/** Sets out for the quickest place of the kind [stand] to click [soul] from that is not in one of the cells [without]; false when there is none. */
	fun goToStand(soul: FairySoul, stand: Stand, without: Set<Long>): Boolean

	/** Once the way to an exact [Stand] is over: a tick of the steps to the spot itself; true when the feet rest there. */
	fun step(soul: FairySoul): Boolean

	/** At an exact [Stand]: the body is in lava, or fell off it. */
	val isOffSpot: Boolean

	/** Turns to [soul] and clicks it as soon as it is under the crosshair. */
	fun click(soul: FairySoul): Click

	/** [Trip.FAILED] because no way leads there; one may lead to other places. */
	val hasNoWay: Boolean

	/** And none does from anywhere else, as far as the island is known: that says nothing about the place the player is at. */
	val isShutOff: Boolean

	/** Sets out for an open place of the island by `/warp`, from where the ways to [souls] are looked for anew; [hold] ends it. */
	fun getOut(souls: List<FairySoul>)
	val exit: Exit
	val exitProblem: String

	/** Alive on the island again, and standing. */
	val isBack: Boolean

	/** [soul] answered, after so many [clicks] and ticks since it was the goal. */
	fun taken(soul: FairySoul, by: SoulEvidence, clicks: Int, ticks: Long)
}

/**
 * One run of Auto Fairy Souls on one island, soul by soul: the counts from the menu if they are old, then to the next soul
 * ([SoulOrder]), next to it, a click, the answer. A soul that does not work out is left out for this run with the reason and
 * never tried again; after every soul the rest is looked at anew. It ends once nothing is left to find or to try.
 *
 * That no way leads to a soul is held against the place first: the soul comes up once more, after those not tried yet, from
 * elsewhere or once nothing else is left. Two of them in a row from the same place mean that the bot is stuck there, and it gets out by `/warp`.
 *
 * The rules only: [SoulBody] is the game, and the failsafes are the bot's. Client thread.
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
		FREE("Getting out"),
		RESPAWN("Coming back"),
		DONE("Done"),
	}

	/** A soul this run does not try again. */
	class LeftOut(val soul: FairySoul, val reason: String)

	/** No way led to [soul]; the feet were at ([x], [y], [z]) in the end. */
	private class NoWay(val soul: FairySoul, val x: Double, val y: Double, val z: Double) {
		var reason = NO_WAY

		/** The same soul's one before. */
		var before: NoWay? = null
	}

	var state = if (readsCounts) State.COUNT else State.PICK
		private set
	private var stateTick = body.tick

	/** The soul it is after. */
	var current: FairySoul? = null
		private set
	private var currentTick = 0L

	/** Ticks spent on it here: a trip to another part of the island or back to it, which may have to wait for its `/warp`, does not count. */
	private var spent = 0
	private var clicks = 0
	private val look = CountLook(body)
	private var arrivedTick = -1L

	/** The feet cells the current soul could not be clicked from, by the kind of place each was, and how often that was so with each kind. */
	private val badStands = SoulBody.Stand.entries.associateWith { HashSet<Long>() }
	private val tries = IntArray(SoulBody.Stand.entries.size)

	/** Clicks from the place it stands at; [clicks] are those of all. */
	private var clicksHere = 0

	/** The kind of place it goes to or stands at. */
	private var stand = SoulBody.Stand.MIDDLE

	/** The places of the other kinds were looked for since the way next to the soul was over. */
	private var isSearched = false

	/** The way goes to any place in reach of the soul ([SoulBody.goInReach]), and the souls it did that for from this part of the island. */
	private var isAround = false
	private val around = HashSet<String>()

	/** Since when it tries to click it from this one: a click that was dropped does not begin that anew. */
	private var aimTick = 0L

	/** For how many ticks in a row it was not to be seen from this one. */
	private var blind = 0

	/** When the counts are read again because of an answer that belongs to no soul for sure; -1: not. */
	private var recountTick = -1L
	private val deaths = HashMap<String, Int>()
	private val out = LinkedHashMap<String, LeftOut>()
	private val now = LinkedHashSet<String>()
	private val before = LinkedHashSet<String>()

	/** The menu was open when the player died: it is read once they are back. */
	private var readsAgain = false
	private val order = SoulOrder()

	/** The souls no way led to, the last time each: they come up once more. */
	private val postponed = HashMap<String, NoWay>()

	/** All souls no way led to before, also where it was the place's fault: to look for one again takes long, so the others come first. */
	private val doubted = HashSet<String>()

	/** The last trip, if it found no way and the bot has not got anywhere since. */
	private var lastNoWay: NoWay? = null

	/** The two souls it is getting out for, how often it tried, why it did not work out the last time, and all souls it got out for. */
	private var trapped: List<NoWay> = emptyList()
	private var exits = 0
	private var exitProblem = ""
	private val freed = HashSet<String>()

	/** Why the run ended although souls are left to try; empty: it did not. */
	var problem = ""
		private set

	val leftOut: Collection<LeftOut> get() = out.values
	val foundNow: Int get() = now.size
	val foundBefore: Int get() = before.size
	val isDone: Boolean get() = state == State.DONE

	/** Between two souls: a moment for a break. */
	val isBetween: Boolean get() = state == State.PICK

	fun tick() {
		if (state != State.RESPAWN) spent++
		when (state) {
			State.COUNT -> count()
			State.PICK -> pick()
			State.GO -> go(current ?: return enter(State.PICK))
			State.STAND -> stand(current ?: return enter(State.PICK))
			State.STEP -> step(current ?: return enter(State.PICK))
			State.CLICK -> click(current ?: return enter(State.PICK))
			State.ANSWER -> answer(current ?: return enter(State.PICK))
			State.FREE -> free()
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
		if (look.tick()) enter(State.PICK)
	}

	private fun pick() {
		if (recountTick >= 0 && body.tick >= recountTick) {
			recountTick = -1
			return enter(State.COUNT)
		}
		val (here, others) = left().partition { soul -> postponed[soul.id]?.let(::isHere) == true }
		val soul = others.firstOrNull { it.id !in doubted } ?: others.firstOrNull() ?: here.firstOrNull { postponed.getValue(it.id).reason == NO_WAY }
		if (soul == null) {
			here.forEach { out[it.id] = LeftOut(it, postponed.getValue(it.id).reason) }
			// An answer that belongs to no soul for sure may have been the last one: the end waits for the counts.
			if (recountTick < 0) enter(State.DONE)
			return
		}
		current = soul
		currentTick = body.tick
		spent = 0
		clicks = 0
		forgetStands()
		if (soul.isSold) return leaveOut(soul, "an NPC wants coins for it")
		setOut(soul)
	}

	/** The souls still to try, the next one first. One that answered in this run is found, whatever an old or wrong count makes of it. */
	private fun left(): List<FairySoul> = order.plan(body.status(), out.keys + now + before, body.x, body.y, body.z)

	private fun forgetStands() {
		badStands.values.forEach { it.clear() }
		tries.fill(0)
	}

	private fun setOut(soul: FairySoul) {
		isAround = false
		if (goToStand(soul, SoulBody.Stand.MIDDLE)) return
		body.goNear(soul)
		enter(State.GO)
	}

	private fun goToStand(soul: FairySoul, kind: SoulBody.Stand): Boolean {
		if (!body.sees(soul) || !body.goToStand(soul, kind, badStands.getValue(kind))) return false
		stand = kind
		clicksHere = 0
		enter(State.STAND)
		return true
	}

	private fun after(kind: SoulBody.Stand): SoulBody.Stand? = SoulBody.Stand.entries.getOrNull(kind.ordinal + 1)

	/** To a place of the kind [from], and only without any of that kind to one that needs more. */
	private fun goToAnyStand(soul: FairySoul, from: SoulBody.Stand): Boolean = SoulBody.Stand.entries.any { it >= from && goToStand(soul, it) }

	private fun go(soul: FairySoul) {
		if (isOver(soul)) return
		if (ticks % LOOK_TICKS == 0L && goToStand(soul, SoulBody.Stand.MIDDLE)) return
		when (body.trip) {
			SoulBody.Trip.RUNNING -> {
				arrivedTick = -1
				isSearched = false
			}
			SoulBody.Trip.FAILED -> failed(soul, SoulBody.Stand.MIDDLE)
			SoulBody.Trip.ARRIVED -> {
				if (!isAround) lastNoWay = null
				if (arrivedTick < 0) arrivedTick = body.tick
				// As near as it gets, and the middle of no cell will do. That takes long to look for: once, when the armor stand is there.
				if (ticks % LOOK_TICKS == 0L && !isSearched && body.sees(soul)) {
					isSearched = true
					if (goToAnyStand(soul, SoulBody.Stand.SPOT)) return
				}
				if (body.tick - arrivedTick <= SEARCH_TICKS) return
				if (body.sees(soul)) leaveOut(soul, "no place to click it from") else if (isAround) noWay(soul) else leaveOut(soul, "nothing hangs there")
			}
		}
	}

	private fun stand(soul: FairySoul) {
		if (isOver(soul)) return
		when (body.trip) {
			SoulBody.Trip.RUNNING -> Unit
			SoulBody.Trip.ARRIVED -> {
				lastNoWay = null
				if (stand.isExact) return enter(State.STEP)
				body.hold()
				aim()
			}
			SoulBody.Trip.FAILED -> failed(soul, after(stand))
		}
	}

	/** The way failed: without one it goes to a place of another kind, from [next] on, if there is any. */
	private fun failed(soul: FairySoul, next: SoulBody.Stand?) {
		if (body.hasNoWay && next != null && goToAnyStand(soul, next)) return
		if (!body.hasNoWay) return leaveOut(soul, body.tripProblem)
		if (!body.sees(soul) && around.add(soul.id)) {
			isAround = true
			body.goInReach(soul)
			return enter(State.GO)
		}
		noWay(soul)
	}

	private fun noWay(soul: FairySoul) {
		val failure = NoWay(soul, body.x, body.y, body.z)
		doubted += soul.id
		val last = lastNoWay
		// For the same two it got out once already, and there is still no way to them: that is not the place's fault.
		if (!body.isShutOff && last != null && last.soul.id != soul.id && isHere(last) && !(last.soul.id in freed && soul.id in freed)) return getOut(last, failure)
		count(failure)
		if (body.isShutOff) lastNoWay = last
		next()
	}

	private fun isHere(failure: NoWay): Boolean {
		val dx = failure.x - body.x
		val dy = failure.y - body.y
		val dz = failure.z - body.z
		return dx * dx + dy * dy + dz * dz <= SAME_PLACE * SAME_PLACE
	}

	/** The first time the soul only waits, the second time it is left out. */
	private fun count(failure: NoWay) {
		lastNoWay = failure
		val soul = failure.soul
		failure.before = postponed.put(soul.id, failure)
		if (failure.before != null) out[soul.id] = LeftOut(soul, failure.reason)
	}

	/** As if there had been no [count] of [failure]. */
	private fun forgive(failure: NoWay) {
		val id = failure.soul.id
		val before = failure.before
		if (before == null) postponed.remove(id) else {
			postponed[id] = before
			out.remove(id)
		}
	}

	/** Stuck: it is the place that has no way out, not the [last] soul nor the one of [failure]. */
	private fun getOut(last: NoWay, failure: NoWay) {
		forgive(last)
		current = null
		body.hold()
		if (exits >= MOST_EXITS) {
			problem = if (exitProblem.isEmpty()) "stuck again after $exits times /warp" else "stuck here, no way out in $exits tries ($exitProblem)"
			left().forEach { out[it.id] = LeftOut(it, problem) }
			return enter(State.DONE)
		}
		trapped = listOf(last, failure)
		body.getOut(left())
		enter(State.FREE)
	}

	private fun free() {
		when (body.exit) {
			SoulBody.Exit.RUNNING -> return
			SoulBody.Exit.OUT -> {
				exits++
				exitProblem = ""
				lastNoWay = null
				around.clear()
				trapped.forEach { freed += it.soul.id }
			}
			SoulBody.Exit.NO_WARP -> trapped.forEach {
				it.reason = NO_WARP
				count(it)
			}
			SoulBody.Exit.FAILED -> {
				exits++
				exitProblem = body.exitProblem.trimEnd('.')
				trapped.forEach(::count)
			}
		}
		enter(State.PICK)
	}

	private fun step(soul: FairySoul) {
		if (isOver(soul) || isOffSpot(soul)) return
		if (body.step(soul)) return aim()
		if (ticks > STEP_TICKS) tryElsewhere(soul, "the exact spot to click it from was not reached")
	}

	/** It cannot be clicked from here: the next place, up to [MOST_STANDS] of one kind and then those of the next. */
	private fun tryElsewhere(soul: FairySoul, reason: String) {
		body.cell?.let(badStands.getValue(stand)::add)
		val next = if (++tries[stand.ordinal] < MOST_STANDS) stand else after(stand)
		if (next == null || !goToAnyStand(soul, next)) leaveOut(soul, if (body.sees(soul)) reason else "nothing hangs there")
	}

	/** At an exact spot the way is over and gets the body out of nothing any more: the next one, or the end for this soul, does. */
	private fun isOffSpot(soul: FairySoul): Boolean {
		if (!stand.isExact || !body.isOffSpot) return false
		tryElsewhere(soul, "it did not stay at the exact spot to click it from")
		return true
	}

	private fun aim() {
		enter(State.CLICK)
		aimTick = body.tick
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
		return isTooLong(soul)
	}

	private fun isTooLong(soul: FairySoul): Boolean {
		if (spent <= SOUL_TICKS) return false
		leaveOut(soul, "it took too long")
		return true
	}

	private fun click(soul: FairySoul) {
		if (isTooLong(soul) || isOffSpot(soul)) return
		when (body.click(soul)) {
			SoulBody.Click.SENT -> {
				clicks++
				clicksHere++
				return enter(State.ANSWER)
			}
			SoulBody.Click.NO_STAND -> if (ticks > SEARCH_TICKS) return leaveOut(soul, "nothing hangs there")
			SoulBody.Click.NO_SIGHT -> {
				// The feet may still slide to where it is.
				if (++blind > BLIND_TICKS) tryElsewhere(soul, "something is in front of it from every place tried")
				return
			}
			SoulBody.Click.NOT_YET -> blind = 0
		}
		if (hasAimed) tryElsewhere(soul, NEVER_AIMED)
	}

	private val hasAimed: Boolean get() = body.tick - aimTick > AIM_TICKS

	private fun answer(soul: FairySoul) {
		if (isTooLong(soul) || isOffSpot(soul)) return
		if (body.clickDropped) {
			clicks--
			clicksHere--
			return if (hasAimed) tryElsewhere(soul, NEVER_AIMED) else enter(State.CLICK)
		}
		if (ticks <= ANSWER_TICKS) return
		when {
			clicks >= MOST_CLICKS -> leaveOut(soul, noAnswer())
			// It may be the place: Hypixel does not say why it takes no click.
			clicksHere >= CLICKS_HERE -> tryElsewhere(soul, noAnswer())
			else -> aim()
		}
	}

	private fun noAnswer() = "no answer to $clicks clicks"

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
		current?.let { soul ->
			val count = deaths.merge(soul.id, 1, Int::plus) ?: 1
			if (count >= MOST_DEATHS) leaveOut(soul, "you died there $count times")
		}
		onAway()
	}

	/** Something took the player elsewhere (a death, a restart): it goes on with the same soul once they are back ([SoulBody.isBack]). */
	fun onAway() {
		if (isDone || state == State.RESPAWN) return
		body.hold()
		if (state == State.COUNT) {
			// The menu would open on the way.
			look.drop()
			readsAgain = true
		}
		forgetStands()
		clicks = 0
		lastNoWay = null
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
		isSearched = false
		blind = 0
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
		out.values.take(MOST_NAMED).groupBy { it.reason }.entries.joinTo(text) { (reason, souls) ->
			souls.joinToString { String.format(Locale.ROOT, "%d %d %d", it.soul.at.x, it.soul.at.y, it.soul.at.z) } + " ($reason)"
		}
		if (out.size > MOST_NAMED) text.append(" and ${out.size - MOST_NAMED} more")
		return text.append('.').toString()
	}

	companion object {
		private const val LOOK_TICKS = 10L

		/** The armor stand may come a moment after the feet. */
		private const val SEARCH_TICKS = 40L
		private const val AIM_TICKS = 60L
		private const val BLIND_TICKS = 5

		/** Four seconds of small steps. */
		private const val STEP_TICKS = 80L
		private const val MOST_STANDS = 3
		private const val ANSWER_TICKS = 20L
		private const val CLICKS_HERE = 2

		/** From all places together. */
		private const val MOST_CLICKS = 8
		const val MOST_DEATHS = 3

		/** Longer than [SoulLedger.LAG_MS]: the counts are behind an answer for so long. */
		private const val RECOUNT_TICKS = 220L

		/** Ten minutes for one soul at most. */
		private const val SOUL_TICKS = 12_000
		private const val MOST_NAMED = 5
		private const val NO_WAY = "no way there"
		private const val NEVER_AIMED = "it never came under the crosshair"
		private const val NO_WARP = "stuck here, no /warp leads out"

		/** Blocks: a bot that is stuck may still get about a little. */
		private const val SAME_PLACE = 24.0
		private const val MOST_EXITS = 3
	}
}
