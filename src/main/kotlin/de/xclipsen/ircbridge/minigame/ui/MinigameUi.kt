package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenNebulaChrome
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

	/**
	 * Wraps [paragraphs] at word boundaries into lines of at most [width] pixels; a word longer than a line is trimmed.
	 * Allocates, so call it once per text or width change, never per frame.
	 */
	fun wrap(font: Font, paragraphs: List<String>, width: Int): List<String> {
		if (width <= 0) return emptyList()
		val lines = ArrayList<String>()
		for (paragraph in paragraphs) {
			val current = StringBuilder()
			for (word in paragraph.split(' ')) {
				if (current.isNotEmpty() && font.width(current.toString() + " " + word) > width) {
					lines += XclipsenNebulaChrome.trim(font, current.toString(), width)
					current.setLength(0)
				}
				if (current.isNotEmpty()) current.append(' ')
				current.append(word)
			}
			if (current.isNotEmpty()) lines += XclipsenNebulaChrome.trim(font, current.toString(), width)
		}
		return lines
	}
}

/**
 * Text shown over a fixed number of one-line form notes (a settings form's note is one line): the lines are wrapped
 * once per text or width change, and each slot returns the same string instance until then, as notes require. A text
 * longer than the slots ends in the last slot, trimmed.
 */
internal class WrappedNotes(val slots: Int) {
	private val lines = arrayOfNulls<String>(slots)
	private var source: List<String>? = null
	private var width = -1

	fun line(index: Int): String? = lines.getOrNull(index)

	/** Re-wraps when [paragraphs] (compared by identity) or [width] changed; true when the lines changed. */
	fun update(font: Font, paragraphs: List<String>, width: Int): Boolean {
		if (paragraphs === source && width == this.width) return false
		source = paragraphs
		this.width = width
		val wrapped = MinigameUi.wrap(font, paragraphs, width)
		for (index in 0 until slots) {
			lines[index] = when {
				index < slots - 1 || wrapped.size <= slots -> wrapped.getOrNull(index)
				else -> XclipsenNebulaChrome.trim(font, wrapped.subList(index, wrapped.size).joinToString(" "), width)
			}
		}
		return true
	}
}
