package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType

/** A game for the warp tests: the player stands where the test puts them, commands are written down. */
internal class FakeWarpWorld(private val limits: WarpLimits = WarpLimits()) : WarpWorld {
	var x = 0.0
	var y = 0.0
	var z = 0.0
	var level: Any = Any()
	var island = IslandType.DWARVEN_MINES
	var server = "mini1A"
	var standing = true
	var now = START_MS
	var state = WarpLimits.Situation()
	override var screenOpen = false
	val commands = ArrayList<String>()

	fun put(place: WarpPlace) {
		x = place.x
		y = place.y
		z = place.z
	}

	override fun view() = WarpView(x, y, z, 90.0f, 0.0f, level, standing && !screenOpen, island, server)

	override fun maySend(now: Long): Boolean = true

	override fun situation(): WarpLimits.Situation = state

	override fun send(command: String, now: Long) {
		commands += command
		limits.onBotSent(now)
	}

	companion object {
		const val START_MS = 1_800_000_000_000L
		const val TICK_MS = 50L
	}
}

/** A memory of its own, nothing locked and nothing measured. */
internal class FakeWarpMemory {
	val locked = HashMap<String, Long>()
	val learned = HashMap<String, LearnedWarp>()
	var saves = 0
	val memory = WarpMemory({ locked }, { learned }, { saves++ })
}
