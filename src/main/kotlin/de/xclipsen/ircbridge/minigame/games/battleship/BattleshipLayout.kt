package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import de.xclipsen.ircbridge.minigame.ui.BoardGrid

/**
 * Where everything of the Battleship board sits inside the match screen's board area (GUI pixels), recomputed on
 * every resize. Setup shows your grid beside the fleet panel; battle shows your grid and the enemy grid side by side.
 * Cell sizes follow the available space; on small windows the decorations (shot log, coordinates, titles) are
 * dropped one at a time until the cells are large enough to aim at comfortably.
 */
internal class BattleshipLayout {
	/** Which decorations surround a grid. [above], [below] and [side] include the grid's frame. */
	data class Chrome(val titles: Boolean, val labels: Boolean, val log: Boolean) {
		val above: Int get() = FRAME + (if (labels) LABEL_HEIGHT else 0) + (if (titles) TITLE_HEIGHT else 0)
		val below: Int get() = FRAME + if (log) LOG_HEIGHT else 0
		val side: Int get() = FRAME + if (labels) ROW_LABEL_WIDTH else 0
	}

	val setupGrid = BoardGrid(SIZE, SIZE, GAP)
	val ownGrid = BoardGrid(SIZE, SIZE, GAP)
	val enemyGrid = BoardGrid(SIZE, SIZE, GAP)

	var setupChrome: Chrome = SETUP_LEVELS.first()
		private set
	var battleChrome: Chrome = BATTLE_LEVELS.first()
		private set

	// Setup: the fleet panel right of the grid, from the title row down to the frame's bottom.
	var panelLeft = 0
		private set
	var panelTop = 0
		private set
	var panelRight = 0
		private set
	var panelBottom = 0
		private set
	var rowHeight = 0
		private set
	var buttonTop = 0
		private set
	val rowsTop: Int get() = panelTop + CAPTION_HEIGHT

	/** Top of the free space below the buttons, used for short control hints. */
	val helpTop: Int get() = buttonTop + BUTTONS_HEIGHT + HELP_GAP
	val buttonWidth: Int get() = (panelRight - panelLeft - BUTTON_GAP) / 2

	// Battle: the shot log centred below both grids.
	var logY = 0
		private set
	var battleCenterX = 0
		private set
	var battleWidth = 0
		private set

	fun fit(left: Int, top: Int, width: Int, height: Int) {
		fitSetup(left, top, width, height)
		fitBattle(left, top, width, height)
	}

	private fun fitSetup(left: Int, top: Int, width: Int, height: Int) {
		val panel = (width * PANEL_SHARE).toInt().coerceIn(PANEL_MIN_WIDTH, PANEL_MAX_WIDTH)
		val (chrome, cell) = choose(SETUP_LEVELS) { chrome ->
			val byWidth = (width - panel - SETUP_GAP - chrome.side - FRAME - (SIZE - 1) * GAP) / SIZE
			val byHeight = (height - chrome.above - chrome.below - (SIZE - 1) * GAP) / SIZE
			minOf(byWidth, byHeight)
		}
		setupChrome = chrome
		val span = span(cell)
		val blockWidth = chrome.side + span + FRAME + SETUP_GAP + panel
		val blockHeight = maxOf(chrome.above + span + chrome.below, PANEL_MIN_HEIGHT)
		val blockLeft = left + (width - blockWidth) / 2
		val blockTop = top + (height - blockHeight) / 2
		setupGrid.fit(blockLeft + chrome.side, blockTop + chrome.above, span, span, cell, cell)
		panelLeft = setupGrid.right + FRAME + SETUP_GAP
		panelRight = panelLeft + panel
		panelTop = blockTop
		panelBottom = blockTop + blockHeight
		rowHeight = ((panelBottom - rowsTop - ROW_BUTTON_GAP - BUTTONS_HEIGHT) / FLEET.size).coerceIn(MIN_ROW_HEIGHT, MAX_ROW_HEIGHT)
		buttonTop = rowsTop + rowHeight * FLEET.size + ROW_BUTTON_GAP
	}

	private fun fitBattle(left: Int, top: Int, width: Int, height: Int) {
		val (chrome, cell) = choose(BATTLE_LEVELS) { chrome ->
			val byWidth = ((width - MIN_BETWEEN) / 2 - chrome.side - FRAME - (SIZE - 1) * GAP) / SIZE
			val byHeight = (height - chrome.above - chrome.below - (SIZE - 1) * GAP) / SIZE
			minOf(byWidth, byHeight)
		}
		battleChrome = chrome
		val span = span(cell)
		val gridWidth = chrome.side + span + FRAME
		val between = (width - 2 * gridWidth).coerceIn(MIN_BETWEEN, MAX_BETWEEN)
		battleWidth = 2 * gridWidth + between
		val blockLeft = left + (width - battleWidth) / 2
		val gridTop = top + (height - chrome.above - span - chrome.below) / 2 + chrome.above
		ownGrid.fit(blockLeft + chrome.side, gridTop, span, span, cell, cell)
		enemyGrid.fit(ownGrid.right + FRAME + between + chrome.side, gridTop, span, span, cell, cell)
		logY = ownGrid.bottom + FRAME + LOG_HEIGHT - LINE_HEIGHT
		battleCenterX = blockLeft + battleWidth / 2
	}

	/** The first decoration level whose cells reach [COMFORT_CELL], else the last one; the cell size is clamped. */
	private inline fun choose(levels: List<Chrome>, cellFor: (Chrome) -> Int): Pair<Chrome, Int> {
		for (chrome in levels) {
			val cell = cellFor(chrome).coerceAtMost(MAX_CELL)
			if (cell >= COMFORT_CELL) return chrome to cell
		}
		val last = levels.last()
		return last to cellFor(last).coerceIn(MIN_CELL, MAX_CELL)
	}

	private fun span(cell: Int): Int = SIZE * cell + (SIZE - 1) * GAP

	companion object {
		const val GAP = 1

		/** The dark frame around each grid (`BoardPainter.frame` padding). */
		const val FRAME = 3

		/** Cap height of the Minecraft font; titles and coordinates have no descenders. */
		const val GLYPH_HEIGHT = 7
		const val LINE_HEIGHT = 9
		const val TEXT_GAP = 2
		const val LABEL_HEIGHT = GLYPH_HEIGHT + 1
		const val TITLE_HEIGHT = GLYPH_HEIGHT + TEXT_GAP
		const val ROW_LABEL_WIDTH = 14
		const val LOG_HEIGHT = LINE_HEIGHT + 3
		const val CAPTION_HEIGHT = 12
		const val BUTTON_HEIGHT = 16
		const val BUTTON_GAP = 3
		const val BUTTONS_HEIGHT = BUTTON_HEIGHT * 2 + BUTTON_GAP

		/** Item icons are 16 px: drawn unscaled from [ICON_CELL], scaled down to [ICON_MIN_CELL]. */
		const val ICON_CELL = 16
		const val ICON_MIN_CELL = 12

		private const val MAX_CELL = 18
		private const val MIN_CELL = 5
		private const val COMFORT_CELL = 9
		private const val MIN_BETWEEN = 12
		private const val MAX_BETWEEN = 36
		private const val SETUP_GAP = 14
		private const val PANEL_SHARE = 0.3f
		private const val PANEL_MIN_WIDTH = 96
		private const val PANEL_MAX_WIDTH = 128
		private const val MIN_ROW_HEIGHT = 10
		private const val MAX_ROW_HEIGHT = 16
		private const val ROW_BUTTON_GAP = 5
		private const val HELP_GAP = 7
		private const val PANEL_MIN_HEIGHT = CAPTION_HEIGHT + MIN_ROW_HEIGHT * 5 + ROW_BUTTON_GAP + BUTTONS_HEIGHT

		private val SETUP_LEVELS = listOf(
			Chrome(titles = true, labels = true, log = false),
			Chrome(titles = false, labels = true, log = false),
			Chrome(titles = false, labels = false, log = false),
		)

		// The log goes first, then coordinates; the titles that tell the two grids apart stay longest.
		private val BATTLE_LEVELS = listOf(
			Chrome(titles = true, labels = true, log = true),
			Chrome(titles = true, labels = true, log = false),
			Chrome(titles = true, labels = false, log = false),
			Chrome(titles = false, labels = false, log = false),
		)
	}
}
