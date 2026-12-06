package de.xclipsen.ircbridge.minigame.games.memory

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryAction
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryLayout
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryRules
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryRulesTest {
	private val rules = MemoryRules

	/** 8 pairs side by side: cards 2k and 2k+1 share value k. */
	private fun ordered(startingSeat: Int = 0): MemoryState =
		rules.initialState(rules.options(MemoryLayout.SMALL), startingSeat, Random(1)).copy(deck = List(16) { it / 2 })

	private fun MemoryState.flip(vararg cards: Int): MemoryState = cards.fold(this) { state, card ->
		assertNull(rules.validate(state, state.turn, MemoryAction(card)), "card $card rejected")
		rules.apply(state, state.turn, MemoryAction(card))
	}

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	@Test
	fun normalizesOptions() {
		assertEquals("""{"pairs":12}""", CanonicalJson.stringify(rules.normalizeOptions(null)))
		assertEquals("""{"pairs":12}""", CanonicalJson.stringify(rules.normalizeOptions(JsonObject())))
		for (pairs in listOf(8, 12, 18)) assertEquals("""{"pairs":$pairs}""", CanonicalJson.stringify(rules.normalizeOptions(json("""{"pairs":$pairs}"""))))
		for (raw in listOf("""{"pairs":10}""", """{"pairs":"12"}""", """{"pairs":12.5}""", """{"pairs":null}""", """{"pairs":12,"x":1}""", """{"size":4}""")) {
			assertNull(rules.normalizeOptions(json(raw)), "accepted $raw")
		}
	}

	@Test
	fun dealsEveryValueTwicePerLayout() {
		for (layout in MemoryLayout.entries) {
			val state = rules.initialState(rules.options(layout), 1, Random(layout.ordinal))
			assertEquals(List(layout.cards) { it / 2 }, state.deck.sorted())
			val view = rules.view(state, 0)
			assertEquals(layout.cols, view.get("cols").asInt)
			assertEquals(layout.rows, view.get("rows").asInt)
			assertEquals(layout.cols * layout.rows, view.getAsJsonArray("cards").size())
			assertEquals(listOf(1), rules.actors(state))
			assertEquals(state, rules.decode(rules.encode(state)))
		}
		assertNotEquals(rules.initialState(JsonObject(), 0, Random(1)).deck, rules.initialState(JsonObject(), 0, Random(2)).deck)
	}

	@Test
	fun pairKeepsTheTurnAndMismatchPassesIt() {
		val paired = ordered().flip(4, 5)
		assertEquals(listOf(0), rules.actors(paired))
		assertEquals(listOf(1, 0), paired.scores())
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.validate(paired, 0, MemoryAction(4)))

		val missed = paired.flip(0, 2)
		assertEquals(listOf(1), rules.actors(missed))
		assertEquals(listOf(0, 2), missed.revealed)
		assertEquals("""{"cards":[0,2],"matched":false,"seat":0}""", CanonicalJson.stringify(rules.view(missed, 1).get("lastPair")))
		// The shown cards may start the next turn; the first flip hides the mismatch.
		assertTrue(MemoryAction(0) in rules.legalActions(missed, 1))
		val next = missed.flip(0)
		assertEquals(listOf(0), next.revealed)
		assertEquals(-1, rules.view(next, 0).getAsJsonArray("cards")[2].asInt)
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.validate(next, 1, MemoryAction(0)))
		assertEquals(listOf(1, 1), next.flip(1).scores())
	}

	@Test
	fun checksErrorsInDocumentedOrder() {
		val state = ordered().flip(3)
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, 1, json("""{"bogus":1}""")))
		for (raw in listOf("""{"card":16}""", """{"card":-1}""", """{"card":"1"}""", """{"card":1.5}""", """{"card":1,"x":0}""", "{}")) {
			assertEquals(GameErrors.INVALID_ACTION, rules.check(state, 0, json(raw)), raw)
		}
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.check(state, 0, json("""{"card":3}""")))
		val finished = ordered().flip(*IntArray(16) { it })
		assertEquals(GameErrors.GAME_OVER, rules.check(finished, 1, json("""{"card":99}""")))
	}

	@Test
	fun decidesWinsAndDraws() {
		val won = ordered().flip(0, 1, 2, 3, 4, 5, 6, 8).flip(6, 7, 8, 9, 10, 11, 12, 13, 14, 15)
		val outcome = rules.outcome(won)!!
		assertEquals(1, outcome.winnerSeat)
		assertEquals("[6,7,8,9,10,11,12,13,14,15]", CanonicalJson.stringify(outcome.highlight))
		assertEquals(emptyList(), rules.actors(won))
		assertTrue(rules.view(won, null).get("turn").isJsonNull)

		val drawn = ordered().flip(0, 1, 2, 3, 4, 5, 6, 7, 8, 10).flip(8, 9, 10, 11, 12, 13, 14, 15)
		assertTrue(rules.outcome(drawn)!!.draw)
	}

	@Test
	fun viewsHideFaceDownCardsAndHistory() {
		val state = ordered().flip(0, 2, 9)
		val expected = """{"cards":[-1,-1,-1,-1,-1,-1,-1,-1,-1,4,-1,-1,-1,-1,-1,-1],"cols":4,""" +
			""""lastPair":{"cards":[0,2],"matched":false,"seat":0},"matchedBy":[-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1],""" +
			""""revealed":[9],"rows":4,"scores":[0,0],"turn":1}"""
		for (seat in listOf(0, 1, null)) assertEquals(expected, CanonicalJson.stringify(rules.view(state, seat)))
	}

	@Test
	fun encodesTheFullState() {
		val state = ordered(startingSeat = 1).flip(0, 2, 3)
		val encoded = "memory;pairs=8;start=1;turn=0;deck=0011223344556677;matched=................;revealed=3;flips=3;" +
			"seen=0,-1,1,2,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1;last=1:0,2:n"
		assertEquals(encoded, rules.encode(state))
		assertEquals(state, rules.decode(encoded))
		val large = rules.initialState(rules.options(MemoryLayout.LARGE), 0, Random(9))
		assertTrue(Regex("deck=[0-9a-h]{36};").containsMatchIn(rules.encode(large)))
	}

	@Test
	fun largeTableMatchesTheBackend() {
		// The conformance fixture has no 18-pair games, so these strings are copied from memory.test.js.
		val ordered = rules.initialState(rules.options(MemoryLayout.LARGE), 1, Random(1)).copy(deck = List(36) { it / 2 })
		val state = ordered.flip(34, 35, 20, 3)
		val encoded = "memory;pairs=18;start=1;turn=0;deck=00112233445566778899aabbccddeeffgghh;" +
			"matched=..................................11;revealed=20,3;flips=4;" +
			"seen=-1,-1,-1,3,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,2,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,0,1;last=1:20,3:n"
		assertEquals(encoded, rules.encode(state))
		assertEquals(state, rules.decode(encoded))
		fun faceDown(count: Int) = List(count) { -1 }.joinToString(",")
		val view = """{"cards":[${faceDown(3)},1,${faceDown(16)},10,${faceDown(13)},17,17],"cols":6,""" +
			""""lastPair":{"cards":[20,3],"matched":false,"seat":1},"matchedBy":[${faceDown(34)},1,1],"revealed":[20,3],"rows":6,"scores":[0,1],"turn":0}"""
		assertEquals(view, CanonicalJson.stringify(rules.view(state, null)))
	}
}
