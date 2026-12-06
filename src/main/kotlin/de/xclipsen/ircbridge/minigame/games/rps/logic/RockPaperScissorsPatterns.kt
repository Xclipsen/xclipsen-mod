package de.xclipsen.ircbridge.minigame.games.rps.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

/** The resolved rounds from one seat's point of view as [RpsChoice] ordinals, oldest first. */
internal class RpsMoves(val mine: IntArray, val theirs: IntArray) {
	val size: Int get() = mine.size

	companion object {
		fun of(history: List<RpsRound>, seat: Int): RpsMoves = RpsMoves(
			IntArray(history.size) { history[it][seat].ordinal },
			IntArray(history.size) { history[it][1 - seat].ordinal },
		)
	}
}

/**
 * Opponent model for the hard computer player, in the spirit of "Iocaine Powder" but probabilistic. Several
 * pattern predictors (frequency, Markov chains of first and second order, reactions, win-stay/lose-shift,
 * history matching) each forecast the opponent's next choice, both directly and second-guessed (the opponent
 * predicting us with the same pattern), each in all three rotations for opponents who think a level further.
 * Every forecast is weighted by its log-likelihood on the visible history with exponential forgetting, and the
 * answer with the best expected result against the mixture is played. Without a clear edge the choice is
 * random, so a patternless opponent finds nothing to exploit.
 */
internal object RpsPatterns {
	private const val RECENCY_DECAY = 0.9
	private const val SMOOTHING = 0.25
	private const val SCORE_DECAY = 0.9
	private const val MAX_MATCH_LENGTH = 6
	private const val MIN_EDGE = 0.02

	/** Rounds the Normal player's frequency count looks back, so it follows a player who changes favourites. */
	private const val FREQUENCY_WINDOW = 12

	/** Most players think only one level deep, so direct, unrotated forecasts start with a head start. */
	private const val NAIVE_PRIOR = 3.0
	private const val OPENING_PAPER_BIAS = 0.3

	/** Adds recency-weighted votes for `subject[length]`, judged from the first [length] rounds, into `votes`. */
	private fun interface Predictor {
		fun vote(subject: IntArray, other: IntArray, length: Int, votes: DoubleArray)
	}

	private val PREDICTORS: List<Predictor> = listOf(
		Predictor { subject, _, length, votes -> tally(length, 0, votes, { true }) { subject[it] } },
		// First- and second-order Markov chains on the subject's own choices.
		Predictor { subject, _, length, votes ->
			if (length >= 2) tally(length, 1, votes, { subject[it - 1] == subject[length - 1] }) { subject[it] }
		},
		Predictor { subject, _, length, votes ->
			if (length >= 3) tally(length, 2, votes, { subject[it - 2] == subject[length - 2] && subject[it - 1] == subject[length - 1] }) { subject[it] }
		},
		// Markov chain on the last joint round.
		Predictor { subject, other, length, votes ->
			if (length >= 2) tally(length, 1, votes, { subject[it - 1] == subject[length - 1] && other[it - 1] == other[length - 1] }) { subject[it] }
		},
		// Shift relative to the subject's own last choice: repeaters and cyclers.
		Predictor { subject, _, length, votes ->
			if (length >= 2) tally(length, 1, votes, { true }) { (subject[length - 1] + shift(subject[it - 1], subject[it])) % 3 }
		},
		// Shift relative to the other's last choice: "play what beats their last".
		Predictor { subject, other, length, votes ->
			if (length >= 2) tally(length, 1, votes, { true }) { (other[length - 1] + shift(other[it - 1], subject[it])) % 3 }
		},
		// Shift after the same result as last round: win-stay, lose-shift and friends.
		Predictor { subject, other, length, votes ->
			if (length >= 2) {
				val lastResult = result(subject[length - 1], other[length - 1])
				tally(length, 1, votes, { result(subject[it - 1], other[it - 1]) == lastResult }) {
					(subject[length - 1] + shift(subject[it - 1], subject[it])) % 3
				}
			}
		},
		Predictor(::longestMatch),
	)

	/** Per predictor: direct and second-guessed, three rotations each; plus one flat forecast. */
	private val EXPERTS = PREDICTORS.size * 6 + 1

	/**
	 * The most frequent choice among the last [FREQUENCY_WINDOW] of the first [length] rounds of [moves], or -1
	 * without a unique one. Plain counts on purpose: breaking ties by recency would turn this into "beat their
	 * last", which a player cycling through the choices beats every round.
	 */
	fun frequency(moves: IntArray, length: Int): Int {
		val counts = IntArray(3)
		for (index in maxOf(0, length - FREQUENCY_WINDOW) until length) counts[moves[index]]++
		val best = (0..2).maxBy { counts[it] }
		return if (counts[best] > 0 && (0..2).count { counts[it] == counts[best] } == 1) best else -1
	}

	fun counterOf(move: Int): Int = (move + 1) % 3

	/** +1 when [mine] beats [theirs], -1 when it loses, 0 for a tie. */
	fun result(mine: Int, theirs: Int): Int = when ((mine - theirs + 3) % 3) {
		1 -> 1
		2 -> -1
		else -> 0
	}

	fun choose(moves: RpsMoves, random: Random, budget: AiBudget): Int {
		if (moves.size == 0) return opening(random)
		val forecasts = Array(EXPERTS) { DoubleArray(3) }
		val logScores = DoubleArray(EXPERTS) { if (it < EXPERTS - 1 && it % 6 == 0) NAIVE_PRIOR else 0.0 }
		for (round in 0 until moves.size) {
			if (budget.expired()) break
			forecast(moves, round, forecasts)
			val actual = moves.theirs[round]
			for (expert in 0 until EXPERTS) logScores[expert] = logScores[expert] * SCORE_DECAY + ln(forecasts[expert][actual])
		}
		forecast(moves, moves.size, forecasts)
		val top = logScores.max()
		val mixture = DoubleArray(3)
		for (expert in 0 until EXPERTS) {
			val weight = exp(logScores[expert] - top)
			for (choice in 0..2) mixture[choice] += weight * forecasts[expert][choice]
		}
		// A choice wins against the one before it and loses against the one after it.
		val edges = DoubleArray(3) { mixture[(it + 2) % 3] - mixture[(it + 1) % 3] }
		val bestEdge = edges.max()
		if (bestEdge < MIN_EDGE * mixture.sum()) return random.nextInt(3)
		val best = (0..2).filter { edges[it] >= bestEdge - 1e-12 }
		return best[random.nextInt(best.size)]
	}

	/** Rock is the most common opening, so paper is slightly favoured; the rest stays uniform. */
	private fun opening(random: Random): Int = if (random.nextDouble() < OPENING_PAPER_BIAS) RpsChoice.PAPER.ordinal else random.nextInt(3)

	/** Fills [into] with every expert's probability forecast of the opponent's choice in round [length]. */
	private fun forecast(moves: RpsMoves, length: Int, into: Array<DoubleArray>) {
		val votes = DoubleArray(3)
		PREDICTORS.forEachIndexed { index, predictor ->
			for (perspective in 0..1) {
				votes.fill(0.0)
				// Second-guessing: forecast our own choice, assuming the opponent plays its counter.
				if (perspective == 0) predictor.vote(moves.theirs, moves.mine, length, votes) else predictor.vote(moves.mine, moves.theirs, length, votes)
				val total = votes.sum() + 3 * SMOOTHING
				for (rotation in 0..2) {
					val target = into[index * 6 + perspective * 3 + rotation]
					val offset = perspective + rotation
					for (choice in 0..2) target[(choice + offset) % 3] = (votes[choice] + SMOOTHING) / total
				}
			}
		}
		into[EXPERTS - 1].fill(1.0 / 3)
	}

	private fun shift(from: Int, to: Int): Int = (to - from + 3) % 3

	/** Votes for what followed every earlier occurrence of the longest recurring suffix of joint rounds. */
	private fun longestMatch(subject: IntArray, other: IntArray, length: Int, votes: DoubleArray) {
		for (size in minOf(MAX_MATCH_LENGTH, length - 1) downTo 1) {
			var found = false
			var weight = 1.0
			for (end in length - 1 downTo size) {
				var back = 1
				while (back <= size && subject[end - back] == subject[length - back] && other[end - back] == other[length - back]) back++
				if (back > size) {
					votes[subject[end]] += weight
					found = true
				}
				weight *= RECENCY_DECAY
			}
			if (found) return
		}
	}

	/** Recency-weighted votes for `value(index)` over the rounds `from until length` that satisfy [matches]. */
	private inline fun tally(length: Int, from: Int, votes: DoubleArray, matches: (Int) -> Boolean, value: (Int) -> Int) {
		var weight = 1.0
		for (index in length - 1 downTo from) {
			if (matches(index)) votes[value(index)] += weight
			weight *= RECENCY_DECAY
		}
	}
}
