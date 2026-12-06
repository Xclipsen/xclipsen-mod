package de.xclipsen.ircbridge.minigame.games.rps

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Where everything of the Rock Paper Scissors board goes, recomputed on every layout (open, resize, GUI scale
 * change). Top to bottom: the arena (both cards, score pips and a caption), the round history and the three choice
 * tiles, centred as one stack. When space runs out the history goes first, then the cards (the caption stays and
 * still tells each round's result); the tiles always stay. Pure arithmetic in GUI pixels, unit tested without Minecraft.
 *
 * Side 0 is always the local player (left card), side 1 the opponent (right card).
 */
internal class RockPaperScissorsLayout {
	var guiScale: Int = 1
		private set

	var showArena: Boolean = false
		private set
	var showCards: Boolean = false
		private set
	var arenaLeft: Int = 0
		private set
	var arenaTop: Int = 0
		private set
	var arenaRight: Int = 0
		private set
	var arenaBottom: Int = 0
		private set

	val cardLeft: IntArray = IntArray(2)
	var cardTop: Int = 0
		private set
	var cardWidth: Int = 0
		private set
	var cardHeight: Int = 0
		private set

	/** Icon size on a card in GUI pixels; every icon texel covers whole physical pixels. */
	var cardIcon: Float = 0f
		private set
	var showCardLabel: Boolean = false
		private set
	var pipTop: Int = 0
		private set
	var centerX: Int = 0
		private set
	var captionY: Int = 0
		private set

	var showHistory: Boolean = false
		private set
	var historyTop: Int = 0
		private set
	var chipWidth: Int = 0
		private set
	var chipHeight: Int = 0
		private set
	var chipIcon: Float = 0f
		private set
	var maxChips: Int = 0
		private set

	val tileLeft: IntArray = IntArray(3)
	var tileTop: Int = 0
		private set
	var tileWidth: Int = 0
		private set
	var tileHeight: Int = 0
		private set
	var tileIcon: Float = 0f
		private set
	var showTileLabel: Boolean = false
		private set
	var showTileKey: Boolean = false
		private set

	val cardCenterY: Int get() = cardTop + cardHeight / 2

	/** [labelWidth] is the widest choice name, [keyWidth] the width of a key digit, both in GUI pixels. */
	fun fit(left: Int, top: Int, width: Int, height: Int, lineHeight: Int, guiScale: Int, labelWidth: Int, keyWidth: Int) {
		this.guiScale = guiScale.coerceAtLeast(1)
		val safeHeight = height.coerceAtLeast(1)
		fitTiles(width, safeHeight, labelWidth, keyWidth)

		chipIcon = fitIcon(if (safeHeight >= LARGE_CHIP_MIN_HEIGHT) LARGE_CHIP_ICON else SMALL_CHIP_ICON, this.guiScale)
		val chipIconRoom = ceil(chipIcon).toInt()
		chipHeight = chipIconRoom + CHIP_PADDING * 2 + CHIP_BAR
		chipWidth = chipIconRoom * 2 + CHIP_PADDING * 2 + 1
		maxChips = ((width + CHIP_GAP) / (chipWidth + CHIP_GAP)).coerceIn(0, MAX_CHIPS)

		val above = safeHeight - tileHeight - SECTION_GAP
		val overhead = ARENA_PADDING * 2 + PIP_GAP + PIP_SIZE + CAPTION_GAP + lineHeight
		val historyRoom = chipHeight + SECTION_GAP
		showHistory = maxChips > 0 && above - historyRoom - overhead >= MIN_CARD_HEIGHT
		val arenaRoom = above - if (showHistory) historyRoom else 0
		fitCards(width, arenaRoom - overhead)
		showArena = showCards || arenaRoom >= lineHeight + CAPTION_ONLY_PADDING * 2
		val arenaHeight = when {
			showCards -> overhead + cardHeight
			showArena -> lineHeight + CAPTION_ONLY_PADDING * 2
			else -> 0
		}

		val total = arenaHeight + (if (showArena) SECTION_GAP else 0) + (if (showHistory) historyRoom else 0) + tileHeight
		var y = top + ((safeHeight - total) / 2).coerceAtLeast(0)
		centerX = left + width / 2
		val pairWidth = cardWidth * 2 + centerGap(cardWidth)
		val arenaWidth = if (showCards) maxOf(pairWidth + sidePadding(cardWidth) * 2, MIN_ARENA_WIDTH).coerceAtMost(width) else width
		arenaLeft = centerX - arenaWidth / 2
		arenaRight = arenaLeft + arenaWidth
		arenaTop = y
		arenaBottom = y + arenaHeight
		cardTop = arenaTop + ARENA_PADDING
		cardLeft[0] = centerX - pairWidth / 2
		cardLeft[1] = cardLeft[0] + pairWidth - cardWidth
		pipTop = cardTop + cardHeight + PIP_GAP
		captionY = if (showCards) pipTop + PIP_SIZE + CAPTION_GAP else arenaTop + CAPTION_ONLY_PADDING
		if (showArena) y = arenaBottom + SECTION_GAP
		if (showHistory) {
			historyTop = y
			y += historyRoom
		}
		tileTop = y
		val tilesWidth = tileWidth * 3 + TILE_GAP * 2
		for (index in 0..2) tileLeft[index] = left + (width - tilesWidth) / 2 + index * (tileWidth + TILE_GAP)
	}

	private fun fitTiles(width: Int, height: Int, labelWidth: Int, keyWidth: Int) {
		tileHeight = (height * TILE_SHARE).roundToInt().coerceIn(MIN_TILE_HEIGHT, MAX_TILE_HEIGHT).coerceAtMost(height)
		tileWidth = ((width - TILE_GAP * 2) / 3).coerceIn(1, MAX_TILE_WIDTH)
		tileIcon = fitIcon((tileHeight - TILE_ICON_INSET * 2).toFloat().coerceAtLeast(1f), guiScale)
		val iconRoom = TILE_PADDING + ceil(tileIcon).toInt()
		showTileLabel = iconRoom + TILE_PADDING + labelWidth + TILE_PADDING <= tileWidth
		val labelRoom = if (showTileLabel) TILE_PADDING + labelWidth else 0
		showTileKey = iconRoom + labelRoom + TILE_PADDING + keyWidth + TILE_PADDING <= tileWidth
	}

	/** The tallest card up to [maxHeight] whose pair (with the centre gap) still fits [width]. */
	private fun fitCards(width: Int, maxHeight: Int) {
		var height = maxHeight.coerceAtMost(MAX_CARD_HEIGHT)
		var cardW = (height * CARD_ASPECT).roundToInt()
		while (height >= MIN_CARD_HEIGHT && cardW * 2 + centerGap(cardW) + sidePadding(cardW) * 2 > width) {
			height--
			cardW = (height * CARD_ASPECT).roundToInt()
		}
		showCards = height >= MIN_CARD_HEIGHT
		cardHeight = height.coerceAtLeast(0)
		cardWidth = cardW.coerceAtLeast(0)
		cardIcon = fitIcon(minOf(cardWidth * ICON_SHARE, cardHeight * ICON_SHARE), guiScale)
		showCardLabel = cardHeight >= LABEL_MIN_CARD_HEIGHT
	}

	/** The choice tile under the cursor, or -1. */
	fun tileAt(x: Int, y: Int): Int {
		if (y < tileTop || y >= tileTop + tileHeight) return -1
		for (index in 0..2) if (x >= tileLeft[index] && x < tileLeft[index] + tileWidth) return index
		return -1
	}

	/** Left edge of history chip [index] when [count] chips are shown, centred under the arena. */
	fun chipLeft(index: Int, count: Int): Int {
		val total = count * chipWidth + (count - 1).coerceAtLeast(0) * CHIP_GAP
		return centerX - total / 2 + index * (chipWidth + CHIP_GAP)
	}

	/** The history chip under the cursor when [count] chips are shown, or -1. */
	fun chipAt(x: Int, y: Int, count: Int): Int {
		if (!showHistory || y < historyTop || y >= historyTop + chipHeight) return -1
		for (index in 0 until count) {
			val chipLeft = chipLeft(index, count)
			if (x >= chipLeft && x < chipLeft + chipWidth) return index
		}
		return -1
	}

	companion object {
		const val SECTION_GAP = 6
		const val ARENA_PADDING = 6
		const val PIP_GAP = 4
		const val PIP_SIZE = 4
		const val PIP_SPACING = 3
		const val CAPTION_GAP = 5

		/**
		 * Without room for cards the arena is just the caption line, which still tells each round's result. It has no
		 * frame, so one pixel is enough; that keeps it in the 320×180 window of an online match (board height 40).
		 */
		const val CAPTION_ONLY_PADDING = 1
		const val MIN_ARENA_WIDTH = 220

		const val MIN_CARD_HEIGHT = 28
		const val MAX_CARD_HEIGHT = 92
		const val CARD_ASPECT = 0.8f
		const val ICON_SHARE = 0.56f
		const val LABEL_MIN_CARD_HEIGHT = 50

		const val TILE_SHARE = 0.16f
		const val MIN_TILE_HEIGHT = 22
		const val MAX_TILE_HEIGHT = 30
		const val MAX_TILE_WIDTH = 116
		const val TILE_GAP = 6
		const val TILE_PADDING = 6
		const val TILE_ICON_INSET = 3

		const val SMALL_CHIP_ICON = 12f
		const val LARGE_CHIP_ICON = 16f
		const val LARGE_CHIP_MIN_HEIGHT = 180
		const val CHIP_PADDING = 2
		const val CHIP_BAR = 2
		const val CHIP_GAP = 3
		const val MAX_CHIPS = 15

		private const val ICON_TEXELS = 16

		/** Centre gap between the two cards; holds "VS" or the arrow towards the round's winner. */
		fun centerGap(cardWidth: Int): Int = ((cardWidth * 0.7f).roundToInt() and 1.inv()).coerceIn(28, 60)

		private fun sidePadding(cardWidth: Int): Int = (cardWidth / 3).coerceIn(12, 30)

		/**
		 * The largest icon size up to [max] GUI pixels at which each of the 16 item texels covers a whole number of
		 * physical pixels, so icons stay crisp; never below one physical pixel per texel.
		 */
		fun fitIcon(max: Float, guiScale: Int): Float {
			val scale = guiScale.coerceAtLeast(1)
			val texel = floor(max * scale / ICON_TEXELS).toInt().coerceAtLeast(1)
			return texel * ICON_TEXELS.toFloat() / scale
		}
	}
}
