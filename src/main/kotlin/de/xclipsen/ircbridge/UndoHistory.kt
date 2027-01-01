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

	/**
	 * [state] takes the place of the current one without a step of its own, for what the mod and not the player changed. A
	 * step that changes nothing that way is dropped.
	 */
	fun amend(state: S) {
		if (state == current) return
		current = state
		if (before.lastOrNull() == state) before.removeLast()
	}

	/** [change]s every kept state, for what the mod and not the player switched; steps that then change nothing are dropped. */
	fun rewrite(change: (S) -> S) {
		current = change(current)
		rewrite(before, change)
		rewrite(after, change)
	}

	/** The last one of [states] is the one next to [current]. */
	private fun rewrite(states: ArrayDeque<S>, change: (S) -> S) {
		val kept = ArrayDeque<S>()
		states.asReversed().forEach { state ->
			val changed = change(state)
			if (changed != (kept.firstOrNull() ?: current)) kept.addFirst(changed)
		}
		states.clear()
		states.addAll(kept)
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
