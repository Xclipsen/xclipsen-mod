package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.Font
import net.minecraft.client.input.KeyEvent
import org.lwjgl.glfw.GLFW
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

	/*
	 * Inline layout for pickers embedded in a row (ClickGUI color options): the saturation/brightness box fills the left,
	 * the hue bar sits on the right. Draw and hit testing share these edge functions, so a click always edits what is drawn.
	 */
	const val INLINE_NONE = 0
	const val INLINE_SATURATION_BRIGHTNESS = 1
	const val INLINE_HUE = 2

	fun inlineHueRight(right: Int): Int = right - INLINE_PADDING
	fun inlineHueLeft(right: Int): Int = inlineHueRight(right) - INLINE_HUE_WIDTH
	fun inlineBoxLeft(left: Int): Int = left + INLINE_PADDING
	fun inlineBoxRight(right: Int): Int = inlineHueLeft(right) - INLINE_PADDING
	fun inlineTop(top: Int): Int = top + INLINE_PADDING
	fun inlineBottom(bottom: Int): Int = bottom - INLINE_PADDING

	fun drawInline(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, rgb: Int, hue: Float, enabled: Boolean) {
		context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_PANE)
		val boxLeft = inlineBoxLeft(left)
		val boxRight = inlineBoxRight(right)
		val boxTop = inlineTop(top)
		val boxBottom = inlineBottom(bottom)
		if (boxRight - boxLeft < 2 || boxBottom - boxTop < 2) return
		val hsb = ClientColor.rgbToHsb(rgb)
		drawSaturationBrightness(context, boxLeft, boxTop, boxRight, boxBottom, hue)
		val hueLeft = inlineHueLeft(right)
		val hueRight = inlineHueRight(right)
		drawHue(context, hueLeft, boxTop, hueRight, boxBottom)
		drawCursor(
			context,
			boxLeft + (hsb.saturation * (boxRight - boxLeft)).toInt(),
			boxTop + ((1f - hsb.brightness) * (boxBottom - boxTop)).toInt(),
		)
		val hueY = boxTop + (hue * (boxBottom - boxTop)).toInt()
		context.fill(hueLeft - 2, hueY - 1, hueRight + 2, hueY + 2, XclipsenUiTokens.TEXT_WHITE)
		if (!enabled) context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
	}

	fun inlineTargetAt(mouseX: Int, mouseY: Int, left: Int, top: Int, right: Int, bottom: Int): Int {
		if (mouseY < inlineTop(top) || mouseY >= inlineBottom(bottom)) return INLINE_NONE
		return when {
			mouseX >= inlineBoxLeft(left) && mouseX < inlineBoxRight(right) -> INLINE_SATURATION_BRIGHTNESS
			mouseX >= inlineHueLeft(right) - 2 && mouseX < inlineHueRight(right) + 2 -> INLINE_HUE
			else -> INLINE_NONE
		}
	}

	/** The color a drag at the pointer selects for [target]; [hueMemory] keeps the hue of greys stable while dragging. */
	fun inlineColorAt(
		target: Int,
		currentRgb: Int,
		hueMemory: XclipsenHueMemory,
		mouseX: Int,
		mouseY: Int,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
	): Int {
		val boxTop = inlineTop(top)
		val boxBottom = inlineBottom(bottom)
		return if (target == INLINE_HUE) {
			val hue = hueAt(mouseY, boxTop, boxBottom)
			val current = ClientColor.rgbToHsb(currentRgb)
			ClientColor.hsbToRgb(hue, current.saturation, current.brightness).also { hueMemory.remember(hue, it) }
		} else {
			val hue = hueMemory.hueFor(currentRgb)
			saturationBrightnessColor(hue, mouseX, mouseY, inlineBoxLeft(left), boxTop, inlineBoxRight(right), boxBottom)
				.also { hueMemory.remember(hue, it) }
		}
	}

	/** Keyboard editing for a focused picker: hue, saturation, and brightness steps clamped to their ranges. */
	fun adjusted(currentRgb: Int, hueMemory: XclipsenHueMemory, hueDelta: Float, saturationDelta: Float, brightnessDelta: Float): Int {
		val hsb = ClientColor.rgbToHsb(currentRgb)
		var hue = hueMemory.hueFor(currentRgb) + hueDelta
		hue -= kotlin.math.floor(hue)
		val result = ClientColor.hsbToRgb(
			hue,
			(hsb.saturation + saturationDelta).coerceIn(0f, 1f),
			(hsb.brightness + brightnessDelta).coerceIn(0f, 1f),
		)
		hueMemory.remember(hue, result)
		return result
	}

	private const val INLINE_PADDING = 6
	private const val INLINE_HUE_WIDTH = 12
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
			GLFW.GLFW_KEY_ESCAPE -> close()
			GLFW.GLFW_KEY_UP -> moveHighlight(-1)
			GLFW.GLFW_KEY_DOWN -> moveHighlight(1)
			GLFW.GLFW_KEY_PAGE_UP -> moveHighlight(-visibleRows())
			GLFW.GLFW_KEY_PAGE_DOWN -> moveHighlight(visibleRows())
			GLFW.GLFW_KEY_HOME -> setHighlight(0)
			GLFW.GLFW_KEY_END -> setHighlight(values.lastIndex)
			GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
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
		if (!isOpen || button != 0) return false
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

/**
 * The shared sound picker: a searchable [SoundCatalog] list with preview, plus volume and pitch, laid out below an
 * anchor row. Every configurable sound in the ClickGUI uses this one layout, and the edge functions are shared between
 * drawing and hit testing.
 */
object XclipsenSoundPickerRenderer {
	const val VISIBLE_ROWS = 6
	const val PREVIEW_LABEL = "Preview"
	const val MIN_VOLUME = 0.0f
	const val MAX_VOLUME = 2.0f
	const val MIN_PITCH = 0.1f
	const val MAX_PITCH = 2.0f
	const val VALUE_STEP = 0.05f
	private const val GAP = XclipsenUiTokens.OPTION_GAP + 2

	fun suggestions(query: String, limit: Int = 8): List<SoundEventRegistration> = SoundCatalog.filtered(query).take(limit)

	fun preview(soundId: String, volume: Float, pitch: Float) {
		SoundCatalog.playMaster(soundId, pitch.coerceIn(MIN_PITCH, MAX_PITCH), volume.coerceIn(MIN_VOLUME, MAX_VOLUME))
	}

	/** Height of the expanded part below the anchor row. */
	fun expandedHeight(): Int =
		GAP + XclipsenUiTokens.SEARCH_FIELD_HEIGHT + GAP + listHeight() + GAP + (XclipsenUiTokens.OPTION_SLIDER_HEIGHT + GAP) * 2

	fun listHeight(): Int = VISIBLE_ROWS * XclipsenUiTokens.LIST_ROW_HEIGHT
	fun searchTop(expandedTop: Int): Int = expandedTop + GAP
	fun searchBottom(expandedTop: Int): Int = searchTop(expandedTop) + XclipsenUiTokens.SEARCH_FIELD_HEIGHT
	fun listTop(expandedTop: Int): Int = searchBottom(expandedTop) + GAP
	fun listBottom(expandedTop: Int): Int = listTop(expandedTop) + listHeight()
	fun volumeTop(expandedTop: Int): Int = listBottom(expandedTop) + GAP
	fun volumeBottom(expandedTop: Int): Int = volumeTop(expandedTop) + XclipsenUiTokens.OPTION_SLIDER_HEIGHT
	fun pitchTop(expandedTop: Int): Int = volumeBottom(expandedTop) + GAP
	fun pitchBottom(expandedTop: Int): Int = pitchTop(expandedTop) + XclipsenUiTokens.OPTION_SLIDER_HEIGHT

	fun steppedVolume(value: Float): Float = XclipsenSliderMath.stepped(value, MIN_VOLUME, MAX_VOLUME, VALUE_STEP)
	fun steppedPitch(value: Float): Float = XclipsenSliderMath.stepped(value, MIN_PITCH, MAX_PITCH, VALUE_STEP)
}

/** Shared stepped-slider math so dragging and arrow keys agree on rounding and clamping. */
object XclipsenSliderMath {
	const val BAR_INSET = 8

	fun stepped(value: Float, min: Float, max: Float, step: Float): Float {
		val rounded = if (step > 0f) min + kotlin.math.round((value - min) / step) * step else value
		return rounded.coerceIn(min, max)
	}

	fun progress(value: Float, min: Float, max: Float): Float = ((value - min) / (max - min).coerceAtLeast(1.0E-6f)).coerceIn(0f, 1f)

	fun valueAt(mouseX: Int, left: Int, right: Int, min: Float, max: Float, step: Float): Float {
		val barLeft = left + BAR_INSET
		val barRight = right - BAR_INSET
		val fraction = ((mouseX - barLeft).toFloat() / (barRight - barLeft).coerceAtLeast(1)).coerceIn(0f, 1f)
		return stepped(min + (max - min) * fraction, min, max, step)
	}

	/** Draws a labeled slider row; [valueWidth] is the cached pixel width of [value]. */
	fun draw(
		context: GuiGraphicsExtractor,
		font: Font,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		label: String,
		value: String,
		valueWidth: Int,
		progress: Float,
		hovered: Boolean,
		enabled: Boolean,
		focused: Boolean,
	) {
		XclipsenControlRenderer.drawRowSurface(context, left, top, right, bottom, hovered, enabled, focused = focused)
		val textY = top + 4
		context.text(font, label, left + BAR_INSET, textY, XclipsenControlRenderer.textColor(hovered, enabled), false)
		context.text(font, value, right - BAR_INSET - valueWidth, textY, if (enabled) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_DISABLED, false)
		XclipsenControlRenderer.drawSliderBar(context, left + BAR_INSET, right - BAR_INSET, bottom - 7, progress, enabled)
	}
}

/**
 * State of one searchable list (sound catalog, mob catalog, variants): the filtered entries for the current query, the
 * scroll position, the keyboard highlight, and the trimmed labels of the visible rows. Filtering runs only when the
 * query or the source changes, and labels are trimmed only when the visible window or width changes, never per frame.
 */
class XclipsenSearchListState<T>(
	private val visibleRows: Int,
	private val source: () -> List<T>,
	private val label: (T) -> String,
	private val matches: (T, String) -> Boolean,
) {
	private var query = ""
	private var filtered: List<T> = emptyList()
	private var labelsValid = false
	private var labelWidth = -1
	private val visibleLabels = arrayOfNulls<String>(visibleRows)
	var scroll = 0
		private set
	var highlight = 0
		private set

	init {
		refilter()
	}

	val size: Int get() = filtered.size
	val maxScroll: Int get() = (filtered.size - visibleRows).coerceAtLeast(0)

	fun entryAt(index: Int): T? = filtered.getOrNull(index)

	fun setQuery(value: String) {
		val normalized = value.trim()
		if (normalized == query) return
		query = normalized
		refilter()
	}

	/** Re-reads the source, e.g. after the entity whose variants are listed changed. */
	fun refilter() {
		val all = source()
		filtered = if (query.isEmpty()) all else all.filter { matches(it, query) }
		scroll = 0
		highlight = 0
		labelsValid = false
	}

	fun scrollBy(rows: Int) = scrollTo(scroll + rows)

	fun scrollTo(value: Int) {
		val next = value.coerceIn(0, maxScroll)
		if (next != scroll) {
			scroll = next
			labelsValid = false
		}
	}

	fun moveHighlight(delta: Int) {
		if (filtered.isEmpty()) return
		highlight = (highlight + delta).coerceIn(0, filtered.lastIndex)
		if (highlight < scroll) scrollTo(highlight)
		if (highlight >= scroll + visibleRows) scrollTo(highlight - visibleRows + 1)
	}

	/** Puts the highlight on [index] (e.g. the selected entry) and scrolls it into view. */
	fun focusIndex(index: Int) {
		if (index !in filtered.indices) return
		highlight = index
		scrollTo(index - visibleRows / 2)
	}

	fun indexOfFirst(predicate: (T) -> Boolean): Int = filtered.indexOfFirst(predicate)

	/** Trimmed labels of the visible slots; recomputed only after scrolling, filtering, or a width change. */
	fun visibleLabels(font: Font, width: Int): Array<String?> {
		if (!labelsValid || width != labelWidth) {
			for (slot in 0 until visibleRows) {
				val entry = filtered.getOrNull(scroll + slot)
				visibleLabels[slot] = entry?.let { XclipsenControlRenderer.trimToWidth(font, label(it), width) }
			}
			labelWidth = width
			labelsValid = true
		}
		return visibleLabels
	}
}

/** Draws a searchable list pane: rows with selected, hovered, and keyboard-highlight states plus the shared scrollbar. */
object XclipsenSearchListRenderer {
	const val TEXT_INSET = 6

	fun slotAt(mouseX: Int, mouseY: Int, left: Int, top: Int, right: Int, rows: Int): Int {
		if (mouseX < left || mouseX >= right || mouseY < top) return -1
		val slot = (mouseY - top) / XclipsenUiTokens.LIST_ROW_HEIGHT
		return if (slot < rows) slot else -1
	}

	fun <T> draw(
		context: GuiGraphicsExtractor,
		font: Font,
		left: Int,
		top: Int,
		right: Int,
		state: XclipsenSearchListState<T>,
		rows: Int,
		selectedIndex: Int,
		hoveredSlot: Int,
		focused: Boolean,
		enabled: Boolean,
	) {
		val bottom = top + rows * XclipsenUiTokens.LIST_ROW_HEIGHT
		context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_PANE)
		val labels = state.visibleLabels(font, right - left - TEXT_INSET * 2 - XclipsenUiTokens.SCROLLBAR_WIDTH)
		for (slot in 0 until rows) {
			val index = state.scroll + slot
			if (index >= state.size) break
			val rowTop = top + slot * XclipsenUiTokens.LIST_ROW_HEIGHT
			val rowBottom = rowTop + XclipsenUiTokens.LIST_ROW_HEIGHT
			val selected = index == selectedIndex
			val hovered = enabled && slot == hoveredSlot
			XclipsenScreenChrome.drawRow(context, left, rowTop, right, rowBottom, selected, hovered)
			if (focused && index == state.highlight) XclipsenControlRenderer.drawFocusOutline(context, left, rowTop, right, rowBottom)
			val color = when {
				!enabled -> XclipsenUiTokens.TEXT_DISABLED
				selected || hovered -> XclipsenUiTokens.TEXT_WHITE
				else -> XclipsenUiTokens.TEXT_PRIMARY
			}
			context.text(font, labels[slot] ?: "", left + TEXT_INSET, rowTop + (XclipsenUiTokens.LIST_ROW_HEIGHT - font.lineHeight) / 2 + 1, color, false)
		}
		if (state.size == 0) {
			context.text(font, EMPTY_LABEL, left + TEXT_INSET, top + 3, XclipsenUiTokens.TEXT_MUTED, false)
		}
		if (bottom - top >= MIN_SCROLLBAR_TRACK) {
			XclipsenScreenChrome.drawScrollbar(context, right - XclipsenUiTokens.SCROLLBAR_WIDTH, top, bottom, state.scroll, state.maxScroll, rows, state.size)
		}
	}

	private const val EMPTY_LABEL = "No matches"
	private const val MIN_SCROLLBAR_TRACK = 8
}
