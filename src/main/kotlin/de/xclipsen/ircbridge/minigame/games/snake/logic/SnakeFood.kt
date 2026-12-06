package de.xclipsen.ircbridge.minigame.games.snake.logic

import kotlin.random.Random

/**
 * Food placement: uniform over the cells the snake does not cover. Every spawn draws from its own generator,
 * derived from the game's seed and the spawn number, so the game stays an immutable value and replays exactly.
 */
internal object SnakeFood {
	/** A free cell of [segments] (-1 = free), or -1 when the snake fills the board. */
	fun spawn(segments: IntArray, seed: Long, spawnIndex: Int): Int {
		val free = segments.count { it < 0 }
		if (free == 0) return -1
		var pick = random(seed, spawnIndex).nextInt(free)
		for (cell in segments.indices) {
			if (segments[cell] >= 0) continue
			if (pick == 0) return cell
			pick--
		}
		error("No free cell left although $free were counted")
	}

	/** SplitMix64 finaliser: neighbouring spawn numbers get unrelated generators. */
	private fun random(seed: Long, spawnIndex: Int): Random {
		var z = seed + (spawnIndex + 1L) * GOLDEN_GAMMA
		z = (z xor (z ushr 30)) * MIX_1
		z = (z xor (z ushr 27)) * MIX_2
		return Random(z xor (z ushr 31))
	}

	private val GOLDEN_GAMMA = 0x9E3779B97F4A7C15uL.toLong()
	private val MIX_1 = 0xBF58476D1CE4E5B9uL.toLong()
	private val MIX_2 = 0x94D049BB133111EBuL.toLong()
}
