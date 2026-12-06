package de.xclipsen.ircbridge.gametest

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.ui.MatchScreen
import de.xclipsen.ircbridge.minigame.ui.MinigameHubScreen
import de.xclipsen.ircbridge.minigame.ui.MinigameInvitesScreen
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import org.slf4j.LoggerFactory
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Online end-to-end test: this client plays real matches through a local backend against a scripted web guest
 * (backend repo: `scripts/minigame-web-guest-bot.js`). `scripts/minigames-e2e.sh` starts the backend and the bot,
 * issues a link code for this client's account and runs the `online-*` targets; see docs/testing.md.
 *
 * Registered only when `XCLIPSEN_E2E_BACKEND` is set, so normal screenshot runs never go online. The client is
 * linked with the real `/xclipsen link <code>` command against the dev backend (`devModeEnabled` +
 * `devBackendBaseUrl`, the existing config mechanism). Everything else goes through the real UI: the invites screen,
 * the hub's name and lobby code fields, board clicks (found by probing a hidden copy of the board), Rematch, Resign
 * and Leave. After every game the bot's copy of the match must agree with the client's: revision, status, result
 * and, without hidden information, the whole view. Battleship checks instead that neither side ever sees the
 * other's unsunk ships, and that the fleets revealed at the end match.
 */
object OnlineMatchE2e : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		val settings = E2eSettings.fromEnvironment() ?: return
		val bot = BotControl(settings.botUrl)
		screens.register(
			name = "online-link",
			description = "Links the client to the e2e backend with /xclipsen link and waits until online play connects",
			needsWorld = true,
			script = { OnlineScenario(this, settings, bot).link() },
		) { hub("tictactoe") }
		screens.register(
			name = "online-tictactoe",
			description = "The web guest invites; accept on the invites screen, play to the end, rematch, then resign round 2",
			needsWorld = true,
			script = { OnlineScenario(this, settings, bot).ticTacToe() },
		) { hub("tictactoe") }
		screens.register(
			name = "online-connectfour",
			description = "Invite the web guest from the hub's name field and play Connect Four to the end",
			needsWorld = true,
			script = { OnlineScenario(this, settings, bot).connectFour() },
		) { hub("connectfour") }
		screens.register(
			name = "online-battleship",
			description = "Join the web guest's lobby by code and play Battleship to the end; hidden fleets are checked",
			needsWorld = true,
			script = { OnlineScenario(this, settings, bot).battleship() },
		) { hub("battleship") }
	}

	private fun hub(gameId: String): Screen = MinigameHubScreen(null, controller(), gameId)

	internal fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }

	internal fun controller(): MinigameController = mod().minigames()
}

/** Settings of an online run; each comes from an environment variable or the matching system property. */
internal data class E2eSettings(
	/** Origin of the local backend, e.g. `http://127.0.0.1:8790`. */
	val backendUrl: String,
	/** One-time link code for this client's account; not needed once the client holds a credential. */
	val linkCode: String?,
	/** The bot's local control API. */
	val botUrl: String,
	val botName: String,
	/** When set, the client's profile UUID must equal it (the link code was issued for that account). */
	val expectedPlayerUuid: String?,
) {
	override fun toString(): String = "E2eSettings(backendUrl=$backendUrl, botUrl=$botUrl, botName=$botName)"

	companion object {
		fun fromEnvironment(): E2eSettings? {
			val backend = setting("XCLIPSEN_E2E_BACKEND")?.trimEnd('/') ?: return null
			return E2eSettings(
				backendUrl = backend,
				linkCode = setting("XCLIPSEN_E2E_LINK_CODE"),
				botUrl = setting("XCLIPSEN_E2E_BOT")?.trimEnd('/') ?: throw IllegalArgumentException("XCLIPSEN_E2E_BOT is not set"),
				botName = setting("XCLIPSEN_E2E_BOT_NAME") ?: "WebBot",
				expectedPlayerUuid = setting("XCLIPSEN_E2E_PLAYER_UUID"),
			)
		}

		private fun setting(envName: String): String? {
			val propertyName = envName.lowercase(Locale.ROOT).replace('_', '.')
			return (System.getenv(envName) ?: System.getProperty(propertyName))?.trim()?.takeIf { it.isNotEmpty() }
		}
	}
}

/** Client of the bot's control API (`createControlServer` in the bot script). Runs on the game-test thread. */
internal class BotControl(private val baseUrl: String) {
	private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

	fun invite(gameId: String): JsonObject = post("/invite", JsonObject().apply { addProperty("gameId", gameId) }).getAsJsonObject("invite")

	fun createLobby(gameId: String): JsonObject = post("/lobby", JsonObject().apply { addProperty("gameId", gameId) }).getAsJsonObject("lobby")

	/** The bot's copy of a match, once it has seen at least [minRevision] (the bot waits up to 10 s). */
	fun match(matchId: String, minRevision: Long): JsonObject = get("/matches/$matchId?minRevision=$minRevision").getAsJsonObject("match")

	private fun get(path: String): JsonObject = send(HttpRequest.newBuilder(URI.create(baseUrl + path)).GET(), path)

	private fun post(path: String, body: JsonObject): JsonObject =
		send(HttpRequest.newBuilder(URI.create(baseUrl + path)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())), path)

	private fun send(builder: HttpRequest.Builder, path: String): JsonObject {
		val response = http.send(builder.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString())
		val json = runCatching { JsonParser.parseString(response.body()).asJsonObject }.getOrNull()
		if (response.statusCode() !in 200..299 || json == null) throw AssertionError("Bot control $path answered HTTP ${response.statusCode()}: ${response.body().take(300)}")
		return json
	}
}

/** One online scenario, driven through [driver] on the game-test thread. */
private class OnlineScenario(private val driver: ScreenshotDriver, private val settings: E2eSettings, private val bot: BotControl) {
	private val random = Random(SEED)

	/** When this player's recent moves were clicked, to stay below the backend's action limit (see [paceMoves]). */
	private val moveTimes = ArrayDeque<Long>()

	// ── Scenarios ────────────────────────────────────────────────────────────

	fun link() {
		ensureLinked()
		val player = driver.onClient { controller().player } ?: throw AssertionError("Online, but the controller has no player")
		LOGGER.info("E2E: online as {} ({}, {})", player.name, player.id, player.kind)
		revealInHub("nameField")
		settle()
		driver.capture("online")
	}

	fun ticTacToe() {
		ensureLinked()
		leaveOnlineMatch()

		// The web guest challenges this player; the invite arrives through the event stream.
		val inviteId = bot.invite("tictactoe").get("inviteId").asString
		awaitTrue("the web guest's invite to arrive", EVENT_MILLIS) { controller().hasIncomingInvite(inviteId) }
		settle()
		driver.capture("invite")
		clickChip("Invites") { it.startsWith("Invites") }
		awaitTrue("the invites screen to open", SCREEN_MILLIS) { it.gui.screen() is MinigameInvitesScreen }
		settle()
		driver.capture("invites")
		clickChip("Accept")

		val start = awaitMatchScreen("tictactoe")
		val opponent = start.opponent ?: throw AssertionError("The match has no opponent: $start")
		check(opponent.name == settings.botName && opponent.kind == "web") { "Expected the web guest ${settings.botName} as opponent, got $opponent" }
		check(start.round == 1) { "A new match must start at round 1: $start" }
		settle()
		driver.capture("start")

		val finished = playToEnd(midShotAfter = 2)
		settle(RESULT_MILLIS)
		driver.capture("finished")
		val agreed = assertAgreement(finished, sameView = true)
		assertTicTacToeResult(agreed)

		// Rematch from the footer; the bot votes as soon as it sees this player's vote.
		clickChip("Rematch")
		val round2 = awaitSnapshot("the rematch to start", EVENT_MILLIS) { it.round == 2 && it.status == MatchStatus.ACTIVE }
		check(round2.matchId != agreed.matchId) { "The rematch must be a new match" }
		check(round2.view.getAsJsonArray("marks") != agreed.view.getAsJsonArray("marks")) {
			"The other seat must start the rematch: marks ${agreed.view.get("marks")} -> ${round2.view.get("marks")}"
		}
		settle()
		driver.capture("rematch")

		// Resign takes two presses: arm, then confirm after the minimum gap.
		clickChip("Resign")
		driver.waitMillis(RESIGN_GAP_MILLIS)
		clickChip("Confirm?")
		val resigned = awaitSnapshot("the resignation to end round 2", EVENT_MILLIS) { it.round == 2 && it.finished }
		val result = resigned.result ?: throw AssertionError("A resigned match has no result: $resigned")
		check(result.reason == "resign" && result.winnerSeat == resigned.opponentSeat && !result.draw) { "Resigning must hand the win to the web guest: $result" }
		assertAgreement(resigned, sameView = true)
		settle(RESULT_MILLIS)
		driver.capture("resigned")
		leaveThroughUi()
	}

	fun connectFour() {
		ensureLinked()
		leaveOnlineMatch()

		// This player challenges the web guest from the hub; the bot accepts and the match screen opens.
		clickField("nameField")
		driver.type(settings.botName)
		driver.waitTicks(2)
		settle()
		driver.capture("invite-typed")
		clickChip("Invite")
		awaitMatchScreen("connectfour")
		settle()
		driver.capture("start")

		val finished = playToEnd(midShotAfter = 4)
		settle(RESULT_MILLIS)
		driver.capture("finished")
		val agreed = assertAgreement(finished, sameView = true)
		check(agreed.result?.reason in setOf("win", "draw")) { "Connect Four must end by the rules: ${agreed.result}" }
		leaveThroughUi()
	}

	fun battleship() {
		ensureLinked()
		leaveOnlineMatch()

		// The web guest opens a lobby; this player joins it with the code (typed in lower case on purpose).
		val code = bot.createLobby("battleship").get("code").asString
		clickField("codeField")
		driver.type(code.lowercase(Locale.ROOT))
		driver.waitTicks(2)
		settle()
		driver.capture("code-typed")
		clickChip("Join")
		val start = awaitMatchScreen("battleship")
		check(start.view.get("phase").asString == "setup") { "Battleship must start with the fleet setup: ${start.view}" }

		// The guest places its fleet first; its placement must not reach this client (the backend sends the action as
		// null, which the client keeps as no last action at all).
		val guestReady = awaitSnapshot("the web guest's fleet", EVENT_MILLIS) { it.view.getAsJsonArray("ready")[it.opponentSeat].asBoolean }
		check(guestReady.lastAction == null) {
			"The guest's fleet placement leaked: lastAction=${guestReady.lastAction} of seat ${guestReady.lastActionSeat}"
		}
		check(guestReady.view.getAsJsonObject("enemy").getAsJsonArray("sunk").isEmpty) { "Enemy ships are visible during the setup: ${guestReady.view}" }
		settle()
		driver.capture("setup")

		// A random fleet (X) and Ready (Enter) through the real keyboard handling of the board.
		driver.pressKey(InputConstants.KEY_X)
		driver.waitMillis(RANDOM_FLEET_MILLIS)
		driver.capture("setup-fleet")
		driver.pressKey(InputConstants.KEY_RETURN)
		awaitSnapshot("the battle to begin", EVENT_MILLIS) { it.view.get("phase").asString != "setup" || it.finished }
		settle()
		driver.capture("battle")

		var turns = 0
		val finished = playToEnd(midShotAfter = 12, maxMoves = 100) { snapshot ->
			if (turns++ % HIDDEN_CHECK_EVERY == 0) assertBattleshipHidden(snapshot)
		}
		settle(RESULT_MILLIS)
		driver.capture("finished")
		val agreed = assertAgreement(finished, sameView = false)
		assertBattleshipReveal(agreed)
		leaveThroughUi()
	}

	// ── Linking ──────────────────────────────────────────────────────────────

	/** Points the client at the e2e backend (dev mode), runs `/xclipsen link <code>` once and waits until online. */
	fun ensureLinked() {
		driver.onClient { client ->
			val user = client.user
			LOGGER.info("E2E: client player {} ({})", user.name, user.profileId)
			settings.expectedPlayerUuid?.let { expected ->
				check(user.profileId.toString().equals(expected, ignoreCase = true)) {
					"The client runs as ${user.name} (${user.profileId}), but the link code was issued for $expected"
				}
			}
			val mod = mod()
			val config = mod.config()
			if (!config.devModeEnabled || config.devBackendBaseUrl != settings.backendUrl || !config.minigamesOnline) {
				mod.saveAndApplyConfig(
					config.copy().apply {
						devModeEnabled = true
						devBackendBaseUrl = settings.backendUrl
						minigamesOnline = true
					},
				)
			}
		}
		if (driver.onClient { mod().modBackendCredential() } == null) {
			val code = settings.linkCode ?: throw AssertionError("The client has no credential for ${settings.backendUrl} and XCLIPSEN_E2E_LINK_CODE is not set")
			runClientCommand("xclipsen link $code")
			awaitTrue("the account link to complete", LINK_MILLIS) { mod().modBackendCredential() != null }
		}
		awaitTrue("online play to connect", CONNECT_MILLIS) { controller().connectionState == MinigameController.ConnectionState.ONLINE }
	}

	/** Runs a client command like a player typing it; Fabric's client command dispatcher never sends it to a server. */
	private fun runClientCommand(command: String) {
		driver.onClient { client ->
			val dispatcher = ClientCommands.getActiveDispatcher() ?: throw AssertionError("Client commands are not registered yet")
			val source = client.connection?.suggestionsProvider as? FabricClientCommandSource ?: throw AssertionError("No client command source (no world loaded)")
			dispatcher.execute(command, source)
		}
	}

	/** Closes a match left over by a failed earlier target (an active one is resigned by the backend on close). */
	private fun leaveOnlineMatch() {
		driver.onClient { controller().onlineMatch?.close() }
		driver.onClient { client ->
			if (client.gui.screen() !is MinigameHubScreen) client.gui.setScreen(MinigameHubScreen(null, controller(), null))
		}
		driver.waitTicks(2)
	}

	// ── Playing ──────────────────────────────────────────────────────────────

	private fun snapshot(): MatchSnapshot = driver.onClient { controller().onlineMatch?.snapshot } ?: throw AssertionError("No online match is current")

	private fun awaitSnapshot(what: String, timeoutMillis: Long, predicate: (MatchSnapshot) -> Boolean): MatchSnapshot =
		awaitValue(what, timeoutMillis) { controller().onlineMatch?.snapshot?.takeIf(predicate) }

	private fun awaitMatchScreen(gameId: String): MatchSnapshot = awaitValue("the $gameId match screen to open", EVENT_MILLIS) { client ->
		val snapshot = controller().onlineMatch?.snapshot
		snapshot?.takeIf { it.gameId == gameId && it.status == MatchStatus.ACTIVE && client.gui.screen() is MatchScreen }
	}

	/** Plays until the match ends: waits for each turn, then clicks a legal move on the real board. */
	private fun playToEnd(midShotAfter: Int, maxMoves: Int = 60, onTurn: (MatchSnapshot) -> Unit = {}): MatchSnapshot {
		var moves = 0
		while (true) {
			val snapshot = awaitSnapshot("this player's turn", TURN_MILLIS) { it.finished || (it.canAct && it.pendingAction == null) }
			if (snapshot.finished) return snapshot
			onTurn(snapshot)
			if (moves >= maxMoves) throw AssertionError("${snapshot.gameId}: no result after $moves moves")
			clickMove(snapshot)
			moves++
			if (moves == midShotAfter) {
				settle()
				driver.capture("mid")
			}
		}
	}

	/** Clicks one legal move and waits until the backend confirmed it (the revision moved on, nothing pending). */
	private fun clickMove(snapshot: MatchSnapshot) {
		val (action, point) = driver.onClient { client -> chooseClick(client, snapshot) }
			?: throw AssertionError("${snapshot.gameId}: no legal move found on the board, view ${snapshot.view}")
		paceMoves()
		driver.click(point.first, point.second)
		driver.parkCursor()
		try {
			awaitSnapshot("the backend to confirm $action", CONFIRM_MILLIS) { it.finished || (it.revision > snapshot.revision && it.pendingAction == null) }
		} catch (failure: AssertionError) {
			val details = driver.onClient { client -> clickDiagnostics(client, point) }
			runCatching { driver.capture("confirm-timeout") }
			throw AssertionError("${failure.message}; click at $point: $details", failure)
		}
	}

	/**
	 * Waits until one more move stays below the backend's action limit (docs/minigames.md, section 4.7: 10 per 3 s per
	 * player), with a margin for request latency. A human never gets near it, but this script answers each turn within
	 * a tick, and Battleship keeps the turn after a hit; past the limit the backend rejects the move with
	 * `rate_limited`, which the client shows as a notice and leaves to the player to click again.
	 */
	private fun paceMoves() {
		while (true) {
			val now = System.currentTimeMillis()
			while (moveTimes.isNotEmpty() && moveTimes.first() <= now - ACTION_WINDOW_MILLIS) moveTimes.removeFirst()
			if (moveTimes.size < ACTIONS_PER_WINDOW) break
			driver.waitMillis(moveTimes.first() + ACTION_WINDOW_MILLIS - now)
		}
		moveTimes.addLast(System.currentTimeMillis())
	}

	/** What the handle and the open match screen hold after a click that was never confirmed. */
	private fun clickDiagnostics(client: Minecraft, point: Pair<Double, Double>): String {
		val handle = controller().onlineMatch
		val current = handle?.snapshot
		val screen = client.gui.screen() as? MatchScreen
			?: return "handle rev ${current?.revision}; the open screen is ${client.gui.screen()?.javaClass?.simpleName}"
		val shown = E2eReflect.get(screen, "snapshot") as MatchSnapshot
		val board = E2eReflect.get(screen, "board") as BoardView
		val boardAction = board.mouseClicked(point.first, point.second, InputConstants.MOUSE_BUTTON_LEFT, shown)
		return "handle rev ${current?.revision} canAct=${current?.canAct} pending=${current?.pendingAction} " +
			"notice=${current?.notice} actors=${current?.actors}; screen shows this handle=${handle?.let(screen::showsMatch)}, " +
			"screen rev ${shown.revision} canAct=${shown.canAct} pending=${shown.pendingAction}; the screen's board answers $boardAction"
	}

	/**
	 * Probes a hidden copy of the board every [PROBE_STEP] pixels and returns a random legal action with the point
	 * nearest to the centre of its clickable area, so no board geometry is duplicated here.
	 */
	private fun chooseClick(client: Minecraft, snapshot: MatchSnapshot): Pair<JsonObject, Pair<Double, Double>>? {
		val screen = client.gui.screen() as? MatchScreen ?: return null
		val left = E2eReflect.int(screen, "boardLeft")
		val top = E2eReflect.int(screen, "boardTop")
		val right = E2eReflect.int(screen, "boardRight")
		val bottom = E2eReflect.int(screen, "boardBottom")
		val definition = MinigameCatalog.versus(snapshot.gameId) ?: return null
		val probe = definition.createBoard()
		probe.layout(left, top, right - left, bottom - top)
		probe.onSnapshotChanged(null, snapshot)
		probe.layout(left, top, right - left, bottom - top)
		val spots = HashMap<String, Pair<JsonObject, MutableList<IntArray>>>()
		for (y in top until bottom step PROBE_STEP) {
			for (x in left until right step PROBE_STEP) {
				val action = probe.mouseClicked(x + 0.5, y + 0.5, InputConstants.MOUSE_BUTTON_LEFT, snapshot) ?: continue
				if (!isLegal(snapshot, action)) continue
				spots.getOrPut(CanonicalJson.stringify(action)) { action to ArrayList() }.second += intArrayOf(x, y)
			}
		}
		val key = spots.keys.sorted().randomOrNull(random) ?: return null
		val (action, points) = spots.getValue(key)
		val centerX = points.sumOf { it[0] } / points.size.toDouble()
		val centerY = points.sumOf { it[1] } / points.size.toDouble()
		val spot = points.minBy { hypot(it[0] - centerX, it[1] - centerY) }
		return action to Pair(spot[0] + 0.5, spot[1] + 0.5)
	}

	/** Whether [action] is legal for this player in the view; boards may also return actions for taken targets. */
	private fun isLegal(snapshot: MatchSnapshot, action: JsonObject): Boolean {
		val view = snapshot.view
		return when (snapshot.gameId) {
			"tictactoe" -> view.getAsJsonArray("board")[action.get("cell").asInt].asString.isEmpty()
			"connectfour" -> view.getAsJsonArray("board")[action.get("column").asInt].asInt == -1
			"battleship" -> {
				if (action.get("type")?.asString != "fire" || view.get("phase").asString != "battle") return false
				val x = action.get("x").asInt
				val y = action.get("y").asInt
				view.getAsJsonObject("enemy").getAsJsonArray("shots").none { it.asJsonArray[0].asInt == x && it.asJsonArray[1].asInt == y }
			}
			else -> false
		}
	}

	// ── Assertions ───────────────────────────────────────────────────────────

	/**
	 * Both sides hold the same match: revision, status, seats, players and result, and with [sameView] (no hidden
	 * information) the same view. Returns the client's snapshot at the compared revision.
	 */
	private fun assertAgreement(clientSnapshot: MatchSnapshot, sameView: Boolean): MatchSnapshot {
		val matchId = clientSnapshot.matchId ?: throw AssertionError("The online match has no id")
		var mine = clientSnapshot
		var theirs = bot.match(matchId, mine.revision)
		// The guest may already be one step further (e.g. its rematch vote): let this client catch up first.
		if (theirs.get("revision").asLong > mine.revision) {
			val revision = theirs.get("revision").asLong
			mine = awaitSnapshot("this client to reach revision $revision", EVENT_MILLIS) { it.matchId == matchId && it.revision >= revision }
			theirs = bot.match(matchId, mine.revision)
		}
		fun expect(condition: Boolean, what: String) {
			if (!condition) throw AssertionError("${mine.gameId} $matchId: $what\n client: $mine\n guest: $theirs")
		}
		expect(theirs.get("revision").asLong == mine.revision, "revisions differ")
		expect(theirs.get("status").asString == mine.status.name, "statuses differ")
		expect(theirs.get("yourSeat").asInt == mine.opponentSeat, "both sides claim the same seat")
		val players = theirs.getAsJsonArray("players")
		expect(players[mine.mySeat].asJsonObject.get("kind").asString == "minecraft", "the guest does not see a Minecraft player in this client's seat")
		expect(players[mine.opponentSeat].asJsonObject.get("name").asString == settings.botName, "the guest's own seat has another name")
		val result = theirs.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
		val ours = mine.result
		expect((result == null) == (ours == null), "only one side has a result")
		if (result != null && ours != null) {
			val winner = result.get("winnerSeat")?.takeUnless { it.isJsonNull }?.asInt
			expect(winner == ours.winnerSeat && result.get("draw").asBoolean == ours.draw && result.get("reason").asString == ours.reason, "results differ")
		}
		if (sameView) expect(CanonicalJson.stringify(theirs.get("state")) == CanonicalJson.stringify(mine.view), "views differ")
		LOGGER.info("E2E: {} {} agreed at revision {}: {}", mine.gameId, matchId, mine.revision, mine.result)
		return mine
	}

	/** The result matches the final board: a win has three of the winner's marks on the highlighted line. */
	private fun assertTicTacToeResult(snapshot: MatchSnapshot) {
		val result = snapshot.result ?: throw AssertionError("No result: $snapshot")
		val board = snapshot.view.getAsJsonArray("board").map { it.asString }
		when (result.reason) {
			"win" -> {
				val mark = snapshot.view.getAsJsonArray("marks")[result.winnerSeat ?: -1].asString
				val line = result.highlight?.asJsonArray?.map { it.asInt } ?: emptyList()
				check(line.size == 3 && line.all { board[it] == mark }) { "The winning line $line does not hold $mark on $board" }
			}
			"draw" -> check(board.none { it.isEmpty() } && result.draw) { "A draw needs a full board: $board" }
			else -> throw AssertionError("Tic-Tac-Toe ended with ${result.reason}")
		}
	}

	/** Neither side sees the other's unsunk ships; both agree on every shot and every sunk ship. */
	private fun assertBattleshipHidden(snapshot: MatchSnapshot) {
		val theirs = bot.match(snapshot.matchId!!, snapshot.revision)
		if (theirs.get("revision").asLong != snapshot.revision) return
		val mine = snapshot.view
		val guest = theirs.getAsJsonObject("state")
		fun expect(condition: Boolean, what: String) {
			if (!condition) throw AssertionError("battleship: $what\n client view: $mine\n guest view: $guest")
		}
		for ((name, view) in listOf("client" to mine, "guest" to guest)) {
			expect(view.getAsJsonObject("enemy").keySet() == setOf("shots", "sunk"), "the $name view shows more of the enemy than shots and sunk ships")
		}
		expect(same(mine.getAsJsonObject("enemy").get("shots"), guest.getAsJsonObject("own").get("shots")), "the client's shots differ from what the guest received")
		expect(same(mine.getAsJsonObject("own").get("shots"), guest.getAsJsonObject("enemy").get("shots")), "the guest's shots differ from what the client received")
		expect(sameShips(mine.getAsJsonObject("enemy").getAsJsonArray("sunk"), sunkShips(guest)), "the client knows other enemy ships than the guest's sunk ones")
		expect(sameShips(guest.getAsJsonObject("enemy").getAsJsonArray("sunk"), sunkShips(mine)), "the guest knows other enemy ships than the client's sunk ones")
		if (snapshot.lastActionSeat == snapshot.opponentSeat) {
			expect(snapshot.lastAction?.has("ships") != true, "the guest's fleet placement reached the client")
		}
	}

	/** At the end both fleets are revealed in the result highlight; they must be exactly the fleets both sides placed. */
	private fun assertBattleshipReveal(snapshot: MatchSnapshot) {
		val result = snapshot.result ?: throw AssertionError("No result: $snapshot")
		if (result.reason != "win") return
		val fleets = result.highlight?.asJsonObject?.getAsJsonArray("fleets") ?: throw AssertionError("A Battleship win reveals no fleets: $result")
		val guest = bot.match(snapshot.matchId!!, snapshot.revision).getAsJsonObject("state")
		check(sameShips(fleets[snapshot.opponentSeat].asJsonArray, guest.getAsJsonObject("own").getAsJsonArray("ships"))) {
			"The revealed guest fleet ${fleets[snapshot.opponentSeat]} differs from the guest's own ${guest.getAsJsonObject("own").get("ships")}"
		}
		check(sameShips(fleets[snapshot.mySeat].asJsonArray, snapshot.view.getAsJsonObject("own").getAsJsonArray("ships"))) {
			"The revealed client fleet ${fleets[snapshot.mySeat]} differs from the client's own ${snapshot.view.getAsJsonObject("own").get("ships")}"
		}
	}

	private fun sunkShips(view: JsonObject): JsonArray =
		JsonArray().also { sunk -> view.getAsJsonObject("own").getAsJsonArray("ships").filter { it.asJsonObject.get("sunk").asBoolean }.forEach(sunk::add) }

	private fun same(a: JsonElement?, b: JsonElement?): Boolean = CanonicalJson.stringify(a) == CanonicalJson.stringify(b)

	/** Same ships by position, length and direction, in any order and ignoring the `sunk` flag. */
	private fun sameShips(a: JsonArray, b: JsonArray): Boolean {
		fun key(ships: JsonArray) = ships.map { ship ->
			val value = ship.asJsonObject
			"${value.get("x").asInt},${value.get("y").asInt},${value.get("length").asInt},${value.get("horizontal").asBoolean}"
		}.sorted()
		return key(a) == key(b)
	}

	// ── UI helpers ───────────────────────────────────────────────────────────

	private fun leaveThroughUi() {
		clickChip("Leave")
		awaitTrue("the hub after leaving the match", SCREEN_MILLIS) { it.gui.screen() is MinigameHubScreen }
		awaitTrue("the match to be closed", SCREEN_MILLIS) { controller().onlineMatch == null }
	}

	/** Clicks the visible chip button labelled [label], scrolling the hub's details pane to it first. */
	private fun clickChip(label: String, matches: (String) -> Boolean = { it == label }) {
		val center = driver.onClient { client ->
			val screen = client.gui.screen() ?: throw AssertionError("No screen is open")
			val chip = screen.children().filterIsInstance<XclipsenChipButton>().firstOrNull { it.visible && it.active && matches(E2eReflect.call(it, "text") as String) }
				?: throw AssertionError("No visible, active chip '$label' on ${screen.javaClass.simpleName}")
			reveal(screen, chip)
			Pair(chip.x + chip.width / 2.0, chip.y + chip.height / 2.0)
		}
		driver.click(center.first, center.second)
		driver.parkCursor()
		driver.waitTicks(2)
	}

	/** Clicks into one of the hub's text fields (`nameField`, `codeField`) after scrolling it into view. */
	private fun clickField(name: String) {
		val center = driver.onClient { client ->
			val hub = client.gui.screen() as? MinigameHubScreen ?: throw AssertionError("The hub is not open")
			val field = hubField(hub, name)
			if (!field.visible || E2eReflect.get(field, "isEditable") != true) throw AssertionError("The hub's $name is not usable (online play connected?)")
			reveal(hub, field)
			Pair(field.x + field.width / 2.0, field.y + field.height / 2.0)
		}
		driver.click(center.first, center.second)
		driver.waitTicks(2)
	}

	private fun revealInHub(name: String) {
		driver.onClient { client ->
			val hub = client.gui.screen() as? MinigameHubScreen ?: throw AssertionError("The hub is not open")
			reveal(hub, hubField(hub, name))
		}
		driver.waitTicks(2)
	}

	private fun hubField(hub: MinigameHubScreen, name: String): EditBox =
		E2eReflect.get(E2eReflect.get(hub, "details")!!, name) as EditBox

	/** Scrolls the hub's details pane so [widget] is fully visible (clicks outside its viewport are ignored). */
	private fun reveal(screen: Screen, widget: AbstractWidget) {
		if (screen !is MinigameHubScreen) return
		val area = E2eReflect.get(E2eReflect.get(screen, "details")!!, "area") ?: return
		if (E2eReflect.call(area, "owns", widget) != true) return
		if (E2eReflect.call(area, "reveal", widget, 4) == true) E2eReflect.call(screen, "layoutAll")
	}

	private fun settle(millis: Long = SETTLE_MILLIS) {
		driver.parkCursor()
		driver.waitMillis(millis)
	}

	private fun ScreenshotDriver.parkCursor() = context.input.setCursorPos(-1.0, -1.0)

	private fun ScreenshotDriver.waitMillis(millis: Long) {
		val end = System.currentTimeMillis() + millis
		do waitTicks(1) while (System.currentTimeMillis() < end)
	}

	private fun awaitTrue(what: String, timeoutMillis: Long, condition: (Minecraft) -> Boolean) {
		awaitValue(what, timeoutMillis) { client -> if (condition(client)) Unit else null }
	}

	private fun <T : Any> awaitValue(what: String, timeoutMillis: Long, probe: (Minecraft) -> T?): T {
		val deadline = System.currentTimeMillis() + timeoutMillis
		while (true) {
			driver.onClient(probe)?.let { return it }
			if (System.currentTimeMillis() > deadline) {
				throw AssertionError("Timed out after $timeoutMillis ms waiting for $what; ${driver.onClient { controller().statusLine() }}")
			}
			driver.waitTicks(1)
		}
	}

	private fun mod(): XclipsenIrcBridgeClient = OnlineMatchE2e.mod()

	private fun controller(): MinigameController = OnlineMatchE2e.controller()

	private companion object {
		val LOGGER = LoggerFactory.getLogger("xclipsen_mod_gametest")
		const val SEED = 20261206L
		const val PROBE_STEP = 2
		const val HIDDEN_CHECK_EVERY = 4
		const val SETTLE_MILLIS = 500L
		const val RESULT_MILLIS = 1_800L
		const val RANDOM_FLEET_MILLIS = 1_000L
		const val RESIGN_GAP_MILLIS = 800L
		const val SCREEN_MILLIS = 5_000L
		const val EVENT_MILLIS = 20_000L
		const val CONFIRM_MILLIS = 10_000L
		// The backend allows 10 actions per 3 s; 8 per 3.5 s leaves room for latency jitter.
		const val ACTIONS_PER_WINDOW = 8
		const val ACTION_WINDOW_MILLIS = 3_500L
		const val TURN_MILLIS = 30_000L
		const val LINK_MILLIS = 20_000L
		const val CONNECT_MILLIS = 40_000L
	}
}

/** Private fields and methods of the mod, which the gametest source set cannot see otherwise. */
private object E2eReflect {
	fun get(target: Any, name: String): Any? = field(target.javaClass, name).get(target)

	fun int(target: Any, name: String): Int = get(target, name) as Int

	fun call(target: Any, name: String, vararg args: Any?): Any? = method(target.javaClass, name, args.size).invoke(target, *args)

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
