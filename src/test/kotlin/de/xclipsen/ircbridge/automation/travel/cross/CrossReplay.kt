package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.BlockBody
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The keys and the camera that a client logged in a simulated trip (`scripts/sim-travel.sh`, its `client.log`), pressed on the
 * [BlockBody] of the crossings: each tick starts where the client's body was, and where this one ends elsewhere it is no copy of
 * vanilla's. The judgement of a crossing, and the walker's look ahead ([WalkMotion]), are only as true as that.
 */
internal object CrossReplay {
	private val TICK = Regex("""t=(\d+)] TICK (\S+) (\S+) (\S+) (\S+) (\S+) \S+ (\S+) (\S+) .*ground=(\d)""")
	private val PLAYER = Regex("""WALKER ATTRIBUTES step=(\S+) .*speed=(\d+)""")

	private class Tick(it: List<String>) {
		val at = it[1].toInt()
		val trip = it[2]
		val x = it[3].toDouble()
		val y = it[4].toDouble()
		val z = it[5].toDouble()
		val yaw = it[6].toFloat()
		/** As held for the next tick, but R: the sprint of this one. */
		val keys = it[7]
		val walks = it[8] == "WALKING"
		val ground = it[9] == "1"

		fun key(ahead: Char, back: Char): Int = (if (ahead in keys) 1 else 0) - if (back in keys) 1 else 0
	}

	/** Prints the ticks that end elsewhere, and how many of how many; whether there is none. */
	fun matches(world: BlockWorld, log: List<String>, print: (String) -> Unit): Boolean {
		val player = log.firstNotNullOf(PLAYER::find).groupValues
		var body: BlockBody? = null
		var ticks = 0
		var off = 0
		var sum = 0.0
		for ((before, now, next) in log.mapNotNull { line -> TICK.find(line)?.let { Tick(it.groupValues) } }.windowed(3)) {
			// Warps and falls into lava are not the walk's, and a walk starts from rest.
			if (before.trip != next.trip || next.at != before.at + 2 || !now.walks || !next.walks) {
				body = null
				continue
			}
			val rests = now.ground && now.x == before.x && now.y == before.y && now.z == before.z
			val copy = body ?: if (rests) BlockBody(world, now.x, now.y, now.z, player[2].toInt() / 1000.0, player[1].toDouble()).also { it.vy = RESTING } else continue
			copy.yaw = next.yaw
			copy.tick(now.key('W', 'S'), now.key('A', 'D'), 'J' in now.keys, 'R' in next.keys, 'C' in now.keys)
			val apart = hypot(copy.x - next.x, copy.z - next.z)
			val higher = copy.y - next.y
			ticks++
			sum += apart
			body = copy
			if (apart > SAME || abs(higher) > SAME) {
				off++
				print("%s t=%d %.3f %.3f %.3f %s: %.3f apart, %.3f higher".format(Locale.ROOT, now.trip, now.at, now.x, now.y, now.z, now.keys, apart, higher))
				body = null
			}
			copy.x = next.x
			copy.y = next.y
			copy.z = next.z
		}
		print("%d ticks, %d end elsewhere, on average %.4f blocks apart".format(Locale.ROOT, ticks, off, sum / maxOf(1, ticks)))
		return ticks > 0 && off == 0
	}

	/** Vanilla's vertical speed of a body that stands. */
	private const val RESTING = -0.0784
	private const val SAME = 0.05
}
