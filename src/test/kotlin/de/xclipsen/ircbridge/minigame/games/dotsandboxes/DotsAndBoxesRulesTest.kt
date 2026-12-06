package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.draw
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesPositions.fresh
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesRules
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DotsAndBoxesRulesTest {
	private val rules = DotsAndBoxesRules

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	@Test
	fun normalizesOptions() {
		assertEquals("""{"size":4}""", CanonicalJson.stringify(rules.normalizeOptions(null)))
		assertEquals("""{"size":4}""", CanonicalJson.stringify(rules.normalizeOptions(JsonObject())))
		for (size in 3..5) assertEquals("""{"size":$size}""", CanonicalJson.stringify(rules.normalizeOptions(json("""{"size":$size}"""))))
		for (raw in listOf("""{"size":2}""", """{"size":6}""", """{"size":"4"}""", """{"size":4.5}""", """{"size":null}""", """{"size":4,"x":1}""", """{"pairs":8}""")) {
			assertNull(rules.normalizeOptions(json(raw)), "accepted $raw")
		}
	}

	@Test
	fun boardSizesHaveTheDocumentedLineAndBoxCounts() {
		for ((size, lines, boxes) in listOf(Triple(3, 24, 9), Triple(4, 40, 16), Triple(5, 60, 25))) {
			val state = rules.initialState(rules.options(size), 1, Random(size))
			assertEquals(
				"""{"boxes":${List(boxes) { -1 }.joinToString(",", "[", "]")},"lastLine":null,"lines":${List(lines) { -1 }.joinToString(",", "[", "]")},"scores":[0,0],"size":$size,"turn":1}""",
				CanonicalJson.stringify(rules.view(state, 0)),
			)
			assertEquals(listOf(1), rules.actors(state))
			assertEquals(lines, rules.legalActions(state, 1).size)
			assertEquals(emptyList(), rules.legalActions(state, 0))
			assertEquals(state, rules.decode(rules.encode(state)))
		}
	}

	@Test
	fun geometryMatchesTheBackendNumbering() {
		val geometry = DotsAndBoxesGeometry.of(3)!!
		// Box 4 (centre): top 4, bottom 7, left 12 + 4 + 1, right 12 + 4 + 2.
		assertEquals(listOf(4, 7, 17, 18), geometry.boxLines[4].toList())
		assertEquals(listOf(0), geometry.lineBoxes[0].toList())
		assertEquals(listOf(1, 4), geometry.lineBoxes[4].toList())
		assertEquals(listOf(0, 1), geometry.lineBoxes[13].toList())
		assertEquals(DotsAndBoxesGeometry.GROUND, geometry.across(12, 0))
		assertEquals(1, geometry.across(13, 0))
	}

	@Test
	fun completingABoxScoresAndKeepsTheTurn() {
		val passed = fresh().draw(0)
		assertEquals(listOf(1), rules.actors(passed))
		val completed = passed.draw(3, 12, 13)
		assertEquals(listOf(0, 1, 0, 1), listOf(0, 3, 12, 13).map { completed.lines[it] })
		assertEquals(1, completed.boxes[0])
		assertEquals(listOf(0, 1), completed.scores())
		assertEquals(1, completed.turn)
		assertEquals(13, completed.lastLine)
	}

	@Test
	fun oneLineCanCompleteTwoBoxes() {
		val state = fresh().draw(0, 1, 3, 4, 12, 14, 13)
		assertEquals(listOf(0, 0), state.boxes.take(2))
		assertEquals(listOf(2, 0), state.scores())
		assertEquals(0, state.turn)
	}

	@Test
	fun validatesInTheDocumentedOrder() {
		val state = fresh().draw(5)
		assertEquals(GameErrors.NOT_YOUR_TURN, rules.check(state, 0, json("""{"line":0}""")))
		for (raw in listOf("""{"line":24}""", """{"line":-1}""", """{"line":"1"}""", """{"line":1.5}""", """{"line":1,"x":1}""", """{"cell":1}""", """{"line":60}""")) {
			assertEquals(GameErrors.INVALID_ACTION, rules.check(state, 1, json(raw)), raw)
		}
		assertEquals(GameErrors.ILLEGAL_MOVE, rules.check(state, 1, json("""{"line":5}""")))
		assertNull(rules.check(rules.initialState(rules.options(5), 0, Random(0)), 0, json("""{"line":59}""")))
	}

	@Test
	fun lastLineEndsTheGameWithTheWinnerBoxesHighlighted() {
		val owners = listOf(0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, -1)
		val open = 19
		val board = fresh(size = 4).let { it.copy(lines = List(it.lines.size) { line -> if (line == open) -1 else 0 }, boxes = owners, turn = 1) }
		val finished = board.draw(open)
		val outcome = rules.outcome(finished)!!
		assertEquals(1, outcome.winnerSeat)
		assertEquals("[2,3,6,7,10,11,13,14,15]", CanonicalJson.stringify(outcome.highlight))
		assertEquals(emptyList(), rules.actors(finished))
		assertEquals(GameErrors.GAME_OVER, rules.check(finished, 1, json("""{"line":0}""")))
		val draw = rules.outcome(board.copy(boxes = List(15) { it % 2 } + (-1)).draw(open))!!
		assertEquals(true, draw.draw)
		assertNull(draw.winnerSeat)
	}

	@Test
	fun encodesLikeTheBackend() {
		val state = fresh(startingSeat = 1).draw(2, 12)
		assertEquals("dotsandboxes;size=3;start=1;turn=1;lines=..1.........0...........;boxes=.........;last=12", rules.encode(state))
		assertEquals(state, rules.decode(rules.encode(state)))
	}
}
