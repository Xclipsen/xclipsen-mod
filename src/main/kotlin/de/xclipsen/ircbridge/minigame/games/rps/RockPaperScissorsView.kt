package de.xclipsen.ircbridge.minigame.games.rps

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.ui.MatchPresentation
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Rock Paper Scissors view (docs/minigames.md, section 5) from the local seat's side: index 0 of every
 * per-side array is you, index 1 the opponent. It also carries the board's wording, so all strings are built once
 * per snapshot, never per frame. Malformed input never throws.
 */
internal class RockPaperScissorsView(
	/** The round being played, or the deciding round once the match is decided. */
	val round: Int,
	val winsNeeded: Int,
	val scores: IntArray,
	/** Whether each side has locked in a choice this round; nothing else is known about a hidden pick. */
	val chosen: BooleanArray,
	/** Your choice of the running round, confirmed or still [pending] online. */
	val myChoice: RpsChoice?,
	val pending: Boolean,
	/** Resolved rounds, oldest first; the engine keeps only the most recent 50. */
	val history: List<Round>,
	/** Every resolved round so far, including those older than [history]. */
	val resolved: Int,
	/** "Round 4 · first to 3", or a match point note. */
	val roundCaption: String,
	val hint: String,
) {
	enum class Outcome { WON, LOST, TIE }

	class Round(val number: Int, val mine: RpsChoice, val theirs: RpsChoice, val outcome: Outcome, val caption: String) {
		val heading: String = "Round $number"
		val tooltip: String = "$heading · $caption"
	}

	val last: Round? get() = history.lastOrNull()

	val opponentReady: Boolean get() = chosen[1]

	/** A side reached [winsNeeded]; the last round decided the match. */
	val decided: Boolean get() = scores[0] >= winsNeeded || scores[1] >= winsNeeded

	companion object {
		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): RockPaperScissorsView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): RockPaperScissorsView {
			val view = snapshot.view
			val me = snapshot.mySeat.coerceIn(0, 1)
			val opponent = MatchPresentation.opponentName(snapshot)
			val seatScores = ViewJson.ints(view, "scores", missing = 0)?.takeIf { it.size == 2 } ?: IntArray(2)
			val scores = intArrayOf(seatScores[me], seatScores[1 - me])
			val winsNeeded = ViewJson.int(view, "winsNeeded")?.takeIf { it > 0 } ?: RockPaperScissorsRules.DEFAULT_WINS_NEEDED
			val pendingChoice = snapshot.pendingAction?.let { ViewJson.string(it, "choice") }?.let(RpsChoice::fromId)
			val myChoice = pendingChoice ?: ViewJson.string(view, "yourChoice")?.let(RpsChoice::fromId)
			val seatChosen = ViewJson.booleans(view, "chosen")?.takeIf { it.size == 2 } ?: BooleanArray(2)
			val chosen = booleanArrayOf(seatChosen[me] || myChoice != null, seatChosen[1 - me])
			val entries = ViewJson.array(view, "history")
				?.mapNotNull { element -> element.takeIf { it.isJsonObject }?.asJsonObject?.let { parseEntry(it, me) } }
				.orEmpty()
			val decided = scores[0] >= winsNeeded || scores[1] >= winsNeeded
			val round = ViewJson.int(view, "round")?.takeIf { it > 0 } ?: (entries.size + 1)
			// While a match runs, `round` counts the unresolved round too.
			val resolved = maxOf(entries.size, if (decided) round else round - 1)
			val firstNumber = resolved - entries.size + 1
			val history = entries.mapIndexed { index, entry ->
				Round(firstNumber + index, entry.mine, entry.theirs, entry.outcome, caption(entry, opponent))
			}
			return RockPaperScissorsView(
				round = round,
				winsNeeded = winsNeeded,
				scores = scores,
				chosen = chosen,
				myChoice = myChoice,
				pending = pendingChoice != null,
				history = history,
				resolved = resolved,
				roundCaption = roundCaption(round, scores, winsNeeded, opponent),
				hint = if (chosen[1]) "$opponent has chosen · pick yours (1-3)" else "pick rock, paper or scissors (1-3)",
			)
		}

		private class Entry(val mine: RpsChoice, val theirs: RpsChoice, val outcome: Outcome)

		private fun parseEntry(entry: JsonObject, me: Int): Entry? {
			val choices = ViewJson.strings(entry, "choices")?.takeIf { it.size == 2 } ?: return null
			val mine = RpsChoice.fromId(choices[me]) ?: return null
			val theirs = RpsChoice.fromId(choices[1 - me]) ?: return null
			val outcome = when (ViewJson.int(entry, "winner")) {
				me -> Outcome.WON
				1 - me -> Outcome.LOST
				else -> Outcome.TIE
			}
			return Entry(mine, theirs, outcome)
		}

		/** "Paper covers rock · your point", "Rock crushes scissors · point for Steve", "Both chose paper · no point". */
		private fun caption(entry: Entry, opponent: String): String = when (entry.outcome) {
			Outcome.WON -> "${entry.mine.label} ${entry.mine.verb} ${entry.theirs.id} · your point"
			Outcome.LOST -> "${entry.theirs.label} ${entry.theirs.verb} ${entry.mine.id} · point for $opponent"
			Outcome.TIE -> "Both chose ${entry.mine.id} · no point"
		}

		private fun roundCaption(round: Int, scores: IntArray, winsNeeded: Int, opponent: String): String {
			val myMatchPoint = scores[0] == winsNeeded - 1
			val theirMatchPoint = scores[1] == winsNeeded - 1
			val note = when {
				myMatchPoint && theirMatchPoint -> "deciding round"
				myMatchPoint -> "match point for you"
				theirMatchPoint -> "match point for $opponent"
				else -> "first to $winsNeeded"
			}
			return "Round $round · $note"
		}
	}
}

/** "Rock", "Paper" or "Scissors". */
internal val RpsChoice.label: String
	get() = when (this) {
		RpsChoice.ROCK -> "Rock"
		RpsChoice.PAPER -> "Paper"
		RpsChoice.SCISSORS -> "Scissors"
	}

/** How this choice beats the one it beats: rock crushes scissors, paper covers rock, scissors cut paper. */
private val RpsChoice.verb: String
	get() = when (this) {
		RpsChoice.ROCK -> "crushes"
		RpsChoice.PAPER -> "covers"
		RpsChoice.SCISSORS -> "cut"
	}
