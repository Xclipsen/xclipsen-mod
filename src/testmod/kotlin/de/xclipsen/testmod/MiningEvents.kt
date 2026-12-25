package de.xclipsen.testmod

import java.util.PriorityQueue

/**
 * Mined ores waiting to regenerate: bedrock or air until their due tick. Pure; [T] is what comes back (a block state on the
 * server). Re-scheduling a position replaces its earlier entry.
 */
class MiningRegen<T : Any> {
	private class Entry<T>(val pos: Long, val due: Int, val state: T, val order: Long)

	private val queue = PriorityQueue<Entry<T>>(compareBy<Entry<T>>({ it.due }, { it.order }))
	private val byPos = HashMap<Long, Entry<T>>()
	private var counter = 0L

	val size: Int get() = byPos.size

	fun schedule(pos: Long, due: Int, state: T) {
		val entry = Entry(pos, due, state, counter++)
		byPos[pos] = entry
		queue.add(entry)
	}

	fun isPending(pos: Long): Boolean = pos in byPos

	/** What [pos] comes back as, or null when it is not waiting. */
	fun pendingState(pos: Long): T? = byPos[pos]?.state

	/** Removes and returns every entry due at [now] (pos to state), earliest first. */
	fun due(now: Int): List<Pair<Long, T>> {
		val out = ArrayList<Pair<Long, T>>()
		while (true) {
			val head = queue.peek() ?: break
			if (head.due > now) break
			queue.poll()
			if (byPos[head.pos] !== head) continue
			byPos.remove(head.pos)
			out += head.pos to head.state
		}
		return out
	}

	/** Removes and returns everything still waiting (server stop: the world is saved with its ores back). */
	fun drainAll(): List<Pair<Long, T>> {
		val out = byPos.map { (pos, entry) -> pos to entry.state }
		byPos.clear()
		queue.clear()
		return out
	}
}

/**
 * The Mithril Gourmand event's chat timeline (Dwarven Mines): started, "Don Expresso is leaving in 1 minute!" one minute
 * before the end, ended. Pure; the server sends the lines [tick] returns.
 */
class MithrilGourmand {
	enum class Line(val text: String) {
		STARTED("MITHRIL GOURMAND STARTED!"),
		LEAVING("Don Expresso is leaving in 1 minute!"),
		ENDED("MITHRIL GOURMAND ENDED!"),
	}

	var active = false
		private set
	private var endsAt = 0
	private var leavingSent = false
	private val pending = ArrayList<Line>()

	/** Starts the event for [durationTicks] (restarts a running one). */
	fun start(now: Int, durationTicks: Int) {
		active = true
		endsAt = now + durationTicks.coerceAtLeast(1)
		leavingSent = durationTicks <= LEAVING_BEFORE_END_TICKS
		pending += Line.STARTED
	}

	/** Ends it at once (sends the end line). */
	fun end() {
		if (!active) return
		active = false
		pending += Line.ENDED
	}

	/** The lines due at [now], in order. */
	fun tick(now: Int): List<Line> {
		if (active && !leavingSent && now >= endsAt - LEAVING_BEFORE_END_TICKS) {
			leavingSent = true
			pending += Line.LEAVING
		}
		if (active && now >= endsAt) end()
		if (pending.isEmpty()) return emptyList()
		val out = pending.toList()
		pending.clear()
		return out
	}

	fun ticksLeft(now: Int): Int = if (active) (endsAt - now).coerceAtLeast(0) else 0

	fun reset() {
		active = false
		leavingSent = false
		pending.clear()
	}

	companion object {
		const val LEAVING_BEFORE_END_TICKS = 1200
	}
}
