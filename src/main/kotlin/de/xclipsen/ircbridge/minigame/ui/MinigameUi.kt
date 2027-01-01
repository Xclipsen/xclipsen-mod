package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Drawing and text pieces shared by the hub, match, invite and solo screens (all on the Nebula sub-screen base). */
object MinigameUi {
	/** How long a notice stays in a footer status line. */
	const val NOTICE_MILLIS = 4_500L

	fun toneColor(tone: MatchPresentation.Tone): Int = when (tone) {
		MatchPresentation.Tone.ACTIVE -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
		MatchPresentation.Tone.WAITING -> XclipsenUiTokens.NEBULA_TEXT_MUTED
		MatchPresentation.Tone.SUCCESS -> XclipsenUiTokens.NEBULA_SUCCESS
		MatchPresentation.Tone.FAILURE -> XclipsenUiTokens.NEBULA_DANGER
		MatchPresentation.Tone.NEUTRAL -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
	}

	/** Draws [text] centred on [centerX] at [scale] (e.g. 2 for a result title); [y] is the top edge. */
	fun drawScaledCentered(context: GuiGraphicsExtractor, font: Font, text: String, centerX: Int, y: Int, scale: Float, color: Int, shadow: Boolean = false) {
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(centerX.toFloat(), y.toFloat())
		pose.scale(scale, scale)
		context.text(font, text, -font.width(text) / 2, 0, color, shadow)
		pose.popMatrix()
	}

	/** A thin horizontal progress bar on the Nebula track, e.g. a turn clock or an invite countdown. */
	fun drawProgressBar(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, height: Int, fraction: Float, color: Int) {
		context.fill(left, top, right, top + height, XclipsenUiTokens.NEBULA_TRACK)
		val filled = left + ((right - left) * fraction.coerceIn(0f, 1f)).toInt()
		if (filled > left) context.fill(left, top, filled, top + height, color)
	}
}
