package de.xclipsen.ircbridge

/**
 * Undo and redo over immutable states: [record] adds the state after a change, [undo] and [redo] step to the one before
 * or after [current]. Keeps the last [limit] steps. Client thread only.
 */
class UndoHistory<S>(initial: S, private val limit: Int = DEFAULT_LIMIT) {
	private val before = ArrayDeque<S>()
	private val after = ArrayDeque<S>()

	var current: S = initial
		private set

	val canUndo: Boolean get() = before.isNotEmpty()
	val canRedo: Boolean get() = after.isNotEmpty()

	/** [state] is the new current one; what was undone before is gone. */
	fun record(state: S) {
		before.addLast(current)
		if (before.size > limit) before.removeFirst()
		after.clear()
		current = state
	}

	/** Steps back; the state to restore, or null at the beginning. */
	fun undo(): S? {
		val state = before.removeLastOrNull() ?: return null
		after.addLast(current)
		current = state
		return state
	}

	/** Steps forward again; the state to restore, or null when nothing was undone. */
	fun redo(): S? {
		val state = after.removeLastOrNull() ?: return null
		before.addLast(current)
		current = state
		return state
	}

	private companion object {
		const val DEFAULT_LIMIT = 100
	}
}
