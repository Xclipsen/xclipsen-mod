package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** A centred window of a minigame screen in GUI pixels. */
data class WindowBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
	val width: Int get() = right - left
	val height: Int get() = bottom - top
	val bodyTop: Int get() = top + XclipsenScreenChrome.HEADER_HEIGHT
	val footerTop: Int get() = bottom - XclipsenScreenChrome.FOOTER_HEIGHT
	val innerLeft: Int get() = left + XclipsenUiTokens.SPACING_MD
	val innerRight: Int get() = right - XclipsenUiTokens.SPACING_MD
}

/** Layout and drawing pieces shared by the hub, match, invite and solo screens. */
object MinigameUi {
	/** How long a notice stays in a footer status line. */
	const val NOTICE_MILLIS = 4_500L

	/** The window size the hub and the solo screens aim for; smaller screens shrink it. */
	const val HUB_WIDTH = 440
	const val HUB_HEIGHT = 270

	/** Board screens get a little more room so 8×8 and two-board games stay readable. */
	const val MATCH_WIDTH = 480
	const val MATCH_HEIGHT = 320

	/** Centres a window of at most [maxWidth] × [maxHeight] and shrinks it to fit the screen with a margin. */
	fun window(screenWidth: Int, screenHeight: Int, maxWidth: Int, maxHeight: Int): WindowBox {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val width = maxWidth.coerceAtMost(screenWidth - margin * 2).coerceAtLeast(MIN_WIDTH.coerceAtMost(screenWidth))
		val height = maxHeight.coerceAtMost(screenHeight - margin * 2).coerceAtLeast(MIN_HEIGHT.coerceAtMost(screenHeight))
		val left = (screenWidth - width) / 2
		val top = (screenHeight - height) / 2
		return WindowBox(left, top, left + width, top + height)
	}

	/** Backdrop, window, header and the footer divider; returns the header bottom. */
	fun drawFrame(context: GuiGraphicsExtractor, font: Font, screenWidth: Int, screenHeight: Int, box: WindowBox, title: String, subtitle: String?): Int {
		XclipsenScreenChrome.drawBackdrop(context, screenWidth, screenHeight)
		val headerBottom = XclipsenScreenChrome.drawWindow(context, font, box.left, box.top, box.right, box.bottom, title, subtitle)
		XclipsenScreenChrome.drawFooterDivider(context, box.left, box.right, box.footerTop)
		return headerBottom
	}

	/** The text baseline of the footer status, aligned with the footer buttons. */
	fun footerTextY(font: Font, box: WindowBox): Int =
		XclipsenScreenChrome.footerButtonY(box.bottom) + (XclipsenUiTokens.CONTROL_HEIGHT - font.lineHeight) / 2 + 1

	fun toneColor(tone: MatchPresentation.Tone): Int = when (tone) {
		MatchPresentation.Tone.ACTIVE -> XclipsenUiTokens.TEXT_WHITE
		MatchPresentation.Tone.WAITING -> XclipsenUiTokens.TEXT_MUTED
		MatchPresentation.Tone.SUCCESS -> XclipsenUiTokens.TEXT_SUCCESS
		MatchPresentation.Tone.FAILURE -> XclipsenUiTokens.TEXT_ERROR
		MatchPresentation.Tone.NEUTRAL -> XclipsenUiTokens.TEXT_PRIMARY
	}

	/** Draws [text] centred on [centerX] at [scale] (e.g. 2 for a lobby code); [y] is the top edge. */
	fun drawScaledCentered(context: GuiGraphicsExtractor, font: Font, text: String, centerX: Int, y: Int, scale: Float, color: Int, shadow: Boolean = false) {
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(centerX.toFloat(), y.toFloat())
		pose.scale(scale, scale)
		context.text(font, text, -font.width(text) / 2, 0, color, shadow)
		pose.popMatrix()
	}

	/** A thin horizontal progress bar, e.g. a turn clock or an invite countdown. */
	fun drawProgressBar(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, height: Int, fraction: Float, color: Int) {
		context.fill(left, top, right, top + height, XclipsenUiTokens.SWITCH_TRACK_OFF)
		val filled = left + ((right - left) * fraction.coerceIn(0f, 1f)).toInt()
		if (filled > left) context.fill(left, top, filled, top + height, color)
	}

	private const val MIN_WIDTH = 240
	private const val MIN_HEIGHT = 160
}
