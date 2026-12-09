package de.xclipsen.ircbridge.minigame.games.rps

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.MinigameUi
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.item.ItemStack
import kotlin.math.floor

/** A card's rectangle on screen after its bob, pop and turn, in GUI pixels; reused every frame. */
internal class CardBox {
	var left: Float = 0f
		private set
	var top: Float = 0f
		private set
	var right: Float = 0f
		private set
	var bottom: Float = 0f
		private set

	/** Horizontal squash of a turning card (1 = flat); icons and emblems shrink with it. */
	var squash: Float = 1f
		private set
	var scale: Float = 1f
		private set

	val centerX: Float get() = (left + right) / 2f
	val centerY: Float get() = (top + bottom) / 2f
	val width: Float get() = right - left
	val height: Float get() = bottom - top

	/** True when the card faces the viewer at its normal size, so printed text fits it. */
	val settled: Boolean get() = squash >= SETTLED && scale >= SETTLED && scale <= 2f - SETTLED

	/** Places a card of [width] × [height] at [left], [top], turned by [squash], scaled by [scale] and raised by [rise]. */
	fun place(left: Int, top: Int, width: Int, height: Int, squash: Float, scale: Float, rise: Float) {
		val halfWidth = width * squash * scale / 2f
		val halfHeight = height * scale / 2f
		val centerX = left + width / 2f
		val centerY = top + height / 2f - rise
		this.left = centerX - halfWidth
		this.right = centerX + halfWidth
		this.top = centerY - halfHeight
		this.bottom = centerY + halfHeight
		this.squash = squash
		this.scale = scale
	}

	private companion object {
		const val SETTLED = 0.97f
	}
}

/**
 * Draws the Rock Paper Scissors pieces: pearl-faced cards with the choice's item, indigo card backs with a "?" or a
 * ready check, your empty slot, halos, the centre arrow and item icons snapped to physical pixels. Fills and items
 * share a GUI stratum in which items always land on top, so fading an item needs a veil in a later stratum: [dim]
 * queues veils and [flushOverlays] draws them all after one [GuiGraphicsExtractor.nextStratum].
 */
internal class RockPaperScissorsPainter {
	private var guiScale = 1
	private var radius = 3f
	private var edge = 1f
	private var cardIcon = 16f
	private var cardHeight = 0
	private var showLabel = false
	private val labelWidths = IntArray(3)

	private val overlayRects = FloatArray(MAX_OVERLAYS * 5)
	private val overlayColors = IntArray(MAX_OVERLAYS)
	private var overlayCount = 0

	fun resize(layout: RockPaperScissorsLayout, font: Font) {
		guiScale = layout.guiScale
		cardHeight = layout.cardHeight
		radius = (layout.cardWidth * RADIUS_SHARE).coerceIn(2f, MAX_RADIUS)
		edge = if (layout.cardWidth >= WIDE_EDGE_CARD) 2f else 1f
		cardIcon = layout.cardIcon
		for (choice in RpsChoice.entries) labelWidths[choice.ordinal] = font.width(LABELS[choice.ordinal])
		showLabel = layout.showCardLabel && labelWidths.max() + (edge + LABEL_MARGIN) * 2 <= layout.cardWidth
	}

	/** A face-up card showing [choice] with an [edgeColor] rim. */
	fun face(context: GuiGraphicsExtractor, font: Font, box: CardBox, choice: RpsChoice, edgeColor: Int) {
		val r = radius * box.scale
		BoardPainter.roundedRect(context, box.left, box.top, box.right, box.bottom, r, edgeColor)
		val rim = edge * box.scale
		BoardPainter.roundedRect(context, box.left + rim, box.top + rim, box.right - rim, box.bottom - rim, (r - rim).coerceAtLeast(0f), RockPaperScissorsGame.CARD_FACE)
		val label = showLabel && box.settled
		val iconSize = cardIcon * box.scale * box.squash
		val contentHeight = if (label) cardIcon + LABEL_GAP + LABEL_HEIGHT else cardIcon
		val iconCenterY = if (label) box.centerY - contentHeight / 2f + cardIcon / 2f else box.centerY
		icon(context, RockPaperScissorsGame.choiceIcon(choice), box.centerX, iconCenterY, iconSize)
		if (label) {
			val x = Math.round(box.centerX - labelWidths[choice.ordinal] / 2f)
			val y = Math.round(box.centerY + contentHeight / 2f - LABEL_HEIGHT)
			context.text(font, LABELS[choice.ordinal], x, y, RockPaperScissorsGame.CARD_INK, false)
		}
	}

	/**
	 * A face-down card. [ready] > 0 shows the check of a locked-in pick at that pop size; otherwise a "?" emblem, with
	 * three waiting dots of which [waitingStep] (0..2) is lit, or none for -1.
	 */
	fun back(context: GuiGraphicsExtractor, font: Font, box: CardBox, ready: Float, waitingStep: Int) {
		val r = radius * box.scale
		BoardPainter.roundedRect(context, box.left, box.top, box.right, box.bottom, r, RockPaperScissorsGame.CARD_BACK)
		val inset = (minOf(box.width, box.height) * TRIM_SHARE).coerceAtLeast(2f)
		val line = box.scale.coerceAtLeast(0.5f)
		if (box.width > inset * 2 + line * 2) {
			BoardPainter.roundedRect(context, box.left + inset, box.top + inset, box.right - inset, box.bottom - inset, (r - inset / 2f).coerceAtLeast(1f), RockPaperScissorsGame.CARD_BACK_TRIM)
			BoardPainter.roundedRect(
				context, box.left + inset + line, box.top + inset + line, box.right - inset - line, box.bottom - inset - line,
				(r - inset / 2f - line).coerceAtLeast(0.5f), RockPaperScissorsGame.CARD_BACK,
			)
		}
		// The emblem keeps its round shape while the card turns; it shrinks with the squash instead.
		val emblem = minOf(box.width / box.squash.coerceAtLeast(MIN_SQUASH), box.height) * EMBLEM_SHARE * box.squash
		if (emblem < 1f) return
		val centerX = box.centerX
		val centerY = box.centerY
		if (ready > 0f) {
			BoardPainter.disc(context, centerX, centerY, emblem * ready, RockPaperScissorsGame.RIVAL_COLOR)
			check(context, centerX, centerY, emblem * CHECK_SHARE * ready, (emblem * STROKE_SHARE).coerceAtLeast(1.5f), RockPaperScissorsGame.CARD_BACK)
			return
		}
		BoardPainter.ring(context, centerX, centerY, emblem, (emblem * STROKE_SHARE).coerceAtLeast(1f), RockPaperScissorsGame.CARD_BACK_TRIM)
		if (!box.settled) return
		val textScale = if (emblem >= LARGE_MARK_EMBLEM) 2f else 1f
		MinigameUi.drawScaledCentered(context, font, "?", Math.round(centerX), Math.round(centerY - textScale * GLYPH_HALF_HEIGHT), textScale, RockPaperScissorsGame.CARD_BACK_TRIM)
		if (waitingStep >= 0) waitingDots(context, centerX, centerY + emblem + (box.bottom - centerY - emblem) / 2f, waitingStep)
	}

	/** Your card before you pick: an empty slot with a "?" and an [outline] that invites a choice. */
	fun slot(context: GuiGraphicsExtractor, font: Font, box: CardBox, outline: Int) {
		val r = radius * box.scale
		BoardPainter.roundedRect(context, box.left, box.top, box.right, box.bottom, r, outline)
		BoardPainter.roundedRect(context, box.left + 1f, box.top + 1f, box.right - 1f, box.bottom - 1f, (r - 1f).coerceAtLeast(0f), SLOT_FILL)
		if (!box.settled) return
		val textScale = if (cardHeight >= LARGE_MARK_CARD) 2f else 1f
		MinigameUi.drawScaledCentered(context, font, "?", Math.round(box.centerX), Math.round(box.centerY - textScale * GLYPH_HALF_HEIGHT), textScale, BoardPainter.HINT_TEXT)
	}

	/** A ring of [width] GUI pixels around [box]; draw it before the card. */
	fun halo(context: GuiGraphicsExtractor, box: CardBox, width: Float, color: Int) {
		BoardPainter.roundedRect(context, box.left - width, box.top - width, box.right + width, box.bottom + width, radius * box.scale + width, color)
	}

	/** Queues a veil of [color] over [box] for [flushOverlays], e.g. to fade a ghost card or dim the round's loser. */
	fun dim(box: CardBox, color: Int) {
		dim(box.left, box.top, box.right, box.bottom, radius * box.scale, color)
	}

	fun dim(left: Float, top: Float, right: Float, bottom: Float, cornerRadius: Float, color: Int) {
		if (overlayCount >= MAX_OVERLAYS || color ushr 24 == 0) return
		val offset = overlayCount * 5
		overlayRects[offset] = left
		overlayRects[offset + 1] = top
		overlayRects[offset + 2] = right
		overlayRects[offset + 3] = bottom
		overlayRects[offset + 4] = cornerRadius
		overlayColors[overlayCount++] = color
	}

	/** Draws the queued veils above everything drawn so far this frame, then forgets them. */
	fun flushOverlays(context: GuiGraphicsExtractor) {
		if (overlayCount == 0) return
		context.nextStratum()
		for (index in 0 until overlayCount) {
			val offset = index * 5
			BoardPainter.roundedRect(
				context, overlayRects[offset], overlayRects[offset + 1], overlayRects[offset + 2], overlayRects[offset + 3],
				overlayRects[offset + 4], overlayColors[index],
			)
		}
		overlayCount = 0
	}

	/** Draws [stack] as a [size] GUI pixel icon centred on ([centerX], [centerY]), its corner on a physical pixel. */
	fun icon(context: GuiGraphicsExtractor, stack: ItemStack, centerX: Float, centerY: Float, size: Float) {
		if (size < MIN_ICON) return
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(snap(centerX - size / 2f), snap(centerY - size / 2f))
		pose.scale(size / ITEM_PIXELS, size / ITEM_PIXELS)
		context.item(stack, 0, 0)
		pose.popMatrix()
	}

	/** A check mark of [size] (half its width) around the centre. */
	fun check(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, size: Float, thickness: Float, color: Int) {
		if (size <= 0f) return
		val elbowX = centerX - size * 0.25f
		val elbowY = centerY + size * 0.55f
		BoardPainter.line(context, centerX - size, centerY, elbowX, elbowY, thickness, color)
		BoardPainter.line(context, elbowX - thickness * 0.35f, elbowY + thickness * 0.35f, centerX + size, centerY - size * 0.6f, thickness, color)
	}

	/** A chevron of half-height [size] pointing left or right, towards the round's winner. */
	fun arrow(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, size: Float, pointsLeft: Boolean, thickness: Float, color: Int) {
		val direction = if (pointsLeft) -1f else 1f
		val tipX = centerX + direction * size / 2f
		val tailX = centerX - direction * size / 2f
		BoardPainter.line(context, tailX, centerY - size, tipX, centerY, thickness, color)
		BoardPainter.line(context, tipX, centerY, tailX, centerY + size, thickness, color)
	}

	/** Three small squares; [lit] is the brightest, so the dots run like "thinking…". */
	private fun waitingDots(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, lit: Int) {
		val left = centerX - (DOT_SIZE * 3 + DOT_GAP * 2) / 2f
		for (index in 0..2) {
			val x = left + index * (DOT_SIZE + DOT_GAP)
			val color = if (index == lit) RockPaperScissorsGame.CARD_BACK_TRIM else DIM_DOT
			BoardPainter.roundedRect(context, x, centerY - DOT_SIZE / 2f, x + DOT_SIZE, centerY + DOT_SIZE / 2f, 0f, color)
		}
	}

	private fun snap(value: Float): Float = floor(value * guiScale + 0.5f) / guiScale

	companion object {
		/** The arena's opaque night violet; veils of it fade ghost and pending cards, round losers and unusable tiles. */
		const val VEIL: Int = BoardPainter.BOARD_BACKGROUND or (0xFF shl 24)

		/** Side 0 is you, side 1 the opponent. */
		fun sideColor(side: Int): Int = if (side == 0) RockPaperScissorsGame.YOU_COLOR else RockPaperScissorsGame.RIVAL_COLOR

		/** The colour of whoever scored a round; a tie is the neutral muted text colour. */
		fun outcomeColor(outcome: RockPaperScissorsView.Outcome): Int = when (outcome) {
			RockPaperScissorsView.Outcome.WON -> RockPaperScissorsGame.YOU_COLOR
			RockPaperScissorsView.Outcome.LOST -> RockPaperScissorsGame.RIVAL_COLOR
			RockPaperScissorsView.Outcome.TIE -> XclipsenUiTokens.NEBULA_TEXT_MUTED
		}

		private const val MAX_OVERLAYS = 8
		private const val ITEM_PIXELS = 16f
		private const val MIN_ICON = 2f
		private const val RADIUS_SHARE = 0.08f
		private const val MAX_RADIUS = 5f
		private const val WIDE_EDGE_CARD = 50
		private const val LABEL_GAP = 3f
		private const val LABEL_MARGIN = 2f

		/** Visible height of a capital letter line in the vanilla font. */
		private const val LABEL_HEIGHT = 8f
		private const val GLYPH_HALF_HEIGHT = 3.5f
		private const val TRIM_SHARE = 0.09f
		private const val MIN_SQUASH = 0.01f
		private const val EMBLEM_SHARE = 0.2f
		private const val STROKE_SHARE = 0.16f
		private const val CHECK_SHARE = 0.5f
		private const val LARGE_MARK_EMBLEM = 11f
		private const val LARGE_MARK_CARD = 44
		private const val DOT_SIZE = 2f
		private const val DOT_GAP = 2f

		/** Your empty slot sits a little lighter than the arena, like a cut-out waiting for a card. */
		private const val SLOT_FILL = BoardPainter.CELL

		private val DIM_DOT = XclipsenMotion.fade(RockPaperScissorsGame.CARD_BACK_TRIM, 0.35f)
		private val LABELS = Array(3) { RpsChoice.entries[it].label.uppercase() }
	}
}
