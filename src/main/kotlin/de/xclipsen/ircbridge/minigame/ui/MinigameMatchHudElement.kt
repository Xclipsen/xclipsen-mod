package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * "Connect Four vs Steve — your turn 0:42" while an online match runs and its match screen is closed, so a turn
 * is not missed while doing something else. Plain text with a shadow; the text is rebuilt only when the match
 * or the displayed second changes.
 */
object MinigameMatchHudElement : XclipsenHudElement(id = "minigame_match", displayName = "Minigame Match") {
	private const val SAMPLE = "Connect Four vs Steve — your turn 0:42"

	private var cachedFor: MatchSnapshot? = null
	private var cachedSecond = Long.MIN_VALUE
	private var cachedText = ""

	override fun isEnabled(config: BridgeConfig): Boolean = config.minigamesOnline

	override fun shouldDraw(config: BridgeConfig): Boolean =
		isEnabled(config) && activeSnapshot() != null && Minecraft.getInstance().gui.screen() !is MatchScreen

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val text = if (example) SAMPLE else activeSnapshot()?.let(::textFor) ?: SAMPLE
		context.text(font, text, 0, 0, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, true)
		return font.width(text).toFloat() to font.lineHeight.toFloat()
	}

	private fun activeSnapshot(): MatchSnapshot? =
		XclipsenIrcBridgeClient.instance?.minigames()?.onlineMatch?.snapshot?.takeIf { it.status == MatchStatus.ACTIVE }

	private fun textFor(snapshot: MatchSnapshot): String {
		val now = System.currentTimeMillis()
		// Keyed on the clock's displayed second, so the countdown text changes exactly when it should.
		val second = snapshot.turnDeadlineMillis?.let { (it - now + 999L) / 1000L } ?: 0L
		if (snapshot !== cachedFor || second != cachedSecond) {
			cachedFor = snapshot
			cachedSecond = second
			cachedText = MatchPresentation.summary(MinigameCatalog.displayName(snapshot.gameId), snapshot, now)
		}
		return cachedText
	}
}
