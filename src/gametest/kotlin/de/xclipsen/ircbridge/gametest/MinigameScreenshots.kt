package de.xclipsen.ircbridge.gametest

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.CallResult
import de.xclipsen.ircbridge.minigame.client.Invite
import de.xclipsen.ircbridge.minigame.client.LocalMatch
import de.xclipsen.ircbridge.minigame.client.Lobby
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.PlayerRef
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.check
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperTile
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.MatchScreen
import de.xclipsen.ircbridge.minigame.ui.MinigameHubScreen
import de.xclipsen.ircbridge.minigame.ui.MinigameInvitesScreen
import de.xclipsen.ircbridge.minigame.ui.MinigameScreens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import org.slf4j.LoggerFactory
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Every minigame screen: the hub (with scripted states, and in the compact layout), the invites screen, each versus
 * game against the computer (start, mid-game, hover, result) and the three solo games. All targets run in the shared world, as the minigames
 * are only reachable in game (`/xclipsen game`).
 *
 * Matches are played by the script itself: it reads the [LocalMatch]'s private state through reflection, picks a
 * legal action for seat 0 (random, or the game's own AI for a stronger human side) and submits it through the
 * [de.xclipsen.ircbridge.minigame.client.MatchHandle]; the computer answers on its worker thread as in real play.
 * Hover points are found by probing a second, invisible board instance with clicks, so no game geometry is
 * duplicated here. Private UI state (hub session, solo sessions, screen fields) is reached through reflection
 * because the gametest source set cannot see `internal` or `private` members of the mod.
 */
object MinigameScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "hub",
			description = "Minigame hub with the default selection; scripted: the Difficulty dropdown, Hard with its tooltip, " +
				"option values, a solo game, the Online tab (connection state), a fake lobby and invite, the Continue banner " +
				"and the invites screen",
			needsWorld = true,
			script = { hubScript() },
		) {
			MinigameFixtures.reset()
			MinigameHubScreen(null, MinigameFixtures.controller(), null)
		}

		screens.register(
			name = "hub-compact",
			description = "Minigame hub in the compact layout (run at GUI scale 3 at 1280x720): the game list, then a game's detail layer",
			needsWorld = true,
			script = { hubCompactScript() },
		) {
			MinigameFixtures.reset()
			MinigameHubScreen(null, MinigameFixtures.controller(), "connectfour")
		}

		for (definition in MinigameCatalog.versusGames) {
			screens.register(
				name = "match-${definition.id}",
				description = "${definition.displayName} against the computer (Normal): start, mid-game, hover and result",
				needsWorld = true,
				script = { MatchScenario(this, definition).run() },
			) {
				MinigameFixtures.reset()
				MinigameFixtures.openVsComputer(definition)
			}
		}

		screens.register(
			name = "solo-minesweeper",
			description = "Minesweeper (Beginner): start, first click, flag, hover, game over, Expert board",
			needsWorld = true,
			script = { minesweeperScript() },
		) { MinigameFixtures.openSolo("minesweeper") }

		screens.register(
			name = "solo-2048",
			description = "2048: start, after several moves, pointer preview, game over",
			needsWorld = true,
			script = { game2048Script() },
		) { MinigameFixtures.openSolo("2048") }

		screens.register(
			name = "solo-snake",
			description = "Snake: ready, moving, eating, paused, game over",
			needsWorld = true,
			script = { snakeScript() },
		) { MinigameFixtures.openSolo("snake") }

		// Registered last: it injects fake invites into the controller and removes them again in its script.
		screens.register(
			name = "invites-sample",
			description = "Invites screen with two fake incoming and one fake outgoing invite (no backend)",
			needsWorld = true,
			script = { invitesSampleScript() },
		) {
			MinigameFixtures.reset()
			MinigameFixtures.injectFakeInvites()
			MinigameInvitesScreen(null, MinigameFixtures.controller())
		}
	}

	// ── Hub ──────────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.hubScript() {
		// A versus game: the Difficulty dropdown open, then Hard picked, once without and once with the row's tooltip.
		selectInHub("connectfour")
		val difficulty = hub { it.panel().revealRow("Difficulty") }
		click(difficulty.centerX, difficulty.centerY)
		parkCursor()
		waitMillis(SHORT_MILLIS)
		capture("difficulty-open")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(2)
		if (onClient { it.gui.screen() } !is MinigameHubScreen) throw AssertionError("Escape on the open dropdown left the hub")
		setHubChoice { session -> Reflect.call(session, "setDifficulty", Difficulty.HARD) }
		waitMillis(SHORT_MILLIS)
		capture("versus-hard")
		val row = hub { it.panel().revealRow("Difficulty") }
		hover(row.centerX, row.centerY)
		waitMillis(TOOLTIP_MILLIS)
		capture("versus-hard-tooltip")
		parkCursor()
		setHubChoice { session -> Reflect.call(session, "setDifficulty", Difficulty.NORMAL) }

		// Games with options, each with its last non-default value picked.
		for (gameId in listOf("dotsandboxes", "memory")) {
			val definition = checkNotNull(MinigameCatalog.versus(gameId))
			val choices = definition.optionChoices()
			val choice = choices.first()
			val indexes = choices.map { it.defaultIndex }.toIntArray()
			indexes[0] = choice.values.indices.last { it != choice.defaultIndex }
			setHubChoice { session ->
				@Suppress("UNCHECKED_CAST")
				(Reflect.call(session, "getOptionIndexes") as MutableMap<String, IntArray>)[gameId] = indexes
			}
			selectInHub(gameId)
			waitMillis(SHORT_MILLIS)
			capture("options-$gameId")
		}

		selectInHub("minesweeper")
		waitMillis(SHORT_MILLIS)
		capture("solo-minesweeper")

		// The Online tab of a versus game; the label names the real connection state.
		selectInHub("tictactoe")
		clickTab("Online")
		val state = onClient { MinigameFixtures.controller().connectionState }
		waitMillis(SHORT_MILLIS)
		capture("online-" + state.name.lowercase().replace('_', '-'))

		// An open lobby and an outgoing invite, as the backend would report them; nothing is sent.
		try {
			onClient { MinigameFixtures.injectFakeLobby("tictactoe") }
			refreshHub()
			waitMillis(SHORT_MILLIS)
			capture("online-lobby")
		} finally {
			onClient { MinigameFixtures.clearInvites() }
			refreshHub()
		}

		// A running computer game: Continue in the footer, the running mark in the list and Resume in the form.
		onClient { MinigameFixtures.controller().startVsComputer("reversi", Difficulty.NORMAL) }
		selectInHub("reversi")
		clickTab("Game")
		waitMillis(SHORT_MILLIS)
		capture("continue-banner")
		onClient { MinigameFixtures.controller().localMatch?.close() }
		waitTicks(2)

		// Invites through the footer button (no backend: the list is empty).
		clickFooter("Invites") { it.startsWith("Invites") }
		val screen = onClient { it.gui.screen() }
		if (screen !is MinigameInvitesScreen) throw AssertionError("The Invites button opened ${screen?.javaClass?.name}")
		parkCursor()
		waitMillis(SHORT_MILLIS)
		capture("invites")
	}

	private fun ScreenshotDriver.hubCompactScript() {
		if (hub { Reflect.get(it.screen, "compact") } != true) throw AssertionError("The window is not compact; run this target at GUI scale 3")
		val item = hub { it.listItemBox(2) }
		click(item.centerX, item.centerY)
		waitTicks(8)
		if (hub { Reflect.get(it.screen, "detailOpen") } != true) throw AssertionError("Clicking a game opened no detail layer")
		parkCursor()
		waitMillis(SHORT_MILLIS)
		capture("detail")
		clickTab("Online")
		waitMillis(SHORT_MILLIS)
		capture("detail-online")
	}

	private fun ScreenshotDriver.selectInHub(gameId: String) {
		onClient { client ->
			val hub = client.gui.screen() as? MinigameHubScreen ?: throw AssertionError("The hub is not open")
			hub.select(gameId)
		}
		parkCursor()
		waitTicks(2)
	}

	/** Changes the hub's session choices (difficulty, options) as its dropdowns do, then refreshes the hub's texts. */
	private fun ScreenshotDriver.setHubChoice(change: (Any) -> Unit) {
		onClient { change(Reflect.objectInstance("de.xclipsen.ircbridge.minigame.ui.HubSession")) }
		refreshHub()
	}

	private fun ScreenshotDriver.refreshHub() {
		onClient { client -> Reflect.call(client.gui.screen() as? MinigameHubScreen ?: throw AssertionError("The hub is not open"), "refresh") }
		waitTicks(2)
	}

	private fun ScreenshotDriver.clickTab(label: String) {
		val box = hub { it.panel().tabBox(label) }
		click(box.centerX, box.centerY)
		parkCursor()
		waitTicks(2)
		val active = hub { it.panel().activeTabLabel() }
		if (active != label) throw AssertionError("Expected the \"$label\" tab, found \"$active\"")
	}

	private fun <T> ScreenshotDriver.hub(block: (SubScreenProbe) -> T): T = subScreen(block)

	// ── Invites sample ───────────────────────────────────────────────────────

	private fun ScreenshotDriver.invitesSampleScript() {
		try {
			val accept = subScreen { it.footerBox("Accept") }
			hover(accept.centerX, accept.centerY)
			waitMillis(SHORT_MILLIS)
			capture("hover")
			val outgoing = subScreen { it.listItemBox(2) }
			click(outgoing.centerX, outgoing.centerY)
			parkCursor()
			waitMillis(SHORT_MILLIS)
			capture("outgoing")
		} finally {
			onClient { MinigameFixtures.clearInvites() }
		}
	}

	// ── Minesweeper ──────────────────────────────────────────────────────────

	private fun ScreenshotDriver.minesweeperScript() {
		fun state(): MinesweeperState = onClient { Reflect.get(screenOrFail(it), "game") as MinesweeperState }
		fun cellCenter(index: Int): Pair<Double, Double> = onClient { client ->
			val layout = Reflect.get(screenOrFail(client), "layout")!!
			val size = Reflect.call(layout, "getCellSize") as Int
			Pair((Reflect.call(layout, "cellLeftOf", index) as Int) + size / 2.0, (Reflect.call(layout, "cellTopOf", index) as Int) + size / 2.0)
		}
		fun isHidden(game: MinesweeperState, cell: Int) = game.tile(cell) == MinesweeperTile.HIDDEN
		fun nearOpenNumber(game: MinesweeperState, cell: Int) =
			game.grid.neighbours(cell).any { game.tile(it) == MinesweeperTile.REVEALED && game.number(it) > 0 }

		val grid = state().grid
		val first = cellCenter(grid.index(grid.width / 2, grid.height / 2))
		click(first.first, first.second)
		parkCursor()
		waitMillis(REVEAL_MILLIS)
		capture("first-click")

		val opened = state()
		val candidates = (0 until grid.cells).filter { isHidden(opened, it) && nearOpenNumber(opened, it) }
			.ifEmpty { (0 until grid.cells).filter { isHidden(opened, it) } }
		if (candidates.isNotEmpty()) {
			val flag = cellCenter(candidates.first())
			click(flag.first, flag.second, InputConstants.MOUSE_BUTTON_RIGHT)
			parkCursor()
			waitMillis(ANIMATION_MILLIS)
			capture("flag")
			candidates.getOrNull(candidates.size / 2)?.takeIf { it != candidates.first() }?.let { cell ->
				val point = cellCenter(cell)
				hover(point.first, point.second)
				waitMillis(HOVER_MILLIS)
				capture("hover")
				parkCursor()
			}
		}

		// Open random hidden cells until the game ends (a mine, usually).
		val random = Random(SEED)
		val deadline = System.currentTimeMillis() + SOLO_END_MILLIS
		while (!state().isOver && System.currentTimeMillis() < deadline) {
			val game = state()
			val hidden = (0 until grid.cells).filter { isHidden(game, it) }
			if (hidden.isEmpty()) break
			val point = cellCenter(hidden.random(random))
			click(point.first, point.second)
			waitTicks(1)
		}
		parkCursor()
		waitMillis(RESULT_VEIL_MILLIS)
		val end = state()
		capture(if (end.isWon) "won" else if (end.isLost) "game-over" else "unfinished")

		clickFooter("Expert")
		parkCursor()
		waitMillis(ANIMATION_MILLIS)
		capture("expert")
	}

	// ── 2048 ─────────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.game2048Script() {
		fun state(): Game2048State = onClient { Reflect.get(screenOrFail(it), "game") as Game2048State }
		val keys = mapOf(
			Game2048Direction.UP to InputConstants.KEY_UP,
			Game2048Direction.DOWN to InputConstants.KEY_DOWN,
			Game2048Direction.LEFT to InputConstants.KEY_LEFT,
			Game2048Direction.RIGHT to InputConstants.KEY_RIGHT,
		)
		val random = Random(SEED)
		fun move(): Boolean {
			val game = state()
			val direction = Game2048Direction.entries.filter { game.canMove(it) }.randomOrNull(random) ?: return false
			pressKey(keys.getValue(direction))
			return true
		}

		repeat(10) { move() }
		parkCursor()
		waitMillis(ANIMATION_MILLIS)
		capture("moves")

		// The pointer near the left edge previews a move to the left.
		val grid = onClient { Reflect.get(screenOrFail(it), "grid") as BoardGrid }
		hover(grid.left + grid.width * 0.12, grid.top + grid.height / 2.0)
		waitMillis(HOVER_MILLIS)
		capture("hover")
		parkCursor()

		val deadline = System.currentTimeMillis() + SOLO_END_MILLIS
		while (!state().isOver && System.currentTimeMillis() < deadline) {
			if (!move()) break
		}
		waitMillis(RESULT_VEIL_MILLIS)
		capture(if (state().isOver) "game-over" else "unfinished")
	}

	// ── Snake ────────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.snakeScript() {
		fun state(): SnakeState = onClient { Reflect.get(screenOrFail(it), "game") as SnakeState }
		val keys = mapOf(
			SnakeDirection.UP to InputConstants.KEY_UP,
			SnakeDirection.DOWN to InputConstants.KEY_DOWN,
			SnakeDirection.LEFT to InputConstants.KEY_LEFT,
			SnakeDirection.RIGHT to InputConstants.KEY_RIGHT,
		)

		// About 7 of the 13 free cells ahead at level 1; a step never comes faster than real time.
		pressKey(InputConstants.KEY_SPACE)
		waitMillis(SNAKE_MOVE_MILLIS)
		capture("moving")

		// Steering with keys between frames is too slow under software rendering (the snake used to hit the wall
		// first), so the script plays these steps itself, all in one client call: each one through the screen's own
		// setGame, exactly like a real step, and no frame can move the snake in between.
		onClient { client ->
			val screen = screenOrFail(client)
			var game = (Reflect.get(screen, "game") as SnakeState).start()
			Reflect.call(screen, "setGame", game)
			var steps = 0
			while (game.score < SNAKE_APPLES && game.status == SnakeStatus.RUNNING && steps++ < SNAKE_MAX_STEPS) {
				val turned = game.turn(SnakePath.towardsFood(game) ?: SnakePath.longestRun(game))
				game = turned.advance(turned.stepIntervalMillis.toLong())
				Reflect.call(screen, "setGame", game)
			}
			// Head into the longest free run, so the few frames until the pause cannot crash it.
			Reflect.call(screen, "setGame", game.turn(SnakePath.longestRun(game)))
		}
		val fed = state()
		if (fed.score < SNAKE_APPLES || fed.isOver) throw AssertionError("The scripted snake did not eat $SNAKE_APPLES apples alive: $fed")
		// Let the new apple pop in; at most a few steps into the free run.
		waitMillis(SHORT_MILLIS)
		if (state().isOver) throw AssertionError("The snake crashed before the eating shot: ${state()}")
		capture("eating")

		pressKey(InputConstants.KEY_P)
		waitMillis(ANIMATION_MILLIS)
		if (state().status != SnakeStatus.PAUSED) throw AssertionError("P did not pause the snake: ${state()}")
		capture("paused")
		pressKey(InputConstants.KEY_P)

		// Run straight into the nearest wall.
		val game = state()
		val width = game.board.width
		val col = game.head % width
		val row = game.head / width
		val toWall = listOf(
			SnakeDirection.LEFT to col,
			SnakeDirection.RIGHT to width - 1 - col,
			SnakeDirection.UP to row,
			SnakeDirection.DOWN to game.board.height - 1 - row,
		).filter { it.first != game.heading.opposite }.minBy { it.second }.first
		if (toWall != game.heading) pressKey(keys.getValue(toWall))
		val deadline = System.currentTimeMillis() + SOLO_END_MILLIS
		while (!state().isOver && System.currentTimeMillis() < deadline) waitTicks(1)
		waitMillis(RESULT_VEIL_MILLIS)
		capture(if (state().isOver) "game-over" else "unfinished")
	}

	// ── Shared driver helpers ────────────────────────────────────────────────

	internal fun ScreenshotDriver.waitMillis(millis: Long) {
		val end = System.currentTimeMillis() + millis
		do waitTicks(1) while (System.currentTimeMillis() < end)
	}

	internal fun ScreenshotDriver.parkCursor() = context.input.setCursorPos(-1.0, -1.0)

	/** Clicks the shown footer button labelled [label] (or whose label [matches]) of a Nebula sub-screen. */
	private fun ScreenshotDriver.clickFooter(label: String, matches: (String) -> Boolean = { it == label }) {
		val box = subScreen { it.footerBox(label, matches) }
		click(box.centerX, box.centerY)
		waitTicks(2)
	}

	internal fun <T> ScreenshotDriver.subScreen(block: (SubScreenProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaSubScreen
			?: throw AssertionError("Expected a Nebula sub-screen, found ${client.gui.screen()?.javaClass?.name}")
		block(SubScreenProbe(screen))
	}

	internal fun screenOrFail(client: Minecraft): Screen = client.gui.screen() ?: throw AssertionError("No screen is open")

	internal const val SEED = 20261206L
	internal const val SHORT_MILLIS = 250L
	internal const val HOVER_MILLIS = 450L
	internal const val TOOLTIP_MILLIS = 900L
	internal const val ANIMATION_MILLIS = 700L
	internal const val REVEAL_MILLIS = 1_200L
	internal const val RESULT_VEIL_MILLIS = 3_000L
	internal const val SOLO_END_MILLIS = 90_000L
	private const val SNAKE_MOVE_MILLIS = 1_200L
	private const val SNAKE_APPLES = 3
	private const val SNAKE_MAX_STEPS = 500
}

/** Path finding for the scripted Snake run: shortest way to the food around the body, and the most open direction. */
private object SnakePath {
	/** The first step of a shortest path from the head to the food, or null when the body blocks every path. */
	fun towardsFood(game: SnakeState): SnakeDirection? {
		val board = game.board
		if (game.food < 0) return null
		val firstStep = arrayOfNulls<SnakeDirection>(board.cells)
		val seen = BooleanArray(board.cells)
		val queue = ArrayDeque<Int>()
		seen[game.head] = true
		queue.add(game.head)
		while (queue.isNotEmpty()) {
			val cell = queue.removeFirst()
			if (cell == game.food) return firstStep[cell]
			for (direction in SnakeDirection.entries) {
				val next = board.neighbour(cell, direction)
				if (next < 0 || seen[next] || blocked(game, next)) continue
				seen[next] = true
				firstStep[next] = firstStep[cell] ?: direction
				queue.add(next)
			}
		}
		return null
	}

	/** The direction with the most free cells straight ahead, never back into the neck. */
	fun longestRun(game: SnakeState): SnakeDirection =
		SnakeDirection.entries.filter { it != game.heading.opposite }.maxBy { freeCells(game, it) }

	private fun freeCells(game: SnakeState, direction: SnakeDirection): Int {
		var cell = game.head
		var count = 0
		while (true) {
			cell = game.board.neighbour(cell, direction)
			if (cell < 0 || blocked(game, cell)) return count
			count++
		}
	}

	/** The tail leaves its cell in the same step, so it does not block. */
	private fun blocked(game: SnakeState, cell: Int): Boolean = game.isSnake(cell) && cell != game.tail
}

/** One scripted game against the computer; the human is seat 0. */
private class MatchScenario(private val driver: ScreenshotDriver, private val definition: VersusGameDefinition<*, *>) {
	private enum class Strategy { RANDOM, AI }

	@Suppress("UNCHECKED_CAST")
	private val rules = definition.rules as GameRules<Any, Any>

	@Suppress("UNCHECKED_CAST")
	private val ai = definition.ai as GameAi<Any, Any>
	private val random = Random(MinigameScreenshots.SEED xor definition.id.hashCode().toLong())
	private val gameId = definition.id

	fun run(): Unit = with(MinigameScreenshots) {
		driver.waitMillis(SETTLE_MILLIS)
		driver.capture("start")
		if (gameId == "battleship") battleshipSetup()

		playMoves(MID_MOVES[gameId] ?: 3)
		awaitTurn()
		driver.parkCursor()
		driver.waitMillis(ANIMATION_MILLIS)
		driver.capture("mid")

		if (!snapshot().finished && hover()) {
			driver.capture("hover")
			afterHover()
		}
		driver.parkCursor()

		val finished = playToEnd(if (gameId in AI_FINISH) Strategy.AI else Strategy.RANDOM)
		driver.parkCursor()
		driver.waitMillis(RESULT_MILLIS)
		driver.capture(if (finished) "finished" else "resigned")
		Unit
	}

	// ── Playing ──────────────────────────────────────────────────────────────

	private fun match(): LocalMatch<*, *> = MinigameFixtures.controller().localMatch ?: throw AssertionError("No computer match of $gameId is running")

	private fun snapshot(): MatchSnapshot = driver.onClient { match().snapshot }

	/** Waits until the human may act or the game is over; the computer needs a few hundred milliseconds per move. */
	private fun awaitTurn(timeoutMillis: Long = TURN_TIMEOUT_MILLIS): MatchSnapshot {
		val deadline = System.currentTimeMillis() + timeoutMillis
		while (true) {
			val snapshot = snapshot()
			if (snapshot.finished || snapshot.canAct) return snapshot
			if (System.currentTimeMillis() > deadline) throw AssertionError("$gameId: the computer did not answer within $timeoutMillis ms")
			driver.waitTicks(1)
		}
	}

	private fun playMoves(count: Int, strategy: Strategy = Strategy.RANDOM) {
		repeat(count) {
			if (awaitTurn().finished) return
			if (!move(strategy)) return
		}
	}

	/** Plays until the game ends; resigns when that takes too long. Returns false after a resignation. */
	private fun playToEnd(strategy: Strategy): Boolean {
		val deadline = System.currentTimeMillis() + FINISH_MILLIS
		while (true) {
			if (awaitTurn().finished) return true
			if (System.currentTimeMillis() > deadline || !move(strategy)) {
				LOGGER.warn("{}: no result after {} ms, resigning for the result screen", gameId, FINISH_MILLIS)
				driver.onClient { match().resign() }
				driver.waitTicks(2)
				return false
			}
		}
	}

	/** Submits one action for seat 0 through the match handle; returns false when there is none. */
	private fun move(strategy: Strategy): Boolean {
		val (state, revision) = driver.onClient {
			val match = match()
			Pair(Reflect.get(match, "state")!!, match.snapshot.revision)
		}
		val action = when (strategy) {
			Strategy.AI -> runCatching { ai.chooseAction(state, HUMAN, Difficulty.HARD, random, AiBudget.millis(AI_MILLIS)) }
				.onFailure { LOGGER.warn("{}: the AI for seat 0 failed, playing a random move", gameId, it) }
				.getOrNull()
			Strategy.RANDOM -> null
		} ?: randomAction(state) ?: return false
		val json = rules.actionToJson(action)
		driver.onClient {
			val match = match()
			if (match.snapshot.revision == revision && match.snapshot.canAct) match.submit(json)
		}
		driver.waitTicks(1)
		return true
	}

	private fun randomAction(state: Any): Any? = rules.legalActions(state, HUMAN)?.randomOrNull(random) ?: rules.randomAction(state, HUMAN, random)

	// ── Hover ────────────────────────────────────────────────────────────────

	private var cleanup: (() -> Unit)? = null

	/** Puts the cursor on a meaningful spot of the board; returns false when there is none. */
	private fun hover(): Boolean {
		if (gameId == "checkers") return checkersHover()
		val point = driver.onClient { client -> probeHoverPoint(client) } ?: return false
		driver.hover(point.first, point.second)
		with(MinigameScreenshots) { driver.waitMillis(HOVER_MILLIS) }
		return true
	}

	private fun afterHover() {
		cleanup?.invoke()
		cleanup = null
	}

	/**
	 * Clicks every few pixels of the board area on a fresh, invisible board instance and keeps the spots whose action
	 * is legal now; returns the centre of the legal action closest to the middle of the board.
	 */
	private fun probeHoverPoint(client: Minecraft): Pair<Double, Double>? {
		val screen = client.gui.screen() as? MatchScreen ?: return null
		val left = Reflect.int(screen, "boardLeft")
		val top = Reflect.int(screen, "boardTop")
		val right = Reflect.int(screen, "boardRight")
		val bottom = Reflect.int(screen, "boardBottom")
		val match = match()
		val snapshot = match.snapshot
		if (!snapshot.canAct) return null
		val state = Reflect.get(match, "state")!!
		val probe = definition.createBoard()
		probe.layout(left, top, right - left, bottom - top)
		probe.onSnapshotChanged(null, snapshot)
		probe.layout(left, top, right - left, bottom - top)
		val legal = HashMap<String, Boolean>()
		val spots = HashMap<String, MutableList<IntArray>>()
		for (y in top until bottom step PROBE_STEP) {
			for (x in left until right step PROBE_STEP) {
				val action: JsonObject = probe.mouseClicked(x + 0.5, y + 0.5, InputConstants.MOUSE_BUTTON_LEFT, snapshot) ?: continue
				val key = action.toString()
				if (legal.getOrPut(key) { rules.check(state, HUMAN, action) == null }) spots.getOrPut(key) { ArrayList() } += intArrayOf(x, y)
			}
		}
		val centerX = (left + right) / 2.0
		val centerY = (top + bottom) / 2.0
		fun centroid(points: List<IntArray>) = Pair(points.sumOf { it[0] } / points.size.toDouble(), points.sumOf { it[1] } / points.size.toDouble())
		val best = spots.values.minByOrNull { points -> centroid(points).let { hypot(it.first - centerX, it.second - centerY) } } ?: return null
		val middle = centroid(best)
		val spot = best.minBy { hypot(it[0] - middle.first, it[1] - middle.second) }
		return Pair(spot[0] + 0.5, spot[1] + 0.5)
	}

	/** Checkers moves take two clicks: select a piece with a legal move and point at its first landing square. */
	private fun checkersHover(): Boolean {
		val points = driver.onClient { client ->
			val screen = client.gui.screen() as? MatchScreen ?: return@onClient null
			val grid = Reflect.get(Reflect.get(screen, "board")!!, "grid") as BoardGrid
			val state = Reflect.get(match(), "state")!!
			val actions = rules.legalActions(state, HUMAN).orEmpty()
			val action = actions.randomOrNull(random) ?: return@onClient null
			val path = rules.actionToJson(action).getAsJsonArray("path")
			val from = path[0].asInt
			val to = path[1].asInt
			// Seat 0 sees the board unflipped.
			doubleArrayOf(grid.centerXOf(from) + 0.5, grid.centerYOf(from) + 0.5, grid.centerXOf(to) + 0.5, grid.centerYOf(to) + 0.5)
		} ?: return false
		driver.click(points[0], points[1])
		driver.waitTicks(2)
		driver.hover(points[2], points[3])
		with(MinigameScreenshots) { driver.waitMillis(HOVER_MILLIS) }
		cleanup = {
			// A right click drops the selection again.
			driver.click(points[2], points[3], InputConstants.MOUSE_BUTTON_RIGHT)
			driver.waitTicks(2)
		}
		return true
	}

	// ── Battleship setup ─────────────────────────────────────────────────────

	/** The fleet editor through the real UI: ghost of the held ship, one placed ship, a random fleet, then Ready. */
	private fun battleshipSetup(): Unit = with(MinigameScreenshots) {
		val center = driver.onClient { client ->
			val screen = client.gui.screen() as? MatchScreen ?: throw AssertionError("The match screen is not open")
			val layout = Reflect.get(Reflect.get(screen, "board")!!, "layout")!!
			val grid = Reflect.call(layout, "getSetupGrid") as BoardGrid
			val cell = 4 * grid.cols + 4
			Pair(grid.centerXOf(cell) + 0.5, grid.centerYOf(cell) + 0.5)
		}
		driver.hover(center.first, center.second)
		driver.waitMillis(HOVER_MILLIS)
		driver.capture("setup-hover")
		driver.click(center.first, center.second)
		driver.parkCursor()
		driver.waitMillis(ANIMATION_MILLIS)
		driver.capture("setup-placed")
		driver.pressKey(InputConstants.KEY_X)
		driver.waitMillis(RANDOM_FLEET_MILLIS)
		driver.capture("setup-random")
		driver.pressKey(InputConstants.KEY_RETURN)
		driver.waitTicks(2)
		val sent = driver.onClient { match().snapshot.view.getAsJsonArray("ready")?.get(HUMAN)?.asBoolean == true || !match().snapshot.canAct }
		if (!sent) {
			LOGGER.warn("battleship: Enter did not send the fleet; sending a random fleet through the handle")
			move(Strategy.RANDOM)
		}
		awaitTurn()
		driver.waitMillis(ANIMATION_MILLIS)
		driver.capture("battle-start")
		Unit
	}

	private companion object {
		const val HUMAN = 0
		const val SETTLE_MILLIS = 1_200L
		const val RESULT_MILLIS = 1_800L
		const val RANDOM_FLEET_MILLIS = 1_500L
		const val TURN_TIMEOUT_MILLIS = 30_000L
		const val FINISH_MILLIS = 150_000L
		const val AI_MILLIS = 250L
		const val PROBE_STEP = 2

		/** Human moves before the mid-game shot. */
		val MID_MOVES = mapOf(
			"tictactoe" to 2,
			"connectfour" to 5,
			"ultimatettt" to 6,
			"reversi" to 8,
			"checkers" to 6,
			"battleship" to 8,
			"dotsandboxes" to 8,
			"rps" to 2,
			"memory" to 4,
		)

		/** Games whose human side plays the game's own AI to the end (a draw or a win is likelier), the rest play randomly. */
		val AI_FINISH = setOf("tictactoe", "connectfour", "reversi", "dotsandboxes", "memory")

		val LOGGER = LoggerFactory.getLogger("xclipsen_mod_gametest")
	}
}

/** Controller access and the local state every minigame target starts from. */
private object MinigameFixtures {
	fun controller(): MinigameController = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }.minigames()

	/** Closes a computer game and forgets the hub's and solo games' session state, so every target starts fresh. */
	fun reset() {
		controller().localMatch?.close()
		val hub = Reflect.objectInstance("de.xclipsen.ircbridge.minigame.ui.HubSession")
		Reflect.call(hub, "setSelectedGameId", *arrayOf<Any?>(null))
		Reflect.call(hub, "setDifficulty", Difficulty.NORMAL)
		(Reflect.call(hub, "getOptionIndexes") as MutableMap<*, *>).clear()
		val minesweeper = Reflect.objectInstance("de.xclipsen.ircbridge.minigame.games.minesweeper.MinesweeperSession")
		Reflect.call(minesweeper, "setVariant", MinesweeperVariant.DEFAULT)
		Reflect.call(minesweeper, "setGame", *arrayOf<Any?>(null))
		val game2048 = Reflect.objectInstance("de.xclipsen.ircbridge.minigame.games.game2048.Game2048Session")
		Reflect.call(game2048, "setGame", *arrayOf<Any?>(null))
		Reflect.call(game2048, "setPeakScore", 0)
		Reflect.call(game2048, "setPeakTile", 0)
		Reflect.call(game2048, "setBestAtStart", *arrayOf<Any?>(null))
		val snake = Reflect.objectInstance("de.xclipsen.ircbridge.minigame.games.snake.SnakeSession")
		Reflect.call(snake, "setGame", *arrayOf<Any?>(null))
		Reflect.call(snake, "setBestAtStart", *arrayOf<Any?>(null))
	}

	fun openVsComputer(definition: VersusGameDefinition<*, *>): Screen {
		val controller = controller()
		val handle = when (val result = controller.startVsComputer(definition.id, Difficulty.NORMAL)) {
			is CallResult.Success -> result.value
			is CallResult.Failure -> throw AssertionError("Could not start ${definition.id}: ${result.message}")
		}
		return MinigameScreens.match(null, controller, handle)
	}

	fun openSolo(gameId: String): Screen {
		reset()
		val definition = MinigameCatalog.solo(gameId) ?: throw AssertionError("Unknown solo game $gameId")
		return definition.createScreen(null, controller())
	}

	/** Two incoming and one outgoing invite, as the backend would deliver them; never sent anywhere. */
	fun injectFakeInvites() {
		val now = System.currentTimeMillis()
		val me = PlayerRef("player-self", controller().ownName(), MatchPlayer.KIND_MINECRAFT)
		val invites = listOf(
			Invite("fake-in-1", "connectfour", JsonObject(), PlayerRef("player-steve", "Steve", MatchPlayer.KIND_MINECRAFT), me, now - 12_000L, now + 48_000L, Invite.STATUS_PENDING),
			Invite("fake-in-2", "battleship", JsonObject(), PlayerRef("player-alex", "Alex", MatchPlayer.KIND_WEB), me, now - 41_000L, now + 19_000L, Invite.STATUS_PENDING),
		)
		val outgoing = Invite("fake-out-1", "reversi", JsonObject(), me, PlayerRef("player-notch", "Notch", MatchPlayer.KIND_MINECRAFT), now - 5_000L, now + 55_000L, Invite.STATUS_PENDING)
		invitesMap("incoming").apply { clear(); invites.forEach { put(it.inviteId, it) } }
		invitesMap("outgoing").apply { clear(); put(outgoing.inviteId, outgoing) }
	}

	/** An open lobby for [gameId] and one outgoing invite, as the backend would report them; never sent anywhere. */
	fun injectFakeLobby(gameId: String) {
		val now = System.currentTimeMillis()
		val me = PlayerRef("player-self", controller().ownName(), MatchPlayer.KIND_MINECRAFT)
		val outgoing = Invite("fake-out-2", gameId, JsonObject(), me, PlayerRef("player-notch", "Notch", MatchPlayer.KIND_MINECRAFT), now - 8_000L, now + 52_000L, Invite.STATUS_PENDING)
		invitesMap("outgoing").apply { clear(); put(outgoing.inviteId, outgoing) }
		Reflect.set(controller(), "lobby", Lobby("K7QF2M", gameId, JsonObject(), me, now + 9 * 60_000L, Lobby.STATUS_OPEN))
	}

	/** Removes every fake invite and the fake lobby again. */
	fun clearInvites() {
		invitesMap("incoming").clear()
		invitesMap("outgoing").clear()
		Reflect.set(controller(), "lobby", null)
	}

	@Suppress("UNCHECKED_CAST")
	private fun invitesMap(name: String): MutableMap<String, Invite> = Reflect.get(controller(), name) as MutableMap<String, Invite>
}

/** Reads private fields and calls private methods of the mod, which the gametest source set cannot see otherwise. */
internal object Reflect {
	fun get(target: Any, name: String): Any? = field(target.javaClass, name).get(target)

	fun int(target: Any, name: String): Int = get(target, name) as Int

	fun set(target: Any, name: String, value: Any?) = field(target.javaClass, name).set(target, value)

	/** A static field, e.g. a `private const val` of a companion object, which Kotlin stores on the outer class. */
	fun constant(type: Class<*>, name: String): Any? = field(type, name).get(null)

	fun call(target: Any, name: String, vararg args: Any?): Any? = method(target.javaClass, name, args.size).invoke(target, *args)

	fun objectInstance(className: String): Any =
		Class.forName(className, true, Reflect::class.java.classLoader).getField("INSTANCE").get(null)

	private fun field(type: Class<*>, name: String): Field {
		var current: Class<*>? = type
		while (current != null) {
			current.declaredFields.firstOrNull { it.name == name }?.let { return it.also { field -> field.isAccessible = true } }
			current = current.superclass
		}
		throw AssertionError("No field '$name' in ${type.name}")
	}

	private fun method(type: Class<*>, name: String, arity: Int): Method {
		var current: Class<*>? = type
		while (current != null) {
			current.declaredMethods.firstOrNull { it.name == name && it.parameterCount == arity }?.let { return it.also { method -> method.isAccessible = true } }
			current = current.superclass
		}
		throw AssertionError("No method '$name' with $arity parameter(s) in ${type.name}")
	}
}
