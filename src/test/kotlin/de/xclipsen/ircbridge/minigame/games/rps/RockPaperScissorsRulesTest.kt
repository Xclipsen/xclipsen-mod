package de.xclipsen.ircbridge.minigame.games.rps

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAction
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsState
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice.PAPER
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice.ROCK
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice.SCISSORS
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RockPaperScissorsRulesTest {
	private val rules = RockPaperScissorsRules

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	private fun fresh(winsNeeded: Int = 3): RockPaperScissorsState = rules.initialState(rules.options(winsNeeded), 0, Random(1))

	private fun choose(state: RockPaperScissorsState, seat: Int, choice: RpsChoice): RockPaperScissorsState {
		val action = RockPaperScissorsAction(choice)
		assertNull(rules.validate(state, seat, action), "seat $seat could not choose $choice")
		return rules.apply(state, seat, action)
	}

	private fun play(state: RockPaperScissorsState, vararg rounds: Pair<RpsChoice, RpsChoice>): RockPaperScissorsState =
		rounds.fold(state) { next, (first, second) -> choose(choose(next, 1, second), 0, first) }

	@Test
	fun normalizesOptions() {
		assertEquals("""{"winsNeeded":3}""", CanonicalJson.stringify(rules.normalizeOptions(null)))
		assertEquals("""{"winsNeeded":3}""", CanonicalJson.stringify(rules.normalizeOptions(JsonObject())))
		for (wins in listOf(2, 3, 4)) assertEquals("""{"winsNeeded":$wins}""", CanonicalJson.stringify(rules.normalizeOptions(json("""{"winsNeeded":$wins}"""))))
		for (raw in listOf("""{"winsNeeded":1}""", """{"winsNeeded":5}""", """{"winsNeeded":"3"}""", """{"winsNeeded":2.5}""", """{"winsNeeded":3,"x":1}""", """{"rounds":3}""")) {
			assertNull(rules.normalizeOptions(json(raw)), "accepted $raw")
		}
	}

	@Test
	fun pendingChoiceIsHiddenFromOpponentAndSpectators() {
		val opponentViews = RpsChoice.entries.map { CanonicalJson.stringify(rules.view(choose(fresh(), 0, it), 1)) }.toSet()
		val spectatorViews = RpsChoice.entries.map { CanonicalJson.stringify(rules.view(choose(fresh(), 0, it), null)) }.toSet()
		assertEquals(1, opponentViews.size)
		assertEquals(1, spectatorViews.size)
		val state = choose(fresh(), 0, SCISSORS)
		assertEquals("scissors", rules.view(state, 0).get("yourChoice").asString)
		assertTrue(rules.view(state, 1).get("yourChoice").isJsonNull)
		assertEquals("[true,false]", CanonicalJson.stringify(rules.view(state, 1).get("chosen")))
		assertFalse(opponentViews.single().contains("scissors"))
	}

	@Test
	fun resolvesRoundsWithTheClassicTable() {
		for (first in RpsChoice.entries) for (second in RpsChoice.entries) {
			val view = rules.view(play(fresh(), first to second), 0)
			val winner = when {
				first == second -> null
				first.beats(second) -> 0
				else -> 1
			}
			assertEquals("""[{"choices":["${first.id}","${second.id}"],"winner":$winner}]""", CanonicalJson.stringify(view.get("history")))
			assertEquals(2, view.get("round").asInt)
			assertEquals("[false,false]", CanonicalJson.stringify(view.get("chosen")))
		}
		assertTrue(PAPER.beats(ROCK) && SCISSORS.beats(PAPER) && ROCK.beats(SCISSORS))
		assertEquals(PAPER, ROCK.counter)
	}

	@Test
	fun firstToWinsNeededWins() {
		var state = play(fresh(2), ROCK to ROCK, PAPER to ROCK)
		assertNull(rules.outcome(state))
		state = play(state, SCISSORS to PAPER)
		assertEquals(GameOutcome(0, false, "win", null), rules.outcome(state))
		assertEquals(emptyList(), rules.actors(state))
		assertEquals(3, rules.view(state, null).get("round").asInt)
	}

	@Test
	fun validatesInTheDocumentedOrder() {
		val state = choose(fresh(), 1, PAPER)
		assertEquals(RockPaperScissorsRules.ALREADY_CHOSEN, rules.validate(state, 1, RockPaperScissorsAction(ROCK)))
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.validate(state, 2, RockPaperScissorsAction(ROCK)))
		for (raw in listOf("""{"choice":"lizard"}""", """{"choice":"Rock"}""", """{"choice":0}""", """{"choice":"rock","x":1}""", "{}")) {
			assertNull(rules.actionFromJson(json(raw)), "parsed $raw")
		}
		val finished = play(fresh(2), ROCK to SCISSORS, ROCK to SCISSORS)
		assertEquals(GameErrors.GAME_OVER, rules.validate(finished, 0, RockPaperScissorsAction(ROCK)))
	}

	/** Same codes as rps.js `validateAction` (and rps.test.js): a second choice is `already_chosen`, even when malformed. */
	@Test
	fun secondChoiceGetsAlreadyChosenThroughCheckLikeTheBackend() {
		val state = choose(fresh(), 0, ROCK)
		assertEquals(RockPaperScissorsRules.ALREADY_CHOSEN, rules.check(state, 0, json("""{"choice":"paper"}""")))
		assertEquals(RockPaperScissorsRules.ALREADY_CHOSEN, rules.check(state, 0, json("""{"bogus":1}""")))
		assertEquals(RockPaperScissorsRules.ALREADY_CHOSEN, rules.check(state, 0, json("{}")))
		assertEquals(GameErrors.INVALID_ACTION, rules.check(state, 1, json("""{"bogus":1}""")))
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, 2, json("""{"choice":"rock"}""")))
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, -1, json("""{"choice":"rock"}""")))
		assertNull(rules.check(state, 1, json("""{"choice":"rock"}""")))
		val finished = play(fresh(2), ROCK to SCISSORS, ROCK to SCISSORS)
		assertEquals(GameErrors.GAME_OVER, rules.check(finished, 0, json("""{"choice":"rock"}""")))
	}

	@Test
	fun keepsOnlyTheLastRoundsInHistory() {
		val ties = Array(60) { RpsChoice.entries[it % 3].let { choice -> choice to choice } }
		val state = play(fresh(), PAPER to ROCK, *ties)
		assertEquals(RockPaperScissorsRules.HISTORY_LIMIT, state.history.size)
		assertEquals(62, rules.view(state, 0).get("round").asInt)
		assertEquals(state, rules.decode(rules.encode(state)))
	}

	@Test
	fun encodesLikeTheBackend() {
		val state = choose(play(fresh(), ROCK to PAPER, SCISSORS to SCISSORS), 1, ROCK)
		assertEquals("rps;wins=3;round=2;scores=0,1;choices=-r;history=rp,ss", rules.encode(state))
		assertEquals(state, rules.decode(rules.encode(state)))
		assertEquals("rps;wins=4;round=0;scores=0,0;choices=--;history=-", rules.encode(fresh(4)))
	}
}
