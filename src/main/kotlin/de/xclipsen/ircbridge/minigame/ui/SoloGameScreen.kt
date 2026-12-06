package de.xclipsen.ircbridge.minigame.ui

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

/**
 * Base screen for solo games (Minesweeper, 2048, Snake): the shared window, a toolbar with variant chips on the
 * left and SCORE / BEST / TIME on the right, the board area, a status line and the footer (New game, Hub).
 * A game only implements the board part through these hooks; all coordinates are GUI pixels of the screen.
 *
 * - [newGame]: reset the game; called once before the first layout, by "New game", the N key and usually from
 *   [onVariantSelected].
 * - [layoutBoard]: the board area changed (open, resize); fit a [BoardGrid] into it here.
 * - [renderBoard]: draw the board inside the area (the screen clips to it). No allocations or parsing here;
 *   animate with [XclipsenMotion] and timestamps you store when the state changes.
 * - [tickGame]: called every client tick (20 per second) while the screen is open, e.g. to move the snake.
 * - [boardClicked]: a mouse click no widget took; `button` is `InputConstants.MOUSE_BUTTON_LEFT`/`_RIGHT`.
 *   Return true when handled.
 * - [boardKeyPressed]: every key except Escape and Tab, before the screen uses it; `keyCode` is an
 *   `InputConstants.KEY_*` value (arrows, WASD, digits). Return true to consume (arrow keys then do not move
 *   widget focus).
 * - [variants], [selectedVariant], [onVariantSelected]: optional chips such as difficulties.
 * - [scoreValue], [bestValue], [timerValue], [statusText]: header and status texts. They are read on every
 *   tick and after input (not per frame), so building strings there is fine; null hides a slot.
 *
 * Helpers: [recordResult] stores a best score for the active account, [best] reads one, [play] plays a minigame
 * sound (respecting the sound toggle), [drawOverlay] draws a "Game over"/"You win" veil over the board and
 * [refreshTexts] updates the cached texts right away after a state change.
 */
abstract class SoloGameScreen(
	protected val parent: Screen?,
	protected val controller: MinigameController,
	protected val definition: SoloGameDefinition,
) : Screen(Component.literal(definition.displayName)), MinigameUiScreen {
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

	/**
	 * A veil over the board with a centred popup panel (the shared popup surface) holding a popping [title], an
	 * optional [subtitle] and an optional [footnote] such as a restart hint. The panel keeps the texts readable over a
	 * busy board, which stays visible, dimmed, around it. Everything fades in from [sinceMillis] (e.g. when the game
	 * ended). The footnote's line is reserved even while [showFootnote] is false, so the panel never changes size.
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
		context.fill(boardLeft, boardTop, boardLeft + boardWidth, boardTop + boardHeight, XclipsenMotion.fade(XclipsenUiTokens.SURFACE_EDITOR_OVERLAY, fade))
		val maxPanelWidth = (boardWidth - XclipsenUiTokens.SPACING_SM * 2).coerceAtLeast(1)
		val maxTextWidth = maxPanelWidth - XclipsenUiTokens.SPACING_LG * 2
		// trimToWidth returns the text itself when it fits, so this allocates nothing in the usual case.
		val subtitleText = subtitle?.takeIf { it.isNotBlank() }?.let { XclipsenControlRenderer.trimToWidth(font, it, maxTextWidth) }
		val footnoteText = footnote?.takeIf { it.isNotBlank() }?.let { XclipsenControlRenderer.trimToWidth(font, it, maxTextWidth) }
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
		context.fill(left, top, left + panelWidth, top + panelHeight, XclipsenMotion.fade(XclipsenUiTokens.SURFACE_POPUP, fade))
		context.fill(left, top, left + panelWidth, top + 2, XclipsenMotion.fade(XclipsenUiTokens.ACCENT, fade))
		BoardPainter.outline(context, left, top, left + panelWidth, top + panelHeight, XclipsenMotion.fade(XclipsenUiTokens.BORDER_SUBTLE, fade))
		// The title pops from 70 % to full size around the middle of its line.
		val scale = OVERLAY_TITLE_SCALE * XclipsenMotion.lerp(0.7f, 1f, XclipsenMotion.easeOutBack(progress))
		var y = top + XclipsenUiTokens.SPACING_MD
		val titleY = y + Math.round((titleHeight - font.lineHeight * scale) / 2f)
		MinigameUi.drawScaledCentered(context, font, title, centerX, titleY, scale, XclipsenMotion.fade(XclipsenUiTokens.TEXT_WHITE, fade), shadow = true)
		y += titleHeight + XclipsenUiTokens.SPACING_XS
		if (subtitleText != null) {
			context.centeredText(font, subtitleText, centerX, y, XclipsenMotion.fade(XclipsenUiTokens.TEXT_PRIMARY, fade))
			y += lineStep
		}
		if (footnoteText != null && showFootnote) {
			context.centeredText(font, footnoteText, centerX, y, XclipsenMotion.fade(XclipsenUiTokens.TEXT_MUTED, fade))
		}
	}

	protected fun refreshTexts() {
		subtitle = subtitleText().orEmpty()
		stats.clear()
		scoreValue()?.let { stats += "SCORE" to it }
		bestValue()?.let { stats += "BEST" to it }
		timerValue()?.let { stats += "TIME" to it }
		// Narrow windows: drop stats from the left (TIME stays longest) instead of drawing over the variant chips.
		firstStat = SoloToolbar.firstFittingStat(stats.size, box.innerRight, chipsRight + XclipsenUiTokens.SPACING_SM, XclipsenUiTokens.SPACING_MD) { index ->
			val (label, value) = stats[index]
			font.width(label) + XclipsenUiTokens.SPACING_XS + font.width(value)
		}
		val next = statusText().orEmpty()
		if (next != status || box.width != statusWidth) {
			status = next
			statusWidth = box.width
			statusLine = XclipsenControlRenderer.trimToWidth(font, next, box.width - XclipsenUiTokens.SPACING_MD * 2)
		}
	}

	// ── Screen ───────────────────────────────────────────────────────────────

	private var box = WindowBox(0, 0, 0, 0)
	private var subtitle = ""
	private var status = ""
	private var statusWidth = -1
	private var statusLine = ""
	private val stats = ArrayList<Pair<String, String>>(3)
	/** Index of the leftmost stat drawn; the ones before it do not fit next to the variant chips. */
	private var firstStat = 0
	/** Right edge of the last variant chip (the box's inner left without chips). */
	private var chipsRight = 0
	private val variantChips = ArrayList<XclipsenChipButton>()
	private lateinit var newGameButton: XclipsenChipButton
	private lateinit var hubButton: XclipsenChipButton
	private var started = false

	override fun init() {
		super.init()
		variants.forEachIndexed { index, label ->
			variantChips += addRenderableWidget(
				XclipsenChipButton({ label }, { selectVariant(index) }, selected = { selectedVariant() == index }),
			)
		}
		newGameButton = addRenderableWidget(XclipsenChipButton.text("New game", XclipsenChipButton.Style.PRIMARY, "Start over (N).") { restart() })
		hubButton = addRenderableWidget(XclipsenChipButton.text("Hub", tooltip = "Back to the Minigame Hub.") { openHub() })
		if (!started) {
			started = true
			newGame()
		}
		layoutAll()
	}

	override fun isPauseScreen(): Boolean = false

	/**
	 * Opens with nothing focused: the board owns the arrows, Space and Enter. Vanilla would focus the first button
	 * when the last input was a key, and Space would then press "New game" or a variant chip and throw away the
	 * resumed game. Tab still reaches every button.
	 */
	override fun setInitialFocus() {}

	override fun repositionElements() {
		layoutAll()
	}

	override fun onClose() {
		minecraft.gui.setScreen(parent)
	}

	override fun tick() {
		super.tick()
		tickGame()
		refreshTexts()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		MinigameUi.drawFrame(context, font, width, height, box, title.string, subtitle)
		drawStats(context)
		context.enableScissor(boardLeft, boardTop, boardLeft + boardWidth, boardTop + boardHeight)
		renderBoard(context, mouseX, mouseY, delta)
		context.disableScissor()
		if (statusLine.isNotEmpty()) {
			context.centeredText(font, statusLine, (box.left + box.right) / 2, statusY(), XclipsenUiTokens.TEXT_PRIMARY)
		}
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (super.mouseClicked(click, doubled)) return true
		val handled = boardClicked(click.x(), click.y(), click.button())
		if (handled) refreshTexts()
		return handled
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		val key = input.key()
		if (!input.isEscape && key != InputConstants.KEY_TAB) {
			if (boardKeyPressed(key, input)) {
				refreshTexts()
				return true
			}
			if (key == InputConstants.KEY_N) {
				restart()
				return true
			}
		}
		return super.keyPressed(input)
	}

	private fun restart() {
		newGame()
		refreshTexts()
	}

	private fun selectVariant(index: Int) {
		onVariantSelected(index)
		layoutAll()
	}

	private fun openHub() {
		MinigameScreens.openHub(this, parent, controller, definition.id)
	}

	private fun layoutAll() {
		box = MinigameUi.window(width, height, MinigameUi.HUB_WIDTH, MinigameUi.MATCH_HEIGHT)
		val toolbarTop = box.bodyTop + XclipsenUiTokens.SPACING_SM + 1
		var x = box.innerLeft
		variantChips.forEachIndexed { index, chip ->
			val chipWidth = font.width(variants.getOrNull(index).orEmpty()) + CHIP_PADDING
			chip.setRectangle(chipWidth, CHIP_HEIGHT, x, toolbarTop)
			x += chipWidth + XclipsenUiTokens.SPACING_XS
		}
		chipsRight = if (variantChips.isEmpty()) box.innerLeft else x - XclipsenUiTokens.SPACING_XS
		XclipsenScreenChrome.layoutFooter(box.right, box.bottom, newGameButton, hubButton)
		val areaTop = toolbarTop + CHIP_HEIGHT + XclipsenUiTokens.SPACING_SM
		val areaBottom = statusY() - XclipsenUiTokens.SPACING_SM
		boardLeft = box.innerLeft
		boardTop = areaTop
		boardWidth = (box.innerRight - box.innerLeft).coerceAtLeast(1)
		boardHeight = (areaBottom - areaTop).coerceAtLeast(1)
		layoutBoard(boardLeft, boardTop, boardWidth, boardHeight)
		refreshTexts()
	}

	private fun statusY(): Int = box.footerTop - XclipsenUiTokens.SPACING_SM - font.lineHeight - 1

	private fun drawStats(context: GuiGraphicsExtractor) {
		val y = box.bodyTop + XclipsenUiTokens.SPACING_SM + 1 + (CHIP_HEIGHT - font.lineHeight) / 2 + 1
		var right = box.innerRight
		for (index in stats.indices.reversed()) {
			if (index < firstStat) break
			val (label, value) = stats[index]
			val valueWidth = font.width(value)
			context.text(font, value, right - valueWidth, y, XclipsenUiTokens.TEXT_WHITE, false)
			val labelRight = right - valueWidth - XclipsenUiTokens.SPACING_XS
			context.text(font, label, labelRight - font.width(label), y, XclipsenUiTokens.TEXT_MUTED, false)
			right = labelRight - font.width(label) - XclipsenUiTokens.SPACING_MD
		}
	}

	private companion object {
		const val CHIP_HEIGHT = 16
		const val CHIP_PADDING = 14
		const val OVERLAY_TITLE_SCALE = 2f
	}
}

/** Pure toolbar maths of [SoloGameScreen], unit-tested without Minecraft. */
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
