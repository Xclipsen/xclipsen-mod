package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.activeModBackendBaseUrl
import de.xclipsen.ircbridge.minigame.ChestLikeScreen
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.ui.InviteToast
import de.xclipsen.ircbridge.minigame.ui.MinigameScreens
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Facade of the minigame runtime for screens, commands and the mod lifecycle: connection state, invites, lobby,
 * the current online and computer match, stats and account progress. Online presence depends on the client running
 * with a linked account and `minigamesOnline` enabled, not on the Minecraft server; while no world is loaded for a
 * while ([AwayTracker]) the client goes offline, so nobody can start a match the player cannot see.
 *
 * Every method must be called on the client thread; callbacks and [Listener] events arrive there too (callbacks
 * of rejected calls may run before the method returns).
 */
class MinigameController(private val mod: XclipsenIrcBridgeClient) {
	enum class ConnectionState(val label: String) {
		NOT_LINKED("Not linked"),
		CONNECTING("Connecting…"),
		ONLINE("Online"),
		OFFLINE("Offline"),
		DISABLED("Online play off"),
	}

	sealed interface Event {
		/** Connection, invites, lobby or recent opponents changed. */
		data object StateChanged : Event

		data class InviteReceived(val invite: Invite) : Event

		/** An invite was accepted, declined, withdrawn or expired. */
		data class InviteResolved(val invite: Invite) : Event

		/** A new match became current (online or vs computer). */
		data class MatchStarted(val handle: MatchHandle) : Event

		data class MatchChanged(val handle: MatchHandle, val previous: MatchSnapshot, val current: MatchSnapshot) : Event

		/** The match was closed and is no longer current. */
		data class MatchClosed(val handle: MatchHandle) : Event

		data class Notice(val message: String, val error: Boolean) : Event
	}

	fun interface Listener {
		fun onMinigameEvent(event: Event)
	}

	private val listeners = CopyOnWriteArrayList<Listener>()
	private val clientExecutor = Executor { task -> Minecraft.getInstance().execute(task) }
	private val aiWorker = AiWorker()
	private val network = MinigameNetwork(LOGGER, clientExecutor, NetworkEvents())
	private val progressSaver = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-minigame-save").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)
	private val incoming = LinkedHashMap<String, Invite>()
	private val outgoing = LinkedHashMap<String, Invite>()
	/** Matches the player left here; late updates for them must not reopen the match. */
	private val closedMatchIds = ArrayDeque<String>()
	private var networkState = MinigameNetwork.State.STOPPED
	private var credentialPresent = false
	private var pendingOpen: (() -> Unit)? = null
	private var progressDirty = false
	private var lastInviteSweepAt = 0L
	private val awayTracker = AwayTracker()
	/** Until when (local clock) a starting match counts as started by the player: they joined a lobby or accepted an invite. */
	private var userStartUntilMillis = 0L
	/** A started match that could not be shown yet (no world, busy screen); presented once a world or an idle menu is there. */
	private var pendingPresent: Pair<OnlineMatch, StartKind>? = null

	var connectionState: ConnectionState = ConnectionState.DISABLED
		private set

	/** Why the connection is not online (error text), if known. */
	var connectionDetail: String? = null
		private set

	/** When the next reconnect attempt happens while OFFLINE (local clock). */
	var retryAtMillis: Long? = null
		private set

	/** The online identity of this client, once a session exists. */
	var player: PlayerRef? = null
		private set

	var lobby: Lobby? = null
		private set

	var onlineMatch: OnlineMatch? = null
		private set

	var localMatch: LocalMatch<*, *>? = null
		private set

	// ── Lifecycle ────────────────────────────────────────────────────────────

	fun initialize() {
		applyConnectionConfig()
	}

	/** After a config save, reload, dev mode toggle or a new account link. */
	fun onConfigChanged() {
		applyConnectionConfig()
	}

	/** Before another Minecraft account's data is loaded; the old account's progress was saved with its config. */
	fun onAccountChanged() {
		progressDirty = false
		localMatch?.close()
		// Unfinished solo runs belong to the old account: never resume them or record them as the new account's best.
		MinigameCatalog.soloGames.forEach { it.resetSession() }
		pendingPresent = null
		userStartUntilMillis = 0L
		network.configure(null)
		clearOnlineState(dropMatch = true)
		networkState = MinigameNetwork.State.STOPPED
		connectionDetail = null
		retryAtMillis = null
		updateConnectionState()
	}

	fun tick(client: Minecraft) {
		pendingOpen?.let { open ->
			pendingOpen = null
			open()
		}
		val now = System.currentTimeMillis()
		val busy = client.gui.screen() is MinigameUiScreen || onlineMatch?.snapshot?.status == MatchStatus.ACTIVE
		if (awayTracker.update(inWorld(client), busy, now)) {
			LOGGER.debug("Minigame presence: {}", if (awayTracker.away) "away (no world loaded)" else "back in a world")
			applyConnectionConfig()
		}
		if (pendingPresent != null) presentPending()
		if (now - lastInviteSweepAt >= INVITE_SWEEP_INTERVAL_MILLIS) {
			lastInviteSweepAt = now
			sweepExpiredInvites(now)
		}
		if (progressDirty) saveProgressAsync()
	}

	fun shutdown() {
		if (progressDirty) saveProgressNow()
		network.shutdown()
		aiWorker.shutdown()
		progressSaver.shutdown()
	}

	fun addListener(listener: Listener) {
		listeners.addIfAbsent(listener)
	}

	fun removeListener(listener: Listener) {
		listeners.remove(listener)
	}

	// ── State for the UI ─────────────────────────────────────────────────────

	fun incomingInvites(): List<Invite> = incoming.values.toList()

	fun incomingInviteCount(): Int = incoming.size

	fun hasIncomingInvite(inviteId: String): Boolean = inviteId in incoming

	fun outgoingInvites(): List<Invite> = outgoing.values.toList()

	/** The match `/xclipsen game` opens: an online match first, else the computer match. */
	fun currentMatch(): MatchHandle? {
		val online = onlineMatch
		val local = localMatch
		return when {
			online != null && (online.snapshot.status == MatchStatus.ACTIVE || local == null) -> online
			else -> local
		}
	}

	fun isOnline(): Boolean = connectionState == ConnectionState.ONLINE

	/** Converts a server timestamp (invite or lobby expiry) to the local clock. */
	fun localTime(serverMillis: Long): Long = network.clock.toLocal(serverMillis)

	/** Text for the hub header, e.g. "Online · 2 invites" or "Offline · retrying in 8 s". */
	fun connectionSummary(nowMillis: Long = System.currentTimeMillis()): String {
		val base = when (connectionState) {
			ConnectionState.OFFLINE -> retryAtMillis?.let { at -> "Offline · retrying in ${((at - nowMillis + 999) / 1000).coerceAtLeast(0)} s" } ?: "Offline"
			else -> connectionState.label
		}
		val invites = incoming.size
		return if (invites > 0) "$base · $invites invite${if (invites == 1) "" else "s"}" else base
	}

	fun recentOpponents(): List<String> = mod.config().minigameProgress.recentOpponents.toList()

	fun computerRecord(gameId: String, difficulty: Difficulty): ComputerRecord = mod.config().minigameProgress.computerRecord(gameId, difficulty)

	fun bestSolo(gameId: String, variant: String): Long? = mod.config().minigameProgress.bestSolo(gameId, variant)

	/** Stores a solo result for the active account; returns true for a new best. */
	fun recordSoloScore(gameId: String, variant: String, score: Long, higherIsBetter: Boolean): Boolean {
		val best = mod.config().minigameProgress.recordSoloScore(gameId, variant, score, higherIsBetter)
		if (best) progressDirty = true
		return best
	}

	fun inviteToastsEnabled(): Boolean = mod.config().minigameInviteToasts

	fun soundsEnabled(): Boolean = mod.config().minigameSounds

	fun definition(gameId: String): MinigameDefinition? = MinigameCatalog.find(gameId)

	fun ownName(): String = Minecraft.getInstance().user.name

	// ── Screens ──────────────────────────────────────────────────────────────

	fun openHub(parent: Screen? = currentScreen(), selectedGameId: String? = null) {
		Minecraft.getInstance().gui.setScreen(MinigameScreens.hub(parent, this, selectedGameId))
	}

	fun openMatch(handle: MatchHandle, parent: Screen? = currentScreen()) {
		Minecraft.getInstance().gui.setScreen(MinigameScreens.match(parent, this, handle))
	}

	/** Opens the hub on the next tick (after the chat screen closed), or the current match without [gameId]. */
	fun openFromCommand(gameId: String?): String? {
		if (gameId != null && MinigameCatalog.find(gameId) == null) return "Unknown game: $gameId."
		val screen = currentScreen()
		if (screen is AbstractContainerScreen<*> && screen !is ChestLikeScreen) return "Close the open container before opening the minigames."
		pendingOpen = {
			val parent = currentScreen()?.takeUnless { it is ChatScreen }
			val match = currentMatch()
			if (gameId == null && match != null) openMatch(match, parent) else openHub(parent, gameId)
		}
		return null
	}

	// ── Computer and solo games ──────────────────────────────────────────────

	/**
	 * Starts (or replaces) the game against the computer; the UI opens the match screen with the handle. A running
	 * game it replaces is resigned and counts as a loss, like leaving an online match (the hub asks first).
	 */
	fun startVsComputer(gameId: String, difficulty: Difficulty, options: JsonObject? = null): CallResult<MatchHandle> {
		val definition = MinigameCatalog.versus(gameId) ?: return CallResult.Failure("Unknown game: $gameId.")
		val match = createLocalMatch(definition, difficulty, options) ?: return CallResult.Failure("These game options are not valid.")
		localMatch?.let { previous ->
			// Still the current match while it resigns, so its loss is recorded; a finished game is only closed.
			previous.resign()
			previous.close()
		}
		localMatch = match
		emit(Event.MatchStarted(match))
		match.start()
		return CallResult.Success(match)
	}

	fun openSolo(gameId: String, parent: Screen? = currentScreen()): String? {
		val definition = MinigameCatalog.solo(gameId) ?: return "Unknown game: $gameId."
		Minecraft.getInstance().gui.setScreen(definition.createScreen(parent, this))
		return null
	}

	// ── Online: invites, lobbies, matches ────────────────────────────────────

	fun invite(target: String, gameId: String, options: JsonObject? = null, callback: (CallResult<Invite>) -> Unit = {}) {
		val problem = when {
			!MinigameProtocol.INVITABLE_NAME.matches(target) -> "Player names have 3-16 letters, digits or underscores."
			target.equals(ownName(), ignoreCase = true) -> "You cannot invite yourself."
			MinigameCatalog.versus(gameId) == null -> "Unknown game: $gameId."
			else -> onlineProblem()
		}
		if (problem != null) {
			callback(CallResult.Failure(problem))
			return
		}
		network.post("/invites", MinigameRequests.invite(target, gameId, options)) { result ->
			val mapped = result.map { it.objectOrNull("invite")?.let(MinigameProtocol::parseInvite) }
			if (mapped is CallResult.Success && mapped.value.pending) {
				outgoing[mapped.value.inviteId] = mapped.value
				emit(Event.StateChanged)
			}
			callback(mapped)
		}
	}

	fun acceptInvite(inviteId: String, callback: (CallResult<Unit>) -> Unit = {}) = respondToInvite(inviteId, true, callback)

	fun denyInvite(inviteId: String, callback: (CallResult<Unit>) -> Unit = {}) = respondToInvite(inviteId, false, callback)

	fun cancelInvite(inviteId: String, callback: (CallResult<Unit>) -> Unit = {}) {
		if (inviteId !in outgoing) {
			callback(CallResult.Failure("No pending invite has that id."))
			return
		}
		network.post("/invites/cancel", MinigameRequests.cancelInvite(inviteId)) { result ->
			if (result is CallResult.Success || result.isGone()) outgoing.remove(inviteId)?.let { emit(Event.InviteResolved(it.copy(status = Invite.STATUS_CANCELLED))) }
			emit(Event.StateChanged)
			callback(result.map { })
		}
	}

	fun createLobby(gameId: String, options: JsonObject? = null, callback: (CallResult<Lobby>) -> Unit = {}) {
		val problem = if (MinigameCatalog.versus(gameId) == null) "Unknown game: $gameId." else onlineProblem()
		if (problem != null) {
			callback(CallResult.Failure(problem))
			return
		}
		network.post("/lobbies", MinigameRequests.createLobby(gameId, options)) { result ->
			val mapped = result.map { it.objectOrNull("lobby")?.let(MinigameProtocol::parseLobby) }
			if (mapped is CallResult.Success) {
				lobby = mapped.value.takeIf(Lobby::open)
				emit(Event.StateChanged)
			}
			callback(mapped)
		}
	}

	/** [rawCode] is user input; it is trimmed and upper-cased. */
	fun joinLobby(rawCode: String, callback: (CallResult<MatchHandle>) -> Unit = {}) {
		val code = MinigameProtocol.normalizeLobbyCode(rawCode)
		val problem = if (code == null) "Lobby codes have 6 letters or digits." else onlineProblem()
		if (problem != null || code == null) {
			callback(CallResult.Failure(problem ?: "Invalid code."))
			return
		}
		userStartUntilMillis = System.currentTimeMillis() + MatchStartPolicy.USER_START_WINDOW_MILLIS
		network.post("/lobbies/join", MinigameRequests.lobbyCode(code)) { result ->
			// A failed join starts nothing: a match someone else starts meanwhile is announced, not opened over gameplay.
			if (result is CallResult.Failure) userStartUntilMillis = 0L
			val mapped = result.map { it.objectOrNull("match")?.let(MinigameProtocol::parseMatch) }
			callback(mapped.map { startOnlineMatch(it) })
		}
	}

	fun closeLobby(callback: (CallResult<Unit>) -> Unit = {}) {
		val current = lobby
		if (current == null) {
			callback(CallResult.Failure("You have no open lobby."))
			return
		}
		network.post("/lobbies/close", MinigameRequests.lobbyCode(current.code)) { result ->
			if ((result is CallResult.Success || result.isGone()) && lobby?.code == current.code) {
				lobby = null
				emit(Event.StateChanged)
			}
			callback(result.map { })
		}
	}

	/**
	 * `/xclipsen game leave`: resigns the running online match, else the running computer match. Returns a problem
	 * when there is nothing to resign; otherwise [onResult] gets the outcome (online: once the backend answered).
	 */
	fun leaveMatch(onResult: (CallResult<Unit>) -> Unit = {}): String? {
		val online = onlineMatch?.takeIf { it.snapshot.status == MatchStatus.ACTIVE }
		val local = localMatch?.takeIf { it.snapshot.status == MatchStatus.ACTIVE }
		when {
			online != null -> online.resign(onResult)
			local != null -> {
				local.resign()
				onResult(CallResult.Success(Unit))
			}
			else -> return "You are not in a running match."
		}
		return null
	}

	/** Stats of [playerName], or of this player when null. */
	fun fetchStats(playerName: String?, callback: (CallResult<PlayerStats>) -> Unit) {
		val problem = when {
			playerName != null && !MinigameProtocol.INVITABLE_NAME.matches(playerName) -> "Player names have 3-16 letters, digits or underscores."
			else -> onlineProblem()
		}
		if (problem != null) {
			callback(CallResult.Failure(problem))
			return
		}
		network.get("/stats", MinigameRequests.stats(playerName)) { result -> callback(result.map(MinigameProtocol::parseStats)) }
	}

	fun fetchLeaderboard(gameId: String, callback: (CallResult<Leaderboard>) -> Unit) {
		val problem = if (!MinigameProtocol.isGameId(gameId)) "Unknown game: $gameId." else onlineProblem()
		if (problem != null) {
			callback(CallResult.Failure(problem))
			return
		}
		network.get("/leaderboard", MinigameRequests.leaderboard(gameId)) { result -> callback(result.map(MinigameProtocol::parseLeaderboard)) }
	}

	/** Retries the connection now instead of waiting for the backoff. */
	fun reconnect() {
		network.reconnectNow()
	}

	fun statusLine(): String {
		val online = onlineMatch?.snapshot?.let { "${it.gameId}#${it.matchId?.take(8)} ${it.status} rev ${it.revision} round ${it.round}" } ?: "none"
		val local = localMatch?.snapshot?.let { "${it.gameId} ${it.difficulty} ${it.status}${if (it.thinking) " thinking" else ""}" } ?: "none"
		return "state=$connectionState${connectionDetail?.let { " ($it)" } ?: ""}, player=${player?.name ?: "-"}, " +
			"invites=in ${incoming.size}/out ${outgoing.size}, lobby=${lobby?.code ?: "none"}, online=$online, local=$local, " +
			"games=${MinigameCatalog.all.size}, away=${awayTracker.away}, aiQueue=${aiWorker.queuedTasks}, ${network.diagnostics()}"
	}

	// ── Internals ────────────────────────────────────────────────────────────

	private fun respondToInvite(inviteId: String, accept: Boolean, callback: (CallResult<Unit>) -> Unit) {
		val invite = incoming[inviteId]
		val problem = if (invite == null) "No pending invite has that id." else onlineProblem()
		if (problem != null) {
			callback(CallResult.Failure(problem))
			return
		}
		if (accept) userStartUntilMillis = System.currentTimeMillis() + MatchStartPolicy.USER_START_WINDOW_MILLIS
		network.post("/invites/respond", MinigameRequests.respondToInvite(inviteId, accept)) { result ->
			if (accept && result is CallResult.Failure) userStartUntilMillis = 0L
			if (result is CallResult.Success || result.isGone()) {
				incoming.remove(inviteId)?.let { removed ->
					emit(Event.InviteResolved(removed.copy(status = if (accept) Invite.STATUS_ACCEPTED else Invite.STATUS_DENIED)))
				}
				emit(Event.StateChanged)
			}
			if (result is CallResult.Success && accept) {
				result.value.objectOrNull("match")?.let(MinigameProtocol::parseMatch)?.let(::startOnlineMatch)
			}
			callback(result.map { })
		}
	}

	private fun <S : Any, A : Any> createLocalMatch(definition: VersusGameDefinition<S, A>, difficulty: Difficulty, options: JsonObject?): LocalMatch<S, A>? {
		val normalized = runCatching { definition.rules.normalizeOptions(options ?: definition.defaultOptions()) }.getOrNull() ?: return null
		val players = listOf(
			MatchPlayer(ownName(), MatchPlayer.KIND_MINECRAFT, true),
			MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true),
		)
		return LocalMatch(definition.id, definition.rules, definition.ai, difficulty, normalized, players, aiWorker, clientExecutor, localListener)
	}

	private fun startOnlineMatch(match: MatchData, kind: StartKind = StartKind.NEW): MatchHandle {
		val existing = onlineMatch
		if (existing != null && existing.matchId == match.matchId) {
			existing.accept(match)
			return existing
		}
		existing?.markCancelled("Another match started.")
		val handle = OnlineMatch(match, transport, network.clock, onlineListener)
		onlineMatch = handle
		lobby = null
		match.players.getOrNull(1 - match.yourSeat)?.name?.let { opponent ->
			if (mod.config().minigameProgress.addRecentOpponent(opponent)) progressDirty = true
		}
		emit(Event.MatchStarted(handle))
		emit(Event.StateChanged)
		presentStartedMatch(handle, kind)
		return handle
	}

	/**
	 * Shows a match (or the next round of a rematch) that just started, as [MatchStartPolicy] decides: the match
	 * screen opens over a minigame screen, over an idle menu without a world, or right after the player joined or
	 * accepted; during gameplay it is announced instead; without a world on a busy screen it waits ([pendingPresent]).
	 */
	private fun presentStartedMatch(handle: OnlineMatch, kind: StartKind = StartKind.NEW) {
		val screen = currentScreen()
		if ((screen as? MinigameUiScreen)?.showsMatch(handle) == true) return
		val inWorld = inWorld(Minecraft.getInstance())
		when (startAction(kind, screen, inWorld)) {
			MatchStartPolicy.Action.OPEN -> {
				userStartUntilMillis = 0L
				openMatch(handle, screen)
			}
			MatchStartPolicy.Action.ANNOUNCE -> announceStartedMatch(handle, kind, inWorld)
			MatchStartPolicy.Action.DEFER -> {
				pendingPresent = handle to kind
				showMatchToast(handle, kind, inWorld = false)
			}
		}
	}

	/** Presents a deferred match start once a world is loaded or an idle menu is open; drops it once it is over. */
	private fun presentPending() {
		val (handle, kind) = pendingPresent ?: return
		if (onlineMatch !== handle || handle.snapshot.status != MatchStatus.ACTIVE) {
			pendingPresent = null
			return
		}
		if (startAction(kind, currentScreen(), inWorld(Minecraft.getInstance())) == MatchStartPolicy.Action.DEFER) return
		pendingPresent = null
		presentStartedMatch(handle, kind)
	}

	private fun startAction(kind: StartKind, screen: Screen?, inWorld: Boolean): MatchStartPolicy.Action {
		val screenKind = screenKind(screen)
		if (kind == StartKind.REMATCH_AFTER_LEAVE) {
			// The player just left this match: follow the server, but do not pull them back into it.
			return if (inWorld || screenKind == MatchStartPolicy.ScreenKind.MINIGAME) MatchStartPolicy.Action.ANNOUNCE else MatchStartPolicy.Action.DEFER
		}
		return MatchStartPolicy.decide(screenKind, inWorld, userStarted = kind == StartKind.NEW && System.currentTimeMillis() <= userStartUntilMillis)
	}

	/** Chat line with `[Open]`, the hub's status line, a sound and a toast; the screen stays as it is. */
	private fun announceStartedMatch(handle: OnlineMatch, kind: StartKind, inWorld: Boolean) {
		val snapshot = handle.snapshot
		val opponent = snapshot.opponent?.name ?: "your opponent"
		val game = MinigameCatalog.displayName(snapshot.gameId)
		val started = when (kind) {
			StartKind.NEW -> "Your $game match against $opponent started."
			StartKind.REMATCH -> "$opponent accepted the rematch: $game round ${snapshot.round} started."
			StartKind.REMATCH_AFTER_LEAVE -> "$opponent accepted the rematch just as you left: $game round ${snapshot.round} started."
		}
		val text = if (snapshot.isMyTurn) "$started It is your turn." else started
		MinigameSounds.play(if (snapshot.isMyTurn) MinigameSounds.Cue.TURN else MinigameSounds.Cue.INVITE)
		if (currentScreen() is MinigameUiScreen) emit(Event.Notice(text, false))
		chat(
			Component.literal("$text ").withStyle(ChatFormatting.WHITE)
				.append(commandButton("[Open]", ChatFormatting.YELLOW, "/xclipsen game", "Open the match")),
		)
		// Without a world the chat line cannot show, so the toast is the only notice there.
		if (inviteToastsEnabled() || !inWorld) showMatchToast(handle, kind, inWorld)
	}

	private fun showMatchToast(handle: OnlineMatch, kind: StartKind, inWorld: Boolean) {
		val snapshot = handle.snapshot
		val matchId = snapshot.matchId ?: return
		val opponent = snapshot.opponent?.name ?: "Your opponent"
		val game = MinigameCatalog.displayName(snapshot.gameId)
		val title = if (kind == StartKind.NEW) "$game vs $opponent started" else "$opponent accepted the rematch"
		val state = if (snapshot.isMyTurn) "Your turn" else if (kind == StartKind.NEW) "Match started" else "Round ${snapshot.round}"
		val detail = if (inWorld) "$state · /xclipsen game" else "$state · join a world to play"
		InviteToast.showMatch("start:$matchId", snapshot.gameId, title, detail, snapshot.turnDeadlineMillis, snapshot.turnDurationMillis) {
			onlineMatch === handle && handle.snapshot.matchId == matchId && handle.snapshot.status == MatchStatus.ACTIVE &&
				(currentScreen() as? MinigameUiScreen)?.showsMatch(handle) != true
		}
	}

	private fun applySnapshot(snapshot: ServerSnapshot) {
		snapshot.player?.let { player = it }
		replaceInvites(incoming, snapshot.incoming)
		replaceInvites(outgoing, snapshot.outgoing)
		lobby = snapshot.lobby?.takeIf(Lobby::open)
		val match = snapshot.match
		val current = onlineMatch
		when {
			match == null -> current?.markCancelled("The match is no longer available on the server.")
			current != null && current.matchId == match.matchId -> current.accept(match)
			match.status == MatchStatus.ACTIVE && match.matchId !in closedMatchIds -> startOnlineMatch(match)
		}
		emit(Event.StateChanged)
	}

	private fun replaceInvites(target: MutableMap<String, Invite>, invites: List<Invite>) {
		target.clear()
		val now = System.currentTimeMillis()
		invites.filter { it.pending && network.clock.toLocal(it.expiresAt) > now }.forEach { target[it.inviteId] = it }
	}

	private fun handleEvent(event: ServerEvent) {
		when (event) {
			is ServerEvent.InviteReceived -> onInviteReceived(event.invite)
			is ServerEvent.InviteUpdated -> onInviteUpdated(event.invite)
			is ServerEvent.MatchStarted -> startOnlineMatch(event.match)
			is ServerEvent.MatchUpdated -> onMatchData(event.match)
			is ServerEvent.MatchEnded -> onMatchData(event.match)
			is ServerEvent.MatchClosed -> onlineMatch?.takeIf { it.matchId == event.matchId }?.closedBy(event.seat, event.expired)
			is ServerEvent.ActionRejected -> onlineMatch?.takeIf { it.matchId == event.matchId }?.rejectAction(event.requestId, event.error, event.match)
			is ServerEvent.PresenceChanged -> onlineMatch?.takeIf { it.matchId == event.matchId }?.presenceChanged(event.seat, event.online, event.reconnectDeadline)
			is ServerEvent.LobbyUpdated -> onLobbyUpdated(event.lobby)
			is ServerEvent.RematchStarted -> onRematchStarted(event)
		}
	}

	private fun onRematchStarted(event: ServerEvent.RematchStarted) {
		val current = onlineMatch
		when {
			// The voter left the match screen meanwhile: the next round must still reach them.
			current != null && current.startNextRound(event.previousMatchId, event.match) -> presentStartedMatch(current, StartKind.REMATCH)
			// The opponent accepted just as the player left: the server seats them in the new round, so the client
			// follows it (a later update would start it anyway), but announces it instead of reopening the match.
			current == null && event.previousMatchId in closedMatchIds -> startOnlineMatch(event.match, StartKind.REMATCH_AFTER_LEAVE)
			else -> startOnlineMatch(event.match)
		}
	}

	private fun onMatchData(match: MatchData) {
		val current = onlineMatch
		if (current != null && current.matchId == match.matchId) current.accept(match)
		else if (match.status == MatchStatus.ACTIVE && match.matchId !in closedMatchIds) startOnlineMatch(match)
	}

	private fun onInviteReceived(invite: Invite) {
		if (!invite.pending || invite.inviteId in incoming) return
		incoming[invite.inviteId] = invite
		emit(Event.InviteReceived(invite))
		emit(Event.StateChanged)
		MinigameSounds.play(MinigameSounds.Cue.INVITE)
		if (inviteToastsEnabled()) InviteToast.show(this, invite)
		chat(
			Component.literal("${invite.from.name}${if (invite.from.kind == MatchPlayer.KIND_WEB) " (web)" else ""} challenged you to ${MinigameCatalog.displayName(invite.gameId)}. ")
				.withStyle(ChatFormatting.WHITE)
				.append(commandButton("[Accept]", ChatFormatting.GREEN, "/xclipsen game accept ${invite.inviteId}", "Accept and start the match"))
				.append(Component.literal(" "))
				.append(commandButton("[Deny]", ChatFormatting.RED, "/xclipsen game deny ${invite.inviteId}", "Decline the invite")),
		)
	}

	private fun onInviteUpdated(invite: Invite) {
		if (invite.pending) {
			if (invite.inviteId in incoming) incoming[invite.inviteId] = invite
			if (invite.inviteId in outgoing) outgoing[invite.inviteId] = invite
			emit(Event.StateChanged)
			return
		}
		val wasOutgoing = outgoing.remove(invite.inviteId) != null
		val wasIncoming = incoming.remove(invite.inviteId) != null
		if (!wasOutgoing && !wasIncoming) return
		emit(Event.InviteResolved(invite))
		emit(Event.StateChanged)
		val game = MinigameCatalog.displayName(invite.gameId)
		val message = when {
			wasOutgoing && invite.status == Invite.STATUS_DENIED -> "${invite.to.name} declined your $game invite."
			wasOutgoing && invite.status == Invite.STATUS_EXPIRED -> outgoingExpiredMessage(invite)
			wasIncoming && invite.status == Invite.STATUS_CANCELLED -> "${invite.from.name} withdrew the $game invite."
			else -> null
		}
		message?.let { notify(it) }
	}

	private fun onLobbyUpdated(update: Lobby) {
		val next = Lobby.afterUpdate(lobby, update)
		if (next == lobby) return
		lobby = next
		emit(Event.StateChanged)
	}

	private fun onOnlineMatchFinished(snapshot: MatchSnapshot) {
		if (currentScreen() is MinigameUiScreen) return
		val outcome = snapshot.myOutcome ?: return
		val opponent = snapshot.opponent?.name ?: "your opponent"
		val game = MinigameCatalog.displayName(snapshot.gameId)
		val reason = snapshot.result?.reason
		val text = when (outcome) {
			SeatOutcome.WON -> "You won against $opponent in $game${if (reason == MatchResult.REASON_RESIGN) " ($opponent resigned)" else if (reason == MatchResult.REASON_TIMEOUT) " (time ran out)" else if (reason == MatchResult.REASON_DISCONNECT) " ($opponent disconnected)" else ""}."
			SeatOutcome.LOST -> "You lost against $opponent in $game${if (reason == MatchResult.REASON_TIMEOUT) " (time ran out)" else ""}."
			SeatOutcome.DRAW -> "Your $game match against $opponent ended in a draw."
		}
		MinigameSounds.play(MinigameSounds.forOutcome(outcome))
		chat(Component.literal(text).withStyle(ChatFormatting.WHITE).append(Component.literal(" ")).append(commandButton("[Open]", ChatFormatting.YELLOW, "/xclipsen game", "Open the match")))
		// Without a world the chat line cannot show (the match ran on while the player was on the title screen).
		if (!inWorld(Minecraft.getInstance())) {
			snapshot.matchId?.let { matchId -> InviteToast.showMatch("result:$matchId", snapshot.gameId, text, "Open it with /xclipsen game in a world", null, null) { true } }
		}
	}

	/**
	 * Drops invites whose expiry passed. Outgoing ones get [InviteExpiry.OUTGOING_GRACE_MILLIS], so the backend's own
	 * answer normally decides the message; when it never comes (e.g. offline) the sweep tells the inviter itself.
	 */
	private fun sweepExpiredInvites(now: Long) {
		val expiredIncoming = incoming.values.filter { InviteExpiry.isExpired(network.clock.toLocal(it.expiresAt), outgoing = false, nowMillis = now) }
		val expiredOutgoing = outgoing.values.filter { InviteExpiry.isExpired(network.clock.toLocal(it.expiresAt), outgoing = true, nowMillis = now) }
		if (expiredIncoming.isEmpty() && expiredOutgoing.isEmpty()) return
		expiredIncoming.forEach { invite ->
			incoming.remove(invite.inviteId)
			emit(Event.InviteResolved(invite.copy(status = Invite.STATUS_EXPIRED)))
		}
		expiredOutgoing.forEach { invite ->
			outgoing.remove(invite.inviteId)
			emit(Event.InviteResolved(invite.copy(status = Invite.STATUS_EXPIRED)))
		}
		emit(Event.StateChanged)
		expiredOutgoing.forEach { notify(outgoingExpiredMessage(it)) }
	}

	private fun outgoingExpiredMessage(invite: Invite): String = "Your ${MinigameCatalog.displayName(invite.gameId)} invite to ${invite.to.name} expired."

	private fun applyConnectionConfig() {
		val config = mod.config()
		val credential = mod.modBackendCredential()
		credentialPresent = !credential.isNullOrBlank()
		val wanted = config.minigamesOnline && credential != null && credentialPresent
		// Away (no world loaded for a while): offline, so the backend closes the lobby and ends pending invites.
		val endpoint = if (wanted && credential != null && !awayTracker.away) {
			MinigameNetwork.Endpoint(activeModBackendBaseUrl(config) + MinigameProtocol.API_PATH, credential, modVersion())
		} else {
			null
		}
		if (endpoint == null && networkState != MinigameNetwork.State.STOPPED) {
			clearOnlineState(dropMatch = false)
			// A running match keeps the away tracker online, so this only leaves one when online play was turned off.
			leaveRunningMatch(turnedOff = !config.minigamesOnline)
			networkState = MinigameNetwork.State.STOPPED
			connectionDetail = null
			retryAtMillis = null
		}
		network.configure(endpoint)
		updateConnectionState()
	}

	/**
	 * Online play stopped during a running match: without a connection the backend forfeits it after its grace
	 * period. The match is marked cancelled here (no zombie ACTIVE match that `/xclipsen game` keeps reopening and
	 * that can neither be played nor resigned) and the player is told; coming back online in time resumes it.
	 * With [credentialRejected] the backend refused the mod credential (revoked, expired or unlinked): it has
	 * already ended this player's session and resigned the match, so there is nothing to come back to.
	 */
	private fun leaveRunningMatch(turnedOff: Boolean, credentialRejected: Boolean = false) {
		val match = onlineMatch?.takeIf { it.snapshot.status == MatchStatus.ACTIVE } ?: return
		val snapshot = match.snapshot
		val game = MinigameCatalog.displayName(snapshot.gameId)
		val opponent = snapshot.opponent?.name ?: "your opponent"
		val cause = if (turnedOff) "Online minigames were turned off" else "Online play stopped"
		val message = if (credentialRejected) {
			"Your account link is no longer accepted, so your $game match against $opponent ended. Use /xclipsen link to play online again."
		} else {
			"$cause, so you left your $game match against $opponent. It counts as a loss unless you come back online right away."
		}
		pendingPresent = null
		match.markCancelled(message)
		notify(message, error = true)
	}

	private fun clearOnlineState(dropMatch: Boolean) {
		val resolved = incoming.values + outgoing.values
		incoming.clear()
		outgoing.clear()
		lobby = null
		player = null
		resolved.forEach { emit(Event.InviteResolved(it.copy(status = Invite.STATUS_CANCELLED))) }
		if (dropMatch) {
			onlineMatch?.let { match ->
				onlineMatch = null
				emit(Event.MatchClosed(match))
			}
		}
		emit(Event.StateChanged)
	}

	private fun updateConnectionState() {
		val next = when {
			!mod.config().minigamesOnline -> ConnectionState.DISABLED
			!credentialPresent || networkState == MinigameNetwork.State.REJECTED -> ConnectionState.NOT_LINKED
			networkState == MinigameNetwork.State.ONLINE -> ConnectionState.ONLINE
			networkState == MinigameNetwork.State.OFFLINE -> ConnectionState.OFFLINE
			else -> ConnectionState.CONNECTING
		}
		if (next != connectionState) {
			connectionState = next
			emit(Event.StateChanged)
		}
	}

	/** Why online actions cannot work right now, or null when they may (they still fail cleanly when offline). */
	fun onlineProblem(): String? = when (connectionState) {
		ConnectionState.DISABLED -> "Online minigames are off. Enable the Minigames module in the ClickGUI (MISC)."
		ConnectionState.NOT_LINKED -> connectionDetail ?: "Link your account with /xclipsen link to play online."
		else -> null
	}

	private fun saveProgressAsync() {
		val bridge = mod
		val profileId = bridge.activePlayerProfileId() ?: return
		val snapshot = bridge.config().minigameProgress.copy()
		try {
			progressSaver.execute {
				try {
					bridge.persistMinigameProgress(profileId, snapshot)
				} catch (exception: Exception) {
					LOGGER.error("Failed to save minigame progress", exception)
					clientExecutor.execute { if (bridge.activePlayerProfileId() == profileId) progressDirty = true }
				}
			}
			progressDirty = false
		} catch (_: RejectedExecutionException) {
			// A save is still running; keep the dirty flag and retry on a later tick.
		}
	}

	private fun saveProgressNow() {
		val profileId = mod.activePlayerProfileId() ?: return
		try {
			mod.persistMinigameProgress(profileId, mod.config().minigameProgress.copy())
			progressDirty = false
		} catch (exception: Exception) {
			LOGGER.error("Failed to save minigame progress on shutdown", exception)
		}
	}

	private fun emit(event: Event) {
		for (listener in listeners) {
			try {
				listener.onMinigameEvent(event)
			} catch (exception: RuntimeException) {
				LOGGER.error("Minigame listener failed for {}", event::class.simpleName, exception)
			}
		}
	}

	/** Shows [message] inline in an open minigame screen (via [Event.Notice]) and in chat otherwise. */
	private fun notify(message: String, error: Boolean = false) {
		emit(Event.Notice(message, error))
		if (currentScreen() !is MinigameUiScreen) {
			chat(Component.literal(message).withStyle(if (error) ChatFormatting.RED else ChatFormatting.WHITE))
		}
	}

	private fun chat(content: Component) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("[Minigames] ").withStyle(ChatFormatting.GOLD).append(content))
	}

	private fun commandButton(label: String, color: ChatFormatting, command: String, hover: String): MutableComponent =
		Component.literal(label).withStyle { style ->
			style.withColor(color)
				.withClickEvent(ClickEvent.RunCommand(command))
				.withHoverEvent(HoverEvent.ShowText(Component.literal(hover)))
		}

	private fun currentScreen(): Screen? = Minecraft.getInstance().gui.screen()

	private fun inWorld(client: Minecraft): Boolean = client.level != null && client.player != null

	private fun screenKind(screen: Screen?): MatchStartPolicy.ScreenKind = when (screen) {
		null -> MatchStartPolicy.ScreenKind.NONE
		is MinigameUiScreen -> MatchStartPolicy.ScreenKind.MINIGAME
		is TitleScreen, is JoinMultiplayerScreen -> MatchStartPolicy.ScreenKind.IDLE_MENU
		else -> MatchStartPolicy.ScreenKind.OTHER
	}

	/** Why a match is presented: it started, the voter's rematch began, or the opponent accepted as the player left. */
	private enum class StartKind { NEW, REMATCH, REMATCH_AFTER_LEAVE }

	/** The backend accepts up to 32 characters of `A-Z a-z 0-9 . _ + -` as client version. */
	private fun modVersion(): String = FabricLoader.getInstance().getModContainer(MOD_ID)
		.map { container -> container.metadata.version.friendlyString.filter { it.isLetterOrDigit() && it.code < 128 || it in "._+-" }.take(32) }
		.orElse("")
		.ifEmpty { "unknown" }

	/** The invite or lobby no longer exists or was resolved on the backend (not e.g. `already_in_match`, where it stays pending). */
	private fun CallResult<*>.isGone(): Boolean = this is CallResult.Failure && (status == 404 || status == 410 || code in GONE_CODES)

	private fun JsonObject.objectOrNull(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject

	private val transport = object : OnlineMatch.Transport {
		override fun sendAction(matchId: String, requestId: String, expectedRevision: Long, action: JsonObject, callback: (CallResult<MatchData>) -> Unit) =
			network.post("/matches/action", MinigameRequests.action(matchId, requestId, expectedRevision, action)) { callback(it.toMatch()) }

		override fun resign(matchId: String, callback: (CallResult<MatchData>) -> Unit) =
			network.post("/matches/resign", MinigameRequests.match(matchId)) { callback(it.toMatch()) }

		override fun rematch(matchId: String, callback: (CallResult<MatchData>) -> Unit) =
			network.post("/matches/rematch", MinigameRequests.match(matchId)) { callback(it.toMatch()) }

		override fun close(matchId: String, callback: (CallResult<Unit>) -> Unit) =
			network.post("/matches/close", MinigameRequests.match(matchId)) { callback(it.map { }) }

		private fun CallResult<JsonObject>.toMatch(): CallResult<MatchData> = map { it.objectOrNull("match")?.let(MinigameProtocol::parseMatch) }
	}

	private val onlineListener = object : OnlineMatch.Listener {
		override fun onChanged(match: OnlineMatch, previous: MatchSnapshot, current: MatchSnapshot) {
			if (onlineMatch !== match) return
			emit(Event.MatchChanged(match, previous, current))
			if (previous.status == MatchStatus.ACTIVE && current.status == MatchStatus.FINISHED && previous.matchId == current.matchId) {
				onOnlineMatchFinished(current)
			}
		}

		override fun onClosed(match: OnlineMatch) {
			if (onlineMatch !== match) return
			onlineMatch = null
			closedMatchIds.addLast(match.matchId)
			if (closedMatchIds.size > CLOSED_MATCH_MEMORY) closedMatchIds.removeFirst()
			emit(Event.MatchClosed(match))
		}
	}

	private val localListener = object : LocalMatch.Listener {
		override fun onChanged(match: LocalMatch<*, *>, previous: MatchSnapshot, current: MatchSnapshot) {
			if (localMatch === match) emit(Event.MatchChanged(match, previous, current))
		}

		override fun onFinished(match: LocalMatch<*, *>, result: MatchResult) {
			if (localMatch !== match) return
			val recorded = mod.config().minigameProgress.recordComputerResult(
				match.gameId,
				match.difficulty,
				result.outcomeFor(LocalMatch.HUMAN_SEAT),
				System.currentTimeMillis(),
			)
			if (recorded) progressDirty = true
		}

		override fun onClosed(match: LocalMatch<*, *>) {
			if (localMatch !== match) return
			localMatch = null
			emit(Event.MatchClosed(match))
		}
	}

	private inner class NetworkEvents : MinigameNetwork.Listener {
		override fun onStateChanged(state: MinigameNetwork.State, detail: String?, retryAtMillis: Long?) {
			networkState = state
			connectionDetail = detail
			this@MinigameController.retryAtMillis = retryAtMillis
			// The backend ends a session whose credential was revoked or unlinked (resigning its match) and then
			// rejects the credential; polling stops, so no event would ever end the match here.
			if (state == MinigameNetwork.State.REJECTED) leaveRunningMatch(turnedOff = false, credentialRejected = true)
			updateConnectionState()
			emit(Event.StateChanged)
		}

		override fun onSession(session: SessionInfo) {
			if (player?.let { it.id != session.player.id } == true) clearOnlineState(dropMatch = true)
			player = session.player
			applySnapshot(session.snapshot ?: ServerSnapshot(session.player, null, emptyList(), emptyList(), null, null))
		}

		override fun onResync(snapshot: ServerSnapshot) {
			applySnapshot(snapshot)
		}

		override fun onEvents(events: List<EventEnvelope>) {
			for (envelope in events) {
				val event = MinigameProtocol.parseEvent(envelope)
				if (event == null) {
					LOGGER.debug("Ignoring minigame event {} of type {}", envelope.id, envelope.type)
					continue
				}
				handleEvent(event)
			}
		}
	}

	companion object {
		private val LOGGER = LoggerFactory.getLogger("xclipsen_minigames")
		private const val MOD_ID = "xclipsen_mod"
		private const val INVITE_SWEEP_INTERVAL_MILLIS = 1_000L
		private const val CLOSED_MATCH_MEMORY = 8
		private val GONE_CODES = setOf("invite_not_pending", "target_offline", "target_busy", "lobby_closed")

		/** Lower-case game id from user input, or null. */
		fun normalizeGameId(raw: String): String? = raw.trim().lowercase(Locale.ROOT).takeIf(MinigameProtocol::isGameId)
	}
}
