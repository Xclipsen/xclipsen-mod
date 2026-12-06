package de.xclipsen.ircbridge.minigame.games.rps.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import kotlin.random.Random

/**
 * Easy plays like a beginner with tells (favours rock, often repeats itself), Normal counters the opponent's
 * most frequent recent choice, Hard runs the [RpsPatterns] ensemble. Truly random play cannot be beaten in
 * this game, so Easy is deliberately predictable. Only resolved rounds are read: the opponent's pending
 * choice is part of the state but never looked at.
 */
object RockPaperScissorsAi : GameAi<RockPaperScissorsState, RockPaperScissorsAction> {
	private const val EASY_REPEAT_CHANCE = 0.5

	/** Weights for rock, paper, scissors. */
	private val EASY_WEIGHTS = doubleArrayOf(0.5, 0.25, 0.25)
	private const val NORMAL_NOISE = 0.25

	// A little noise keeps Hard from being fully deterministic, and thus exploitable, against a patient human.
	private const val HARD_NOISE = 0.05

	override fun chooseAction(
		state: RockPaperScissorsState,
		seat: Int,
		difficulty: Difficulty,
		random: Random,
		budget: AiBudget,
	): RockPaperScissorsAction {
		require(seat in RockPaperScissorsRules.actors(state)) { "Seat $seat cannot choose now" }
		val moves = RpsMoves.of(state.history, seat)
		val move = when (difficulty) {
			Difficulty.EASY -> beginner(moves, random)
			Difficulty.NORMAL -> if (random.nextDouble() < NORMAL_NOISE) random.nextInt(3) else frequencyCounter(moves, random)
			Difficulty.HARD -> if (random.nextDouble() < HARD_NOISE) random.nextInt(3) else RpsPatterns.choose(moves, random, budget)
		}
		return RockPaperScissorsAction(RpsChoice.entries[move])
	}

	private fun beginner(moves: RpsMoves, random: Random): Int {
		if (moves.size > 0 && random.nextDouble() < EASY_REPEAT_CHANCE) return moves.mine.last()
		var roll = random.nextDouble()
		EASY_WEIGHTS.forEachIndexed { move, weight ->
			if (roll < weight) return move
			roll -= weight
		}
		return EASY_WEIGHTS.lastIndex
	}

	private fun frequencyCounter(moves: RpsMoves, random: Random): Int {
		val favourite = RpsPatterns.frequency(moves.theirs, moves.size)
		return if (favourite < 0) random.nextInt(3) else RpsPatterns.counterOf(favourite)
	}
}
