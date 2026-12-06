package de.xclipsen.ircbridge.minigame

import de.xclipsen.ircbridge.minigame.client.MinigameProtocol
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Guards the registration that only the running client would otherwise notice (docs/minigames.md, sections 2 and 6). */
class MinigameCatalogTest {
	@Test
	fun hubOrderFollowsTheCatalogue() {
		assertEquals(
			listOf(
				"tictactoe", "connectfour", "ultimatettt", "reversi", "checkers", "battleship", "dotsandboxes", "rps", "memory",
				"minesweeper", "2048", "snake",
			),
			MinigameCatalog.all.map { it.id },
		)
		assertEquals(MinigameCatalog.all.size, MinigameCatalog.versusGames.size + MinigameCatalog.soloGames.size)
		assertTrue(MinigameCatalog.soloGames.all { it.solo })
	}

	@Test
	fun everyIdIsAValidWireId() {
		for (game in MinigameCatalog.all) {
			assertTrue(MinigameProtocol.isGameId(game.id), "${game.id} is not a valid game id")
			assertTrue(game.displayName.isNotBlank() && game.tagline.isNotBlank() && game.ruleLines.isNotEmpty(), "${game.id} lacks hub texts")
			assertEquals(game, MinigameCatalog.find(game.id))
		}
	}

	@Test
	fun versusGamesShareTheirIdWithTheBackendEngine() {
		for (game in MinigameCatalog.versusGames) {
			assertFalse(game.solo, game.id)
			assertEquals(game.id, game.rules.id, "${game.id}: definition and rules disagree")
			// The fixture is generated from the backend engine, so its presence means the backend can host this game online.
			assertNotNull(javaClass.getResource("/minigames/conformance/${game.id}.json"), "${game.id}: no conformance fixture")
			assertNotEquals(game.seatColor(0), game.seatColor(1), "${game.id}: both seats share a colour")
			assertStartsWithDefaults(game)
		}
	}

	private fun <S : Any, A : Any> assertStartsWithDefaults(game: VersusGameDefinition<S, A>) {
		val options = assertNotNull(game.rules.normalizeOptions(game.defaultOptions()), "${game.id}: default options rejected")
		for (choice in game.optionChoices()) {
			choice.values.indices.forEach { index ->
				assertNotNull(game.rules.normalizeOptions(choice.applyTo(options, index)), "${game.id}: option ${choice.key} #$index rejected")
			}
		}
		val state = game.rules.initialState(options, 0, Random(7))
		assertTrue(0 in game.rules.actors(state), "${game.id}: the starting seat cannot act")
		assertTrue(game.rules.view(state, 0).has("turn"), "${game.id}: view lacks \"turn\"")
		val encoded = game.rules.encode(state)
		assertEquals(encoded, game.rules.encode(game.rules.decode(encoded)), "${game.id}: encode round trip")
	}
}
