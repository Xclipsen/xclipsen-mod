package de.xclipsen.ircbridge.autominer

import java.util.Locale

/**
 * One run of the Route Miner along its [spots]: which one is next, when the one it stands at is done, and what each gave.
 * Pure (times in ms), so it is unit-tested; the walk between them and the mining are [RouteMiner]'s and the engine's.
 *
 * - The spots come round in order. One whose ore is not due back yet is passed over; with none due, the run goes to the one
 *   due first and waits there ([waits]).
 * - A spot is done ([isDone]) once [LEAVE_LOOKS] looks in a row found no break worth [LEAVE_SHARE] of a full one, or after
 *   [longestStayMs]. One found empty (others were there) counts as mined just now; with all of them empty for the Idle
 *   Timeout the run ends ([dryMs]).
 */
internal class RouteRun(val spots: List<RouteSpot>, private val longestStayMs: Long) {
	private class Visit(var cell: Long) {
		/** Its ore is back then; 0 before the first visit. */
		var dueMs = 0L
		/** The run mined there itself on the last visit (not only found it empty). */
		var mined = false
		var noWay = false
		var blocks = 0
		var stayMs = 0L
	}

	private val visits = spots.map { Visit(it.cell) }

	/** The spot the run is at or on its way to (an index of [spots]). */
	var at = 0
		private set
	val spot: RouteSpot get() = spots[at]
	/** Where the walk to the spot goes: its cell, or the one beside it the run came to stand on before ([arrive]). */
	val cell: Long get() = visits[at].cell
	var arrived = false
		private set

	/** Nothing is left to do at the spot the run stands at. */
	var isDone = false
		private set

	/** The visit under way: it goes on when the player was taken away from the spot and the run came back ([lost]). */
	private var begun = false
	/** Blocks of ore gone around the run on this visit. */
	private var blocks = 0
	private var arrivedMs = 0L
	/** Looks in a row that found nothing worth it, and the block that was dug during the last one. */
	private var looks = 0
	private var lookedDuring: Long? = null

	var rounds = 0
		private set
	private var roundStartMs = 0L
	var lastRoundMs = 0L
		private set
	var passedOver = 0
		private set
	var foundEmpty = 0
		private set
	private var totalBlocks = 0
	private var totalStayMs = 0L
	private var startMs = 0L

	var isStarted = false
		private set

	/** Spots found empty in a row, and since when: the engine's idle time begins anew at each of them. */
	private var emptyInARow = 0
	private var drySinceMs = 0L

	/** The run sets out for spot [first]. */
	fun start(first: Int, nowMs: Long) {
		at = first
		isStarted = true
		startMs = nowMs
		roundStartMs = nowMs
	}

	/** The run is at the spot, or on the cell [beside] it, as no way leads to the spot itself. */
	fun arrive(nowMs: Long, beside: Long? = null) {
		beside?.let { visits[at].cell = it }
		arrived = true
		isDone = false
		looks = 0
		if (begun) return
		begun = true
		blocks = 0
		arrivedMs = nowMs
	}

	/** The player left the spot: the run has to go back to it. */
	fun lost() {
		arrived = false
	}

	/** The run is taken away from the spot it stands at (to the camp): what it began there counts as done, else it comes back. */
	fun breakOff(nowMs: Long) {
		if (begun && blocks > 0) leave(nowMs) else lost()
	}

	/** Once a tick at the spot: the longest stay is over some time. */
	fun tick(nowMs: Long) {
		if (waits(nowMs)) emptyInARow = 0
		if (arrived && nowMs - maxOf(arrivedMs, visits[at].dueMs) > longestStayMs) isDone = true
	}

	/**
	 * The best next break gives [breakBlocks] of the [fullBreak] of its ore (null: there is nothing to mine). True to mine it.
	 * Looks ahead [during] the dig of one block count as one, however often they are repeated.
	 */
	fun take(breakBlocks: Double?, fullBreak: Double, nowMs: Long, during: Long? = null): Boolean {
		if (!arrived || isDone) return false
		if (breakBlocks != null && breakBlocks >= LEAVE_SHARE * fullBreak) {
			looks = 0
			return true
		}
		if (during == null || during != lookedDuring || looks == 0) looks++
		lookedDuring = during
		if (looks >= LEAVE_LOOKS && !waits(nowMs)) isDone = true
		return false
	}

	/** At the spot before its ore is back: the run waits for it. */
	fun waits(nowMs: Long): Boolean = arrived && visits[at].let { it.mined && it.dueMs > nowMs }

	/** A block of the spot's ore is gone near the run. */
	fun blockGone() {
		if (!arrived) return
		blocks++
		emptyInARow = 0
	}

	/** How long the run has found nothing but empty spots, once it was at all of them. */
	fun dryMs(nowMs: Long): Long = if (emptyInARow < visits.count { !it.noWay }) 0L else nowMs - drySinceMs

	/** On to the next spot from the one the run stands at. False when no spot is left to go to. */
	fun leave(nowMs: Long): Boolean {
		visits[at].also {
			it.dueMs = nowMs + spot.regrowMs
			it.mined = blocks > 0
			it.blocks = blocks
			it.stayMs = nowMs - arrivedMs
			totalBlocks += blocks
			totalStayMs += it.stayMs
		}
		if (blocks == 0) {
			foundEmpty++
			if (emptyInARow++ == 0) drySinceMs = nowMs
		}
		return head(nowMs)
	}

	/** No way leads to the spot the run is heading for: it is left out from now on. False when no spot is left to go to. */
	fun noWay(nowMs: Long): Boolean {
		visits[at].noWay = true
		return head(nowMs)
	}

	private fun head(nowMs: Long): Boolean {
		arrived = false
		isDone = false
		begun = false
		val order = (1..spots.size).map { (at + it) % spots.size }.filter { !visits[it].noWay }
		val next = order.firstOrNull { visits[it].dueMs <= nowMs } ?: order.minByOrNull { visits[it].dueMs } ?: return false
		passedOver += order.indexOf(next)
		if (next <= at) {
			rounds++
			lastRoundMs = nowMs - roundStartMs
			roundStartMs = nowMs
		}
		at = next
		return true
	}

	/** Another server: whatever was mined on the last one is there again. */
	fun forgetMined() {
		visits.forEach { it.dueMs = 0L }
		emptyInARow = 0
	}

	fun roundMs(nowMs: Long): Long = nowMs - roundStartMs

	/** For the status line: per spot its blocks and seconds on the last visit, and the share of the time spent on the way. */
	fun statusText(nowMs: Long): String {
		val spent = (nowMs - startMs).coerceAtLeast(1)
		val staying = totalStayMs + if (arrived) nowMs - arrivedMs else 0L
		return String.format(
			Locale.ROOT, "spot=%d/%d %s %s rounds=%d lastRound=%ds blocks=%d (%.0f/min) travel=%d%% passedOver=%d foundEmpty=%d noWay=%d visits(%s)",
			at + 1, spots.size, spot.label, if (!arrived) "ahead" else if (waits(nowMs)) "waiting" else "here", rounds, lastRoundMs / 1000,
			totalBlocks, totalBlocks * 60_000.0 / spent, 100 - staying * 100 / spent, passedOver, foundEmpty, visits.count { it.noWay },
			visits.withIndex().joinToString(" ") { (i, visit) -> "${i + 1}:${visit.blocks}b/${visit.stayMs / 1000}s" },
		)
	}

	companion object {
		/** The next break has to give this share of a full one. Anything from 30 to 70 % mines about the same per hour (calculated, 2026-12-28). */
		const val LEAVE_SHARE = 0.6
		/** So many looks in a row, as the choice strays from the best block now and then. */
		const val LEAVE_LOOKS = 2
	}
}
