package de.xclipsen.ircbridge.fairysouls

/** What every part of a run uses of the game ([AutoFairySoulsBot]; fake ones in the tests). */
internal interface RunBody {
	/** Client ticks; only differences count. */
	val tick: Long

	fun say(text: String)
}

/** The game's menu with the counts. */
internal interface CountBody : RunBody {
	/** Opens the menu; [counts] says how that stands. */
	fun readCounts()

	/** Drops [readCounts], also a menu that is still to come. */
	fun stopReading()
	val counts: SoulCountWalk.Result
	val countsProblem: String
}

/** The way to something, and the click on it. */
internal interface WalkBody : RunBody {
	/** The cell the feet are in, as the ways to a stand name it; null on none. */
	val cell: Long?
	val trip: SoulBody.Trip
	val tripProblem: String

	/** The last click never went out: something came in front at the last moment. */
	val clickDropped: Boolean

	/** Keys and camera are let go, and a trip or a [SoulBody.getOut] on the way to a soul is over. */
	fun hold()
}

/** One look into the menu with the counts, as a step of a run: asks once, waits, and says so when it came to nothing. Pure. */
internal class CountLook(private val body: CountBody) {
	private var asked = false

	/** Once per tick; true once the counts are read or will not be. */
	fun tick(): Boolean {
		if (!asked) {
			asked = true
			body.readCounts()
			return false
		}
		when (body.counts) {
			SoulCountWalk.Result.RUNNING -> return false
			SoulCountWalk.Result.READ -> Unit
			else -> body.say("could not read the Fairy Souls Guide (${body.countsProblem.ifEmpty { "interrupted" }}); going on with what is known.")
		}
		asked = false
		return true
	}

	/** The menu would open at the wrong moment; the next [tick] asks again. */
	fun drop() {
		if (asked) body.stopReading()
		asked = false
	}
}
