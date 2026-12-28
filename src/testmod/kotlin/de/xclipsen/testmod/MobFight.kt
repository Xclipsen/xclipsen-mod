package de.xclipsen.testmod

import java.util.Locale

/** One mob's health from its spawn to its death, in server ticks. Pure. */
class MobLife(val kind: MobKind) {
	enum class Hit {
		HURT, KILLED,
		/** Hypixel's mobs take the next hit only some ticks after the last, like vanilla's. */
		TOO_SOON,
		SHIELDED,
	}

	var health = kind.maxHealth
		private set
	/** Hits that hurt it. */
	var hits = 0
		private set
	private var hitAt = Int.MIN_VALUE / 2
	private var shieldEnds = Int.MIN_VALUE / 2
	private var wasShielded = false

	fun isShielded(now: Int): Boolean = now < shieldEnds

	/** A hit for [damage]. A Shy is out of reach for [shieldTicks] once, from the hit on that takes it to half its health. */
	fun hit(damage: Int, now: Int, cooldown: Int, shieldTicks: Int): Hit {
		if (health <= 0 || now - hitAt < cooldown) return Hit.TOO_SOON
		if (isShielded(now)) return Hit.SHIELDED
		hitAt = now
		hits++
		health = (health - damage).coerceAtLeast(0)
		if (health == 0) return Hit.KILLED
		if (kind == MobKind.SHY && !wasShielded && health * 2 <= kind.maxHealth) {
			wasShielded = true
			shieldEnds = now + shieldTicks
		}
		return Hit.HURT
	}
}

/** The Rift Time of the player. Pure. */
class RiftTime(seconds: Int) {
	private var ticks = seconds * TICKS

	val seconds: Int get() = (ticks + TICKS - 1) / TICKS

	/** One server tick; false once the time is over. */
	fun tick(): Boolean {
		if (ticks > 0) ticks--
		return ticks > 0
	}

	/** A mob takes [seconds] of it, but never the last ten. */
	fun lose(seconds: Int) {
		ticks = maxOf(ticks - seconds * TICKS, minOf(ticks, SAFE_SECONDS * TICKS))
	}

	/** `6m40s`, `45s`. */
	fun text(): String = if (seconds >= 60) "%dm%02ds".format(Locale.ROOT, seconds / 60, seconds % 60) else "${seconds}s"

	private companion object {
		const val TICKS = 20
		const val SAFE_SECONDS = 10
	}
}

/** The hearts a Splatter knocked out of the player: each spot on the ground gives [HEALTH] of the maximum back. Pure. */
class SplatteredHearts(spots: List<Spot>, private val ends: Int) {
	class Spot(val x: Double, val y: Double, val z: Double)

	private val left = spots.toMutableList()

	val spots: List<Spot> get() = left

	/** What the player's maximum lacks, in half hearts. */
	val lost: Int get() = left.size * HEALTH

	fun isOver(now: Int): Boolean = left.isEmpty() || now >= ends

	/** The feet are at ([x], [y], [z]): how many spots they picked up. */
	fun step(x: Double, y: Double, z: Double): Int {
		val before = left.size
		left.removeIf { square(it.x - x) + square(it.z - z) <= PICK_RADIUS * PICK_RADIUS && y - it.y in -PICK_HEIGHT..PICK_HEIGHT }
		return before - left.size
	}

	private fun square(value: Double) = value * value

	companion object {
		const val COUNT = 4
		/** Two hearts. */
		const val HEALTH = 4
		private const val PICK_RADIUS = 0.8
		private const val PICK_HEIGHT = 1.5
	}
}
