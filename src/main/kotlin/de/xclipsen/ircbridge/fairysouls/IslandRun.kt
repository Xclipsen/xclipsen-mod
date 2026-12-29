package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip

/** What an [IslandRun] sees and does in the game. */
internal interface IslandBody : CountBody {
	/** The island the player is on, alive; null while nobody can say: a world change, a death, a lobby. */
	val here: IslandType?
	fun souls(island: IslandType): IslandSouls

	/** The trip to another island, or to another closed part of one. */
	fun travel(target: IslandTrip.Target)
	val travel: IslandTrip.State
	val travelFailure: IslandTrip.Failure?
	val travelProblem: String

	/** Walks away from the fight that holds the trip back; [isAside] once it is there, or cannot go on. */
	fun stepAside()
	val isAside: Boolean

	/** A run over the souls of [island], on which the player is. */
	fun collect(island: IslandType): SoulRun

	/** [run] is over: everything on [island] is found or left out. */
	fun collected(island: IslandType, run: SoulRun)

	/** So many souls at least wait for Tia the Fairy after [foundNow] found in this run. */
	fun unspent(foundNow: Int): Int
	fun visitTia(): TiaVisit
}

/**
 * The whole run of Auto Fairy Souls: the counts of all islands from the menu if they are old, then island by island
 * ([IslandOrder]) a trip there and a [SoulRun] on it, at the end Tia the Fairy ([TiaVisit]). With [only] it stays on that
 * island. An island no trip leads to is left out with the reason. Whatever takes the player off the island, a death or a
 * restart, is followed by a trip back. The rules only: [IslandBody] is the game, and the failsafes are the bot's. Client thread.
 */
internal class IslandRun(
	private val body: IslandBody,
	private val only: IslandType?,
	/** The islands it may go to. */
	private val islands: Set<IslandType>,
	private val order: IslandOrder,
	readsCounts: Boolean,
) {
	enum class State(val label: String) {
		COUNT("Reading the menu"),
		CHOOSE("Choosing an island"),
		TRAVEL("To another island"),
		ASIDE("Leaving a fight"),
		COLLECT("Collecting"),
		TIA("At Tia the Fairy"),
		DONE("Done"),
	}

	var state = if (readsCounts) State.COUNT else State.CHOOSE
		private set
	private val look = CountLook(body)

	/** The island it is on or on the way to; null before the first and after the last one. */
	var island: IslandType? = null
		private set

	/** The souls of [island], once there. */
	var souls: SoulRun? = null
		private set
	private var tia: TiaVisit? = null
	private var toTia = false

	/** Why it ended before its time, for the player. */
	var problem = ""
		private set
	private val visited = LinkedHashMap<IslandType, SoulRun>()
	private val skipped = LinkedHashMap<IslandType, String>()
	private var planned = false

	/** Trips to [island] that ended at a locked `/warp`, in a row. */
	private var tries = 0

	/** The way back was planned once more already. */
	private var isBackAgain = false
	private var fights = 0
	private var refusals = 0

	val isDone: Boolean get() = state == State.DONE

	/** On one island only. */
	val isSingle: Boolean get() = only != null
	val foundNow: Int get() = visited.values.sumOf { it.foundNow } + (souls?.foundNow ?: 0)

	/** Between two souls or islands: a moment for a break. */
	val isBetween: Boolean get() = state == State.CHOOSE || state == State.COLLECT && souls?.isBetween == true

	/** What it is doing, for the HUD. */
	val label: String get() = if (state == State.COLLECT) souls?.state?.label ?: state.label else if (state == State.TRAVEL && toTia) "To Tia the Fairy" else state.label

	/** The island it is on or on the way to, for the HUD: "The Park, 3 of 9"; null in between. */
	val place: String?
		get() {
			val name = island?.displayName ?: return null
			return if (only != null || toTia) name else "$name, ${visited.size + 1} of ${visited.size + 1 + ahead}"
		}

	/** Islands to go to after this one, by the last plan. */
	private var ahead = 0

	fun tick() {
		when (state) {
			State.COUNT -> if (body.here != null && look.tick()) state = State.CHOOSE
			State.CHOOSE -> choose()
			State.TRAVEL -> travel()
			State.ASIDE -> if (body.isAside) goAgain()
			State.COLLECT -> collect()
			State.TIA -> tia()
			State.DONE -> Unit
		}
	}

	// ── Islands ───────────────────────────────────────────────────────

	private fun choose() {
		val here = body.here ?: return
		if (only != null) return if (visited.isEmpty() && skipped.isEmpty()) begin(only) else finish()
		val plan = order.plan(islands - visited.keys - skipped.keys, here)
		if (!planned) {
			planned = true
			body.say(overview(plan))
		}
		val next = plan.stops.firstOrNull()
		if (next == null) {
			plan.skipped.forEach { skipped[it.island] = it.reason }
			return finish()
		}
		if (next.island != island) tries = 0
		ahead = plan.stops.size - 1
		if (next.entry == null) return begin(next.island)
		island = next.island
		go(IslandTrip.Target(next.island, next.entry.place))
	}

	private fun begin(island: IslandType) {
		this.island = island
		souls = body.collect(island)
		state = State.COLLECT
	}

	private fun collect() {
		val run = souls ?: return begin(island ?: return choose())
		val here = body.here
		if (here != null && here != island) return goBack(run)
		run.tick()
		if (run.isDone) close()
	}

	/** Every soul of the island is found or left out. */
	private fun close() {
		val island = island ?: return
		souls?.let { run ->
			visited[island] = run
			body.say(run.summary(island.displayName))
			body.collected(island, run)
			// In a row the next island's `/warp` leads out.
			if (only != null && problem.isEmpty()) problem = run.problem
		}
		souls = null
		this.island = null
		state = State.CHOOSE
	}

	// ── Trips ─────────────────────────────────────────────────────────

	/** A death or a restart took the player off the island. */
	private fun goBack(run: SoulRun) {
		val island = island ?: return
		run.onAway()
		isBackAgain = false
		body.say("back to ${island.displayName}.")
		go(order.back(island, run.current))
	}

	private var target: IslandTrip.Target? = null

	private fun go(target: IslandTrip.Target) {
		this.target = target
		body.travel(target)
		state = State.TRAVEL
	}

	private fun goAgain() {
		go(target ?: return choose())
	}

	private fun travel() {
		when (body.travel) {
			IslandTrip.State.ARRIVED -> {
				fights = 0
				refusals = 0
				if (toTia) return meetTia()
				state = State.COLLECT
			}
			IslandTrip.State.FAILED -> tripFailed()
			else -> Unit
		}
	}

	private fun tripFailed() {
		val reason = body.travelProblem
		when (body.travelFailure) {
			IslandTrip.Failure.BLOCKED -> {
				if (++fights > MOST_FIGHTS) return giveUp(reason)
				body.stepAside()
				state = State.ASIDE
			}
			// Every other island would need a command as well.
			IslandTrip.Failure.REFUSED -> if (++refusals >= MOST_REFUSALS) giveUp(reason) else leaveOut(reason)
			// Locked, as it only now turned out: another part of the island may have a `/warp` that is not, also on the way back.
			IslandTrip.Failure.NO_WARP -> {
				val island = island
				when {
					island == null || toTia -> leaveOut(reason)
					souls == null -> if (only == null && ++tries < MOST_TRIES) state = State.CHOOSE else leaveOut(reason)
					isBackAgain -> leaveOut(reason)
					else -> {
						isBackAgain = true
						go(order.back(island, souls?.current))
					}
				}
			}
			else -> leaveOut(reason)
		}
	}

	/** This island cannot be reached; the souls found there before count. */
	private fun leaveOut(reason: String) {
		if (toTia) return giveUp(reason)
		val island = island ?: return choose()
		skipped[island] = reason
		body.say(if (souls != null) "no way back to ${island.displayName}: $reason." else "${island.displayName} left out: $reason.")
		if (souls != null) close()
		this.island = null
		state = State.CHOOSE
	}

	/** No trip works any more. */
	private fun giveUp(reason: String) {
		problem = reason
		island?.let { if (!toTia) skipped[it] = reason }
		if (souls != null) close()
		end()
	}

	// ── The end ───────────────────────────────────────────────────────

	private fun finish() {
		val unspent = body.unspent(foundNow)
		if (unspent < TiaExchange.PRICE) return end()
		if (body.here == TiaVisit.PLACE.island) return meetTia()
		if (only != null) {
			body.say("$unspent souls or more to exchange at Tia the Fairy in the Hub.")
			return end()
		}
		toTia = true
		island = TiaVisit.PLACE.island
		go(TiaVisit.PLACE)
	}

	private fun meetTia() {
		toTia = true
		island = TiaVisit.PLACE.island
		tia = tia ?: body.visitTia()
		state = State.TIA
	}

	private fun tia() {
		val visit = tia ?: return end()
		val here = body.here
		if (here != null && here != TiaVisit.PLACE.island) {
			visit.onAway()
			return go(TiaVisit.PLACE)
		}
		if (here == null) return
		visit.tick()
		if (!visit.isDone) return
		body.say(visit.outcome)
		end()
	}

	private fun end() {
		island = null
		state = State.DONE
	}

	// ── What comes in between ─────────────────────────────────────────

	/** The game's answer to a click ([SoulRun.onAnswer]). */
	fun onAnswer(by: SoulEvidence, soul: FairySoul?) {
		souls?.onAnswer(by, soul)
	}

	fun onDeath() {
		if (state == State.COLLECT) souls?.onDeath()
		onAway()
	}

	/** A death or an announced restart: the player may stand anywhere now. */
	fun onAway() {
		when (state) {
			State.COUNT -> look.drop()
			State.COLLECT -> souls?.onAway()
			State.TIA -> tia?.onAway()
			// The trip goes on from wherever that is.
			State.ASIDE -> goAgain()
			else -> Unit
		}
	}

	// ── For the chat ──────────────────────────────────────────────────

	private fun overview(plan: IslandOrder.Plan): String {
		val text = StringBuilder()
		if (plan.stops.isEmpty()) text.append("no island to go to") else plan.stops.joinTo(text, prefix = "going to ") { stop ->
			"${stop.island.displayName}${body.souls(stop.island).left?.let { " ($it)" }.orEmpty()}"
		}
		if (plan.skipped.isNotEmpty()) plan.skipped.joinTo(text, prefix = ". Left out: ") { "${it.island.displayName} (${it.reason})" }
		return text.append('.').toString()
	}

	/** What is still to be said when it ends, now or because it is stopped: the island it is on, and all of them together. */
	fun summary(): List<String> {
		val lines = ArrayList<String>()
		val here = island
		souls?.let { if (here != null) lines += it.summary(here.displayName) }
		if (only != null) return lines
		val runs = visited.values + listOfNotNull(souls)
		val text = StringBuilder("all in all $foundNow found now on ${runs.count { it.foundNow > 0 }} islands, ${runs.sumOf { it.leftOut.size }} souls left out")
		if (skipped.isNotEmpty()) skipped.entries.joinTo(text, prefix = "; not done: ") { (island, reason) -> "${island.displayName} ($reason)" }
		lines += text.append('.').toString()
		return lines
	}

	/** For `/xclipsen dev fairysouls status`. */
	fun statusText(): String = "$state at ${place ?: "-"}, done=[${visited.entries.joinToString { "${it.key} ${it.value.foundNow}" }}], skipped=[${skipped.entries.joinToString { "${it.key}: ${it.value}" }}], " +
		"tia=${tia?.state ?: "-"}"

	private companion object {
		/** Trips to one island that turn out to need another `/warp`. */
		const val MOST_TRIES = 4

		/** Walks away from a fight, each after a minute of waiting. */
		const val MOST_FIGHTS = 2

		/** Islands in a row Hypixel does not warp to: then it is not the island. */
		const val MOST_REFUSALS = 2
	}
}
