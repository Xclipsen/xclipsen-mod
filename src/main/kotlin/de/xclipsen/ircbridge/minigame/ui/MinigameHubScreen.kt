package de.xclipsen.ircbridge.minigame.ui

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.CallResult
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

/**
 * The Minigame Hub: the game list on the left, the selected game's details on the right, a Continue banner while
 * a match runs, and Invites / Close in the footer. Texts that change over time are refreshed on ticks (once per
 * second for countdowns) and on controller events, never built per frame.
 */
class MinigameHubScreen(
	private val parent: Screen?,
	private val controller: MinigameController,
	initialGameId: String?,
	initialNotice: String? = null,
) : Screen(Component.literal("Minigames")), MinigameUiScreen {
	private var selectedId: String? = initialGameId?.takeIf { MinigameCatalog.find(it) != null }
		?: HubSession.selectedGameId?.takeIf { MinigameCatalog.find(it) != null }
		?: MinigameCatalog.all.firstOrNull()?.id
	private val list = HubGameList({ selectedId }, ::isRunning, { select(it.id) })
	private val listener = MinigameController.Listener(::onEvent)
	private lateinit var details: HubDetailsPane
	private lateinit var continueButton: XclipsenChipButton
	private lateinit var invitesButton: XclipsenChipButton
	private lateinit var closeButton: XclipsenChipButton

	private var box = WindowBox(0, 0, 0, 0)
	private var listLeft = 0
	private var listRight = 0
	private var detailsLeft = 0
	private var detailsRight = 0
	private var panesTop = 0
	private var panesBottom = 0
	private var bannerTop = 0
	private var banner: MatchHandle? = null
	private var bannerText = ""
	private var subtitle = ""
	private var invitesLabel = "Invites"
	private var status = initialNotice.orEmpty()
	private var statusError = false
	private var statusAt = if (initialNotice != null) XclipsenMotion.now() else 0L
	private var lastRefreshSecond = -1L
	private var statsRequested = false

	init {
		HubSession.selectedGameId = selectedId
	}

	/** Selects [gameId] in the list and the details pane (used when returning from a match). */
	fun select(gameId: String) {
		if (MinigameCatalog.find(gameId) == null) return
		selectedId = gameId
		HubSession.selectedGameId = gameId
		if (!::details.isInitialized) return
		details.select(MinigameCatalog.find(gameId))
		layoutAll()
		if (list.revealSelected()) layoutAll()
	}

	fun showNotice(message: String) = setStatus(message, error = false)

	override fun init() {
		super.init()
		list.widgets().forEach { addWidget(it) }
		details = HubDetailsPane(controller, font, DetailsCallbacks())
		details.widgets().forEach { addWidget(it) }
		continueButton = addRenderableWidget(XclipsenChipButton.text("Continue", XclipsenChipButton.Style.PRIMARY, "Open the running match.") { continueMatch() })
		invitesButton = addRenderableWidget(
			XclipsenChipButton({ invitesLabel }, ::openInvites, selected = { controller.incomingInviteCount() > 0 }, tooltip = "Pending invites from and to other players."),
		)
		closeButton = addRenderableWidget(XclipsenChipButton.text("Close") { onClose() })
		details.select(selectedId?.let(MinigameCatalog::find))
		layoutAll()
		if (list.revealSelected()) layoutAll()
	}

	override fun added() {
		super.added()
		controller.addListener(listener)
		statsRequested = false
		if (::details.isInitialized) refresh()
	}

	override fun removed() {
		controller.removeListener(listener)
		super.removed()
	}

	override fun isPauseScreen(): Boolean = false

	override fun repositionElements() {
		layoutAll()
	}

	override fun onClose() {
		minecraft.gui.setScreen(parent)
	}

	override fun tick() {
		super.tick()
		val second = XclipsenMotion.now() / 1000L
		if (second != lastRefreshSecond) refresh()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		MinigameUi.drawFrame(context, font, width, height, box, title.string, subtitle)
		drawBanner(context)
		XclipsenScreenChrome.drawPane(context, font, listLeft, panesTop, listRight, panesBottom)
		XclipsenScreenChrome.drawPane(context, font, detailsLeft, panesTop, detailsRight, panesBottom)
		list.render(context, font, mouseX, mouseY, delta)
		details.render(context, mouseX, mouseY, delta)
		if (status.isNotEmpty()) {
			XclipsenScreenChrome.drawStatus(context, font, status, box.innerLeft, MinigameUi.footerTextY(font, box), invitesButton.x - box.innerLeft - XclipsenUiTokens.SPACING_SM, statusError)
		}
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean =
		list.area.guardClick(click.x(), click.y()) {
			details.area.guardClick(click.x(), click.y()) { super.mouseClicked(click, doubled) }
		}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (list.area.contains(mouseX, mouseY)) {
			if (list.area.scrollByWheel(verticalAmount)) layoutAll()
			return true
		}
		if (details.area.contains(mouseX, mouseY)) {
			if (details.area.scrollByWheel(verticalAmount)) layoutAll()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		val key = input.key()
		if ((key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) && details.submitField(focused)) return true
		val handled = super.keyPressed(input)
		revealFocused()
		return handled
	}

	private fun revealFocused() {
		val widget = focused as? AbstractWidget ?: return
		if (list.area.reveal(widget) || details.area.reveal(widget)) layoutAll()
	}

	// ── State ────────────────────────────────────────────────────────────────

	private fun onEvent(event: MinigameController.Event) {
		when (event) {
			is MinigameController.Event.InviteReceived -> setStatus(
				"${event.invite.from.name} challenged you to ${MinigameCatalog.displayName(event.invite.gameId)}. Open Invites to answer.",
				error = false,
			)
			is MinigameController.Event.Notice -> setStatus(event.message, event.error)
			else -> Unit
		}
		refresh()
	}

	/** Recomputes the time- and state-dependent texts and lays out again. */
	private fun refresh() {
		lastRefreshSecond = XclipsenMotion.now() / 1000L
		if (controller.isOnline() && !statsRequested) requestStats()
		if (status.isNotEmpty() && XclipsenMotion.now() - statusAt > STATUS_MILLIS) status = ""
		layoutAll()
	}

	private fun requestStats() {
		statsRequested = true
		details.statsLoading = true
		controller.fetchStats(null) { result ->
			details.statsLoading = false
			if (result is CallResult.Success) details.onlineStats = result.value
			if (::details.isInitialized) layoutAll()
		}
	}

	private fun setStatus(message: String, error: Boolean) {
		status = message
		statusError = error
		statusAt = XclipsenMotion.now()
	}

	private fun isRunning(gameId: String): Boolean =
		controller.onlineMatch?.snapshot?.let { it.gameId == gameId && it.status == MatchStatus.ACTIVE } == true ||
			controller.localMatch?.snapshot?.let { it.gameId == gameId && it.status == MatchStatus.ACTIVE } == true

	/** The match the banner offers to continue: a running match, or a finished online match still open for a rematch. */
	private fun bannerMatch(): MatchHandle? {
		val match = controller.currentMatch() ?: return null
		val snapshot = match.snapshot
		return match.takeIf { snapshot.status == MatchStatus.ACTIVE || (snapshot.mode == MatchMode.ONLINE && snapshot.status == MatchStatus.FINISHED && !snapshot.opponentLeft) }
	}

	private fun continueMatch() {
		val match = banner ?: return
		controller.openMatch(match, this)
	}

	private fun openInvites() {
		minecraft.gui.setScreen(MinigameInvitesScreen(this, controller))
	}

	// ── Layout ───────────────────────────────────────────────────────────────

	private fun layoutAll() {
		box = MinigameUi.window(width, height, MinigameUi.HUB_WIDTH, MinigameUi.HUB_HEIGHT)
		val now = XclipsenMotion.now()
		subtitle = controller.connectionSummary(now)
		val invites = controller.incomingInviteCount()
		invitesLabel = if (invites > 0) "Invites ($invites)" else "Invites"
		val gap = XclipsenUiTokens.SPACING_SM
		var top = box.bodyTop + gap
		banner = bannerMatch()
		val current = banner
		continueButton.visible = current != null
		if (current != null) {
			bannerTop = top
			val name = MinigameCatalog.displayName(current.snapshot.gameId)
			val buttonLeft = box.right - gap - XclipsenUiTokens.SPACING_XS - CONTINUE_WIDTH
			continueButton.setRectangle(CONTINUE_WIDTH, BANNER_HEIGHT - 6, buttonLeft, top + 3)
			val textLeft = box.left + gap + BANNER_TEXT_LEFT
			bannerText = XclipsenControlRenderer.trimToWidth(font, MatchPresentation.summary(name, current.snapshot, now), buttonLeft - textLeft - gap)
			top += BANNER_HEIGHT + gap
		}
		panesTop = top
		panesBottom = box.footerTop - gap
		val inner = box.width - gap * 3
		val listWidth = (inner * LIST_SHARE).toInt().coerceIn(LIST_MIN_WIDTH, LIST_MAX_WIDTH).coerceAtMost(inner / 2)
		listLeft = box.left + gap
		listRight = listLeft + listWidth
		detailsLeft = listRight + gap
		detailsRight = box.right - gap
		list.layout(listLeft + 1, panesTop + 1, listRight - 1, panesBottom - 1)
		details.layout(detailsLeft + 1, panesTop + 1, detailsRight - 1, panesBottom - 1)
		XclipsenScreenChrome.layoutFooter(box.right, box.bottom, invitesButton, closeButton)
	}

	private fun drawBanner(context: GuiGraphicsExtractor) {
		val current = banner ?: return
		val left = box.left + XclipsenUiTokens.SPACING_SM
		val right = box.right - XclipsenUiTokens.SPACING_SM
		val bottom = bannerTop + BANNER_HEIGHT
		val definition = MinigameCatalog.find(current.snapshot.gameId)
		context.fill(left, bannerTop, right, bottom, XclipsenUiTokens.SURFACE_SETTING)
		context.fill(left, bannerTop, left + 2, bottom, definition?.accent ?: XclipsenUiTokens.ACCENT)
		definition?.let { context.item(it.icon(), left + 6, bannerTop + (BANNER_HEIGHT - 16) / 2) }
		context.text(font, bannerText, left + BANNER_TEXT_LEFT, bannerTop + (BANNER_HEIGHT - font.lineHeight) / 2 + 1, XclipsenUiTokens.TEXT_WHITE, false)
	}

	private inner class DetailsCallbacks : HubDetailsPane.Callbacks {
		override fun status(message: String, error: Boolean) = setStatus(message, error)

		override fun openMatch(handle: MatchHandle) = controller.openMatch(handle, this@MinigameHubScreen)

		override fun openSolo(gameId: String) {
			controller.openSolo(gameId, this@MinigameHubScreen)?.let { setStatus(it, error = true) }
		}

		override fun relayout() {
			if (::details.isInitialized) layoutAll()
		}
	}

	private companion object {
		const val STATUS_MILLIS = 6_000L
		const val BANNER_HEIGHT = 22
		const val BANNER_TEXT_LEFT = 26
		const val CONTINUE_WIDTH = 64
		const val LIST_SHARE = 0.34
		const val LIST_MIN_WIDTH = 104
		const val LIST_MAX_WIDTH = 150
	}
}
