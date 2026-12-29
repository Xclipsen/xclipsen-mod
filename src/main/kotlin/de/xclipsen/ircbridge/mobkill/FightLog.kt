package de.xclipsen.ircbridge.mobkill

import java.util.Locale
import kotlin.math.hypot

/**
 * What the fights with mobs that take more than one hit are like, by what the bot knows of them each tick anyway: how long one takes, what it
 * costs, from how far and how often the mob hits, and how fast it runs at the player. A line for each fight ([over], [prune], [end]) and all of
 * a kind together ([summary]). The kind is the entry of the player's list, so no other player's name gets in. Pure.
 */
internal class FightLog {
	/** Of one fight, or of all of a kind added up. */
	private class Numbers {
		var fights = 0
		/** Ticks at it. */
		var ticks = 0
		var hits = 0
		var blows = 0
		var damage = 0.0
		/** Blocks from the eyes to its body at each blow, ticks from one blow to the next, blocks a second on its way to the player. */
		val distances = ArrayDeque<Double>()
		val gaps = ArrayDeque<Double>()
		val speeds = ArrayDeque<Double>()

		fun add(other: Numbers) {
			fights += other.fights
			ticks += other.ticks
			hits += other.hits
			blows += other.blows
			damage += other.damage
			distances.addAll(other.distances)
			gaps.addAll(other.gaps)
			speeds.addAll(other.speeds)
			for (samples in listOf(distances, gaps, speeds)) while (samples.size > MAX_SAMPLES) samples.removeFirst()
		}

		/** A fight on average; from many blows and ticks the middle one, which those that went astray do not shift. */
		fun text(): String {
			val each = fights.coerceAtLeast(1).toDouble()
			val taken = if (blows == 0) "" else " (${number(damage / each)} health, from ${number(median(distances))} blocks, ${number(distances.max())} at most" +
				(if (gaps.isEmpty()) "" else ", every ${number(median(gaps))} ticks") + ")"
			val speed = if (speeds.isEmpty()) "never seen running up" else "runs up at ${number(median(speeds))} blocks/s"
			return "${number(ticks / each / 20.0)} s, hits ${number(hits / each)}, blows taken ${number(blows / each)}$taken, $speed"
		}
	}

	private class Fight(val kind: String) {
		val numbers = Numbers().also { it.fights = 1 }
		var last = 0L
		var lastBlow = -1L
		/** The last tick it ran straight at the player, and for how many it has. */
		var ran = 0L
		var runs = 0
	}

	private val open = LinkedHashMap<Int, Fight>()
	private val kinds = LinkedHashMap<String, Numbers>()
	/** Whose blow the health goes down for. */
	private var blow: Fight? = null
	private var blowTick = 0L
	private var health = Double.NaN

	private fun fight(id: Int, kind: String, tick: Long): Fight = open.getOrPut(id) { Fight(kind) }.also { it.last = tick }

	/**
	 * The mob [id] the bot is after or, [atIt], fights at [tick], with [hits] of ours on it so far: the player stands ([dx], [dz]) from it, and it has moved by
	 * ([vx], [vz]) since the tick before.
	 */
	fun follow(id: Int, kind: String, tick: Long, atIt: Boolean, hits: Int, dx: Double, dz: Double, vx: Double, vz: Double) {
		val fight = fight(id, kind, tick)
		if (atIt) fight.numbers.ticks++
		fight.numbers.hits = maxOf(fight.numbers.hits, hits)
		val distance = hypot(dx, dz)
		val speed = hypot(vx, vz)
		if (distance !in RUN_UP_FROM..RUN_UP_TO || speed !in SLOWEST..FASTEST || dx * vx + dz * vz < STRAIGHT * distance * speed) return
		fight.runs = if (fight.ran == tick - 1) fight.runs + 1 else 1
		fight.ran = tick
		// Until then it may only be starting off, or have turned this way by chance.
		if (fight.runs > RUNNING_TICKS) fight.numbers.speeds.addLast(speed * 20.0)
	}

	/** The mob [id] hit the player, whose eyes were [distance] blocks from its body. */
	fun hurt(id: Int, kind: String, tick: Long, distance: Double) {
		// It fell before the run began: from how far, and what it cost, nobody saw.
		if (health.isNaN()) return
		val fight = fight(id, kind, tick)
		fight.numbers.blows++
		fight.numbers.distances.addLast(distance)
		if (fight.lastBlow >= 0 && tick - fight.lastBlow <= MAX_GAP) fight.numbers.gaps.addLast((tick - fight.lastBlow).toDouble())
		fight.lastBlow = tick
		blow = fight
		blowTick = tick
	}

	/** The mob [from] goes on as the entity [to] ([MobHits.move]). */
	fun move(from: Int, to: Int) {
		open[to] = open.remove(from) ?: return
	}

	/** The player's health at [tick], after [hurt]: what it loses right after a blow is that one's. */
	fun health(tick: Long, now: Double) {
		if (now < health && tick - blowTick <= DAMAGE_TICKS) blow?.let { it.numbers.damage += health - now }
		health = now
	}

	/** The fight with [id] ended, [how]: its line, or null when it did not take [LEAST_HITS]. */
	fun over(id: Int, how: String, hits: Int = 0): String? {
		val fight = open.remove(id) ?: return null
		val numbers = fight.numbers
		numbers.hits = maxOf(numbers.hits, hits)
		if (numbers.hits < LEAST_HITS) return null
		kinds.getOrPut(fight.kind, ::Numbers).add(numbers)
		return "${fight.kind} $how: ${numbers.text()}"
	}

	/** The lines of the fights nothing has been seen of for a while. */
	fun prune(tick: Long): List<String> = open.filterValues { tick - it.last > OVER_TICKS }.keys.mapNotNull { over(it, LEFT) }

	/** The run is over, and with it every fight. */
	fun end(): List<String> = open.keys.toList().mapNotNull { over(it, LEFT) }

	fun summary(): String = kinds.entries.joinToString("; ") { (kind, numbers) -> "${numbers.fights} of $kind: ${numbers.text()}" }.ifEmpty { "-" }

	fun clear() {
		open.clear()
		kinds.clear()
		blow = null
		health = Double.NaN
	}

	private companion object {
		const val LEFT = "left"
		/** With fewer it was no fight that takes several. */
		const val LEAST_HITS = 2
		const val OVER_TICKS = 200L
		const val MAX_SAMPLES = 1_000

		/** It runs at the player from so far, not nearer: there it slows down to hit. */
		const val RUN_UP_FROM = 3.0
		const val RUN_UP_TO = 16.0
		/** Blocks a tick: slower it stands, faster it was put there. */
		const val SLOWEST = 0.05
		const val FASTEST = 1.0
		/** The cosine of the angle it may run past the player. */
		const val STRAIGHT = 0.9
		const val RUNNING_TICKS = 5

		/** Farther apart two blows are not one after the other. */
		const val MAX_GAP = 100L
		/** The health may come a little after the blow. */
		const val DAMAGE_TICKS = 3L

		fun median(samples: Collection<Double>): Double = samples.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

		fun number(value: Double): String = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0")
	}
}
