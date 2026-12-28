package de.xclipsen.ircbridge.mobkill

import kotlin.math.abs

/** What the action bar says about the Rift Time left. Pure. */
internal object RiftClock {
	/** Seconds left in "6m40s ф Left" or "45sф Left", or null when [text] tells none. The sign is one of the server's own font by now (U+E020). */
	fun seconds(text: String): Int? {
		val match = PATTERN.find(text.replace(FORMATTING, "")) ?: return null
		val minutes = match.groupValues[1].toIntOrNull()
		val seconds = match.groupValues[2].toIntOrNull()
		return if (minutes == null && seconds == null) null else (minutes ?: 0) * 60 + (seconds ?: 0)
	}

	/** The chat's last warning, a line of its own (players' lines begin with their name), whatever the action bar shows: ten seconds from now the server sends everybody back to the Hub. */
	fun isEnding(text: String): Boolean = text.replace(FORMATTING, "").trim() == "THE RIFT IS COLLAPSING"

	const val ENDING_SECONDS = 10

	private val FORMATTING = Regex("§.")
	private val PATTERN = Regex("""(?:(\d{1,3})m\s*)?(?:(\d{1,3})s\s*)?(?:[фφ]|[\uE000-\uF8FF]\s*Left)""")
}

/**
 * A Splatter takes 8 hearts of the player's most when it is nearly dead, and whoever has no more than those then is thrown into the
 * Oubliette. So it is only hit with more, until that is over. Pure.
 */
internal object Splatter {
	const val NAME = "Splatter"

	/** Health (two a heart) that is not enough. */
	const val TAKES = 16f

	/** With this much health left it has done it: on a video it did between 69 and 58, players name 67. */
	private const val OVER = 58.0

	fun needsHearts(label: String, mobHealth: Double?, ownHealth: Float): Boolean =
		label.equals(NAME, ignoreCase = true) && ownHealth <= TAKES && (mobHealth == null || mobHealth > OVER)
}

/** The Splatter that has just taken its hearts: nearly dead, whatever its label still says, and harmless to hit from then on. Pure. */
internal class SplatterBurst {
	private var most = 0f

	/** The id of that Splatter, or -1. */
	var by = -1
		private set

	/** Once a tick with the most health there is now; [lastHit] tells the Splatter that was hit last, or -1. */
	fun tick(maxHealth: Float, lastHit: () -> Int) {
		if (maxHealth <= Splatter.TAKES && most > Splatter.TAKES) by = lastHit()
		most = maxHealth
	}

	fun clear() {
		most = 0f
		by = -1
	}
}

/**
 * The hearts a Splatter knocks out of the player: they lie around as heart particles and give back their share of the health when
 * walked over. Collected from the particles the server sends. Pure.
 */
internal class HeartSpots {
	class Spot(val x: Double, val y: Double, val z: Double, var tick: Long)

	private val spots = ArrayList<Spot>()
	private val taken = ArrayList<Spot>()
	val size: Int get() = spots.size

	/** Heart particles around ([x], [y], [z]), with the player at ([ownX], [ownZ]): his own healing shows them too. */
	fun seen(x: Double, y: Double, z: Double, ownX: Double, ownZ: Double, tick: Long) {
		if (abs(x - ownX) < OWN && abs(z - ownZ) < OWN) return
		taken.removeIf { tick - it.tick > TAKEN_TICKS }
		if (taken.any { it.covers(x, y, z) }) return
		val near = spots.firstOrNull { it.covers(x, y, z) }
		if (near != null) near.tick = tick else if (spots.size < MAX_SPOTS) spots += Spot(x, y, z, tick)
	}

	/** The spots that still show hearts; those within reach of the feet at ([x], [z]) are picked up. */
	fun open(x: Double, z: Double, tick: Long): List<Spot> {
		spots.removeIf { tick - it.tick > FRESH_TICKS }
		spots.filter { abs(it.x - x) < PICKED && abs(it.z - z) < PICKED }.forEach { drop(it, tick) }
		return spots
	}

	/** [spot] was picked up, or cannot be reached. */
	fun drop(spot: Spot, tick: Long) {
		spots.remove(spot)
		taken += Spot(spot.x, spot.y, spot.z, tick)
	}

	fun clear() {
		spots.clear()
		taken.clear()
	}

	private fun Spot.covers(x: Double, y: Double, z: Double): Boolean = abs(this.x - x) <= MERGE && abs(this.z - z) <= MERGE && abs(this.y - y) <= MERGE_HEIGHT

	companion object {
		const val MAX_SPOTS = 12
		const val FRESH_TICKS = 30L
		const val TAKEN_TICKS = 100L
		const val MERGE = 1.2
		const val MERGE_HEIGHT = 2.0
		const val PICKED = 0.6
		const val OWN = 0.9
	}
}
