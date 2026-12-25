package de.xclipsen.testmod

import kotlin.math.min

/**
 * One player's dig on the fake Hypixel server, block positions packed as longs (`BlockPos.asLong`). Pure logic: the
 * server feeds it the player's dig actions ([start], [abort]) as they arrive and one [tick] per server tick, breaks the
 * block when [tick] says so and reports that with [onBroken].
 *
 * Hypixel breaks a block after `HypixelOres.miningTicks` ticks of digging, counted by the server from the first tick it
 * runs after the start arrived (a one-tick block breaks in that tick; [elapsed]). The high-ping rules of November 2026
 * are switches ([Rules]):
 * - keepProgress: switching to another block keeps the progress on this one, and coming back resumes it (off: every
 *   start begins at zero, as before);
 * - carryOver: the ticks a player keeps attacking a block that already broke (they cannot see the break yet) count
 *   for the next block they start right after, at most carryOverCap ticks;
 * - pingless (applied by the caller): an instant block breaks in the tick its start arrives, before the server tick,
 *   and the client may remove it at once.
 */
class MiningDig(private val memory: Int = DEFAULT_MEMORY) {
	data class Rules(val keepProgress: Boolean, val carryOver: Boolean, val carryOverCap: Int)

	/** What a server tick of this player was spent on, for the run statistics. */
	enum class TickUse { IDLE, DIGGING, NO_ORE, WAITING }

	/** The block being dug, or null. */
	var target: Long? = null
		private set

	/** Ticks dug on [target] so far, carry-over included. */
	var progress = 0
		private set

	/** Server tick [target] was started in. */
	var startedAt = 0
		private set

	/**
	 * Server ticks [tick] ran since [target] started, the breaking one included: what the dig took on the server, from
	 * the first tick after the start arrived (a start that arrives between two ticks first counts in the next one).
	 */
	var elapsed = 0
		private set

	/** Carry-over ticks [target] started with. */
	var carried = 0
		private set

	/** Ticks resumed from earlier digging on [target] (keepProgress). */
	var resumed = 0
		private set

	/** The block that broke while the player still attacked it; ticks attacked since ([leftover]). */
	var brokenTarget: Long? = null
		private set

	var leftover = 0
		private set

	/** Tick the leftover stopped counting (the player released or moved on); null while it still counts. */
	private var leftoverEndedAt: Int? = null

	/** Progress of blocks the player switched away from (keepProgress), oldest first. */
	private val kept = LinkedHashMap<Long, Int>()

	/** A start: the client's crosshair is on [pos] with the attack key held. A repeated start of [target] changes nothing. */
	fun start(pos: Long, now: Int, rules: Rules) {
		if (pos == target) return
		stash(rules)
		val carry = if (rules.carryOver && leftoverUsable(now)) min(leftover, rules.carryOverCap) else 0
		clearLeftover()
		resumed = if (rules.keepProgress) kept.remove(pos) ?: 0 else 0
		target = pos
		startedAt = now
		elapsed = 0
		carried = carry
		progress = resumed + carry
	}

	/** An abort: the attack key was released on [pos], or the crosshair moved off it (a start of the next block follows). */
	fun abort(pos: Long, now: Int, rules: Rules) {
		if (pos == brokenTarget && leftoverEndedAt == null) leftoverEndedAt = now
		if (pos != target) return
		stash(rules)
		target = null
		progress = 0
	}

	/**
	 * One server tick. [required] is the mining ticks of [target] right now, or null when it cannot be mined (not an ore,
	 * mined out, out of reach, no tool). True when the block breaks this tick: the caller breaks it and calls [onBroken].
	 */
	fun tick(required: Int?): Boolean {
		if (brokenTarget != null && leftoverEndedAt == null) leftover++
		target ?: return false
		elapsed++
		if (required == null) return false
		progress++
		return progress >= required
	}

	/** True when [start] would break the block at once: [required] ≤ what the start already brings. */
	fun breaksOnStart(required: Int): Boolean = target != null && progress + 1 >= required

	/** How this tick is used, for the statistics; call after [tick] with the same [required]. */
	fun use(required: Int?): TickUse = when {
		target != null && required != null -> TickUse.DIGGING
		target != null -> TickUse.NO_ORE
		brokenTarget != null && leftoverEndedAt == null -> TickUse.WAITING
		else -> TickUse.IDLE
	}

	/** [pos] broke (the player's own break of [target], or a spread or another player took it). */
	fun onBroken(pos: Long) {
		kept.remove(pos)
		if (pos != target) return
		target = null
		progress = 0
		brokenTarget = pos
		leftover = 0
		leftoverEndedAt = null
	}

	/** [pos] changed by itself (regenerated): progress kept on it is stale. */
	fun forget(pos: Long) {
		kept.remove(pos)
	}

	fun keptProgress(pos: Long): Int? = kept[pos]

	fun reset() {
		target = null
		progress = 0
		elapsed = 0
		carried = 0
		resumed = 0
		kept.clear()
		clearLeftover()
	}

	private fun stash(rules: Rules) {
		val current = target ?: return
		if (rules.keepProgress && progress > 0) {
			kept.remove(current)
			kept[current] = progress
			while (kept.size > memory) kept.remove(kept.keys.first())
		}
	}

	/** The leftover counts while the player still attacks the broken block, and right after they let go of it. */
	private fun leftoverUsable(now: Int): Boolean {
		if (brokenTarget == null) return false
		val ended = leftoverEndedAt ?: return true
		return now - ended <= LEFTOVER_GRACE_TICKS
	}

	private fun clearLeftover() {
		brokenTarget = null
		leftover = 0
		leftoverEndedAt = null
	}

	companion object {
		const val DEFAULT_MEMORY = 16

		/** An abort of the broken block and the start of the next one arrive together (one tick apart at most). */
		const val LEFTOVER_GRACE_TICKS = 1
	}
}
