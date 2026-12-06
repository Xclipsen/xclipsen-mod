package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.Font
import net.minecraft.client.input.KeyEvent
import java.util.Locale

object XclipsenColorPickerRenderer {
	fun drawSaturationBrightness(
		context: GuiGraphicsExtractor,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		hue: Float,
	) {
		val width = (right - left).coerceAtLeast(1)
		for (offset in 0 until width step STRIP_WIDTH) {
			val saturation = offset.toFloat() / (width - 1).coerceAtLeast(1)
			val color = ClientColor.hsbToRgb(hue, saturation, 1f)
			context.fillGradient(
				left + offset,
				top,
				(left + offset + STRIP_WIDTH).coerceAtMost(right),
				bottom,
				ClientColor.argb(color, 255),
				0xFF000000.toInt(),
			)
		}
		context.fill(left, top, right, top + 1, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left, bottom - 1, right, bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		context.fill(left, top, left + 1, bottom, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(right - 1, top, right, bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
	}

	fun drawHue(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int) {
		val colors = HUE_COLORS
		val segmentHeight = (bottom - top).toFloat() / colors.lastIndex
		for (index in 0 until colors.lastIndex) {
			val segmentTop = top + (index * segmentHeight).toInt()
			val segmentBottom = if (index == colors.lastIndex - 1) bottom else top + ((index + 1) * segmentHeight).toInt()
			context.fillGradient(left, segmentTop, right, segmentBottom, colors[index], colors[index + 1])
		}
	}

	fun drawCursor(context: GuiGraphicsExtractor, centerX: Int, centerY: Int, radius: Int = 4) {
		context.fill(centerX - radius, centerY - radius, centerX + radius + 1, centerY - radius + 1, XclipsenUiTokens.TEXT_WHITE)
		context.fill(centerX - radius, centerY + radius, centerX + radius + 1, centerY + radius + 1, XclipsenUiTokens.TEXT_WHITE)
		context.fill(centerX - radius, centerY - radius, centerX - radius + 1, centerY + radius + 1, XclipsenUiTokens.TEXT_WHITE)
		context.fill(centerX + radius, centerY - radius, centerX + radius + 1, centerY + radius + 1, XclipsenUiTokens.TEXT_WHITE)
		context.fill(centerX - 1, centerY - 1, centerX + 2, centerY + 2, XclipsenUiTokens.SURFACE_PANEL_HEADER)
	}

	fun saturationBrightnessColor(hue: Float, mouseX: Int, mouseY: Int, left: Int, top: Int, right: Int, bottom: Int): Int {
		val saturation = ((mouseX - left).toFloat() / (right - left).coerceAtLeast(1)).coerceIn(0f, 1f)
		val brightness = (1f - ((mouseY - top).toFloat() / (bottom - top).coerceAtLeast(1))).coerceIn(0f, 1f)
		return ClientColor.hsbToRgb(hue, saturation, brightness)
	}

	fun hueAt(mouseY: Int, top: Int, bottom: Int): Float = ((mouseY - top).toFloat() / (bottom - top).coerceAtLeast(1)).coerceIn(0f, 1f)

	private const val STRIP_WIDTH = 4
	private val HUE_COLORS = intArrayOf(
		0xFFFF0000.toInt(), 0xFFFFFF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FFFF.toInt(),
		0xFF0000FF.toInt(), 0xFFFF00FF.toInt(), 0xFFFF0000.toInt(),
	)
}

/**
 * Grey and black colors carry no hue, so deriving the hue from RGB alone snaps the picker back to red.
 * This remembers the last meaningful hue for the color currently being edited.
 */
class XclipsenHueMemory {
	private var hue = 0f
	private var syncedRgb = -1

	fun hueFor(rgb: Int): Float {
		if (rgb != syncedRgb) {
			val hsb = ClientColor.rgbToHsb(rgb)
			if (hsb.saturation > 0f && hsb.brightness > 0f) hue = hsb.hue
			syncedRgb = rgb
		}
		return hue
	}

	fun remember(hue: Float, rgb: Int) {
		this.hue = hue
		syncedRgb = rgb
	}
}

data class XclipsenPickerBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
	fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
}

/** Popup frames in the shared window style: popup surface and subtle border, plus a header band with accent edge when titled. */
private object XclipsenPopupFrame {
	private const val TITLE_BAND_HEIGHT = XclipsenUiTokens.PANEL_HEADER_HEIGHT

	fun draw(context: GuiGraphicsExtractor, bounds: XclipsenPickerBounds) {
		context.fill(bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.SURFACE_POPUP)
		drawBorder(context, bounds)
	}

	fun drawTitled(context: GuiGraphicsExtractor, font: Font, bounds: XclipsenPickerBounds, title: String) {
		context.fill(bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.SURFACE_POPUP)
		val bandBottom = (bounds.top + TITLE_BAND_HEIGHT).coerceAtMost(bounds.bottom)
		context.fill(bounds.left, bounds.top, bounds.right, bandBottom, XclipsenUiTokens.SURFACE_PANEL_HEADER)
		context.fill(bounds.left, bounds.top, bounds.right, bounds.top + 2, XclipsenUiTokens.ACCENT)
		context.fill(bounds.left, bandBottom - 1, bounds.right, bandBottom, XclipsenUiTokens.BORDER_SUBTLE)
		drawBorder(context, bounds)
		val titleText = XclipsenControlRenderer.trimToWidth(font, title.uppercase(Locale.ROOT), bounds.right - bounds.left - 16)
		context.text(font, titleText, bounds.left + 8, bounds.top + 8, XclipsenUiTokens.TEXT_WHITE, true)
	}

	private fun drawBorder(context: GuiGraphicsExtractor, bounds: XclipsenPickerBounds) {
		context.outline(bounds.left, bounds.top, bounds.right - bounds.left, bounds.bottom - bounds.top, XclipsenUiTokens.BORDER_SUBTLE)
	}
}

class XclipsenDropdownPopup<T>(
	private val values: List<T>,
	private val label: (T) -> String,
	private val selectedValue: () -> T,
	private val onSelected: (T) -> Unit,
	private val maxVisibleRows: Int = 8,
) {
	private var scroll = 0
	private var highlightedIndex = 0
	private var renderedRows = maximumVisibleRows()
	var isOpen: Boolean = false
		private set

	fun toggle() {
		if (isOpen) {
			close()
			return
		}
		if (values.isEmpty()) return
		isOpen = true
		renderedRows = maximumVisibleRows()
		highlightedIndex = values.indexOf(selectedValue()).coerceAtLeast(0)
		ensureHighlightedVisible()
	}

	fun close(): Boolean {
		if (!isOpen) return false
		isOpen = false
		return true
	}

	fun draw(
		context: GuiGraphicsExtractor,
		font: Font,
		anchor: XclipsenPickerBounds,
		viewport: XclipsenPickerBounds,
		mouseX: Int,
		mouseY: Int,
	) {
		if (!isOpen || values.isEmpty()) return
		val popup = popupBounds(anchor, viewport)
		XclipsenPopupFrame.draw(context, popup)
		val keyboardHighlight = Minecraft.getInstance().lastInputType.isKeyboard
		val hasScrollbar = values.size > visibleRows()
		val textRightInset = if (hasScrollbar) 10 else 6
		val current = selectedValue()
		for (slot in 0 until visibleRows()) {
			val index = scroll + slot
			val value = values.getOrNull(index) ?: break
			val row = rowBounds(popup, slot)
			val hovered = row.contains(mouseX, mouseY)
			val highlighted = index == highlightedIndex
			val selected = value == current
			XclipsenScreenChrome.drawRow(context, row.left, row.top, row.right, row.bottom, selected, hovered || highlighted)
			if (selected && (hovered || highlighted)) context.fill(row.left, row.top, row.right, row.bottom, XclipsenUiTokens.SURFACE_HOVER)
			if (highlighted && keyboardHighlight) context.outline(row.left, row.top, row.right - row.left, row.bottom - row.top, XclipsenUiTokens.ACCENT)
			val color = if (selected || hovered || highlighted) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY
			val text = XclipsenControlRenderer.trimToWidth(font, label(value), row.right - row.left - 7 - textRightInset)
			context.text(font, text, row.left + 7, row.top + (row.bottom - row.top - font.lineHeight) / 2 + 1, color, false)
		}
		// The shared scrollbar needs a track of at least its minimum thumb height (8 px); a clamped tiny popup omits it.
		if (hasScrollbar && popup.bottom - popup.top - 4 >= 8) {
			XclipsenScreenChrome.drawScrollbar(context, popup.right - 4, popup.top + 2, popup.bottom - 2, scroll, maxScroll(), visibleRows(), values.size)
		}
	}

	fun mouseClicked(mouseX: Int, mouseY: Int, anchor: XclipsenPickerBounds, viewport: XclipsenPickerBounds): Boolean {
		if (!isOpen) return false
		if (anchor.contains(mouseX, mouseY)) return false
		val popup = popupBounds(anchor, viewport)
		if (!popup.contains(mouseX, mouseY)) {
			close()
			return true
		}
		val slot = (mouseY - popup.top - 1) / ROW_HEIGHT
		val index = scroll + slot
		val value = values.getOrNull(index) ?: return true
		close()
		onSelected(value)
		return true
	}

	fun mouseScrolled(
		mouseX: Int,
		mouseY: Int,
		verticalAmount: Double,
		anchor: XclipsenPickerBounds,
		viewport: XclipsenPickerBounds,
	): Boolean {
		if (!isOpen || !popupBounds(anchor, viewport).contains(mouseX, mouseY)) return false
		val direction = when {
			verticalAmount > 0.0 -> -1
			verticalAmount < 0.0 -> 1
			else -> 0
		}
		scroll = (scroll + direction).coerceIn(0, maxScroll())
		return true
	}

	fun keyPressed(input: KeyEvent): Boolean {
		if (!isOpen || values.isEmpty()) return false
		when (input.key()) {
			InputConstants.KEY_ESCAPE -> close()
			InputConstants.KEY_UP -> moveHighlight(-1)
			InputConstants.KEY_DOWN -> moveHighlight(1)
			InputConstants.KEY_PAGEUP -> moveHighlight(-visibleRows())
			InputConstants.KEY_PAGEDOWN -> moveHighlight(visibleRows())
			InputConstants.KEY_HOME -> setHighlight(0)
			InputConstants.KEY_END -> setHighlight(values.lastIndex)
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> {
				val value = values[highlightedIndex]
				close()
				onSelected(value)
			}
			else -> return false
		}
		return true
	}

	private fun moveHighlight(direction: Int) {
		setHighlight((highlightedIndex + direction).coerceIn(0, values.lastIndex))
	}

	private fun setHighlight(index: Int) {
		highlightedIndex = index.coerceIn(0, values.lastIndex)
		ensureHighlightedVisible()
	}

	private fun ensureHighlightedVisible() {
		if (highlightedIndex < scroll) scroll = highlightedIndex
		if (highlightedIndex >= scroll + visibleRows()) scroll = highlightedIndex - visibleRows() + 1
		scroll = scroll.coerceIn(0, maxScroll())
	}

	private fun popupBounds(anchor: XclipsenPickerBounds, viewport: XclipsenPickerBounds): XclipsenPickerBounds {
		val popupWidth = (anchor.right - anchor.left).coerceAtMost(viewport.right - viewport.left).coerceAtLeast(1)
		val belowTop = anchor.bottom + XclipsenUiTokens.SPACING_XS
		val belowSpace = (viewport.bottom - belowTop).coerceAtLeast(0)
		val aboveSpace = (anchor.top - XclipsenUiTokens.SPACING_XS - viewport.top).coerceAtLeast(0)
		val opensBelow = belowSpace >= maximumVisibleRows() * ROW_HEIGHT + 2 || belowSpace >= aboveSpace
		val availableHeight = (if (opensBelow) belowSpace else aboveSpace).coerceAtLeast(ROW_HEIGHT + 2)
		renderedRows = maximumVisibleRows().coerceAtMost(((availableHeight - 2) / ROW_HEIGHT).coerceAtLeast(1))
		ensureHighlightedVisible()
		val popupHeight = visibleRows() * ROW_HEIGHT + 2
		val left = anchor.left.coerceIn(viewport.left, (viewport.right - popupWidth).coerceAtLeast(viewport.left))
		val top = if (opensBelow) {
			belowTop
		} else {
			(anchor.top - XclipsenUiTokens.SPACING_XS - popupHeight).coerceAtLeast(viewport.top)
		}
		return XclipsenPickerBounds(left, top, left + popupWidth, (top + popupHeight).coerceAtMost(viewport.bottom))
	}

	private fun rowBounds(popup: XclipsenPickerBounds, slot: Int): XclipsenPickerBounds {
		val top = popup.top + 1 + slot * ROW_HEIGHT
		return XclipsenPickerBounds(popup.left + 1, top, popup.right - 1, (top + ROW_HEIGHT).coerceAtMost(popup.bottom - 1))
	}

	private fun maximumVisibleRows(): Int = values.size.coerceAtMost(maxVisibleRows.coerceAtLeast(1))
	private fun visibleRows(): Int = values.size.coerceAtMost(renderedRows.coerceAtLeast(1))
	private fun maxScroll(): Int = (values.size - visibleRows()).coerceAtLeast(0)

	private companion object {
		const val ROW_HEIGHT = 22
	}
}

class XclipsenColorPickerPopup(
	private val title: String,
	private val colorGetter: () -> String,
	private val colorSetter: (String) -> Unit,
) {
	private var dragTarget: DragTarget? = null
	private val hueMemory = XclipsenHueMemory()
	var isOpen: Boolean = false
		private set

	fun toggle() {
		isOpen = !isOpen
		dragTarget = null
	}

	fun close(): Boolean {
		if (!isOpen) return false
		isOpen = false
		dragTarget = null
		return true
	}

	fun draw(context: GuiGraphicsExtractor, font: Font, popup: XclipsenPickerBounds) {
		if (!isOpen) return
		val rgb = ClientColor.parseRgb(colorGetter()) ?: DEFAULT_PICKER_COLOR
		val hsb = ClientColor.rgbToHsb(rgb)
		val hue = hueMemory.hueFor(rgb)
		XclipsenPopupFrame.drawTitled(context, font, popup, title)
		val saturationBrightness = saturationBrightnessBounds(popup)
		val hueBar = hueBounds(popup)
		XclipsenColorPickerRenderer.drawSaturationBrightness(
			context,
			saturationBrightness.left,
			saturationBrightness.top,
			saturationBrightness.right,
			saturationBrightness.bottom,
			hue,
		)
		XclipsenColorPickerRenderer.drawHue(context, hueBar.left, hueBar.top, hueBar.right, hueBar.bottom)
		XclipsenColorPickerRenderer.drawCursor(
			context,
			saturationBrightness.left + (hsb.saturation * (saturationBrightness.right - saturationBrightness.left)).toInt(),
			saturationBrightness.top + ((1f - hsb.brightness) * (saturationBrightness.bottom - saturationBrightness.top)).toInt(),
		)
		val hueY = hueBar.top + (hue * (hueBar.bottom - hueBar.top)).toInt()
		context.fill(hueBar.left - 2, hueY - 1, hueBar.right + 2, hueY + 2, XclipsenUiTokens.TEXT_WHITE)
	}

	fun mouseClicked(mouseX: Int, mouseY: Int, popup: XclipsenPickerBounds): Boolean {
		if (!isOpen) return false
		if (!popup.contains(mouseX, mouseY)) {
			close()
			return true
		}
		val target = when {
			saturationBrightnessBounds(popup).contains(mouseX, mouseY) -> DragTarget.SATURATION_BRIGHTNESS
			hueBounds(popup).contains(mouseX, mouseY) -> DragTarget.HUE
			else -> return true
		}
		dragTarget = target
		updateColor(mouseX, mouseY, target, popup)
		return true
	}

	fun mouseDragged(button: Int, mouseX: Int, mouseY: Int, popup: XclipsenPickerBounds): Boolean {
		val target = dragTarget ?: return false
		if (!isOpen || button != InputConstants.MOUSE_BUTTON_LEFT) return false
		updateColor(mouseX, mouseY, target, popup)
		return true
	}

	fun mouseReleased() {
		dragTarget = null
	}

	private fun updateColor(mouseX: Int, mouseY: Int, target: DragTarget, popup: XclipsenPickerBounds) {
		val rgb = ClientColor.parseRgb(colorGetter()) ?: DEFAULT_PICKER_COLOR
		val result = when (target) {
			DragTarget.SATURATION_BRIGHTNESS -> saturationBrightnessBounds(popup).let { bounds ->
				val hue = hueMemory.hueFor(rgb)
				XclipsenColorPickerRenderer.saturationBrightnessColor(hue, mouseX, mouseY, bounds.left, bounds.top, bounds.right, bounds.bottom)
					.also { hueMemory.remember(hue, it) }
			}
			DragTarget.HUE -> hueBounds(popup).let { bounds ->
				val hue = XclipsenColorPickerRenderer.hueAt(mouseY, bounds.top, bounds.bottom)
				val current = ClientColor.rgbToHsb(rgb)
				ClientColor.hsbToRgb(hue, current.saturation, current.brightness).also { hueMemory.remember(hue, it) }
			}
		}
		colorSetter(ClientColor.formatRgb(result))
	}

	private fun saturationBrightnessBounds(popup: XclipsenPickerBounds) =
		XclipsenPickerBounds(popup.left + 12, popup.top + 28, popup.right - 36, popup.bottom - 12)

	private fun hueBounds(popup: XclipsenPickerBounds) =
		XclipsenPickerBounds(popup.right - 26, popup.top + 28, popup.right - 12, popup.bottom - 12)

	private enum class DragTarget { SATURATION_BRIGHTNESS, HUE }

	private companion object {
		const val DEFAULT_PICKER_COLOR = 0x00FF00
	}
}

object XclipsenSoundPickerRenderer {
	fun suggestions(query: String, limit: Int = 8): List<SoundEventRegistration> = SoundCatalog.filtered(query).take(limit)

	fun preview(soundId: String, volume: Float, pitch: Float) {
		val client = net.minecraft.client.Minecraft.getInstance()
		SoundCatalog.playMaster(soundId, pitch.coerceIn(0.1f, 2.0f), volume.coerceIn(0.0f, 2.0f))
	}
}

/**
 * Right-click menu in the shared popup style. It opens at the cursor, stays inside the viewport (scrolling when it is
 * taller), and supports hover, keyboard highlight (Up/Down, Enter, Esc), disabled and destructive entries. The owner
 * routes draw, mouse and key events to it before its own handling while [isOpen].
 */
class XclipsenContextMenu {
	sealed interface Entry

	class Action(
		val label: String,
		val enabled: Boolean = true,
		val danger: Boolean = false,
		val run: () -> Unit,
	) : Entry

	data object Separator : Entry

	private var entries: List<Entry> = emptyList()
	private var anchorX = 0
	private var anchorY = 0
	private var highlighted = -1
	private var scroll = 0
	private var lastBounds = XclipsenPickerBounds(0, 0, 0, 0)
	var isOpen: Boolean = false
		private set

	fun open(x: Int, y: Int, items: List<Entry>) {
		entries = items.dropWhile { it is Separator }.dropLastWhile { it is Separator }
		if (entries.isEmpty()) return
		anchorX = x
		anchorY = y
		scroll = 0
		highlighted = -1
		isOpen = true
	}

	fun close(): Boolean {
		if (!isOpen) return false
		isOpen = false
		return true
	}

	fun draw(context: GuiGraphicsExtractor, font: Font, viewport: XclipsenPickerBounds, mouseX: Int, mouseY: Int) {
		if (!isOpen) return
		val popup = bounds(font, viewport).also { lastBounds = it }
		XclipsenPopupFrame.draw(context, popup)
		context.enableScissor(popup.left + 1, popup.top + 1, popup.right - 1, popup.bottom - 1)
		val keyboard = Minecraft.getInstance().lastInputType.isKeyboard
		var top = popup.top + 1 - scroll
		for ((index, entry) in entries.withIndex()) {
			when (entry) {
				Separator -> {
					context.fill(popup.left + 6, top + SEPARATOR_HEIGHT / 2, popup.right - 6, top + SEPARATOR_HEIGHT / 2 + 1, XclipsenUiTokens.BORDER_SUBTLE)
					top += SEPARATOR_HEIGHT
				}
				is Action -> {
					val row = XclipsenPickerBounds(popup.left + 1, top, popup.right - 1, top + ROW_HEIGHT)
					val hovered = entry.enabled && row.contains(mouseX, mouseY) && popup.contains(mouseX, mouseY)
					if (hovered || (entry.enabled && index == highlighted)) context.fill(row.left, row.top, row.right, row.bottom, XclipsenUiTokens.SURFACE_SELECTED)
					if (keyboard && index == highlighted) context.outline(row.left, row.top, row.right - row.left, row.bottom - row.top, XclipsenUiTokens.ACCENT)
					val color = when {
						!entry.enabled -> XclipsenUiTokens.TEXT_DISABLED
						entry.danger -> XclipsenUiTokens.TEXT_ERROR
						hovered -> XclipsenUiTokens.TEXT_WHITE
						else -> XclipsenUiTokens.TEXT_PRIMARY
					}
					val text = XclipsenControlRenderer.trimToWidth(font, entry.label, row.right - row.left - TEXT_INSET * 2)
					context.text(font, text, row.left + TEXT_INSET, row.top + (ROW_HEIGHT - font.lineHeight) / 2 + 1, color, false)
					top += ROW_HEIGHT
				}
			}
		}
		context.disableScissor()
	}

	/** Consumes every click while open: an entry runs its action, a click outside only closes the menu. */
	fun mouseClicked(mouseX: Int, mouseY: Int): Boolean {
		if (!isOpen) return false
		val popup = lastBounds
		if (!popup.contains(mouseX, mouseY)) {
			close()
			return true
		}
		val index = entryAt(mouseY - popup.top - 1 + scroll)
		val entry = entries.getOrNull(index) as? Action ?: return true
		if (!entry.enabled) return true
		close()
		entry.run()
		return true
	}

	fun mouseScrolled(mouseX: Int, mouseY: Int, verticalAmount: Double): Boolean {
		if (!isOpen) return false
		if (lastBounds.contains(mouseX, mouseY)) {
			scroll = (scroll - (verticalAmount * ROW_HEIGHT).toInt()).coerceIn(0, maxScroll())
		}
		return true
	}

	fun keyPressed(input: KeyEvent): Boolean {
		if (!isOpen) return false
		when (input.key()) {
			InputConstants.KEY_ESCAPE -> close()
			InputConstants.KEY_UP -> moveHighlight(-1)
			InputConstants.KEY_DOWN -> moveHighlight(1)
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> {
				val entry = entries.getOrNull(highlighted) as? Action
				if (entry != null && entry.enabled) {
					close()
					entry.run()
				}
			}
			else -> return true
		}
		return true
	}

	private fun moveHighlight(direction: Int) {
		if (entries.none { it is Action && it.enabled }) return
		var index = highlighted
		repeat(entries.size) {
			index = Math.floorMod(index + direction, entries.size)
			val entry = entries[index]
			if (entry is Action && entry.enabled) {
				highlighted = index
				ensureVisible(index)
				return
			}
		}
	}

	private fun ensureVisible(index: Int) {
		val top = offsetOf(index)
		val visible = lastBounds.bottom - lastBounds.top - 2
		if (top < scroll) scroll = top
		if (top + ROW_HEIGHT > scroll + visible) scroll = top + ROW_HEIGHT - visible
		scroll = scroll.coerceIn(0, maxScroll())
	}

	private fun entryAt(offset: Int): Int {
		var top = 0
		for ((index, entry) in entries.withIndex()) {
			val height = if (entry is Separator) SEPARATOR_HEIGHT else ROW_HEIGHT
			if (offset in top until top + height) return index
			top += height
		}
		return -1
	}

	private fun offsetOf(index: Int): Int = entries.take(index).sumOf { if (it is Separator) SEPARATOR_HEIGHT else ROW_HEIGHT }

	private fun contentHeight(): Int = offsetOf(entries.size)

	private fun maxScroll(): Int = (contentHeight() - (lastBounds.bottom - lastBounds.top - 2)).coerceAtLeast(0)

	private fun bounds(font: Font, viewport: XclipsenPickerBounds): XclipsenPickerBounds {
		val labelWidth = entries.maxOfOrNull { if (it is Action) font.width(it.label) else 0 } ?: 0
		val width = (labelWidth + TEXT_INSET * 2 + 2).coerceAtLeast(MIN_WIDTH).coerceAtMost((viewport.right - viewport.left).coerceAtLeast(1))
		val height = (contentHeight() + 2).coerceAtMost((viewport.bottom - viewport.top).coerceAtLeast(1))
		val left = (if (anchorX + width <= viewport.right) anchorX else anchorX - width).coerceIn(viewport.left, (viewport.right - width).coerceAtLeast(viewport.left))
		val top = (if (anchorY + height <= viewport.bottom) anchorY else anchorY - height).coerceIn(viewport.top, (viewport.bottom - height).coerceAtLeast(viewport.top))
		return XclipsenPickerBounds(left, top, left + width, top + height)
	}

	private companion object {
		const val ROW_HEIGHT = 16
		const val SEPARATOR_HEIGHT = 5
		const val TEXT_INSET = 8
		const val MIN_WIDTH = 120
	}
}
