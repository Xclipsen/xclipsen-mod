package de.xclipsen.ircbridge.mobkill

/**
 * The hits the bot sent and what came of them, in client ticks: a mob that dies up to [CREDIT_TICKS] after a hit is a kill of ours,
 * also when the bot is at the next one by then; whether one hit is enough for the mobs of a rule ([isOneHit]); and which mob takes
 * no damage at all. Pure.
 */
internal class MobHits {
	enum class Outcome { KILL, SURVIVED, IMMUNE }

	class Result(val outcome: Outcome, val id: Int, val label: String, val ruleId: String, val hits: Int, val x: Double, val y: Double, val z: Double)

	/** What is to be seen of a mob now; null in [update] once it is dead or gone. */
	class State(val health: Double?, val hurt: Boolean, val x: Double, val y: Double, val z: Double)

	private class Mob(var id: Int, val label: String, val ruleId: String, val first: Long) {
		var last = first
		var hits = 0
		var answered = false
		/** The first hit did something that is to be seen. */
		var seen = false
		var health: Double? = null
		/** Hits since it was last seen to take damage, and the tick of the first of these. */
		var vain = 0
		var vainSince = first
		/** It flashed red since then. */
		var flashed = false
		var x = 0.0
		var y = 0.0
		var z = 0.0
	}

	private class Rule {
		val first = ArrayDeque<Boolean>()
		var kills = 0
		var oneHit = false
	}

	private class Killed(val hits: Int, val tick: Long)

	private val mobs = LinkedHashMap<Int, Mob>()

	/** Kills already reported, for as long as the mob may still be seen falling over. */
	private val killed = HashMap<Int, Killed>()
	private val rules = HashMap<String, Rule>()

	/** Ticks until something was to be seen of the last first hits. */
	private val answers = ArrayDeque<Long>()

	val ids: Set<Int> get() = mobs.keys

	/** A hit on [id] went out. */
	fun sent(id: Int, label: String, ruleId: String, tick: Long, state: State) {
		val mob = mobs.getOrPut(id) { Mob(id, label, ruleId, tick).also { it.health = state.health } }
		mob.last = tick
		if (mob.vain++ == 0) {
			mob.vainSince = tick
			mob.flashed = false
		}
		mob.hits++
		mob.place(state)
	}

	/** The answer to a first hit is still under way: whether the mob needs another one is not known yet. */
	fun isOpen(id: Int, tick: Long, window: Long): Boolean = mobs[id]?.let { it.hits == 1 && tick - it.last <= window } == true

	/** Our hits on [id] so far, also for a while after they killed it. */
	fun on(id: Int): Int = mobs[id]?.hits ?: killed[id]?.hits ?: 0

	/** When the last hit on [id] went out, or -1. */
	fun lastSent(id: Int): Long = mobs[id]?.last ?: -1L

	/** For how long hits on [id] have done nothing; 0 while they do, or too few went out to tell. */
	fun vainTicks(id: Int, tick: Long): Long = mobs[id]?.takeIf { it.vain >= IMMUNE_HITS }?.let { tick - it.vainSince } ?: 0L

	/** The hits on [id] that did nothing so far do not count: it could not be hurt then. */
	fun renew(id: Int) {
		mobs[id]?.vain = 0
	}

	/** The last hit on [id] was none after all. */
	fun takeBack(id: Int) {
		val mob = mobs[id] ?: return
		if (mob.hits <= 1) mobs.remove(id) else mob.hits--
		mob.vain = (mob.vain - 1).coerceAtLeast(0)
	}

	/** The mob [from] goes on as the entity [to]. */
	fun move(from: Int, to: Int) {
		val mob = mobs.remove(from) ?: return
		mob.id = to
		mobs[to] = mob
	}

	/** A mob at ([x], [y], [z]) may have been hurt by a hit of ours on it or right beside it (Cleave). */
	fun covers(id: Int, x: Double, y: Double, z: Double, tick: Long): Boolean = mobs.values.any { mob ->
		tick - mob.last <= OWN_TICKS && (mob.id == id || square(mob.x - x) + square(mob.y - y) + square(mob.z - z) <= CLEAVE_RADIUS * CLEAVE_RADIUS)
	}

	/** Goes through the mobs that were hit; [look] tells what is to be seen of one. [window]: ticks until the server's answer to a hit is here; [inSight]: whether a mob that was there last and is gone has died. */
	fun update(tick: Long, window: Long, inSight: (x: Double, z: Double) -> Boolean = { _, _ -> true }, look: (Int) -> State?): List<Result> {
		killed.values.removeIf { tick - it.tick > CREDIT_TICKS }
		if (mobs.isEmpty()) return emptyList()
		val results = ArrayList<Result>()
		val iterator = mobs.values.iterator()
		while (iterator.hasNext()) {
			val mob = iterator.next()
			val state = look(mob.id)
			if (state == null) {
				iterator.remove()
				if (tick - mob.last > CREDIT_TICKS || !inSight(mob.x, mob.z)) continue
				noteAnswer(mob, tick)
				if (!mob.answered) learn(mob.ruleId, killed = mob.hits == 1)
				killed[mob.id] = Killed(mob.hits, tick)
				results += mob.result(Outcome.KILL)
				continue
			}
			mob.place(state)
			val before = mob.health
			// Without a health in its name the red flash has to do.
			if (if (state.health != null && before != null) state.health < before else state.hurt) {
				mob.vain = 0
				noteAnswer(mob, tick)
			}
			if (state.health != null) mob.health = state.health
			if (state.hurt) mob.flashed = true
			if (!mob.answered && tick - mob.first > window) {
				mob.answered = true
				learn(mob.ruleId, killed = false)
				results += mob.result(Outcome.SURVIVED)
			}
			val patience = if (mob.flashed && (state.health ?: 0.0) >= COARSE_HEALTH) COARSE_TICKS else IMMUNE_TICKS
			if (mob.vain >= IMMUNE_HITS && mob.last - mob.vainSince >= patience) {
				iterator.remove()
				results += mob.result(Outcome.IMMUNE)
			} else if (tick - mob.last > FORGET_TICKS) {
				iterator.remove()
			}
		}
		return results
	}

	private fun noteAnswer(mob: Mob, tick: Long) {
		if (mob.seen) return
		mob.seen = true
		// After a second one nobody knows which of them it was.
		if (mob.hits > 1 && tick - mob.first > MAX_WINDOW_TICKS) return
		answers.addLast(tick - mob.first)
		while (answers.size > ANSWERS) answers.removeFirst()
	}

	/** Ticks until the server's answer to a hit is here, by how long the last ones took; before there are some, by the ping. */
	fun window(pingMs: Int): Long {
		if (answers.size < KNOWN_ANSWERS) return guess(pingMs)
		// A first hit that went past the mob makes its answer late: not by the slowest.
		return (answers.sorted()[answers.size * 3 / 4] + SPARE_TICKS).coerceAtMost(MAX_WINDOW_TICKS)
	}

	/** One hit kills the mobs of this rule: seen at once, and until [SURVIVALS] of the last [MEMORY] took more. */
	fun isOneHit(ruleId: String): Boolean = rules[ruleId]?.oneHit == true

	private fun learn(ruleId: String, killed: Boolean) {
		val rule = rules.getOrPut(ruleId, ::Rule)
		rule.first.addLast(killed)
		while (rule.first.size > MEMORY) rule.first.removeFirst()
		rule.kills = if (killed) rule.kills + 1 else 0
		val survived = rule.first.count { !it }
		if (rule.oneHit) {
			if (survived >= SURVIVALS) rule.oneHit = false
		} else if (killed && (survived == 0 || rule.kills >= KILLS)) {
			rule.oneHit = true
			rule.first.clear()
		}
	}

	fun clear() {
		mobs.clear()
		killed.clear()
		rules.clear()
		answers.clear()
	}

	private fun Mob.place(state: State) {
		x = state.x
		y = state.y
		z = state.z
	}

	private fun Mob.result(outcome: Outcome) = Result(outcome, id, label, ruleId, hits, x, y, z)

	private fun square(value: Double): Double = value * value

	companion object {
		const val CREDIT_TICKS = 60L
		const val FORGET_TICKS = 200L
		const val OWN_TICKS = 14L
		const val CLEAVE_RADIUS = 4.5
		const val IMMUNE_HITS = 6
		const val IMMUNE_TICKS = 40L

		/** From here on a label rounds the health ("1.2M"): many hits may not show in it, so a mob that flashes red gets longer. */
		const val COARSE_HEALTH = 1_000_000.0
		const val COARSE_TICKS = 300L
		const val MEMORY = 6
		const val SURVIVALS = 2
		const val KILLS = 3

		/** Ticks until a hit is answered with a ping of [pingMs]: there and back, a server tick or two, and the frame that shows it. The player list says 1 or 0 when it does not know. */
		fun guess(pingMs: Int): Long = if (pingMs <= 1) UNKNOWN_TICKS else (WINDOW_TICKS + 2 * pingMs / 50).coerceAtMost(MAX_WINDOW_TICKS)

		private const val ANSWERS = 8
		private const val KNOWN_ANSWERS = 3
		private const val SPARE_TICKS = 2L
		private const val UNKNOWN_TICKS = 10L
		private const val WINDOW_TICKS = 4L
		private const val MAX_WINDOW_TICKS = 30L
	}
}
