package de.xclipsen.ircbridge.minigame.ui

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenAccentPalette
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenPickerBounds
import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent

/**
 * Base screen for solo games (Minesweeper, 2048, Snake) on the Nebula sub-screen base: the detail canvas holds SCORE /
 * BEST / TIME, the board area and a status line; the footer holds the variant choices (e.g. difficulties), the game's
 * own actions ([extraFooterActions]), Hub and New game. A game only implements the board part through these hooks;
 * all coordinates are GUI pixels of the screen. Back, Escape and Hub return to the hub (or what opened the game).
 *
 * - [newGame]: reset the game; called once before the first layout, by "New game", the N key and usually from
 *   [onVariantSelected].
 * - [layoutBoard]: the board area changed (open, resize); fit a [BoardGrid] into it here.
 * - [renderBoard]: draw the board inside the area (the screen clips to it). No allocations or parsing here;
 *   animate with [XclipsenMotion] and timestamps you store when the state changes.
 * - [tickGame]: called every client tick (20 per second) while the screen is open, e.g. to move the snake.
 * - [boardClicked]: a mouse click in the canvas; `button` is `InputConstants.MOUSE_BUTTON_LEFT`/`_RIGHT`. Return true
 *   when handled.
 * - [boardKeyPressed]: every key except Escape and Tab, before the screen uses it; `keyCode` is an
 *   `InputConstants.KEY_*` value (arrows, WASD, digits). Return true to consume (arrow keys then do not move the focus).
 *   Space and Enter belong to a footer button only while it shows the keyboard focus ([hasKeyboardFocus]); a key that
 *   steers the board drops that focus ([clearKeyboardFocus]).
 * - [variants], [selectedVariant], [onVariantSelected]: optional footer choices such as difficulties.
 * - [scoreValue], [bestValue], [timerValue], [statusText]: canvas and status texts. They are read on every tick and
 *   after input (not per frame), so building strings there is fine; null hides a slot.
 *
 * Helpers: [recordResult] stores a best score for the active account, [best] reads one, [play] plays a minigame
 * sound (respecting the sound toggle), [drawOverlay] draws a "Game over"/"You win" panel over the board and
 * [refreshTexts] updates the cached texts right away after a state change.
 */
abstract class SoloGameScreen(
	parent: Screen?,
	protected val controller: MinigameController,
	protected val definition: SoloGameDefinition,
) : XclipsenNebulaSubScreen(parent, controller.mod, ConfigSection.MINIGAMES, definition.displayName, hasList = false), MinigameUiScreen {
	// ── Hooks ────────────────────────────────────────────────────────────────

	protected abstract fun newGame()

	protected abstract fun layoutBoard(left: Int, top: Int, width: Int, height: Int)

	protected abstract fun renderBoard(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float)

	protected open fun tickGame() {}

	protected open fun boardClicked(mouseX: Double, mouseY: Double, button: Int): Boolean = false

	protected open fun boardKeyPressed(keyCode: Int, input: KeyEvent): Boolean = false

	protected open val variants: List<String> = emptyList()

	protected open fun selectedVariant(): Int = 0

	protected open fun onVariantSelected(index: Int) {}

	/** Footer actions of the game itself (e.g. 2048's Undo), placed between the variants and Hub. */
	protected open fun extraFooterActions(): List<FooterAction> = emptyList()

	protected open fun scoreValue(): String? = null

	protected open fun bestValue(): String? = null

	protected open fun timerValue(): String? = null

	protected open fun statusText(): String? = null

	/** Header subtitle next to the title; defaults to the selected variant. */
	protected open fun subtitleText(): String? = variants.getOrNull(selectedVariant())

	// ── Board area (valid after the first layout) ────────────────────────────

	protected var boardLeft: Int = 0
		private set
	protected var boardTop: Int = 0
		private set
	protected var boardWidth: Int = 0
		private set
	protected var boardHeight: Int = 0
		private set

	// ── Helpers ──────────────────────────────────────────────────────────────

	/** Stores [score] for [variant] when it beats the best; plays the win sound and returns true for a new best. */
	protected fun recordResult(variant: String, score: Long, higherIsBetter: Boolean): Boolean {
		val best = controller.recordSoloScore(definition.id, variant, score, higherIsBetter)
		if (best) play(MinigameSounds.Cue.WIN)
		return best
	}

	protected fun best(variant: String): Long? = controller.bestSolo(definition.id, variant)

	protected fun play(cue: MinigameSounds.Cue) = MinigameSounds.play(cue)

	/** Fills the whole board area with [color] in the board frame's rounded shape (a veil, or a cover while paused). */
	protected fun fillBoardArea(context: GuiGraphicsExtractor, color: Int) {
		XclipsenShapes.roundedRect(context, boardLeft, boardTop, boardLeft + boardWidth, boardTop + boardHeight, BoardPainter.FRAME_RADIUS, color)
	}

	/**
	 * A veil over the board with a centred popup panel holding a popping [title], an optional [subtitle] and an
	 * optional [footnote] such as a restart hint. The panel keeps the texts readable over a busy board, which stays
	 * visible, dimmed, around it. Everything fades in from [sinceMillis] (e.g. when the game ended). The footnote's line
	 * is reserved even while [showFootnote] is false, so the panel never changes size.
	 */
	protected fun drawOverlay(
		context: GuiGraphicsExtractor,
		title: String,
		subtitle: String?,
		sinceMillis: Long,
		footnote: String? = null,
		showFootnote: Boolean = true,
	) {
		val progress = XclipsenMotion.progress(sinceMillis, XclipsenMotion.STANDARD_MILLIS)
		val fade = XclipsenMotion.easeOutCubic(progress)
		fillBoardArea(context, XclipsenMotion.fade(BoardPainter.VEIL, fade))
		val maxPanelWidth = (boardWidth - XclipsenUiTokens.SPACING_SM * 2).coerceAtLeast(1)
		val maxTextWidth = maxPanelWidth - XclipsenUiTokens.SPACING_LG * 2
		// trim returns the text itself when it fits, so this allocates nothing in the usual case.
		val subtitleText = subtitle?.takeIf { it.isNotBlank() }?.let { XclipsenNebulaChrome.trim(font, it, maxTextWidth) }
		val footnoteText = footnote?.takeIf { it.isNotBlank() }?.let { XclipsenNebulaChrome.trim(font, it, maxTextWidth) }
		val titleHeight = (font.lineHeight * OVERLAY_TITLE_SCALE).toInt()
		val lineStep = XclipsenUiTokens.SPACING_XS + font.lineHeight
		var contentWidth = (font.width(title) * OVERLAY_TITLE_SCALE).toInt()
		var contentHeight = titleHeight
		if (subtitleText != null) {
			contentWidth = maxOf(contentWidth, font.width(subtitleText))
			contentHeight += lineStep
		}
		if (footnoteText != null) {
			contentWidth = maxOf(contentWidth, font.width(footnoteText))
			contentHeight += lineStep
		}
		val panelWidth = (contentWidth + XclipsenUiTokens.SPACING_LG * 2).coerceAtMost(maxPanelWidth)
		val panelHeight = contentHeight + XclipsenUiTokens.SPACING_MD * 2
		val centerX = boardLeft + boardWidth / 2
		val left = centerX - panelWidth / 2
		val top = boardTop + (boardHeight - panelHeight) / 2
		BoardPainter.panel(context, left, top, left + panelWidth, top + panelHeight, fade)
		// The title pops from 70 % to full size around the middle of its line.
		val scale = OVERLAY_TITLE_SCALE * XclipsenMotion.lerp(0.7f, 1f, XclipsenMotion.easeOutBack(progress))
		var y = top + XclipsenUiTokens.SPACING_MD
		val titleY = y + Math.round((titleHeight - font.lineHeight * scale) / 2f)
		MinigameUi.drawScaledCentered(context, font, title, centerX, titleY, scale, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, fade), shadow = true)
		y += titleHeight + XclipsenUiTokens.SPACING_XS
		if (subtitleText != null) {
			context.centeredText(font, subtitleText, centerX, y, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, fade))
			y += lineStep
		}
		if (footnoteText != null && showFootnote) {
			context.centeredText(font, footnoteText, centerX, y, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_MUTED, fade))
		}
	}

	protected fun refreshTexts() {
		setSubtitle(subtitleText().orEmpty())
		stats.clear()
		scoreValue()?.let { stats += "SCORE" to it }
		bestValue()?.let { stats += "BEST" to it }
		timerValue()?.let { stats += "TIME" to it }
		// Narrow windows: drop stats from the left (TIME stays longest) instead of drawing over the canvas edge.
		firstStat = SoloToolbar.firstFittingStat(stats.size, area.right, area.left, XclipsenUiTokens.SPACING_MD) { index ->
			val (label, value) = stats[index]
			font.width(label) + XclipsenUiTokens.SPACING_XS + font.width(value)
		}
		val next = statusText().orEmpty()
		val width = area.right - area.left
		if (next != status || width != statusWidth) {
			status = next
			statusWidth = width
			statusLine = XclipsenNebulaChrome.trim(font, next, width - XclipsenUiTokens.SPACING_MD * 2)
		}
	}

	// ── Screen ───────────────────────────────────────────────────────────────

	private val canvas = Canvas()
	private var area = XclipsenPickerBounds(0, 0, 0, 0)
	private var status = ""
	private var statusWidth = -1
	private var statusLine = ""
	private val stats = ArrayList<Pair<String, String>>(3)
	/** Index of the leftmost stat drawn; the ones before it do not fit the canvas. */
	private var firstStat = 0
	private var started = false

	override fun footerActions(): List<FooterAction> = buildList {
		variants.forEachIndexed { index, label ->
			add(FooterAction(label, tooltip = "Start a new $label game.", selected = { selectedVariant() == index }) { selectVariant(index) })
		}
		addAll(extraFooterActions())
		add(FooterAction("Hub", tooltip = "Back to the Minigame Hub.") { openHub() })
		add(FooterAction("New game", style = XclipsenNebulaChrome.ButtonStyle.PRIMARY, tooltip = "Start over (N).") { restart() })
	}

	override fun detailCanvas(): DetailCanvas = canvas

	override fun save(closing: Boolean): Boolean = true

	/** Back and Escape return to the hub (or what opened the game). */
	override fun backScreen(): Screen? = parent

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		if (input.isEscape || key == InputConstants.KEY_TAB) return false
		if (boardKeyPressed(key, input)) {
			refreshTexts()
			return true
		}
		if (key == InputConstants.KEY_N) {
			restart()
			return true
		}
		return false
	}

	override fun init() {
		super.init()
		if (!started) {
			started = true
			newGame()
		}
		layoutAll(detailArea())
	}

	override fun repositionElements() {
		super.repositionElements()
		layoutAll(detailArea())
	}

	override fun tick() {
		super.tick()
		tickGame()
		refreshTexts()
	}

	private fun restart() {
		newGame()
		refreshTexts()
	}

	private fun selectVariant(index: Int) {
		onVariantSelected(index)
		layoutAll(detailArea())
	}

	private fun openHub() {
		MinigameScreens.openHub(this, parent, controller, definition.id)
	}

	/** The stats row at the top of the canvas [bounds], the board below it and the status line at the bottom. */
	private fun layoutAll(bounds: XclipsenPickerBounds) {
		area = bounds
		val areaTop = bounds.top + STATS_HEIGHT + XclipsenUiTokens.SPACING_SM
		val areaBottom = statusY() - XclipsenUiTokens.SPACING_SM
		boardLeft = bounds.left
		boardTop = areaTop
		boardWidth = (bounds.right - bounds.left).coerceAtLeast(1)
		boardHeight = (areaBottom - areaTop).coerceAtLeast(1)
		layoutBoard(boardLeft, boardTop, boardWidth, boardHeight)
		refreshTexts()
	}

	private fun statusY(): Int = area.bottom - font.lineHeight - 1

	private fun drawStats(context: GuiGraphicsExtractor) {
		val y = area.top + (STATS_HEIGHT - font.lineHeight) / 2 + 1
		var right = area.right
		for (index in stats.indices.reversed()) {
			if (index < firstStat) break
			val (label, value) = stats[index]
			val valueWidth = font.width(value)
			context.text(font, value, right - valueWidth, y, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
			val labelRight = right - valueWidth - XclipsenUiTokens.SPACING_XS
			context.text(font, label, labelRight - font.width(label), y, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			right = labelRight - font.width(label) - XclipsenUiTokens.SPACING_MD
		}
	}

	/** The detail canvas: stats, the board (clipped) and the status line; clicks go to [boardClicked]. */
	private inner class Canvas : DetailCanvas {
		override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
			if (area != this@SoloGameScreen.area) layoutAll(area)
			drawStats(context)
			context.enableScissor(boardLeft, boardTop, boardLeft + boardWidth, boardTop + boardHeight)
			renderBoard(context, mouseX, mouseY, delta)
			context.disableScissor()
			if (statusLine.isNotEmpty()) {
				context.centeredText(font, statusLine, (area.left + area.right) / 2, statusY(), XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			}
		}

		override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
			val handled = boardClicked(click.x(), click.y(), click.button())
			if (handled) refreshTexts()
			return handled
		}

		override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean = false

		override fun mouseReleased(click: MouseButtonEvent): Boolean = false

		override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean = false
	}

	private companion object {
		const val STATS_HEIGHT = 12
		const val OVERLAY_TITLE_SCALE = 2f
	}
}

/** Pure stats-row maths of [SoloGameScreen], unit-tested without Minecraft. */
internal object SoloToolbar {
	/**
	 * The index of the leftmost of [count] stats that still fits when they are right-aligned at [right], each
	 * [width] wide and [spacing] apart, and none may start left of [limit]. Stats are dropped from the left, so the
	 * last one stays longest; returns [count] when not even that one fits.
	 */
	inline fun firstFittingStat(count: Int, right: Int, limit: Int, spacing: Int, width: (Int) -> Int): Int {
		var x = right
		for (index in count - 1 downTo 0) {
			val left = x - width(index)
			if (left < limit) return index + 1
			x = left - spacing
		}
		return 0
	}
}
