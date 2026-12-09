package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.Invite
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MinigameController
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.toasts.Toast
import net.minecraft.client.gui.components.toasts.ToastManager
import net.minecraft.world.item.ItemStack

/**
 * A vanilla toast for an incoming invite in the Nebula colours (popup surface, accent strip and bar): game icon, who challenges you, how to answer and
 * a bar for the time left. It hides after [DISPLAY_MILLIS] or as soon as the invite is answered or expires. The
 * controller shows it next to the chat line when `minigameInviteToasts` is on; it plays no sound of its own
 * (the invite cue already did, gated by `minigameSounds`). [showMatch] uses the same toast to announce an online
 * match that started while its screen is not open.
 */
class InviteToast private constructor(
	private val token: String,
	private val relevant: () -> Boolean,
	private val icon: ItemStack?,
	private val title: String,
	private val detail: String,
	private val expiresAtLocal: Long,
	private val lifetimeMillis: Long,
) : Toast {
	private var visibility = Toast.Visibility.SHOW
	private var trimmedFor: Font? = null
	private var titleText = ""
	private var detailText = ""

	override fun getWantedVisibility(): Toast.Visibility = visibility

	override fun update(manager: ToastManager, fullyVisibleForMillis: Long) {
		val shownFor = fullyVisibleForMillis.toDouble() / manager.notificationDisplayTimeMultiplier.coerceAtLeast(MIN_MULTIPLIER)
		visibility = if (!relevant() || shownFor >= DISPLAY_MILLIS || System.currentTimeMillis() >= expiresAtLocal) Toast.Visibility.HIDE else Toast.Visibility.SHOW
	}

	override fun getToken(): Any = token

	override fun width(): Int = WIDTH

	override fun height(): Int = HEIGHT

	override fun extractRenderState(context: GuiGraphicsExtractor, font: Font, fullyVisibleForMillis: Long) {
		if (trimmedFor !== font) {
			trimmedFor = font
			titleText = XclipsenNebulaChrome.trim(font, title, WIDTH - TEXT_LEFT - PADDING)
			detailText = XclipsenNebulaChrome.trim(font, detail, WIDTH - TEXT_LEFT - PADDING)
		}
		val accent = BoardPainter.accent()
		context.fill(0, 0, WIDTH, HEIGHT, XclipsenUiTokens.NEBULA_POPUP)
		context.fill(0, 0, WIDTH, 2, accent.accent)
		BoardPainter.outline(context, 0, 0, WIDTH, HEIGHT, XclipsenUiTokens.NEBULA_BORDER_STRONG)
		icon?.let { context.item(it, PADDING, (HEIGHT - 16) / 2) }
		context.text(font, titleText, TEXT_LEFT, 7, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		context.text(font, detailText, TEXT_LEFT, 18, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		val remaining = (expiresAtLocal - System.currentTimeMillis()).toFloat() / lifetimeMillis
		MinigameUi.drawProgressBar(context, 1, HEIGHT - 3, WIDTH - 1, 2, remaining, accent.translucent)
	}

	companion object {
		private const val WIDTH = 180
		private const val HEIGHT = 32
		private const val PADDING = 8
		private const val TEXT_LEFT = 30
		private const val DISPLAY_MILLIS = 8_000.0
		private const val MIN_MULTIPLIER = 0.1
		private const val DEFAULT_LIFETIME_MILLIS = 60_000L

		/** Shows the toast for [invite] unless one for the same invite is already visible. */
		fun show(controller: MinigameController, invite: Invite) {
			val manager = Minecraft.getInstance().gui.toastManager()
			if (manager.getToast(InviteToast::class.java, invite.inviteId) != null) return
			val definition = MinigameCatalog.find(invite.gameId)
			val sender = invite.from.name + if (invite.from.kind == MatchPlayer.KIND_WEB) " (web)" else ""
			val lifetime = (invite.expiresAt - invite.createdAt).takeIf { invite.createdAt > 0L && it > 0L } ?: DEFAULT_LIFETIME_MILLIS
			manager.addToast(
				InviteToast(
					token = invite.inviteId,
					relevant = { controller.hasIncomingInvite(invite.inviteId) },
					icon = definition?.icon(),
					title = "$sender challenges you",
					detail = "${MinigameCatalog.displayName(invite.gameId)} · /xclipsen game",
					expiresAtLocal = controller.localTime(invite.expiresAt),
					lifetimeMillis = lifetime,
				),
			)
		}

		/**
		 * Announces news of an online match whose screen is not open (it started, the next round began, it ended
		 * while no world was loaded). [token] keeps one toast per piece of news. The bar shows the running turn clock
		 * when there is one; the toast hides early once [relevant] turns false (e.g. the match screen was opened).
		 */
		fun showMatch(token: String, gameId: String, title: String, detail: String, deadlineLocal: Long?, turnMillis: Long?, relevant: () -> Boolean) {
			val manager = Minecraft.getInstance().gui.toastManager()
			if (manager.getToast(InviteToast::class.java, token) != null) return
			// Without a turn clock the bar shows the display time instead.
			val clock = if (deadlineLocal != null && turnMillis != null && turnMillis > 0L) deadlineLocal to turnMillis else null
			manager.addToast(
				InviteToast(
					token = token,
					relevant = relevant,
					icon = MinigameCatalog.find(gameId)?.icon(),
					title = title,
					detail = detail,
					expiresAtLocal = clock?.first ?: (System.currentTimeMillis() + DISPLAY_MILLIS.toLong()),
					lifetimeMillis = clock?.second ?: DISPLAY_MILLIS.toLong(),
				),
			)
		}
	}
}
