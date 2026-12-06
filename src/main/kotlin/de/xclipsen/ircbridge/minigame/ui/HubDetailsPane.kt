package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.CallResult
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameController.ConnectionState
import de.xclipsen.ircbridge.minigame.client.MinigameDefinition
import de.xclipsen.ircbridge.minigame.client.MinigameProtocol
import de.xclipsen.ircbridge.minigame.client.PlayerStats
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.core.Difficulty
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.network.chat.Component

/** Hub choices that survive closing and reopening the hub during one game session. */
internal object HubSession {
	var selectedGameId: String? = null
	var difficulty: Difficulty = Difficulty.NORMAL
	val optionIndexes = HashMap<String, IntArray>()
}

/**
 * The hub's right pane for the selected game: title and rules, VS COMPUTER (difficulty, options, Play/Resume),
 * ONLINE (invite by name, recent opponents, lobby codes, connection state) and the stats lines. Solo games show
 * Play and their best results instead. All widgets are created once and placed per layout pass in a [ScrollArea].
 */
internal class HubDetailsPane(
	private val controller: MinigameController,
	private val font: Font,
	private val callbacks: Callbacks,
) {
	interface Callbacks {
		fun status(message: String, error: Boolean)
		fun openMatch(handle: MatchHandle)
		fun openSolo(gameId: String)
		/** Something changed that needs a new layout pass (a request finished, a field changed). */
		fun relayout()
	}

	private enum class Style { TEXT, CAPTION, TITLE, CODE }

	private class PaneText(val text: String, val x: Int, val y: Int, val color: Int, val style: Style)

	val area = ScrollArea(scrollStep = SCROLL_STEP)
	var definition: MinigameDefinition? = null
		private set
	var onlineStats: PlayerStats? = null
	var statsLoading = false

	private val texts = ArrayList<PaneText>()
	private var iconX = 0
	private var iconY = 0
	private var accentY = 0
	private var wrapCacheKey = ""
	private var wrappedRules: List<String> = emptyList()
	private var inviteBusy = false
	private var lobbyBusy = false
	private var joinBusy = false
	/** The outgoing invite whose Cancel request is in flight. */
	private var cancellingInviteId: String? = null
	private var recentNames: List<String> = emptyList()
	/** When Play was first pressed while another computer game runs; a second press within the window replaces it. */
	private var replaceArmedAt = 0L

	private val difficultyChips = Difficulty.entries.map { difficulty ->
		area.own(
			XclipsenChipButton(
				{ difficulty.label },
				{ HubSession.difficulty = difficulty; callbacks.relayout() },
				selected = { HubSession.difficulty == difficulty },
				tooltip = DIFFICULTY_TOOLTIPS.getValue(difficulty),
			),
		)
	}

	/** Option chips of every game, created up front so keyboard focus order stays stable. */
	private val optionChips: Map<String, List<List<XclipsenChipButton>>> = MinigameCatalog.versusGames.associate { game ->
		game.id to game.optionChoices().mapIndexed { choiceIndex, choice ->
			choice.values.mapIndexed { valueIndex, value ->
				area.own(
					XclipsenChipButton(
						{ value.label },
						{ optionIndexes(game)[choiceIndex] = valueIndex; callbacks.relayout() },
						selected = { optionIndexes(game)[choiceIndex] == valueIndex },
					),
				)
			}
		}
	}

	private val playButton = area.own(XclipsenChipButton({ playLabel() }, ::play, style = XclipsenChipButton.Style.PRIMARY))
	private val retryButton = area.own(XclipsenChipButton.text("Retry", tooltip = "Reconnect to the minigame server now.") { controller.reconnect() })
	val nameField: EditBox = area.own(field(PLAYER_NAME_LENGTH, "Player name", "Player to invite"))
	private val inviteButton = area.own(XclipsenChipButton.text("Invite", XclipsenChipButton.Style.PRIMARY, "Invite this player; they have 60 seconds to accept.") { invite() })
	private val recentChips = List(RECENT_CHIPS) { index ->
		area.own(XclipsenChipButton({ recentNames.getOrNull(index).orEmpty() }, { fillName(index) }, tooltip = "Fill in this recent opponent."))
	}
	private val cancelInviteButton = area.own(XclipsenChipButton.text("Cancel", XclipsenChipButton.Style.DANGER, "Withdraw this invite.") { cancelInvite() })
	private val createCodeButton = area.own(XclipsenChipButton.text("Create code", tooltip = "Open a lobby; anyone with the code can join within 10 minutes.") { createLobby() })
	val codeField: EditBox = area.own(field(LOBBY_CODE_LENGTH, "Lobby code", "Code"))
	private val joinButton = area.own(XclipsenChipButton.text("Join", tooltip = "Join the lobby with this code.") { join() })
	private val copyCodeButton = area.own(XclipsenChipButton.text("Copy", tooltip = "Copy the code to the clipboard.") { copyCode() })
	private val closeLobbyButton = area.own(XclipsenChipButton.text("Close", XclipsenChipButton.Style.DANGER, "Close the lobby.") { closeLobby() })

	fun widgets(): List<AbstractWidget> = buildList {
		addAll(difficultyChips)
		optionChips.values.forEach { choices -> choices.forEach(::addAll) }
		add(playButton)
		add(retryButton)
		add(nameField)
		add(inviteButton)
		addAll(recentChips)
		add(cancelInviteButton)
		add(createCodeButton)
		add(codeField)
		add(joinButton)
		add(copyCodeButton)
		add(closeLobbyButton)
	}

	fun select(next: MinigameDefinition?) {
		if (next?.id != definition?.id) area.scrollTo(0)
		definition = next
	}

	/** Enter in a text field triggers its action; returns false when [focused] is no field of this pane. */
	fun submitField(focused: Any?): Boolean {
		when {
			focused === nameField && nameField.visible -> invite()
			focused === codeField && codeField.visible -> join()
			else -> return false
		}
		return true
	}

	// ── Layout ───────────────────────────────────────────────────────────────

	fun layout(left: Int, top: Int, right: Int, bottom: Int) {
		area.setViewport(left, top, right, bottom)
		do {
			texts.clear()
			area.beginLayout()
			val contentHeight = definition?.let { layoutGame(it, left + PADDING, right - ScrollArea.SCROLLBAR_SPACE - PADDING) } ?: emptyHeight()
		} while (area.endLayout(contentHeight))
	}

	private fun emptyHeight(): Int {
		text("Select a game on the left.", area.left + PADDING, PADDING, XclipsenUiTokens.TEXT_MUTED)
		return PADDING * 2 + font.lineHeight
	}

	private fun layoutGame(game: MinigameDefinition, x: Int, right: Int): Int {
		val width = (right - x).coerceAtLeast(1)
		var y = PADDING
		iconX = x
		iconY = area.screenY(y)
		texts += PaneText(XclipsenControlRenderer.trimToWidth(font, game.displayName, width - TITLE_LEFT), x + TITLE_LEFT, area.screenY(y + 4), XclipsenUiTokens.TEXT_WHITE, Style.TITLE)
		y += 18
		accentY = area.screenY(y)
		y += 6
		for (line in rules(game, width)) {
			text(line, x, y, XclipsenUiTokens.TEXT_PRIMARY)
			y += LINE_HEIGHT
		}
		y += SECTION_GAP
		y = if (game is VersusGameDefinition<*, *>) layoutVersus(game, x, right, y) else layoutSolo(game, x, right, y)
		return y + PADDING
	}

	private fun layoutSolo(game: MinigameDefinition, x: Int, right: Int, top: Int): Int {
		var y = top
		area.place(playButton, x, y, (right - x).coerceAtMost(PLAY_WIDTH))
		y += XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_SM
		val best = (game as? SoloGameDefinition)?.bestSummary(controller) ?: "No best result yet."
		for (line in wrap(best, right - x)) {
			text(line, x, y, XclipsenUiTokens.TEXT_MUTED)
			y += LINE_HEIGHT
		}
		return y
	}

	private fun layoutVersus(game: VersusGameDefinition<*, *>, x: Int, right: Int, top: Int): Int {
		var y = top
		val width = right - x
		caption("VS COMPUTER", x, y)
		y += CAPTION_HEIGHT
		val chipWidth = ((width - CHIP_GAP * 2) / 3).coerceAtMost(CHIP_MAX_WIDTH)
		difficultyChips.forEachIndexed { index, chip -> area.place(chip, x + index * (chipWidth + CHIP_GAP), y, chipWidth, CHIP_HEIGHT) }
		y += CHIP_HEIGHT + XclipsenUiTokens.SPACING_XS
		game.optionChoices().forEachIndexed { choiceIndex, choice ->
			text(choice.label, x, y + 4, XclipsenUiTokens.TEXT_MUTED)
			val chipsLeft = x + font.width(choice.label) + XclipsenUiTokens.SPACING_SM
			val chips = optionChips[game.id]?.getOrNull(choiceIndex).orEmpty()
			var chipX = chipsLeft
			choice.values.forEachIndexed { valueIndex, value ->
				val chip = chips.getOrNull(valueIndex) ?: return@forEachIndexed
				val chipWidth = font.width(value.label) + CHIP_PADDING
				if (chipX + chipWidth > right && chipX > chipsLeft) {
					chipX = chipsLeft
					y += CHIP_HEIGHT + CHIP_GAP
				}
				area.place(chip, chipX, y, chipWidth, CHIP_HEIGHT)
				chipX += chipWidth + CHIP_GAP
			}
			y += CHIP_HEIGHT + XclipsenUiTokens.SPACING_XS
		}
		val playWidth = PLAY_WIDTH.coerceAtMost(width / 2)
		area.place(playButton, right - playWidth, y, playWidth)
		text(computerRecordText(game), x, y + 6, XclipsenUiTokens.TEXT_MUTED, width - playWidth - XclipsenUiTokens.SPACING_SM)
		y += XclipsenUiTokens.CONTROL_HEIGHT + SECTION_GAP
		return layoutOnline(game, x, right, y)
	}

	private fun layoutOnline(game: VersusGameDefinition<*, *>, x: Int, right: Int, top: Int): Int {
		var y = top
		val width = right - x
		val state = controller.connectionState
		caption("ONLINE", x, y)
		val (stateText, stateColor) = connectionBadge(state)
		text(stateText, right - font.width(stateText), y, stateColor)
		y += CAPTION_HEIGHT
		if (state == ConnectionState.DISABLED || state == ConnectionState.NOT_LINKED) {
			val hint = if (state == ConnectionState.DISABLED) {
				"Online play is off. Turn on the Minigames module in the ClickGUI (Misc) to invite players."
			} else {
				controller.onlineProblem() ?: "Signing in with your Minecraft account..."
			}
			for (line in wrap(hint, width)) {
				text(line, x, y, XclipsenUiTokens.TEXT_PRIMARY)
				y += LINE_HEIGHT
			}
			return y
		}
		val online = state == ConnectionState.ONLINE
		if (!online) {
			val retryWidth = RETRY_WIDTH.coerceAtMost(width / 3)
			area.place(retryButton, right - retryWidth, y, retryWidth, CHIP_HEIGHT)
			retryButton.active = state == ConnectionState.OFFLINE
			text(controller.connectionSummary(), x, y + 4, XclipsenUiTokens.TEXT_MUTED, width - retryWidth - XclipsenUiTokens.SPACING_SM)
			y += CHIP_HEIGHT + XclipsenUiTokens.SPACING_SM
		}

		val inviteWidth = ACTION_WIDTH.coerceAtMost(width / 3)
		area.place(nameField, x, y, width - inviteWidth - XclipsenUiTokens.SPACING_XS)
		area.place(inviteButton, right - inviteWidth, y, inviteWidth)
		nameField.setEditable(online)
		inviteButton.active = online && !inviteBusy && MinigameProtocol.INVITABLE_NAME.matches(nameField.value.trim())
		y += XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_XS

		y = layoutRecent(x, right, y, online)
		y = layoutOutgoing(x, right, y)
		y = layoutLobby(game, x, right, y, online)
		statsText(game.id)?.let { line ->
			text(line, x, y, XclipsenUiTokens.TEXT_MUTED, width)
			y += LINE_HEIGHT
		}
		return y
	}

	private fun layoutRecent(x: Int, right: Int, top: Int, online: Boolean): Int {
		val recent = controller.recentOpponents()
		recentNames = recent
		if (recent.isEmpty()) return top
		var y = top
		var chipX = x
		recentChips.forEachIndexed { index, chip ->
			val name = recent.getOrNull(index) ?: return@forEachIndexed
			val chipWidth = font.width(name) + CHIP_PADDING
			if (chipX + chipWidth > right && chipX > x) {
				chipX = x
				y += CHIP_HEIGHT + CHIP_GAP
			}
			area.place(chip, chipX, y, chipWidth, CHIP_HEIGHT)
			chip.active = online
			chipX += chipWidth + CHIP_GAP
		}
		return y + CHIP_HEIGHT + XclipsenUiTokens.SPACING_SM
	}

	private fun layoutOutgoing(x: Int, right: Int, top: Int): Int {
		val invite = controller.outgoingInvites().lastOrNull() ?: return top
		val seconds = ((controller.localTime(invite.expiresAt) - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
		val cancelWidth = CANCEL_WIDTH.coerceAtMost((right - x) / 3)
		area.place(cancelInviteButton, right - cancelWidth, top, cancelWidth, CHIP_HEIGHT)
		cancelInviteButton.active = cancellingInviteId == null
		val game = if (invite.gameId == definition?.id) "" else " (${MinigameCatalog.displayName(invite.gameId)})"
		text("Waiting for ${invite.to.name}$game · ${seconds} s", x, top + 4, XclipsenUiTokens.TEXT_PRIMARY, right - x - cancelWidth - XclipsenUiTokens.SPACING_SM)
		return top + CHIP_HEIGHT + XclipsenUiTokens.SPACING_SM
	}

	private fun layoutLobby(game: VersusGameDefinition<*, *>, x: Int, right: Int, top: Int, online: Boolean): Int {
		var y = top
		val width = right - x
		val lobby = controller.lobby
		if (lobby != null) {
			val forGame = if (lobby.gameId == game.id) "Lobby code" else "Lobby code · ${MinigameCatalog.displayName(lobby.gameId)}"
			text(forGame, x, y, XclipsenUiTokens.TEXT_MUTED, width)
			y += LINE_HEIGHT + 1
			texts += PaneText(lobby.code, x, area.screenY(y), XclipsenUiTokens.TEXT_WHITE, Style.CODE)
			val buttonWidth = CANCEL_WIDTH.coerceAtMost(width / 4)
			area.place(closeLobbyButton, right - buttonWidth, y + 1, buttonWidth, CHIP_HEIGHT)
			area.place(copyCodeButton, right - buttonWidth * 2 - CHIP_GAP, y + 1, buttonWidth, CHIP_HEIGHT)
			closeLobbyButton.active = !lobbyBusy
			y += CODE_HEIGHT + XclipsenUiTokens.SPACING_XS
			val minutes = ((controller.localTime(lobby.expiresAt) - System.currentTimeMillis()).coerceAtLeast(0L) + 59_999L) / 60_000L
			text("Share it; the match starts when someone joins · ${minutes} min left", x, y, XclipsenUiTokens.TEXT_MUTED, width)
			return y + LINE_HEIGHT + XclipsenUiTokens.SPACING_SM
		}
		val createWidth = CREATE_WIDTH.coerceAtMost(width / 3)
		val joinWidth = JOIN_WIDTH.coerceAtMost(width / 5)
		area.place(createCodeButton, x, y, createWidth)
		area.place(codeField, x + createWidth + XclipsenUiTokens.SPACING_SM, y, width - createWidth - joinWidth - XclipsenUiTokens.SPACING_SM - XclipsenUiTokens.SPACING_XS)
		area.place(joinButton, right - joinWidth, y, joinWidth)
		createCodeButton.active = online && !lobbyBusy
		codeField.setEditable(online)
		joinButton.active = online && !joinBusy && MinigameProtocol.normalizeLobbyCode(codeField.value) != null
		return y + XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_SM
	}

	// ── Rendering ────────────────────────────────────────────────────────────

	fun render(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		area.beginClip(context)
		definition?.let { game ->
			context.item(game.icon(), iconX, iconY)
			context.fill(iconX, accentY, iconX + ACCENT_WIDTH, accentY + 2, game.accent)
		}
		for (text in texts) {
			when (text.style) {
				Style.TEXT -> context.text(font, text.text, text.x, text.y, text.color, false)
				Style.CAPTION -> XclipsenScreenChrome.drawCaption(context, font, text.text, text.x, text.y)
				Style.TITLE -> context.text(font, text.text, text.x, text.y, text.color, true)
				Style.CODE -> drawCode(context, text)
			}
		}
		area.renderWidgets(context, mouseX, mouseY, delta)
		area.endClip(context)
	}

	private fun drawCode(context: GuiGraphicsExtractor, text: PaneText) {
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(text.x.toFloat(), text.y.toFloat())
		pose.scale(CODE_SCALE, CODE_SCALE)
		context.text(font, text.text, 0, 0, text.color, true)
		pose.popMatrix()
	}

	// ── Actions ──────────────────────────────────────────────────────────────

	private fun play() {
		val game = definition ?: return
		if (game.solo) {
			callbacks.openSolo(game.id)
			return
		}
		resumableMatch()?.let {
			callbacks.openMatch(it)
			return
		}
		// Starting another game resigns the running one (a loss vs the computer), so the first press only asks.
		val running = controller.localMatch?.takeIf { it.snapshot.status == MatchStatus.ACTIVE }
		if (running != null) {
			// Same rule as Resign: a double click (or a press right after arming) is not a decision.
			val now = XclipsenMotion.now()
			when (MatchPresentation.resignPress(now, replaceArmedAt)) {
				MatchPresentation.ResignPress.ARM -> {
					replaceArmedAt = now
					callbacks.status("Your ${MinigameCatalog.displayName(running.gameId)} game is still running. Press Play again to resign it (a loss) and start ${game.displayName}.", true)
					return
				}
				MatchPresentation.ResignPress.IGNORE -> return
				MatchPresentation.ResignPress.CONFIRM -> Unit
			}
		}
		replaceArmedAt = 0L
		when (val result = controller.startVsComputer(game.id, HubSession.difficulty, selectedOptions(game as VersusGameDefinition<*, *>))) {
			is CallResult.Success -> callbacks.openMatch(result.value)
			is CallResult.Failure -> callbacks.status(result.message, true)
		}
	}

	private fun invite() {
		val game = definition as? VersusGameDefinition<*, *> ?: return
		val name = nameField.value.trim()
		if (inviteBusy) return
		if (!MinigameProtocol.INVITABLE_NAME.matches(name)) {
			callbacks.status("Player names have 3-16 letters, digits or underscores.", true)
			return
		}
		inviteBusy = true
		controller.invite(name, game.id, selectedOptions(game)) { result ->
			inviteBusy = false
			when (result) {
				is CallResult.Success -> {
					nameField.value = ""
					callbacks.status("Invited ${result.value.to.name} to ${game.displayName}. Waiting for an answer…", false)
				}
				is CallResult.Failure -> callbacks.status(result.message, true)
			}
			callbacks.relayout()
		}
		callbacks.relayout()
	}

	private fun cancelInvite() {
		val invite = controller.outgoingInvites().lastOrNull() ?: return
		// One request at a time: a double click would otherwise end in a red "already cancelled" after it worked.
		if (cancellingInviteId != null) return
		cancellingInviteId = invite.inviteId
		controller.cancelInvite(invite.inviteId) { result ->
			cancellingInviteId = null
			if (result is CallResult.Failure) callbacks.status(result.message, true) else callbacks.status("Invite to ${invite.to.name} withdrawn.", false)
			callbacks.relayout()
		}
		callbacks.relayout()
	}

	private fun createLobby() {
		val game = definition as? VersusGameDefinition<*, *> ?: return
		if (lobbyBusy) return
		lobbyBusy = true
		controller.createLobby(game.id, selectedOptions(game)) { result ->
			lobbyBusy = false
			when (result) {
				is CallResult.Success -> callbacks.status("Lobby ${result.value.code} is open. Share the code with a friend.", false)
				is CallResult.Failure -> callbacks.status(result.message, true)
			}
			callbacks.relayout()
		}
		callbacks.relayout()
	}

	private fun closeLobby() {
		if (lobbyBusy) return
		lobbyBusy = true
		controller.closeLobby { result ->
			lobbyBusy = false
			if (result is CallResult.Failure) callbacks.status(result.message, true) else callbacks.status("Lobby closed.", false)
			callbacks.relayout()
		}
		callbacks.relayout()
	}

	private fun join() {
		if (joinBusy) return
		val code = MinigameProtocol.normalizeLobbyCode(codeField.value)
		if (code == null) {
			callbacks.status("Lobby codes have 6 letters or digits, e.g. K7QF2M.", true)
			return
		}
		joinBusy = true
		controller.joinLobby(code) { result ->
			joinBusy = false
			when (result) {
				// The controller opens the match screen itself when the match starts.
				is CallResult.Success -> codeField.value = ""
				is CallResult.Failure -> callbacks.status(result.message, true)
			}
			callbacks.relayout()
		}
		callbacks.relayout()
	}

	private fun copyCode() {
		val code = controller.lobby?.code ?: return
		Minecraft.getInstance().keyboardHandler.clipboard = code
		callbacks.status("Copied $code to the clipboard.", false)
	}

	private fun fillName(index: Int) {
		val name = recentNames.getOrNull(index) ?: return
		nameField.value = name
		nameField.moveCursorToEnd(false)
		callbacks.relayout()
	}

	// ── Texts ────────────────────────────────────────────────────────────────

	private fun playLabel(): String = when {
		definition?.solo == true -> "Play"
		resumableMatch() != null -> "Resume"
		replaceArmed() -> "Confirm?"
		else -> "Play"
	}

	private fun replaceArmed(): Boolean = XclipsenMotion.now() - replaceArmedAt < MatchPresentation.RESIGN_CONFIRM_MILLIS

	/** The running computer game of the selected game, which Play resumes instead of replacing. */
	private fun resumableMatch(): MatchHandle? =
		controller.localMatch?.takeIf { it.gameId == definition?.id && it.snapshot.status == MatchStatus.ACTIVE }

	private fun computerRecordText(game: VersusGameDefinition<*, *>): String {
		val difficulty = HubSession.difficulty
		val record = controller.computerRecord(game.id, difficulty)
		if (record.played == 0) return "${difficulty.label}: not played yet"
		val streak = if (record.bestStreak > 1) " · best streak ${record.bestStreak}" else ""
		return "${difficulty.label}: ${record.wins} W  ${record.losses} L  ${record.draws} D$streak"
	}

	private fun statsText(gameId: String): String? {
		if (controller.connectionState != ConnectionState.ONLINE) return null
		val stats = onlineStats ?: return if (statsLoading) "Loading online stats…" else null
		// The backend counts rated matches only (an aborted game or one against a web guest is not), so finished
		// unrated matches leave these stats empty.
		val line = stats.games[gameId]?.takeIf { it.played > 0 } ?: return "Online: no rated matches yet"
		return "Online: rating ${line.rating} · ${line.wins} W  ${line.losses} L  ${line.draws} D"
	}

	private fun connectionBadge(state: ConnectionState): Pair<String, Int> = when (state) {
		ConnectionState.ONLINE -> "● Online" to XclipsenUiTokens.TEXT_SUCCESS
		ConnectionState.CONNECTING -> "Connecting…" to XclipsenUiTokens.TEXT_MUTED
		ConnectionState.OFFLINE -> "Offline" to XclipsenUiTokens.TEXT_ERROR
		ConnectionState.NOT_LINKED -> "Not signed in" to XclipsenUiTokens.TEXT_MUTED
		ConnectionState.DISABLED -> "Off" to XclipsenUiTokens.TEXT_MUTED
	}

	private fun optionIndexes(game: VersusGameDefinition<*, *>): IntArray =
		HubSession.optionIndexes.getOrPut(game.id) { game.optionChoices().map { it.defaultIndex }.toIntArray() }

	private fun selectedOptions(game: VersusGameDefinition<*, *>): JsonObject {
		val indexes = optionIndexes(game)
		return game.optionChoices().foldIndexed(game.defaultOptions()) { index, options, choice -> choice.applyTo(options, indexes.getOrElse(index) { choice.defaultIndex }) }
	}

	private fun rules(game: MinigameDefinition, width: Int): List<String> {
		val key = "${game.id}:$width"
		if (key != wrapCacheKey) {
			wrapCacheKey = key
			wrappedRules = game.ruleLines.flatMap { wrap(it, width) }
		}
		return wrappedRules
	}

	private fun wrap(text: String, width: Int): List<String> {
		if (width <= 0) return emptyList()
		val lines = ArrayList<String>()
		var current = StringBuilder()
		for (word in text.split(' ')) {
			val candidate = if (current.isEmpty()) word else "$current $word"
			if (current.isNotEmpty() && font.width(candidate) > width) {
				lines += current.toString()
				current = StringBuilder(word)
			} else {
				current = StringBuilder(candidate)
			}
		}
		if (current.isNotEmpty()) lines += XclipsenControlRenderer.trimToWidth(font, current.toString(), width)
		return lines
	}

	private fun text(value: String, x: Int, contentY: Int, color: Int, maxWidth: Int = Int.MAX_VALUE) {
		texts += PaneText(XclipsenControlRenderer.trimToWidth(font, value, maxWidth), x, area.screenY(contentY), color, Style.TEXT)
	}

	private fun caption(value: String, x: Int, contentY: Int) {
		texts += PaneText(value, x, area.screenY(contentY), XclipsenUiTokens.TEXT_MUTED, Style.CAPTION)
	}

	private fun field(maxLength: Int, narration: String, hint: String): EditBox =
		EditBox(font, 0, 0, 100, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal(narration)).also {
			it.setMaxLength(maxLength)
			it.setHint(Component.literal(hint))
			it.setBordered(true)
			it.setTextColor(XclipsenUiTokens.TEXT_PRIMARY)
			it.setTextColorUneditable(XclipsenUiTokens.TEXT_DISABLED)
			it.setResponder { callbacks.relayout() }
		}

	private companion object {
		const val PADDING = 8
		const val TITLE_LEFT = 22
		const val LINE_HEIGHT = 10
		const val CAPTION_HEIGHT = 13
		const val SECTION_GAP = 8
		const val CHIP_HEIGHT = 16
		const val CHIP_GAP = 3
		const val CHIP_PADDING = 12
		const val CHIP_MAX_WIDTH = 64
		const val PLAY_WIDTH = 82
		const val ACTION_WIDTH = 60
		const val RETRY_WIDTH = 54
		const val CANCEL_WIDTH = 52
		const val CREATE_WIDTH = 82
		const val JOIN_WIDTH = 46
		const val ACCENT_WIDTH = 24
		const val CODE_SCALE = 2f
		const val CODE_HEIGHT = 18
		const val SCROLL_STEP = 16
		const val RECENT_CHIPS = 8
		const val PLAYER_NAME_LENGTH = 16
		const val LOBBY_CODE_LENGTH = 6
		val DIFFICULTY_TOOLTIPS = mapOf(
			Difficulty.EASY to "Relaxed: the computer makes mistakes.",
			Difficulty.NORMAL to "A fair game: solid but beatable.",
			Difficulty.HARD to "The computer plays its best.",
		)
	}
}
