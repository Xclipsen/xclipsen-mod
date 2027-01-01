package de.xclipsen.ircbridge

/**
 * Saves the edits of a screen shortly after they were made and keeps them as undo steps. [state] gives everything that
 * can be undone as one text and [save] writes the working copy to the config. [kept] is the history of the last time the
 * screen was open; it goes on while the config still holds its last state. The screen calls [changed] after every edit
 * and [tick] every tick. Client thread only.
 */
internal class EditSteps(private val state: () -> String, kept: UndoHistory<String>?, private val save: () -> Unit) {
	/** For the screen to hand back as [kept] the next time. */
	val history: UndoHistory<String> = state().let { now -> kept?.takeIf { it.current == now } ?: UndoHistory(now, LIMIT) }

	/** Ticks until the edits are saved; 0 while there are none. */
	private var countdown = 0

	val canUndo: Boolean get() = countdown > 0 || history.canUndo

	/** Something was edited: it is saved and becomes a step after [delay] ticks, or right away by [flush]. */
	fun changed(delay: Int = 1) {
		countdown = delay
	}

	/** Whether the player has changed something since the last step. */
	fun hasEdits(): Boolean = state() != history.current

	fun tick() {
		if (countdown > 0 && --countdown == 0) commit()
	}

	fun flush() {
		if (countdown > 0) commit()
	}

	/** Makes what changed since the last step an undo step, without saving it. */
	fun record() {
		if (hasEdits()) history.record(state())
	}

	/** What was just changed is not the player's edit and joins the last step, see [UndoHistory.amend]. */
	fun amend() = history.amend(state())

	/** Before an edit: what the mod changed since the last step is not part of it, unless an edit is still going on. */
	fun begin() {
		if (countdown == 0) amend()
	}

	/** Finishes what is being edited, then steps back or forward: the state to restore, or null when there is none. */
	fun step(redo: Boolean): String? {
		commit()
		return if (redo) history.redo() else history.undo()
	}

	private fun commit() {
		countdown = 0
		record()
		save()
	}

	companion object {
		private const val LIMIT = 50
		/** The delay for an edit that may still go on: typing, a slider, a wipe over checkboxes. */
		const val LONG_DELAY_TICKS = 10
	}
}
