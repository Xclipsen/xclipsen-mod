package de.xclipsen.ircbridge.minigame.games.battleship

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAction
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAi
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipPhase
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipState
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BattleshipAiTest {
	/** A position reached by random play: setup, a half-placed setup or any point of the battle. */
	private fun randomPosition(random: Random): BattleshipState {
		var state = BattleshipRules.initialState(JsonObject(), random.nextInt(2), random)
		val steps = random.nextInt(0, 160)
		repeat(steps) {
			val actors = BattleshipRules.actors(state)
			if (actors.isEmpty()) return state
			val seat = actors.random(random)
			state = BattleshipRules.apply(state, seat, BattleshipRules.randomAction(state, seat, random)!!)
		}
		return state
	}

	private fun play(difficulties: List<Difficulty>, seed: Int): Int {
		val random = Random(seed)
		var state = BattleshipRules.initialState(JsonObject(), seed % 2, random)
		while (BattleshipRules.outcome(state) == null) {
			val seat = BattleshipRules.actors(state).first()
			val action = BattleshipAi.chooseAction(state, seat, difficulties[seat], random, AiBudget.unlimited())
			assertNull(BattleshipRules.validate(state, seat, action), "AI chose an illegal action $action")
			state = BattleshipRules.apply(state, seat, action)
		}
		return BattleshipRules.outcome(state)!!.winnerSeat!!
	}

	/** Wins of [strong] over [weak] in [games] seeded games with alternating seats and starting seats. */
	private fun wins(strong: Difficulty, weak: Difficulty, games: Int): Int = (0 until games).count { seed ->
		val strongSeat = (seed / 2) % 2
		val difficulties = if (strongSeat == 0) listOf(strong, weak) else listOf(weak, strong)
		play(difficulties, seed) == strongSeat
	}

	/** Shots [difficulty] needs to sink a random fleet when the opponent never fires back. */
	private fun shotsToSink(difficulty: Difficulty, seed: Int): Int {
		val random = Random(seed)
		var state = BattleshipRules.initialState(JsonObject(), 0, random)
		state = BattleshipRules.apply(state, 0, BattleshipRules.randomAction(state, 0, random)!!)
		state = BattleshipRules.apply(state, 1, BattleshipRules.randomAction(state, 1, random)!!)
		var shots = 0
		while (BattleshipRules.outcome(state) == null) {
			val action = BattleshipAi.chooseAction(state, 0, difficulty, random, AiBudget.unlimited())
			state = BattleshipRules.apply(state, 0, action).copy(turn = 0)
			shots++
		}
		return shots
	}

	@Test
	fun returnsValidActionsInReachablePositions() {
		for (difficulty in Difficulty.entries) {
			val random = Random(difficulty.ordinal * 1_000 + 7)
			var checked = 0
			while (checked < 200) {
				val state = randomPosition(random)
				val actors = BattleshipRules.actors(state)
				if (actors.isEmpty()) continue
				val seat = actors.random(random)
				val action = BattleshipAi.chooseAction(state, seat, difficulty, random, AiBudget.of(difficulty))
				assertNull(BattleshipRules.validate(state, seat, action), "$difficulty chose $action in ${BattleshipRules.encode(state)}")
				checked++
			}
		}
	}

	@Test
	fun hardBeatsEasyClearly() {
		val games = 60
		val wins = wins(Difficulty.HARD, Difficulty.EASY, games)
		assertTrue(wins >= games * 0.9, "Hard won only $wins of $games games against Easy")
	}

	@Test
	fun strengthGrowsWithDifficulty() {
		val games = 60
		assertTrue(wins(Difficulty.NORMAL, Difficulty.EASY, games) >= games * 0.7, "Normal does not beat Easy clearly")
		val hardOverNormal = wins(Difficulty.HARD, Difficulty.NORMAL, games)
		assertTrue(hardOverNormal >= games * 0.55, "Hard won only $hardOverNormal of $games games against Normal")
		val average = Difficulty.entries.associateWith { difficulty -> (1..40).map { shotsToSink(difficulty, it) }.average() }
		assertTrue(average.getValue(Difficulty.HARD) < 55.0, "Hard needs ${average.getValue(Difficulty.HARD)} shots on average")
		assertTrue(average.getValue(Difficulty.HARD) < average.getValue(Difficulty.NORMAL), "Hard is not more accurate than Normal: $average")
		assertTrue(average.getValue(Difficulty.NORMAL) < average.getValue(Difficulty.EASY) - 10, "Normal is not clearly better than Easy: $average")
	}

	@Test
	fun decisionsStayWithinBudget() {
		val random = Random(11)
		val positions = generateSequence { randomPosition(random) }
			.filter { it.phase == BattleshipPhase.BATTLE && BattleshipRules.actors(it).isNotEmpty() }
			.take(30)
			.toList()
		for (difficulty in Difficulty.entries) {
			for (state in positions) {
				val seat = BattleshipRules.actors(state).single()
				val started = System.nanoTime()
				BattleshipAi.chooseAction(state, seat, difficulty, random, AiBudget.of(difficulty))
				val elapsedMillis = (System.nanoTime() - started) / 1_000_000
				assertTrue(elapsedMillis <= difficulty.budgetMillis * 3 / 2, "$difficulty took $elapsedMillis ms")
			}
			val setup = BattleshipRules.initialState(JsonObject(), 0, random)
			val started = System.nanoTime()
			BattleshipAi.chooseAction(setup, 0, difficulty, random, AiBudget.of(difficulty))
			assertTrue((System.nanoTime() - started) / 1_000_000 <= difficulty.budgetMillis * 3 / 2, "$difficulty placement too slow")
		}
	}

	@Test
	fun firingIgnoresHiddenShips() {
		// Moving an enemy ship the shooter knows nothing about must not change the AI's decision.
		val random = Random(23)
		var compared = 0
		while (compared < 150) {
			val state = randomPosition(random)
			if (state.phase != BattleshipPhase.BATTLE || BattleshipRules.actors(state).isEmpty()) continue
			val seat = BattleshipRules.actors(state).single()
			val moved = relocateUntouchedShip(state, 1 - seat, random) ?: continue
			assertEquals(CanonicalJson.stringify(BattleshipRules.view(state, seat)), CanonicalJson.stringify(BattleshipRules.view(moved, seat)))
			for (difficulty in Difficulty.entries) {
				val seed = random.nextInt()
				val original = BattleshipAi.chooseAction(state, seat, difficulty, Random(seed), AiBudget.unlimited())
				val alternative = BattleshipAi.chooseAction(moved, seat, difficulty, Random(seed), AiBudget.unlimited())
				assertEquals(original, alternative, "$difficulty used hidden information")
			}
			compared++
		}
	}

	/** Moves one ship of [owner] that no shot touched to another spot no shot touched, or null if impossible. */
	private fun relocateUntouchedShip(state: BattleshipState, owner: Int, random: Random): BattleshipState? {
		val fleet = state.fleets[owner]!!
		val shot = BooleanArray(BattleshipBoard.CELLS) { state.hasFiredAt(1 - owner, it) }
		val index = fleet.indices.filter { i -> fleet[i].cells().none { shot[it] } }.randomOrNull(random) ?: return null
		val others = fleet.filterIndexed { i, _ -> i != index }.flatMap { it.cells().toList() }.toSet()
		val target = BattleshipBoard.placements(fleet[index].length)
			.filter { candidate -> candidate != fleet[index] && candidate.cells().none { shot[it] || it in others } }
			.randomOrNull(random) ?: return null
		val fleets = state.fleets.toMutableList().also { it[owner] = (fleet - fleet[index] + target).sortedWith(Ship.ORDER) }
		return state.copy(fleets = fleets)
	}

	@Test
	fun hardFleetsAreSpreadOut() {
		val random = Random(31)
		repeat(200) {
			val fleet = BattleshipAi.spreadFleet(random)
			assertTrue(BattleshipRules.isValidFleet(fleet), "invalid fleet $fleet")
			for (a in fleet.indices) for (b in a + 1 until fleet.size) {
				val touching = fleet[a].cells().any { first -> fleet[b].cells().any { second -> chebyshev(first, second) <= 1 } }
				assertTrue(!touching, "ships touch in $fleet")
			}
			val border = fleet.count { ship -> ship.cells().any { it % 10 == 0 || it % 10 == 9 || it / 10 == 0 || it / 10 == 9 } }
			assertTrue(border <= 2, "$border ships on the border in $fleet")
		}
		val setup = BattleshipRules.initialState(JsonObject(), 0, random)
		val action = BattleshipAi.chooseAction(setup, 0, Difficulty.HARD, random, AiBudget.of(Difficulty.HARD))
		assertTrue(action is BattleshipAction.Place)
	}

	private fun chebyshev(a: Int, b: Int): Int = maxOf(abs(a % 10 - b % 10), abs(a / 10 - b / 10))
}
