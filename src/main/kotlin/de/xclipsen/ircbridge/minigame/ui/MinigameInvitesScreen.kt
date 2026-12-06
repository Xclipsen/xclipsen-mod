package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.CallResult
import de.xclipsen.ircbridge.minigame.client.Invite
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

/**
 * Pending invites: incoming ones with Accept / Deny and a countdown, outgoing ones with Cancel. Rows are rebuilt
 * when the invite lists change; accepting starts the match and the controller switches to the match screen.
 */
class MinigameInvitesScreen(
	private val parent: Screen?,
	private val controller: MinigameController,
) : Screen(Component.literal("Invites")), MinigameUiScreen {
	/** [buttons] are laid out right-aligned in order, each with its fixed width. */
	private class Row(val invite: Invite, val incoming: Boolean, val buttons: List<Pair<XclipsenChipButton, Int>>) {
		var contentY = 0
		var title = ""
		var detail = ""
		var fraction = 0f
	}

	private val listener = MinigameController.Listener { event ->
		when (event) {
			is MinigameController.Event.InviteReceived, is MinigameController.Event.InviteResolved -> rebuildRows()
			// A session start or resync replaces the invite lists with only this event; rebuild just when they changed,
			// so unrelated updates keep the buttons (and their focus and hover).
			is MinigameController.Event.StateChanged -> if (invitesChanged()) rebuildRows()
			is MinigameController.Event.Notice -> setStatus(event.message, event.error)
			else -> Unit
		}
	}
	private val area = ScrollArea(scrollStep = ROW_HEIGHT)
	private val rows = ArrayList<Row>()
	/** Invites with an Accept, Deny or Cancel request in flight; their buttons are disabled until it returns. */
	private val pendingIds = HashSet<String>()
	private var box = WindowBox(0, 0, 0, 0)
	private var subtitle = ""
	private var status = ""
	private var statusError = false
	private var lastRefreshSecond = -1L
	private lateinit var backButton: XclipsenChipButton

	val returnScreen: Screen? get() = parent

	override fun init() {
		super.init()
		backButton = addRenderableWidget(XclipsenChipButton.text("Back") { onClose() })
		rebuildRows()
	}

	override fun added() {
		super.added()
		controller.addListener(listener)
		// Shown again (e.g. back from a match): events while it was hidden never reached the rows.
		if (::backButton.isInitialized && invitesChanged()) rebuildRows()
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
		if (second == lastRefreshSecond) return
		// Once a second also catches list changes no event announced, so a gone invite never keeps its row.
		if (invitesChanged()) rebuildRows() else layoutAll()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		MinigameUi.drawFrame(context, font, width, height, box, title.string, subtitle)
		XclipsenScreenChrome.drawPane(context, font, area.left - 1, area.top - 1, area.right + 1, area.bottom + 1)
		area.beginClip(context)
		if (rows.isEmpty()) {
			context.centeredText(font, "No pending invites.", (area.left + area.right) / 2, area.top + XclipsenUiTokens.SPACING_LG, XclipsenUiTokens.TEXT_MUTED)
		}
		for (row in rows) drawRow(context, row)
		area.renderWidgets(context, mouseX, mouseY, delta)
		area.endClip(context)
		XclipsenScreenChrome.drawStatus(context, font, status, box.innerLeft, MinigameUi.footerTextY(font, box), backButton.x - box.innerLeft - XclipsenUiTokens.SPACING_SM, statusError)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean =
		area.guardClick(click.x(), click.y()) { super.mouseClicked(click, doubled) }

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (area.contains(mouseX, mouseY)) {
			if (area.scrollByWheel(verticalAmount)) layoutAll()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		val handled = super.keyPressed(input)
		if ((focused as? AbstractWidget)?.let(area::reveal) == true) layoutAll()
		return handled
	}

	private fun rebuildRows() {
		if (!::backButton.isInitialized) return
		for (row in rows) row.buttons.forEach { (button, _) ->
			area.disown(button)
			removeWidget(button)
		}
		rows.clear()
		controller.incomingInvites().forEach { invite ->
			rows += Row(invite, incoming = true, buttons = listOf(
				button("Accept", XclipsenChipButton.Style.PRIMARY) { respond(invite, accept = true) } to ACCEPT_WIDTH,
				button("Deny", XclipsenChipButton.Style.DANGER) { respond(invite, accept = false) } to BUTTON_WIDTH,
			))
		}
		controller.outgoingInvites().forEach { invite ->
			rows += Row(invite, incoming = false, buttons = listOf(button("Cancel", XclipsenChipButton.Style.DANGER) { cancel(invite) } to BUTTON_WIDTH))
		}
		layoutAll()
	}

	private fun button(label: String, style: XclipsenChipButton.Style, onPress: () -> Unit): XclipsenChipButton =
		addWidget(area.own(XclipsenChipButton.text(label, style, onPress = onPress)))

	/** True when the controller's invites differ from the rows (added, gone or updated, e.g. after a resync). */
	private fun invitesChanged(): Boolean {
		val incoming = controller.incomingInvites()
		val outgoing = controller.outgoingInvites()
		if (rows.size != incoming.size + outgoing.size) return true
		return rows.indices.any { index ->
			val row = rows[index]
			row.invite != (if (index < incoming.size) incoming[index] else outgoing[index - incoming.size]) || row.incoming != index < incoming.size
		}
	}

	private fun respond(invite: Invite, accept: Boolean) {
		// One request per invite: a double click would otherwise end in a red "already accepted/denied".
		if (!pendingIds.add(invite.inviteId)) return
		val callback: (CallResult<Unit>) -> Unit = { result ->
			pendingIds.remove(invite.inviteId)
			when (result) {
				is CallResult.Success -> if (!accept) setStatus("Declined the invite from ${invite.from.name}.", error = false)
				is CallResult.Failure -> setStatus(result.message, error = true)
			}
			layoutAll()
		}
		if (accept) controller.acceptInvite(invite.inviteId, callback) else controller.denyInvite(invite.inviteId, callback)
		layoutAll()
	}

	private fun cancel(invite: Invite) {
		if (!pendingIds.add(invite.inviteId)) return
		controller.cancelInvite(invite.inviteId) { result ->
			pendingIds.remove(invite.inviteId)
			if (result is CallResult.Failure) setStatus(result.message, error = true)
			layoutAll()
		}
		layoutAll()
	}

	private fun setStatus(message: String, error: Boolean) {
		status = message
		statusError = error
	}

	private fun layoutAll() {
		lastRefreshSecond = XclipsenMotion.now() / 1000L
		box = MinigameUi.window(width, height, WINDOW_WIDTH, WINDOW_HEIGHT)
		val incoming = rows.count { it.incoming }
		subtitle = "$incoming incoming · ${rows.size - incoming} sent"
		val left = box.left + XclipsenUiTokens.SPACING_SM + 1
		val right = box.right - XclipsenUiTokens.SPACING_SM - 1
		area.setViewport(left, box.bodyTop + XclipsenUiTokens.SPACING_SM + 1, right, box.footerTop - XclipsenUiTokens.SPACING_SM - 1)
		val now = System.currentTimeMillis()
		do {
			area.beginLayout()
			var y = 0
			for (row in rows) {
				row.contentY = y
				var buttonRight = right - ScrollArea.SCROLLBAR_SPACE - XclipsenUiTokens.SPACING_XS
				val idle = row.invite.inviteId !in pendingIds
				for ((button, buttonWidth) in row.buttons.asReversed()) {
					area.place(button, buttonRight - buttonWidth, y + (ROW_HEIGHT - BUTTON_HEIGHT) / 2, buttonWidth, BUTTON_HEIGHT)
					button.active = idle
					buttonRight -= buttonWidth + XclipsenUiTokens.SPACING_XS
				}
				describe(row, now, buttonRight - (left + TEXT_LEFT) - XclipsenUiTokens.SPACING_SM)
				y += ROW_HEIGHT + ROW_GAP
			}
		} while (area.endLayout(y))
		XclipsenScreenChrome.layoutFooter(box.right, box.bottom, backButton)
	}

	private fun describe(row: Row, now: Long, textWidth: Int) {
		val invite = row.invite
		val other = if (row.incoming) invite.from else invite.to
		val web = if (other.kind == MatchPlayer.KIND_WEB) " (web)" else ""
		val game = MinigameCatalog.displayName(invite.gameId)
		val remaining = controller.localTime(invite.expiresAt) - now
		val total = (invite.expiresAt - invite.createdAt).takeIf { invite.createdAt > 0L && it > 0L } ?: DEFAULT_INVITE_MILLIS
		row.fraction = remaining.toFloat() / total
		row.title = XclipsenControlRenderer.trimToWidth(font, if (row.incoming) "${other.name}$web challenges you" else "Waiting for ${other.name}$web", textWidth)
		row.detail = XclipsenControlRenderer.trimToWidth(font, "$game · ${MatchPresentation.clock(remaining)} left", textWidth)
	}

	private fun drawRow(context: GuiGraphicsExtractor, row: Row) {
		val top = area.screenY(row.contentY)
		val left = area.left
		val right = area.right - ScrollArea.SCROLLBAR_SPACE
		context.fill(left, top, right, top + ROW_HEIGHT, XclipsenUiTokens.SURFACE_SETTING)
		MinigameCatalog.find(row.invite.gameId)?.let { context.item(it.icon(), left + 5, top + (ROW_HEIGHT - 16) / 2 - 1) }
		context.text(font, row.title, left + TEXT_LEFT, top + 4, if (row.incoming) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY, false)
		context.text(font, row.detail, left + TEXT_LEFT, top + 14, XclipsenUiTokens.TEXT_MUTED, false)
		MinigameUi.drawProgressBar(context, left, top + ROW_HEIGHT - 2, right, 2, row.fraction, if (row.incoming) XclipsenUiTokens.ACCENT else XclipsenUiTokens.ACCENT_TRANSLUCENT)
	}

	private companion object {
		const val WINDOW_WIDTH = 340
		const val WINDOW_HEIGHT = 220
		const val ROW_HEIGHT = 28
		const val ROW_GAP = 3
		const val TEXT_LEFT = 26
		const val BUTTON_HEIGHT = 16
		const val BUTTON_WIDTH = 48
		const val ACCEPT_WIDTH = 56
		const val DEFAULT_INVITE_MILLIS = 60_000L
	}
}
