package de.xclipsen.ircbridge.slayer

import java.util.UUID

/**
 * The player's own slayer boss, remembered for [memoryTicks] after its owner tag was last seen: the owner stand
 * ([SlayerOwnerTag]) is not shown on every scan (out of label range, a respawned stand), so a boss once seen as ours
 * stays ours by its UUID for a while. Shared by the Blaze slayer display and the Spot Farming bot's Revenant fights.
 * Pure (positions as numbers), so it is unit tested.
 */
class OwnBossMemory(private val memoryTicks: Int = DEFAULT_MEMORY_TICKS) {
	var uuid: UUID? = null
		private set
	var x = 0.0
		private set
	var y = 0.0
		private set
	var z = 0.0
		private set
	private var lastSeenTick = 0L
	private var known = false

	/** The boss [uuid] showed the player's owner tag at [tick], standing at ([x], [y], [z]). */
	fun remember(uuid: UUID, x: Double, y: Double, z: Double, tick: Long) {
		this.uuid = uuid
		this.x = x
		this.y = y
		this.z = z
		lastSeenTick = tick
		known = true
	}

	/** Whether the remembered boss was confirmed within [memoryTicks] of [tick]. */
	fun isFresh(tick: Long): Boolean = known && tick - lastSeenTick <= memoryTicks

	/** Whether [candidate] is the remembered boss and the memory is fresh. */
	fun isOwn(candidate: UUID, tick: Long): Boolean = candidate == uuid && isFresh(tick)

	/** Forgets a memory that went stale by [tick]; a fresh one stays. */
	fun expire(tick: Long) {
		if (known && !isFresh(tick)) clear()
	}

	fun clear() {
		uuid = null
		known = false
		lastSeenTick = 0L
		x = 0.0
		y = 0.0
		z = 0.0
	}

	companion object {
		/** 20 s: longer than a gap in the owner stand, shorter than a new boss of another player taking its place. */
		const val DEFAULT_MEMORY_TICKS = 400
	}
}
