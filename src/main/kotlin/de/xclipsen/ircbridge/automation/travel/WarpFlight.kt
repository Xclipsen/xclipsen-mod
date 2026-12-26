package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import kotlin.math.sqrt

/**
 * Watches the player from a sent `/warp` to standing at its landing, one per warp, from the position of every tick.
 * The teleport is a jump of more than [JUMP_BLOCKS] between two ticks (nobody walks that) or another world. It is the
 * warp's when it ends at the landing, or when Hypixel said "Warping..."; any other jump is not explained. Pure.
 */
internal class WarpFlight(
	val warp: Warp,
	/** Where it should land; the learned place can differ from the list's. */
	private val landing: WarpPlace?,
	private val from: WarpView,
	/** Ticks to stand still after the arrival, as a player looks around first. */
	private val pauseTicks: Int = 0,
) {
	enum class State {
		/** Not teleported yet. */
		WAITING,

		/** Teleported, not to be moved yet. */
		SETTLING,

		/** On the ground and looked around: go on from here. */
		READY,

		/** Another island, a lobby or limbo. */
		LOST,
	}

	var state = State.WAITING
		private set
	/** Hypixel said "Warping...": the next jump is this warp's, wherever it ends. */
	var accepted = false
	/** The next ticks bring it. After a [resume] nobody knows: it may have come unseen. */
	val isSure: Boolean get() = accepted && !resumed || changingServer
	/** The world changed and its server has not told the island yet. */
	val changingServer: Boolean get() = state == State.WAITING && last.world !== from.world

	/** Where the teleport ended; null before. */
	var landed: WarpView? = null
		private set
	/** Ticks from the send to standing on the ground there. */
	var ticks = 0
		private set
	/** Blocks the body moved between the teleport and now. */
	val slid: Double get() = landed?.let { distance(it, last) } ?: 0.0
	/** Teleported, but not to where the warp should land. */
	val elsewhere: Boolean get() = landed?.let { !warp.isAt(landing, it.x, it.y, it.z) } ?: false

	/** The same island on another server: everything found on the old one is gone. Null when the warp came from another island. */
	val lobbyChanged: Boolean?
		get() = landed?.takeIf { from.island == warp.island }?.let { it.world !== from.world && (it.server.isEmpty() || it.server != from.server) }

	private var last = from
	private var settling = 0
	private var standing = 0
	private var paused = 0
	private var resumed = false

	/** Whether the feet at ([x], [y], [z]) may be there by this warp's one teleport. */
	fun explains(x: Double, y: Double, z: Double): Boolean = when (state) {
		State.WAITING -> accepted || warp.isAt(landing, x, y, z)
		State.LOST -> false
		else -> landed?.let { WarpPlace(it.x, it.y, it.z).distance(x, y, z) <= JUMP_BLOCKS } ?: false
	}

	/**
	 * Nobody ticked it for a while and the player is at [view] now: true when its teleport can still come and only a jump
	 * from there counts, false when it is over (another world, already at the landing).
	 */
	fun resume(view: WarpView): Boolean {
		if (state != State.WAITING || view.world !== from.world || warp.isAt(landing, view.x, view.y, view.z)) return false
		last = view
		resumed = true
		return true
	}

	/** One tick with the player at [view], null while the world loads. */
	fun tick(view: WarpView?): State {
		if (state == State.READY || state == State.LOST) return state
		if (landed == null || standing < STANDING_TICKS) ticks++
		if (view == null) return state
		val newWorld = view.world !== from.world
		val jumped = newWorld || distance(view, last) > JUMP_BLOCKS
		last = view
		if (state == State.WAITING) {
			if (!jumped || (newWorld && !view.islandKnown)) return state
			if (!newWorld && !accepted && !warp.isAt(landing, view.x, view.y, view.z)) return state
			landed = view
			state = State.SETTLING
		}
		if (view.islandKnown && view.island != warp.island) {
			state = State.LOST
			return state
		}
		settling++
		if (standing < STANDING_TICKS) {
			standing = if (view.standing) standing + 1 else 0
			if (standing < STANDING_TICKS && settling < MAX_SETTLING_TICKS) return state
			standing = STANDING_TICKS
		}
		if (paused++ >= pauseTicks) state = State.READY
		return state
	}

	private fun distance(a: WarpView, b: WarpView): Double {
		val dx = a.x - b.x
		val dy = a.y - b.y
		val dz = a.z - b.z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	companion object {
		const val JUMP_BLOCKS = 8.0
		const val STANDING_TICKS = 3
		/** Landed in water or on a mob: go on anyway after this. */
		const val MAX_SETTLING_TICKS = 60
	}
}
