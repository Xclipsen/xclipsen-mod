package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget

/**
 * A vertically scrolled region of a screen. Its widgets are registered with the screen through `addWidget` (so
 * they take input and keyboard focus) but rendered here inside a scissor, so rows may be partly visible.
 * Layout works in content coordinates: [beginLayout], [place] every shown widget at a content y, then
 * [endLayout] with the content height. Widgets not placed in a pass are hidden.
 */
internal class ScrollArea(private val scrollStep: Int = XclipsenUiTokens.CONTROL_HEIGHT) {
	var left = 0
		private set
	var top = 0
		private set
	var right = 0
		private set
	var bottom = 0
		private set
	var scroll = 0
		private set
	var contentHeight = 0
		private set

	/** Counts finished layout passes, so [guardClick] can tell whether its action laid the area out again. */
	var layoutGeneration = 0
		private set

	private val widgets = ArrayList<AbstractWidget>()
	private val placed = HashSet<AbstractWidget>()

	val viewportHeight: Int get() = (bottom - top).coerceAtLeast(0)
	val maxScroll: Int get() = (contentHeight - viewportHeight).coerceAtLeast(0)

	/** Registers a widget rendered and clipped by this area; the screen must also `addWidget` it. */
	fun <T : AbstractWidget> own(widget: T): T = widget.also { widgets += it }

	fun disown(widget: AbstractWidget) {
		widgets.remove(widget)
		placed.remove(widget)
	}

	fun owns(widget: Any?): Boolean = widget is AbstractWidget && widget in widgets

	fun setViewport(left: Int, top: Int, right: Int, bottom: Int) {
		this.left = left
		this.top = top
		this.right = right
		this.bottom = bottom.coerceAtLeast(top)
	}

	fun beginLayout() {
		placed.clear()
	}

	/** Screen y of a content y. */
	fun screenY(contentY: Int): Int = top + contentY - scroll

	fun place(widget: AbstractWidget, x: Int, contentY: Int, width: Int, height: Int = XclipsenUiTokens.CONTROL_HEIGHT) {
		widget.setRectangle(width.coerceAtLeast(1), height, x, screenY(contentY))
		placed += widget
	}

	/** Hides unplaced widgets; returns true when the scroll offset had to change, so the caller lays out again. */
	fun endLayout(contentHeight: Int): Boolean {
		this.contentHeight = contentHeight
		layoutGeneration++
		for (widget in widgets) widget.visible = widget in placed
		val clamped = scroll.coerceIn(0, maxScroll)
		if (clamped == scroll) return false
		scroll = clamped
		return true
	}

	fun contains(x: Double, y: Double): Boolean = x >= left && x < right && y >= top && y < bottom

	/** Scrolls by mouse wheel notches; returns true when the offset changed. */
	fun scrollByWheel(verticalAmount: Double): Boolean {
		val notches = when {
			verticalAmount > 0.0 -> -1
			verticalAmount < 0.0 -> 1
			else -> 0
		}
		return scrollTo(scroll + notches * scrollStep)
	}

	fun scrollTo(value: Int): Boolean {
		val next = value.coerceIn(0, maxScroll)
		if (next == scroll) return false
		scroll = next
		return true
	}

	/** Scrolls so [widget] (e.g. one focused with Tab) is fully visible; returns true when the offset changed. */
	fun reveal(widget: AbstractWidget, margin: Int = XclipsenUiTokens.SPACING_XS): Boolean {
		if (widget !in widgets || !widget.visible) return false
		return when {
			widget.y < top + margin -> scrollTo(scroll - (top + margin - widget.y))
			widget.bottom > bottom - margin -> scrollTo(scroll + (widget.bottom - (bottom - margin)))
			else -> false
		}
	}

	fun beginClip(context: GuiGraphicsExtractor) {
		context.enableScissor(left, top, right, bottom)
	}

	fun renderWidgets(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		for (widget in widgets) widget.extractRenderState(context, mouseX, mouseY, delta)
	}

	fun endClip(context: GuiGraphicsExtractor) {
		context.disableScissor()
		XclipsenScreenChrome.drawScrollbar(context, right - SCROLLBAR_INSET, top, bottom, scroll, maxScroll, viewportHeight, contentHeight)
	}

	/**
	 * Runs [action] (the screen's click dispatch) so that a click outside the viewport cannot reach the clipped,
	 * invisible part of a widget in this area. When the action laid this area out again (e.g. a click on a game row
	 * selected another game), that layout already decided which widgets are visible, so nothing is restored.
	 */
	inline fun <T> guardClick(x: Double, y: Double, action: () -> T): T {
		if (contains(x, y)) return action()
		val hidden = visibleWidgets()
		hidden.forEach { it.visible = false }
		val generation = layoutGeneration
		try {
			return action()
		} finally {
			if (layoutGeneration == generation) hidden.forEach { it.visible = true }
		}
	}

	fun visibleWidgets(): List<AbstractWidget> = widgets.filter { it.visible }

	companion object {
		const val SCROLLBAR_INSET = 4
		/** Width reserved at the right edge for the scrollbar. */
		const val SCROLLBAR_SPACE = 7
	}
}
