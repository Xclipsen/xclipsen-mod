package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.CallResult
import de.xclipsen.ircbridge.minigame.client.Invite
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.gui.screens.Screen

/**
 * Pending invites on the Nebula sub-screen base: incoming and sent invites in the list (with their countdown), the
 * selected one's details on the right, and Accept / Decline (incoming) or Withdraw (sent) in the footer. Rows follow
 * the controller's invite lists (events, and a check once a second); accepting starts the match and the controller
 * switches to the match screen. Back returns to the screen that opened the invites, usually the hub.
 */
class MinigameInvitesScreen(
	parent: Screen?,
	private val controller: MinigameController,
) : XclipsenNebulaSubScreen(parent, controller.mod, ConfigSection.MINIGAMES, "Invites"), MinigameUiScreen {
	private class Row(val invite: Invite, val incoming: Boolean, val item: XclipsenNebulaList.Item)

	private val listener = MinigameController.Listener { event ->
		when (event) {
			is MinigameController.Event.InviteReceived, is MinigameController.Event.InviteResolved -> rebuildRows()
			// A session start or resync replaces the invite lists with only this event; rebuild just when they changed,
			// so unrelated updates keep the selection and focus.
			is MinigameController.Event.StateChanged -> if (invitesChanged()) rebuildRows()
			is MinigameController.Event.Notice -> setStatus(event.message, event.error)
			else -> Unit
		}
	}
	private val rows = ArrayList<Row>()
	/** Invites with an Accept, Deny or Cancel request in flight; their actions are disabled until it returns. */
	private val pendingIds = HashSet<String>()
	private var lastRefreshSecond = -1L

	// The selected invite's details, derived once a second; the notes read these cached strings.
	private var selectedRow: Row? = null
	private var headline = ""
	private var timeText = ""

	private val declineAction = FooterAction(
		"Decline",
		tooltip = "Turn the invite down.",
		visible = { selectedRow?.incoming == true },
		enabled = { selectedIdle() },
	) { selectedRow?.let { respond(it.invite, accept = false) } }
	private val withdrawAction = FooterAction(
		"Withdraw",
		tooltip = "Withdraw your invite.",
		visible = { selectedRow?.incoming == false },
		enabled = { selectedIdle() },
	) { selectedRow?.let { cancel(it.invite) } }
	private val acceptAction = FooterAction(
		"Accept",
		style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
		tooltip = "Accept and start the match.",
		visible = { selectedRow?.incoming == true },
		enabled = { selectedIdle() },
	) { selectedRow?.let { respond(it.invite, accept = true) } }

	private val form = settingsForm {
		group {
			note({ headline.takeIf { selectedRow != null } })
			note({ timeText.takeIf { selectedRow != null } })
		}
	}

	/** The screen to return to; Escape from a screen opened here skips past the invites. */
	val returnScreen: Screen? get() = parent

	init {
		rebuildRows()
	}

	// region Sub-screen hooks

	override fun footerActions(): List<FooterAction> = listOf(declineAction, withdrawAction, acceptAction)

	override fun listCaption(): String = "Pending"

	override fun emptyListText(): String = "No pending invites."

	override fun emptyDetailText(): String = if (rows.isEmpty()) "Invites from other players show up here." else "Select an invite."

	override fun save(closing: Boolean): Boolean = true

	override fun backScreen(): Screen? = parent

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		selectedRow = rows.firstOrNull { it.item === item }
		panel.setForm(if (selectedRow != null) form else null)
		describeSelection(System.currentTimeMillis())
		panel.onValueChanged()
	}

	// endregion

	// region Screen

	override fun added() {
		super.added()
		controller.addListener(listener)
		// Shown again (e.g. back from a match): events while it was hidden never reached the rows.
		if (invitesChanged()) rebuildRows()
	}

	override fun removed() {
		controller.removeListener(listener)
		super.removed()
	}

	override fun tick() {
		super.tick()
		val second = XclipsenMotion.now() / 1000L
		if (second == lastRefreshSecond) return
		// Once a second also catches list changes no event announced, so a gone invite never keeps its row.
		if (invitesChanged()) rebuildRows() else refreshTexts()
	}

	// endregion

	private fun selectedIdle(): Boolean = selectedRow?.let { it.invite.inviteId !in pendingIds } == true

	private fun rebuildRows() {
		val previous = selectedRow?.invite?.inviteId
		val oldItems = rows.associate { it.invite.inviteId to it.item }
		rows.clear()
		controller.incomingInvites().forEach { invite -> rows += Row(invite, incoming = true, oldItems[invite.inviteId] ?: XclipsenNebulaList.Item(invite.inviteId)) }
		controller.outgoingInvites().forEach { invite -> rows += Row(invite, incoming = false, oldItems[invite.inviteId] ?: XclipsenNebulaList.Item(invite.inviteId)) }
		list.setItems(rows.map { it.item })
		refreshTexts()
		val keep = rows.firstOrNull { it.invite.inviteId == previous } ?: rows.firstOrNull()
		if (keep?.item === list.selected) onListSelect(keep?.item) else selectItem(keep?.item, open = false)
	}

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

	/** Row texts with their countdowns, the subtitle and the selected invite's details. */
	private fun refreshTexts() {
		lastRefreshSecond = XclipsenMotion.now() / 1000L
		val now = System.currentTimeMillis()
		val incoming = rows.count { it.incoming }
		setSubtitle("$incoming incoming · ${rows.size - incoming} sent")
		for (row in rows) {
			val invite = row.invite
			val other = if (row.incoming) invite.from else invite.to
			val web = if (other.kind == MatchPlayer.KIND_WEB) " (web)" else ""
			val item = row.item
			// The marker says the direction; the name stays readable next to it.
			item.title = "${other.name}$web"
			item.subtitle = "${MinigameCatalog.displayName(invite.gameId)} · ${MatchPresentation.clock(controller.localTime(invite.expiresAt) - now)} left"
			item.itemIcon = item.itemIcon ?: MinigameCatalog.find(invite.gameId)?.icon()
			item.marker = if (row.incoming) INCOMING_MARKER else SENT_MARKER
			item.markerColor = if (row.incoming) 0 else XclipsenUiTokens.NEBULA_TEXT_DISABLED
			item.dimmed = invite.inviteId in pendingIds
		}
		list.invalidateText()
		describeSelection(now)
	}

	private fun describeSelection(now: Long) {
		val row = selectedRow ?: return
		val invite = row.invite
		val game = MinigameCatalog.displayName(invite.gameId)
		headline = if (row.incoming) "${invite.from.name} challenges you to $game." else "You invited ${invite.to.name} to $game."
		timeText = "Expires in ${MatchPresentation.clock(controller.localTime(invite.expiresAt) - now)}"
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
			refreshTexts()
		}
		if (accept) controller.acceptInvite(invite.inviteId, callback) else controller.denyInvite(invite.inviteId, callback)
		refreshTexts()
	}

	private fun cancel(invite: Invite) {
		if (!pendingIds.add(invite.inviteId)) return
		controller.cancelInvite(invite.inviteId) { result ->
			pendingIds.remove(invite.inviteId)
			if (result is CallResult.Failure) setStatus(result.message, error = true)
			refreshTexts()
		}
		refreshTexts()
	}

	private companion object {
		const val INCOMING_MARKER = "Incoming"
		const val SENT_MARKER = "Sent"
	}
}
