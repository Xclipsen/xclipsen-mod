package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenAccentPalette
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The match screen's player bar: the local player's card on the left, the opponent's on the right, the turn clock
 * (online) or "VS" between them and a countdown bar below. The cards are Nebula cards; the acting seat's card takes the
 * accent's selected surface and a breathing underline in its seat colour, so whose turn it is reads at a glance while
 * the seat colours stay the games' own. Texts are prepared in [refresh] (snapshot change, tick, resize) so [render]
 * only draws.
 */
internal class MatchPlayerBar {
	private var left = 0
	private var top = 0
	private var right = 0
	private var showClockBar = false

	private val names = arrayOf("", "")
	private val labels = arrayOf("", "")
	private val scoreTexts = arrayOf("", "")
	private val colors = IntArray(2)
	private val acting = BooleanArray(2)
	private val offline = BooleanArray(2)
	private var mySeat = 0
	private var centerText = "VS"
	private var centerColor = XclipsenUiTokens.NEBULA_TEXT_MUTED
	private var clockFraction = 0f
	/** Ten seconds left on the own turn: the clock turns to the danger colour (otherwise it uses the accent). */
	private var clockUrgent = false
	private var clockVisible = false

	// Without the server's turn length (turnDurationMillis), the bar compares the remaining time with the turn as first seen.
	private var trackedDeadline: Long? = null
	private var trackedSince = 0L

	val height: Int get() = CARD_HEIGHT + if (showClockBar) CLOCK_GAP + CLOCK_HEIGHT else 0

	fun layout(left: Int, top: Int, right: Int, mode: MatchMode) {
		this.left = left
		this.top = top
		this.right = right
		showClockBar = mode == MatchMode.ONLINE
	}

	fun refresh(font: Font, snapshot: MatchSnapshot, definition: VersusGameDefinition<*, *>, scores: IntArray?, nowMillis: Long) {
		mySeat = snapshot.mySeat
		val textWidth = cardWidth() - PADDING * 2 - SWATCH - GAP * 3
		for (seat in 0..1) {
			val player = snapshot.players.getOrNull(seat)
			labels[seat] = definition.seatLabel(seat, snapshot)
			colors[seat] = definition.seatColor(seat, snapshot)
			scoreTexts[seat] = scores?.getOrNull(seat)?.toString().orEmpty()
			acting[seat] = snapshot.status == MatchStatus.ACTIVE && seat in snapshot.actors
			offline[seat] = snapshot.mode == MatchMode.ONLINE && player?.online == false
			val name = player?.name.orEmpty() + if (player?.kind == MatchPlayer.KIND_WEB) " (web)" else ""
			val reserved = font.width(labels[seat]) + font.width(scoreTexts[seat]) + GAP * 2
			names[seat] = XclipsenNebulaChrome.trim(font, name, (textWidth - reserved).coerceAtLeast(0))
		}
		refreshClock(snapshot, nowMillis)
	}

	private fun refreshClock(snapshot: MatchSnapshot, nowMillis: Long) {
		val deadline = snapshot.turnDeadlineMillis?.takeIf { snapshot.status == MatchStatus.ACTIVE }
		if (deadline != trackedDeadline) {
			trackedDeadline = deadline
			trackedSince = nowMillis
		}
		clockVisible = deadline != null
		if (deadline == null) {
			centerText = "VS"
			centerColor = XclipsenUiTokens.NEBULA_TEXT_MUTED
			clockUrgent = false
			return
		}
		val remaining = deadline - nowMillis
		clockFraction = MatchPresentation.clockFraction(remaining, snapshot.turnDurationMillis ?: (deadline - trackedSince))
		clockUrgent = snapshot.isMyTurn && remaining < URGENT_MILLIS
		centerText = MatchPresentation.clock(remaining)
		centerColor = if (clockUrgent) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_PRIMARY
	}

	fun render(context: GuiGraphicsExtractor, font: Font, nowMillis: Long, accent: XclipsenAccentPalette) {
		val cardWidth = cardWidth()
		drawCard(context, font, mySeat, left, left + cardWidth, mirrored = false, nowMillis, accent)
		drawCard(context, font, 1 - mySeat, right - cardWidth, right, mirrored = true, nowMillis, accent)
		val centerX = (left + right) / 2
		context.centeredText(font, centerText, centerX, top + (CARD_HEIGHT - font.lineHeight) / 2 + 1, centerColor)
		if (showClockBar && clockVisible) {
			MinigameUi.drawProgressBar(context, left, top + CARD_HEIGHT + CLOCK_GAP, right, CLOCK_HEIGHT, clockFraction, if (clockUrgent) XclipsenUiTokens.NEBULA_DANGER else accent.accent)
		}
	}

	private fun drawCard(context: GuiGraphicsExtractor, font: Font, seat: Int, cardLeft: Int, cardRight: Int, mirrored: Boolean, nowMillis: Long, accent: XclipsenAccentPalette) {
		val bottom = top + CARD_HEIGHT
		val radius = XclipsenUiTokens.RADIUS_CONTROL
		XclipsenShapes.roundedRect(context, cardLeft, top, cardRight, bottom, radius, if (acting[seat]) accent.selectedSurface else XclipsenUiTokens.NEBULA_CARD)
		XclipsenShapes.roundedFrame(context, cardLeft, top, cardRight, bottom, radius, if (acting[seat]) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER)
		if (acting[seat]) {
			// The acting seat's underline breathes gently so the turn is visible at a glance.
			val strength = XclipsenMotion.lerp(0.55f, 1f, XclipsenMotion.pulse(nowMillis))
			context.fill(cardLeft + radius, bottom - 2, cardRight - radius, bottom - 1, XclipsenMotion.fade(colors[seat], strength))
		}
		val textY = top + (CARD_HEIGHT - font.lineHeight) / 2 + 1
		val swatchY = top + (CARD_HEIGHT - SWATCH) / 2
		val nameColor = when {
			offline[seat] -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
			acting[seat] -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
		}
		if (!mirrored) {
			var x = cardLeft + PADDING
			BoardPainter.disc(context, x + SWATCH / 2f, swatchY + SWATCH / 2f, SWATCH / 2f, colors[seat])
			x += SWATCH + GAP
			context.text(font, names[seat], x, textY, nameColor, false)
			x += font.width(names[seat]) + GAP
			context.text(font, labels[seat], x, textY, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			context.text(font, scoreTexts[seat], cardRight - PADDING - font.width(scoreTexts[seat]), textY, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		} else {
			var x = cardRight - PADDING - SWATCH
			BoardPainter.disc(context, x + SWATCH / 2f, swatchY + SWATCH / 2f, SWATCH / 2f, colors[seat])
			x -= GAP + font.width(names[seat])
			context.text(font, names[seat], x, textY, nameColor, false)
			x -= GAP + font.width(labels[seat])
			context.text(font, labels[seat], x, textY, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			context.text(font, scoreTexts[seat], cardLeft + PADDING, textY, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		}
	}

	private fun cardWidth(): Int = ((right - left - CENTER_WIDTH) / 2).coerceAtLeast(1)

	private companion object {
		const val CARD_HEIGHT = 22
		const val CENTER_WIDTH = 44
		const val PADDING = 6
		const val SWATCH = 8
		const val GAP = 5
		const val CLOCK_GAP = 3
		const val CLOCK_HEIGHT = 2
		const val URGENT_MILLIS = 10_000L
	}
}
