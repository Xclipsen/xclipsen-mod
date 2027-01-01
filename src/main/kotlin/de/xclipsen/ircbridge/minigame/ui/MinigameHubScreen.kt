package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.XclipsenIcon
import de.xclipsen.ircbridge.XclipsenMenuTab
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.CallResult
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameController.ConnectionState
import de.xclipsen.ircbridge.minigame.client.MinigameDefinition
import de.xclipsen.ircbridge.minigame.client.MinigameProtocol
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import de.xclipsen.ircbridge.minigame.client.PlayerStats
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.settings.SettingGroupBuilder
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import java.util.Locale

/** Hub choices that survive closing and reopening the hub during one game session. */
internal object HubSession {
	var selectedGameId: String? = null
	var difficulty: Difficulty = Difficulty.NORMAL
	val optionIndexes = HashMap<String, IntArray>()
}

/**
 * The Minigame Hub on the Nebula sub-screen base: the games on the left, the selected game's form on the right. A
 * versus game has the tabs Game (rules, difficulty, options, Play or Resume and the record against the computer) and
 * Online (connection, invite by name, recent opponents, the outgoing invite, lobby codes and online stats); a solo
 * game shows its rules, Play and its best results. The footer opens the invites and continues a running match, whose
 * summary stands in the status line.
 *
 * Texts that change over time are derived once a second and on controller events, never per frame; the form's notes
 * and per-frame enabled checks read those cached values. Network calls run through the controller's executors.
 */
class MinigameHubScreen(
	parent: Screen?,
	private val controller: MinigameController,
	initialGameId: String?,
	initialNotice: String? = null,
) : XclipsenNebulaSubScreen(parent, controller.mod, ConfigSection.MINIGAMES, "Minigame Hub", menuTab = XclipsenMenuTab.GAMES), MinigameUiScreen {
	private val listener = MinigameController.Listener(::onEvent)
	private val items: List<XclipsenNebulaList.Item> = MinigameCatalog.all.map { game ->
		XclipsenNebulaList.Item(game).apply {
			title = game.displayName
			subtitle = game.tagline
			itemIcon = game.icon()
			keywords = if (game.solo) "solo" else "versus"
		}
	}

	private var game: MinigameDefinition? = null
	/** The game and the running computer game the form was built for; another pair rebuilds it. */
	private var formKey = ""

	// Derived texts; a note returns the same instance until its text changes.
	private val rules = WrappedNotes(RULE_SLOTS)
	private val onlineHint = WrappedNotes(HINT_SLOTS)
	private var onlineHintSource: List<String> = emptyList()
	private var recordText = ""
	private var bestText = ""
	private var connectionText = ""
	private var outgoingText: String? = null
	private var lobbyCode = ""
	private var lobbyStamp = 0L
	private var lobbyText: String? = null
	private var statsLine: String? = null

	// State the form's conditions read (enabled checks run per frame, so they only read these fields).
	private var connection = ConnectionState.DISABLED
	private var online = false
	private var canGoOnline = false
	private var lobbyOpen = false
	private var hasRecent = false
	private var resumable: MatchHandle? = null
	private var inviteName = ""
	private var nameValid = false
	private var codeInput = ""
	private var codeValid = false
	private var inviteBusy = false
	private var lobbyBusy = false
	private var joinBusy = false
	/** The outgoing invite whose Cancel request is in flight. */
	private var cancellingInviteId: String? = null
	/** Text fields show values the hub replaced (a sent invite, a picked opponent); recreate them on the next tick. */
	private var reloadFields = false

	private var banner: MatchHandle? = null
	private var shownInviteCount = -1
	private var noticeAt = 0L
	private var lastRefreshSecond = -1L
	private var statsRequested = false
	private var statsLoading = false
	/** Between added and removed: only a shown hub listens and asks for stats. */
	private var attached = false
	private var onlineStats: PlayerStats? = null

	private val invitesAction = FooterAction(
		"Invites",
		icon = XclipsenIcon.SOCIAL,
		tooltip = "Pending invites from and to other players.",
		selected = { controller.incomingInviteCount() > 0 },
	) { openInvites() }
	private val continueAction = FooterAction(
		"Continue",
		style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
		tooltip = "Open the running match.",
		visible = { banner != null },
	) { continueMatch() }

	init {
		list.setItems(items)
		val initial = initialGameId?.takeIf { MinigameCatalog.find(it) != null }
			?: HubSession.selectedGameId?.takeIf { MinigameCatalog.find(it) != null }
			?: MinigameCatalog.all.firstOrNull()?.id
		items.firstOrNull { (it.key as MinigameDefinition).id == initial }?.let { selectItem(it, open = false) }
		if (initialNotice != null) notice(initialNotice, error = false)
	}

	/** Selects [gameId] in the list and its form (used when returning from a match). */
	fun select(gameId: String) {
		val item = items.firstOrNull { (it.key as MinigameDefinition).id == gameId } ?: return
		selectItem(item, open = false)
		list.ensureSelectedVisible()
	}

	fun showNotice(message: String) = notice(message, error = false)

	// region Sub-screen hooks

	override fun footerActions(): List<FooterAction> = listOf(invitesAction, continueAction)

	override fun listCaption(): String = "Games"

	override fun emptyDetailText(): String = "Select a game on the left."

	override fun save(closing: Boolean): Boolean = true

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		val next = item?.key as? MinigameDefinition
		game = next
		HubSession.selectedGameId = next?.id
		formKey = ""
		refresh()
	}

	override fun onFormValueChanged() {
		refreshTexts(XclipsenMotion.now())
	}

	// endregion

	// region Screen

	override fun added() {
		super.added()
		controller.addListener(listener)
		attached = true
		statsRequested = false
		refresh()
	}

	override fun removed() {
		controller.removeListener(listener)
		attached = false
		super.removed()
	}

	override fun tick() {
		super.tick()
		if (reloadFields) {
			reloadFields = false
			panel.reload()
		}
		if (XclipsenMotion.now() / 1000L != lastRefreshSecond) refresh()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		// Rules and hints wrap to the form's width; this only allocates when the text or the width changed.
		val width = panel.rowWidth() - NOTE_INSET
		val current = game
		var changed = current != null && rules.update(font, current.ruleLines, width)
		changed = onlineHint.update(font, onlineHintSource, width) || changed
		if (changed) panel.onValueChanged()
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	// endregion

	// region State

	private fun onEvent(event: MinigameController.Event) {
		when (event) {
			is MinigameController.Event.InviteReceived -> notice(
				"${event.invite.from.name} challenged you to ${MinigameCatalog.displayName(event.invite.gameId)}. Open Invites to answer.",
				error = false,
			)
			is MinigameController.Event.Notice -> notice(event.message, event.error)
			else -> Unit
		}
		refresh()
	}

	private fun notice(message: String, error: Boolean) {
		setStatus(message, error)
		noticeAt = XclipsenMotion.now()
	}

	/** Derives every time- and state-dependent text and state, rebuilds the form when needed and re-checks its rows. */
	private fun refresh() {
		val now = XclipsenMotion.now()
		lastRefreshSecond = now / 1000L
		if (attached && controller.isOnline() && !statsRequested) requestStats()
		if (noticeAt > 0L && now - noticeAt > STATUS_MILLIS) {
			noticeAt = 0L
			if (!statusIsPrompt()) clearStatus()
		}
		setSubtitle(controller.connectionSummary(now))
		val invites = controller.incomingInviteCount()
		if (invites != shownInviteCount) {
			shownInviteCount = invites
			invitesAction.label = if (invites > 0) "Invites ($invites)" else "Invites"
		}
		banner = bannerMatch()
		setIdleStatus(banner?.let { MatchPresentation.summary(MinigameCatalog.displayName(it.snapshot.gameId), it.snapshot, now) }.orEmpty(), false)
		refreshMarkers()

		val current = game
		val running = controller.localMatch?.takeIf { it.snapshot.status == MatchStatus.ACTIVE }
		resumable = running?.takeIf { it.gameId == current?.id }
		val key = "${current?.id}|${running?.gameId}"
		if (key != formKey) {
			formKey = key
			panel.setForm(current?.let { buildForm(it, running) }, keepState = true)
		}
		refreshTexts(now)
		panel.onValueChanged()
	}

	/** The connection, invite, lobby and record texts of the selected game. */
	private fun refreshTexts(now: Long) {
		connection = controller.connectionState
		online = connection == ConnectionState.ONLINE
		canGoOnline = connection != ConnectionState.DISABLED && connection != ConnectionState.NOT_LINKED
		hasRecent = controller.recentOpponents().isNotEmpty()
		connectionText = when (connection) {
			ConnectionState.ONLINE -> "Status: online"
			ConnectionState.CONNECTING -> "Status: connecting…"
			ConnectionState.OFFLINE -> "Status: offline"
			ConnectionState.NOT_LINKED -> "Status: not signed in"
			ConnectionState.DISABLED -> "Status: off"
		}
		val hint = when (connection) {
			ConnectionState.DISABLED -> DISABLED_HINT
			ConnectionState.NOT_LINKED -> controller.onlineProblem() ?: SIGNING_IN_HINT
			ConnectionState.ONLINE -> null
			else -> controller.connectionSummary(now)
		}
		if (hint != onlineHintSource.firstOrNull()) onlineHintSource = hint?.let(::listOf) ?: emptyList()

		val current = game
		if (current is VersusGameDefinition<*, *>) {
			recordText = computerRecordText(current)
			statsLine = statsText(current.id)
		} else if (current is SoloGameDefinition) {
			bestText = current.bestSummary(controller) ?: "No best result yet."
		}

		val invite = controller.outgoingInvites().lastOrNull()
		outgoingText = invite?.let {
			val seconds = ((controller.localTime(it.expiresAt) - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
			val other = if (it.gameId == current?.id) "" else " (${MinigameCatalog.displayName(it.gameId)})"
			"Waiting for ${it.to.name}$other · $seconds s"
		}

		val lobby = controller.lobby
		lobbyOpen = lobby != null
		if (lobby != null) {
			if (lobby.code != lobbyCode) {
				lobbyCode = lobby.code
				lobbyStamp++
			}
			val minutes = ((controller.localTime(lobby.expiresAt) - System.currentTimeMillis()).coerceAtLeast(0L) + 59_999L) / 60_000L
			val other = if (lobby.gameId == current?.id) "" else "${MinigameCatalog.displayName(lobby.gameId)} · "
			lobbyText = "${other}Click to copy; the match starts when someone joins · $minutes min left"
		} else {
			lobbyText = null
		}
	}

	/** The running mark on each game's row. */
	private fun refreshMarkers() {
		var changed = false
		for (item in items) {
			val game = item.key as MinigameDefinition
			val running = isRunning(game.id)
			val marker = when {
				running -> RUNNING_MARKER
				game.solo -> SOLO_MARKER
				else -> ""
			}
			if (item.marker !== marker) {
				item.marker = marker
				item.markerColor = if (running) XclipsenUiTokens.NEBULA_SUCCESS else XclipsenUiTokens.NEBULA_TEXT_DISABLED
				changed = true
			}
		}
		if (changed) list.invalidateText()
	}

	private fun requestStats() {
		statsRequested = true
		statsLoading = true
		controller.fetchStats(null) { result ->
			statsLoading = false
			if (result is CallResult.Success) onlineStats = result.value
			refresh()
		}
	}

	private fun isRunning(gameId: String): Boolean =
		controller.onlineMatch?.snapshot?.let { it.gameId == gameId && it.status == MatchStatus.ACTIVE } == true ||
			controller.localMatch?.snapshot?.let { it.gameId == gameId && it.status == MatchStatus.ACTIVE } == true

	/** The match Continue opens: a running match, or a finished online match still open for a rematch. */
	private fun bannerMatch(): MatchHandle? {
		val match = controller.currentMatch() ?: return null
		val snapshot = match.snapshot
		return match.takeIf { snapshot.status == MatchStatus.ACTIVE || (snapshot.mode == MatchMode.ONLINE && snapshot.status == MatchStatus.FINISHED && !snapshot.opponentLeft) }
	}

	// endregion

	// region Form

	private fun buildForm(game: MinigameDefinition, running: MatchHandle?): SettingsForm = when (game) {
		is VersusGameDefinition<*, *> -> versusForm(game, running)
		else -> settingsForm {
			// One untitled group: a solo game has no tabs, so a group title would only repeat the list.
			group {
				ruleNotes()
				button("Play", description = "Start ${game.displayName}.") { openSolo(game.id) }
				note({ bestText })
			}
		}
	}

	private fun versusForm(game: VersusGameDefinition<*, *>, running: MatchHandle?): SettingsForm = settingsForm {
		group("Game") {
			ruleNotes()
			dropdown(
				"Difficulty", Difficulty.entries, { it.label }, { HubSession.difficulty }, { _, value -> HubSession.difficulty = value },
				description = DIFFICULTY_DESCRIPTION,
			)
			game.optionChoices().forEachIndexed { choiceIndex, choice ->
				dropdown(
					choice.label, choice.values.indices.toList(), { choice.values[it].label },
					{ optionIndexes(game)[choiceIndex] }, { _, index -> optionIndexes(game)[choiceIndex] = index },
				)
			}
			note({ recordText })
			button("Resume", description = "Back to your running game against the computer.", visibleWhen = { resumable != null }) { resume() }
			// Starting another game resigns the running one (a loss), so Play asks first, like Resign.
			val other = running?.takeIf { it.snapshot.gameId != game.id }
			if (other != null) {
				button(
					"Play", description = "Start a game against the computer.", visibleWhen = { resumable == null },
					confirmLabel = "Confirm?",
					confirmPrompt = "Your ${MinigameCatalog.displayName(other.snapshot.gameId)} game is still running. Press Play again to resign it (a loss) and start ${game.displayName}.",
					confirmGuardMillis = MatchPresentation.RESIGN_MIN_GAP_MILLIS,
					confirmTimeoutMillis = MatchPresentation.RESIGN_CONFIRM_MILLIS,
				) { startComputerGame(game) }
			} else {
				button("Play", description = "Start a game against the computer.", visibleWhen = { resumable == null }) { startComputerGame(game) }
			}
		}
		group("Online") {
			note({ connectionText }, { connection == ConnectionState.OFFLINE })
			hintNotes()
			button("Retry now", description = "Reconnect to the minigame server now.", visibleWhen = { canGoOnline && !online }, enabledWhen = { connection == ConnectionState.OFFLINE }) {
				controller.reconnect()
			}
			text(
				"Invite player", { inviteName }, { _, value -> setInviteName(value) }, placeholder = "Player name", maxLength = PLAYER_NAME_LENGTH,
				description = "The Minecraft name of the player to challenge.", visibleWhen = { canGoOnline }, enabledWhen = { online },
				onSubmit = { invite() },
			)
			button("Invite", description = "Invite this player; they have 60 seconds to accept.", visibleWhen = { canGoOnline }, enabledWhen = { online && !inviteBusy && nameValid }) {
				invite()
			}
			searchList(
				"Recent opponent", { controller.recentOpponents() }, { it }, { name, query -> name.lowercase(Locale.ROOT).contains(query) },
				{ inviteName }, { _, name -> fillName(name) }, searchHint = "Search recent opponents...", emptyMessage = "No recent opponents yet.",
				description = "Fill in a player you played recently.", visibleWhen = { canGoOnline && hasRecent }, enabledWhen = { online },
			)
			note({ outgoingText })
			button("Cancel invite", danger = true, description = "Withdraw this invite.", visibleWhen = { outgoingText != null }, enabledWhen = { cancellingInviteId == null }) {
				cancelInvite()
			}
			actionValue(
				"Lobby code", { lobbyStamp }, { lobbyCode }, { true }, description = "Click to copy the code to the clipboard.", visibleWhen = { lobbyOpen },
			) { copyCode() }
			note({ lobbyText })
			button("Close lobby", danger = true, description = "Close the lobby.", visibleWhen = { lobbyOpen }, enabledWhen = { !lobbyBusy }) { closeLobby() }
			button(
				"Create lobby code", description = "Open a lobby; anyone with the code can join within 10 minutes.",
				visibleWhen = { canGoOnline && !lobbyOpen }, enabledWhen = { online && !lobbyBusy },
			) { createLobby() }
			text(
				"Join with code", { codeInput }, { _, value -> setCodeInput(value) }, placeholder = "e.g. K7QF2M", maxLength = LOBBY_CODE_LENGTH,
				description = "A lobby code a friend shared with you.", visibleWhen = { canGoOnline && !lobbyOpen }, enabledWhen = { online },
				onSubmit = { join() },
			)
			button("Join lobby", description = "Join the lobby with this code.", visibleWhen = { canGoOnline && !lobbyOpen }, enabledWhen = { online && !joinBusy && codeValid }) {
				join()
			}
			note({ statsLine })
		}
	}

	private fun SettingGroupBuilder.ruleNotes() {
		for (index in 0 until RULE_SLOTS) note({ rules.line(index) })
	}

	private fun SettingGroupBuilder.hintNotes() {
		for (index in 0 until HINT_SLOTS) note({ onlineHint.line(index) })
	}

	private fun setInviteName(value: String) {
		inviteName = value
		nameValid = MinigameProtocol.INVITABLE_NAME.matches(value.trim())
	}

	private fun setCodeInput(value: String) {
		codeInput = value
		codeValid = MinigameProtocol.normalizeLobbyCode(value) != null
	}

	// endregion

	// region Actions

	private fun continueMatch() {
		val match = banner ?: return
		controller.openMatch(match, this)
	}

	private fun openInvites() {
		minecraft.gui.setScreen(MinigameInvitesScreen(this, controller))
	}

	private fun openSolo(gameId: String) {
		controller.openSolo(gameId, this)?.let { notice(it, error = true) }
	}

	private fun resume() {
		resumable?.let { controller.openMatch(it, this) }
	}

	private fun startComputerGame(game: VersusGameDefinition<*, *>) {
		when (val result = controller.startVsComputer(game.id, HubSession.difficulty, selectedOptions(game))) {
			is CallResult.Success -> controller.openMatch(result.value, this)
			is CallResult.Failure -> notice(result.message, error = true)
		}
	}

	private fun invite() {
		val game = game as? VersusGameDefinition<*, *> ?: return
		val name = inviteName.trim()
		if (inviteBusy) return
		if (!MinigameProtocol.INVITABLE_NAME.matches(name)) {
			notice("Player names have 3-16 letters, digits or underscores.", error = true)
			return
		}
		inviteBusy = true
		controller.invite(name, game.id, selectedOptions(game)) { result ->
			inviteBusy = false
			when (result) {
				is CallResult.Success -> {
					setInviteName("")
					reloadFields = true
					notice("Invited ${result.value.to.name} to ${game.displayName}. Waiting for an answer…", error = false)
				}
				is CallResult.Failure -> notice(result.message, error = true)
			}
			refresh()
		}
	}

	private fun cancelInvite() {
		val invite = controller.outgoingInvites().lastOrNull() ?: return
		// One request at a time: a double click would otherwise end in a red "already cancelled" after it worked.
		if (cancellingInviteId != null) return
		cancellingInviteId = invite.inviteId
		controller.cancelInvite(invite.inviteId) { result ->
			cancellingInviteId = null
			if (result is CallResult.Failure) notice(result.message, error = true) else notice("Invite to ${invite.to.name} withdrawn.", error = false)
			refresh()
		}
	}

	private fun createLobby() {
		val game = game as? VersusGameDefinition<*, *> ?: return
		if (lobbyBusy) return
		lobbyBusy = true
		controller.createLobby(game.id, selectedOptions(game)) { result ->
			lobbyBusy = false
			when (result) {
				is CallResult.Success -> notice("Lobby ${result.value.code} is open. Share the code with a friend.", error = false)
				is CallResult.Failure -> notice(result.message, error = true)
			}
			refresh()
		}
	}

	private fun closeLobby() {
		if (lobbyBusy) return
		lobbyBusy = true
		controller.closeLobby { result ->
			lobbyBusy = false
			if (result is CallResult.Failure) notice(result.message, error = true) else notice("Lobby closed.", error = false)
			refresh()
		}
	}

	private fun join() {
		if (joinBusy) return
		val code = MinigameProtocol.normalizeLobbyCode(codeInput)
		if (code == null) {
			notice("Lobby codes have 6 letters or digits, e.g. K7QF2M.", error = true)
			return
		}
		joinBusy = true
		controller.joinLobby(code) { result ->
			joinBusy = false
			when (result) {
				// The controller opens the match screen itself when the match starts.
				is CallResult.Success -> {
					setCodeInput("")
					reloadFields = true
				}
				is CallResult.Failure -> notice(result.message, error = true)
			}
			refresh()
		}
	}

	private fun copyCode() {
		val code = controller.lobby?.code ?: return
		minecraft.keyboardHandler.clipboard = code
		notice("Copied $code to the clipboard.", error = false)
	}

	private fun fillName(name: String) {
		setInviteName(name)
		reloadFields = true
	}

	// endregion

	// region Texts

	private fun computerRecordText(game: VersusGameDefinition<*, *>): String {
		val difficulty = HubSession.difficulty
		val record = controller.computerRecord(game.id, difficulty)
		if (record.played == 0) return "${difficulty.label}: not played yet"
		val streak = if (record.bestStreak > 1) " · best streak ${record.bestStreak}" else ""
		return "${difficulty.label}: ${record.wins} W  ${record.losses} L  ${record.draws} D$streak"
	}

	private fun statsText(gameId: String): String? {
		if (connection != ConnectionState.ONLINE) return null
		val stats = onlineStats ?: return if (statsLoading) "Loading online stats…" else null
		// The backend counts rated matches only (an aborted game or one against a web guest is not), so finished
		// unrated matches leave these stats empty.
		val line = stats.games[gameId]?.takeIf { it.played > 0 } ?: return "Online: no rated matches yet"
		return "Online: rating ${line.rating} · ${line.wins} W  ${line.losses} L  ${line.draws} D"
	}

	private fun optionIndexes(game: VersusGameDefinition<*, *>): IntArray =
		HubSession.optionIndexes.getOrPut(game.id) { game.optionChoices().map { it.defaultIndex }.toIntArray() }

	private fun selectedOptions(game: VersusGameDefinition<*, *>): JsonObject {
		val indexes = optionIndexes(game)
		return game.optionChoices().foldIndexed(game.defaultOptions()) { index, options, choice -> choice.applyTo(options, indexes.getOrElse(index) { choice.defaultIndex }) }
	}

	// endregion

	private companion object {
		const val STATUS_MILLIS = 6_000L
		const val RULE_SLOTS = 8
		const val HINT_SLOTS = 3
		/** A note's text starts this far inside the row on both sides (the settings panel's row padding). */
		const val NOTE_INSET = 16
		const val PLAYER_NAME_LENGTH = 16
		const val LOBBY_CODE_LENGTH = 6
		const val RUNNING_MARKER = "Running"
		const val SOLO_MARKER = "Solo"
		const val DISABLED_HINT = "Online play is off. Turn on the Minigames module in the ClickGUI (Social) to invite players."
		const val SIGNING_IN_HINT = "Signing in with your Minecraft account..."
		const val DIFFICULTY_DESCRIPTION = "Easy: the computer makes mistakes. Normal: solid but beatable. Hard: the computer plays its best."
	}
}
