package de.xclipsen.ircbridge.automation.travel

/** What an [NpcApproach] sees and does in the game. */
internal interface ApproachBody {
	/** Client ticks; only differences count. */
	val tick: Long

	/** How the way it set out on last stands. */
	val way: Traveler.Status

	/** Sets out for where the NPC is known to stand. */
	fun goNear()

	/** Whether the NPC is loaded. */
	val seesNpc: Boolean

	/** Sets out for the quickest place beside it that is not one of [without]; false when there is none. */
	fun goToStand(without: Set<Long>): Boolean
}

/** The way up to an NPC: to its known place, and once it is loaded to a place beside it. The rules only: [ApproachBody] is the game. */
internal class NpcApproach(private val body: ApproachBody) {
	enum class Result {
		RUNNING,

		/** At a place beside it. */
		THERE,
		NO_WAY,

		/** At its known place, and it is not there. */
		NOBODY,

		/** It is there, but no place beside it will do. */
		NO_STAND,
	}

	/** Places beside it (feet cells) that turned out to be of no use. */
	val badStands = HashSet<Long>()
	private var isToStand = false
	private var startTick = 0L
	private var arrivedTick = NEVER

	fun start() {
		body.goNear()
		begin(toStand = false)
	}

	/** On to the next place beside it; false when it is not loaded or there is none left. */
	fun toStand(): Boolean {
		if (!body.seesNpc || !body.goToStand(badStands)) return false
		begin(toStand = true)
		return true
	}

	fun tick(): Result {
		if (!isToStand && (body.tick - startTick) % LOOK_TICKS == 0L && toStand()) return Result.RUNNING
		when (body.way) {
			Traveler.Status.FAILED -> return Result.NO_WAY
			Traveler.Status.ARRIVED -> Unit
			else -> {
				arrivedTick = NEVER
				return Result.RUNNING
			}
		}
		if (isToStand) return Result.THERE
		if (arrivedTick == NEVER) arrivedTick = body.tick
		if (body.tick - arrivedTick <= SEARCH_TICKS) return Result.RUNNING
		return if (body.seesNpc) Result.NO_STAND else Result.NOBODY
	}

	private fun begin(toStand: Boolean) {
		isToStand = toStand
		startTick = body.tick
		arrivedTick = NEVER
	}

	private companion object {
		const val NEVER = -1L
		const val LOOK_TICKS = 10L

		/** Entities come a moment after the chunk. */
		const val SEARCH_TICKS = 60L
	}
}
