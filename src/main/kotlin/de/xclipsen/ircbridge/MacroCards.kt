package de.xclipsen.ircbridge

/** What the button of a macro's card does. */
internal enum class MacroAction(val label: String) {
	START("Start"),
	STOP("Stop"),
	CANCEL("Cancel"),
	CONTINUE("Continue"),
	TURN_ON("Turn on"),

	/** One `/warp` to the place the macro works at; starts nothing. */
	WARP("Warp there"),
}

/** The sections of the Macros window, from top to bottom. */
internal enum class MacroGroup(val title: String) {
	/** The macro that runs, gets ready or waits for the player to go on. */
	ACTIVE(""),
	HERE("Works here"),
	ELSEWHERE("Somewhere else"),
}

/** One macro of the Macros window as it is shown: where it stands, what it says and what its button does. */
internal data class MacroCard(
	val group: MacroGroup,
	/** The line under the name. */
	val line: String,
	/** Null when the macro cannot do anything right now; [line] says why. */
	val action: MacroAction?,
	/** The numbers of an [MacroGroup.ACTIVE] run: a label and its value. */
	val facts: List<Pair<String, String>> = emptyList(),
) {
	companion object {
		/**
		 * The card of a macro in [state] whose module is [on] or off. [paused]: an opened screen stopped its run, which can
		 * go on. [fits]: it works on the island the player is on; otherwise it works at [place], which a `/warp` leads to
		 * when [warps]. [run] is the run that is still open, [last] the one before. Pure.
		 */
		fun of(
			state: MacroRowState, on: Boolean, paused: Boolean, fits: Boolean, place: String, warps: Boolean,
			run: MacroRunLog.Open? = null, last: MacroRun? = null,
		): MacroCard = when {
			state == MacroRowState.Running -> MacroCard(MacroGroup.ACTIVE, "Running", MacroAction.STOP, facts(run))
			state == MacroRowState.Starting -> MacroCard(MacroGroup.ACTIVE, "Getting ready", MacroAction.CANCEL)
			paused && on -> MacroCard(MacroGroup.ACTIVE, if (state is MacroRowState.Blocked) state.reason else "Stopped for this window", MacroAction.CONTINUE.takeIf { state == MacroRowState.Ready }, facts(run))
			!on -> MacroCard(if (fits) MacroGroup.HERE else MacroGroup.ELSEWHERE, if (fits) "Switched off" else place, MacroAction.TURN_ON)
			state == MacroRowState.Ready -> MacroCard(MacroGroup.HERE, lastText(last), MacroAction.START)
			fits -> MacroCard(MacroGroup.HERE, (state as MacroRowState.Blocked).reason, null)
			else -> MacroCard(MacroGroup.ELSEWHERE, place, MacroAction.WARP.takeIf { warps })
		}

		/** "Last: 1h 12m, 9 commissions, 2.10M". */
		fun lastText(run: MacroRun?): String {
			if (run == null) return "Not run yet"
			val progress = run.progress()
			return buildString {
				append("Last: ").append(TrackerFormat.duration(run.activeMs))
				if (progress != null) append(", ").append(progress.countText())
				progress?.profit?.let { append(", ").append(TrackerFormat.compact(it)) }
			}
		}

		private fun facts(run: MacroRunLog.Open?): List<Pair<String, String>> {
			if (run == null) return emptyList()
			val facts = arrayListOf("Ran for" to TrackerFormat.duration(run.activeMs))
			val progress = run.progress ?: return facts
			facts += progress.unit.replaceFirstChar(Char::uppercaseChar) + "s" to TrackerFormat.count(progress.count)
			val value = progress.profit ?: progress.count.toDouble()
			if (progress.profit != null) facts += "Profit" to TrackerFormat.compact(value)
			// A rate of the first minute says nothing yet.
			if (run.activeMs >= MIN_RATE_MS) facts += "Per hour" to TrackerFormat.compact(value * HOUR_MS / run.activeMs)
			return facts
		}

		private const val MIN_RATE_MS = 60_000L
		private const val HOUR_MS = 3_600_000.0
	}
}
