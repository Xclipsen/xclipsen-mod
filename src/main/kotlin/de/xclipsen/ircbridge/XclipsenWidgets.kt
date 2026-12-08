package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractSliderButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.input.InputWithModifiers
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import java.util.Locale
import kotlin.math.roundToInt

/** Shared drawing primitives for Xclipsen controls, used by the ClickGUI and by widget-based screens. */
object XclipsenControlRenderer {
	const val SWITCH_WIDTH = 18
	const val SWITCH_HEIGHT = 6
	private const val SWITCH_KNOB_SIZE = 8
	private const val ELLIPSIS = "..."

	fun drawSwitch(context: GuiGraphicsExtractor, x: Int, y: Int, on: Boolean, enabled: Boolean) {
		val activeColor = on && enabled
		context.fill(x, y, x + SWITCH_WIDTH, y + SWITCH_HEIGHT, if (activeColor) XclipsenUiTokens.ACCENT_TRANSLUCENT else XclipsenUiTokens.SWITCH_TRACK_OFF)
		val knobX = x + if (on) SWITCH_WIDTH - SWITCH_KNOB_SIZE else 0
		val knobColor = when {
			!enabled -> XclipsenUiTokens.SWITCH_TRACK_OFF
			on -> XclipsenUiTokens.TEXT_WHITE
			else -> XclipsenUiTokens.SWITCH_KNOB_OFF
		}
		context.fill(knobX, y - 1, knobX + SWITCH_KNOB_SIZE, y + SWITCH_HEIGHT + 1, knobColor)
	}

	fun drawSliderBar(context: GuiGraphicsExtractor, left: Int, right: Int, y: Int, progress: Float, enabled: Boolean) {
		val fillRight = left + ((right - left) * progress.coerceIn(0.0f, 1.0f)).toInt()
		context.fill(left, y, right, y + 3, XclipsenUiTokens.SWITCH_TRACK_OFF)
		context.fill(left, y, fillRight, y + 3, if (enabled) XclipsenUiTokens.ACCENT_TRANSLUCENT else XclipsenUiTokens.TEXT_DISABLED)
		context.fill(fillRight - 2, y - 2, fillRight + 2, y + 5, if (enabled) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_DISABLED)
	}

	fun drawSurface(
		context: GuiGraphicsExtractor,
		widget: AbstractWidget,
		selected: Boolean = false,
		base: Int = XclipsenUiTokens.SURFACE_SETTING,
	) {
		val left = widget.x
		val top = widget.y
		val right = widget.right
		val bottom = widget.bottom
		context.fill(left, top, right, bottom, if (selected) XclipsenUiTokens.SURFACE_SELECTED else base)
		if (selected) context.fill(left, bottom - 1, right, bottom, XclipsenUiTokens.ACCENT)
		if (!widget.active) {
			context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		} else if (widget.isHovered()) {
			context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_HOVER)
			context.fill(left, top + 3, left + 2, bottom - 3, XclipsenUiTokens.ACCENT)
		}
		if (widget.isFocused && widget.active && Minecraft.getInstance().lastInputType.isKeyboard) {
			context.outline(left, top, right - left, bottom - top, XclipsenUiTokens.ACCENT)
		}
	}

	fun textColor(widget: AbstractWidget, selected: Boolean = false): Int = when {
		!widget.active -> XclipsenUiTokens.TEXT_DISABLED
		selected || widget.isHovered() -> XclipsenUiTokens.TEXT_WHITE
		else -> XclipsenUiTokens.TEXT_PRIMARY
	}

	fun trimToWidth(font: Font, text: String, maxWidth: Int): String {
		if (maxWidth <= 0) return ""
		if (font.width(text) <= maxWidth) return text
		return font.plainSubstrByWidth(text, (maxWidth - font.width(ELLIPSIS)).coerceAtLeast(0)) + ELLIPSIS
	}

	fun drawSwatch(context: GuiGraphicsExtractor, x: Int, y: Int, size: Int, rgb: Int) {
		context.fill(x - 1, y - 1, x + size + 1, y + size + 1, XclipsenUiTokens.TEXT_WHITE)
		context.fill(x, y, x + size, y + size, ClientColor.argb(rgb, 255))
	}
}

/**
 * Shared Nebula control renderers in the accent gradient: the pill switch, the slider rail and the colour swatch. The
 * Nebula ClickGUI draws its controls through them; the Nebula sub-screens will too.
 */
object XclipsenNebulaControls {
	const val SWITCH_WIDTH = XclipsenUiTokens.NEBULA_SWITCH_WIDTH
	const val SWITCH_HEIGHT = XclipsenUiTokens.NEBULA_SWITCH_HEIGHT
	const val SLIDER_RAIL_HEIGHT = 3
	const val SLIDER_KNOB_RADIUS = 3.5f
	const val SWATCH_SIZE = 10
	const val CHECKBOX_SIZE = 11
	private const val KNOB_INSET = 2

	/**
	 * A pill switch at ([x], [y]). [knob] runs from 0 (off, knob left) to 1 (on, knob right) so callers can animate the
	 * slide; the accent fill fades in with it. Disabled switches are dimmed.
	 */
	fun drawSwitch(context: GuiGraphicsExtractor, x: Int, y: Int, knob: Float, enabled: Boolean, hovered: Boolean, accent: XclipsenAccentPalette) {
		val right = x + SWITCH_WIDTH
		val bottom = y + SWITCH_HEIGHT
		val amount = knob.coerceIn(0f, 1f)
		XclipsenShapes.roundedRect(context, x, y, right, bottom, XclipsenUiTokens.RADIUS_PILL, XclipsenUiTokens.NEBULA_TRACK)
		if (amount > 0f) {
			if (enabled) {
				val start = if (hovered) accent.hover else accent.accent
				val end = if (hovered) accent.hoverGradientEnd else accent.gradientEnd
				XclipsenShapes.roundedRectGradient(context, x, y, right, bottom, XclipsenUiTokens.RADIUS_PILL, XclipsenMotion.fade(start, amount), XclipsenMotion.fade(end, amount))
			} else {
				XclipsenShapes.roundedRect(context, x, y, right, bottom, XclipsenUiTokens.RADIUS_PILL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_BORDER_STRONG, amount))
			}
		}
		val radius = (SWITCH_HEIGHT - KNOB_INSET * 2) / 2f
		val travel = SWITCH_WIDTH - KNOB_INSET * 2 - radius * 2f
		XclipsenShapes.disc(
			context,
			x + KNOB_INSET + radius + travel * amount,
			y + SWITCH_HEIGHT / 2f,
			radius,
			if (enabled) XclipsenUiTokens.NEBULA_KNOB else XclipsenUiTokens.NEBULA_KNOB_DISABLED,
		)
	}

	/** A slider rail from [left] to [right] centred on [centerY], filled to [progress] (0..1) with a round knob. */
	fun drawSlider(context: GuiGraphicsExtractor, left: Int, right: Int, centerY: Int, progress: Float, enabled: Boolean, hovered: Boolean, accent: XclipsenAccentPalette) {
		if (right <= left) return
		val top = centerY - SLIDER_RAIL_HEIGHT / 2
		val bottom = top + SLIDER_RAIL_HEIGHT
		val fillRight = left + ((right - left) * progress.coerceIn(0f, 1f)).toInt()
		XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_PILL, XclipsenUiTokens.NEBULA_TRACK)
		if (fillRight > left) {
			if (enabled) {
				val start = if (hovered) accent.hover else accent.accent
				XclipsenShapes.roundedRectGradient(context, left, top, fillRight, bottom, XclipsenUiTokens.RADIUS_PILL, start, if (hovered) accent.hoverGradientEnd else accent.gradientEnd)
			} else {
				XclipsenShapes.roundedRect(context, left, top, fillRight, bottom, XclipsenUiTokens.RADIUS_PILL, XclipsenUiTokens.NEBULA_BORDER_STRONG)
			}
		}
		XclipsenShapes.disc(
			context,
			fillRight.toFloat(),
			centerY + 0.5f,
			SLIDER_KNOB_RADIUS,
			if (enabled) XclipsenUiTokens.NEBULA_KNOB else XclipsenUiTokens.NEBULA_KNOB_DISABLED,
		)
	}

	/** A rounded colour swatch of [rgb] with a subtle border. */
	fun drawSwatch(context: GuiGraphicsExtractor, x: Int, y: Int, rgb: Int, enabled: Boolean) {
		val color = ClientColor.argb(rgb, if (enabled) 255 else 0x60)
		XclipsenShapes.roundedRect(context, x, y, x + SWATCH_SIZE, y + SWATCH_SIZE, XclipsenUiTokens.RADIUS_CONTROL / 2, color)
		XclipsenShapes.roundedFrame(context, x, y, x + SWATCH_SIZE, y + SWATCH_SIZE, XclipsenUiTokens.RADIUS_CONTROL / 2, XclipsenUiTokens.NEBULA_BORDER_STRONG)
	}

	/**
	 * One cell of a toggle grid at ([x], [y]), [size] wide with a 1px gap: active cells in the accent (the gradient while
	 * hovered), [marked] cells outlined in the accent (e.g. the plot you stand in). Disabled grids are dimmed.
	 */
	fun drawCell(context: GuiGraphicsExtractor, x: Int, y: Int, size: Int, active: Boolean, hovered: Boolean, marked: Boolean, enabled: Boolean, accent: XclipsenAccentPalette) {
		val right = x + size - 1
		val bottom = y + size - 1
		val radius = XclipsenUiTokens.RADIUS_CONTROL / 2
		XclipsenShapes.roundedRect(context, x, y, right, bottom, radius, XclipsenUiTokens.NEBULA_INPUT)
		when {
			active && !enabled -> XclipsenShapes.roundedRect(context, x, y, right, bottom, radius, XclipsenUiTokens.NEBULA_BORDER_STRONG)
			active && hovered -> XclipsenShapes.roundedRectGradient(context, x, y, right, bottom, radius, accent.hover, accent.hoverGradientEnd)
			active -> XclipsenShapes.roundedRect(context, x, y, right, bottom, radius, accent.translucent)
			hovered -> XclipsenShapes.roundedRect(context, x, y, right, bottom, radius, XclipsenUiTokens.NEBULA_CARD_HOVER)
		}
		val border = when {
			marked && enabled -> accent.hover
			marked -> XclipsenUiTokens.NEBULA_BORDER_STRONG
			else -> XclipsenUiTokens.NEBULA_BORDER
		}
		XclipsenShapes.roundedFrame(context, x, y, right, bottom, radius, border)
	}

	/** The state of a list checkbox: a group of entries can be partly checked. */
	enum class Check { ON, OFF, PARTIAL }

	/**
	 * A [CHECKBOX_SIZE] checkbox at ([x], [y]): checked in the accent gradient with a [XclipsenIcon.CHECK] mark, partly
	 * checked with a bar, unchecked as an inset box whose border brightens while [hovered]. Disabled boxes are dimmed.
	 */
	fun drawCheckbox(context: GuiGraphicsExtractor, x: Int, y: Int, state: Check, hovered: Boolean, enabled: Boolean, accent: XclipsenAccentPalette) {
		val right = x + CHECKBOX_SIZE
		val bottom = y + CHECKBOX_SIZE
		val radius = XclipsenUiTokens.RADIUS_CONTROL / 2
		if (state == Check.OFF) {
			XclipsenShapes.roundedRect(context, x, y, right, bottom, radius, XclipsenUiTokens.NEBULA_INPUT)
			XclipsenShapes.roundedFrame(context, x, y, right, bottom, radius, if (hovered && enabled) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER_STRONG)
			return
		}
		when {
			!enabled -> XclipsenShapes.roundedRect(context, x, y, right, bottom, radius, XclipsenUiTokens.NEBULA_BORDER_STRONG)
			hovered -> XclipsenShapes.roundedRectGradient(context, x, y, right, bottom, radius, accent.hover, accent.hoverGradientEnd)
			else -> XclipsenShapes.roundedRectGradient(context, x, y, right, bottom, radius, accent.accent, accent.gradientEnd)
		}
		val mark = if (enabled) XclipsenUiTokens.NEBULA_TEXT_ON_ACCENT else XclipsenUiTokens.NEBULA_TEXT_DISABLED
		if (state == Check.ON) {
			XclipsenIcons.draw(context, XclipsenIcon.CHECK, x + (CHECKBOX_SIZE - XclipsenIcons.SIZE) / 2, y + (CHECKBOX_SIZE - XclipsenIcons.SIZE) / 2, mark)
		} else {
			context.fill(x + 3, y + CHECKBOX_SIZE / 2 - 1, right - 3, y + CHECKBOX_SIZE / 2 + 1, mark)
		}
	}

	/** The keyboard-focus ring around a control or row. */
	fun drawFocus(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, radius: Int, accent: XclipsenAccentPalette) {
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, radius, accent.focus)
	}
}

/**
 * A flat, focusable push button that can also act as a selectable chip with an optional item icon or color swatch.
 * Without a [label] lambda the button shows its [message], so callers can update the text like a vanilla button.
 */
class XclipsenChipButton(
	private val label: (() -> String)?,
	private val onPress: () -> Unit,
	private val selected: () -> Boolean = { false },
	private val icon: () -> ItemStack? = { null },
	private val swatch: () -> Int? = { null },
	private val style: Style = Style.NORMAL,
	tooltip: String? = null,
) : AbstractButton(0, 0, XclipsenUiTokens.BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty()) {
	enum class Style { NORMAL, PRIMARY, DANGER }

	init {
		tooltip?.let { setTooltip(Tooltip.create(Component.literal(it))) }
	}

	private fun text(): String = label?.invoke() ?: message.string

	override fun onPress(input: InputWithModifiers) {
		onPress()
	}

	override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val isSelected = selected()
		val base = if (style == Style.PRIMARY) XclipsenUiTokens.SURFACE_PRIMARY else XclipsenUiTokens.SURFACE_SETTING
		XclipsenControlRenderer.drawSurface(context, this, isSelected, base)
		val font = Minecraft.getInstance().font
		var contentLeft = x + 5
		val stack = icon()
		if (stack != null && !stack.isEmpty) {
			context.item(stack, x + 3, y + (height - 16) / 2)
			contentLeft = x + 22
		}
		val swatchColor = swatch()
		if (swatchColor != null) {
			XclipsenControlRenderer.drawSwatch(context, contentLeft, y + (height - 10) / 2, 10, swatchColor)
			contentLeft += 15
		}
		val text = text()
		val color = when {
			!active -> XclipsenUiTokens.TEXT_DISABLED
			style == Style.DANGER -> XclipsenUiTokens.TEXT_ERROR
			else -> XclipsenControlRenderer.textColor(this, isSelected)
		}
		val textY = y + (height - font.lineHeight) / 2 + 1
		if (stack == null && swatchColor == null) {
			val trimmed = XclipsenControlRenderer.trimToWidth(font, text, width - 8)
			context.text(font, trimmed, x + (width - font.width(trimmed)) / 2, textY, color, false)
		} else {
			context.text(font, XclipsenControlRenderer.trimToWidth(font, text, x + width - contentLeft - 4), contentLeft, textY, color, false)
		}
	}

	override fun updateWidgetNarration(output: NarrationElementOutput) {
		if (label != null) message = Component.literal(label.invoke())
		defaultButtonNarrationText(output)
	}

	companion object {
		/** A plain text button whose label is updated through [message], as with vanilla buttons. */
		fun text(label: String, style: Style = Style.NORMAL, tooltip: String? = null, onPress: () -> Unit): XclipsenChipButton =
			XclipsenChipButton(null, onPress, style = style, tooltip = tooltip).also { it.message = Component.literal(label) }
	}
}

/** A focusable on/off row matching the ClickGUI toggle look. */
class XclipsenToggleButton(
	private val label: () -> String,
	private val value: () -> Boolean,
	private val onToggle: (Boolean) -> Unit,
	tooltip: String? = null,
) : AbstractButton(0, 0, XclipsenUiTokens.BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty()) {
	init {
		tooltip?.let { setTooltip(Tooltip.create(Component.literal(it))) }
	}

	override fun onPress(input: InputWithModifiers) {
		onToggle(!value())
	}

	override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenControlRenderer.drawSurface(context, this)
		val font = Minecraft.getInstance().font
		val switchX = right - XclipsenControlRenderer.SWITCH_WIDTH - 6
		val textWidth = switchX - x - 10
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, label(), textWidth),
			x + 6,
			y + (height - font.lineHeight) / 2 + 1,
			XclipsenControlRenderer.textColor(this),
			false,
		)
		XclipsenControlRenderer.drawSwitch(context, switchX, y + (height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, value(), active)
	}

	override fun updateWidgetNarration(output: NarrationElementOutput) {
		message = Component.literal("${label()}: ${if (value()) "On" else "Off"}")
		defaultButtonNarrationText(output)
	}
}

/**
 * A focusable slider over a stepped numeric range; arrow keys adjust it after Enter/Space like vanilla sliders.
 * The range is read lazily so one slider can follow a selection whose bounds change; call [syncFromSource] after such changes.
 */
class XclipsenSlider(
	private val label: String,
	private val range: () -> ClosedFloatingPointRange<Double>,
	private val step: Double,
	private val getter: () -> Double,
	private val setter: (Double) -> Unit,
	private val format: (Double) -> String = { String.format(Locale.ROOT, "%.2f", it) },
) : AbstractSliderButton(0, 0, XclipsenUiTokens.BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty(), 0.0) {
	init {
		syncFromSource()
	}

	private val min: Double get() = range().start
	private val max: Double get() = range().endInclusive

	fun syncFromSource() {
		value = ((getter().coerceIn(min, max) - min) / (max - min).coerceAtLeast(1.0E-9)).coerceIn(0.0, 1.0)
		updateMessage()
	}

	override fun updateMessage() {
		message = Component.literal("$label: ${format(currentValue())}")
	}

	override fun applyValue() {
		setter(currentValue())
	}

	override fun extractWidgetRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenControlRenderer.drawSurface(context, this)
		val font = Minecraft.getInstance().font
		val valueText = format(currentValue())
		val valueWidth = font.width(valueText)
		val color = XclipsenControlRenderer.textColor(this)
		context.text(font, XclipsenControlRenderer.trimToWidth(font, label, width - valueWidth - 16), x + 6, y + 3, color, false)
		context.text(font, valueText, right - valueWidth - 6, y + 3, if (active) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_DISABLED, false)
		if (isFocused && canChangeValue && active) context.fill(x, bottom - 1, right, bottom, XclipsenUiTokens.ACCENT)
		XclipsenControlRenderer.drawSliderBar(context, x + 6, right - 6, bottom - 6, value.toFloat(), active)
		handleCursor(context)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (active && canChangeValue && (input.isLeft || input.isRight)) {
			val direction = if (input.isLeft) -1 else 1
			val increment = step.coerceAtLeast((max - min) / 100.0)
			val next = (currentValue() + direction * increment).coerceIn(min, max)
			setValue((next - min) / (max - min).coerceAtLeast(1.0E-9))
			return true
		}
		return super.keyPressed(input)
	}

	private fun currentValue(): Double {
		val raw = min + value * (max - min)
		val stepped = if (step > 0.0) min + ((raw - min) / step).roundToInt() * step else raw
		return stepped.coerceIn(min, max)
	}
}

/** Shared window chrome so every Xclipsen screen draws the same frame, header, panes, list rows, and footer. */
object XclipsenScreenChrome {
	const val HEADER_HEIGHT = XclipsenUiTokens.WINDOW_HEADER_HEIGHT
	const val FOOTER_HEIGHT = XclipsenUiTokens.WINDOW_FOOTER_HEIGHT
	const val FOOTER_BUTTON_WIDTH = 82
	const val FOOTER_BUTTON_GAP = 6
	private const val MIN_SCROLL_THUMB = 8

	fun drawBackdrop(context: GuiGraphicsExtractor, width: Int, height: Int) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
	}

	/** Draws the window body, header band, and title with an optional muted subtitle; returns the header bottom. */
	fun drawWindow(
		context: GuiGraphicsExtractor,
		font: Font,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		title: String,
		subtitle: String? = null,
	): Int {
		val headerBottom = top + HEADER_HEIGHT
		context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(left, top, right, headerBottom, XclipsenUiTokens.SURFACE_PANEL_HEADER)
		context.fill(left, top, right, top + 2, XclipsenUiTokens.ACCENT)
		context.fill(left, headerBottom - 1, right, headerBottom, XclipsenUiTokens.BORDER_SUBTLE)
		drawBorder(context, left, top, right, bottom)
		val titleText = XclipsenControlRenderer.trimToWidth(font, title.uppercase(Locale.ROOT), right - left - 20)
		context.text(font, titleText, left + 10, top + 10, XclipsenUiTokens.TEXT_WHITE, true)
		if (!subtitle.isNullOrBlank()) {
			val subtitleLeft = left + 18 + font.width(titleText)
			val subtitleText = XclipsenControlRenderer.trimToWidth(font, subtitle, right - subtitleLeft - 10)
			if (subtitleText.isNotEmpty()) context.text(font, subtitleText, subtitleLeft, top + 10, XclipsenUiTokens.TEXT_MUTED, false)
		}
		return headerBottom
	}

	/** An inset area for lists or grouped content, optionally with a small caption above its rows. */
	fun drawPane(context: GuiGraphicsExtractor, font: Font, left: Int, top: Int, right: Int, bottom: Int, caption: String? = null) {
		context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_PANE)
		drawBorder(context, left, top, right, bottom)
		if (!caption.isNullOrBlank()) drawCaption(context, font, caption, left + 8, top + 7)
	}

	fun drawCaption(context: GuiGraphicsExtractor, font: Font, text: String, x: Int, y: Int) {
		context.text(font, text.uppercase(Locale.ROOT), x, y, XclipsenUiTokens.TEXT_MUTED, false)
	}

	/** The divider above a footer whose buttons sit at [footerButtonY]. */
	fun drawFooterDivider(context: GuiGraphicsExtractor, left: Int, right: Int, footerTop: Int) {
		context.fill(left, footerTop, right, footerTop + 1, XclipsenUiTokens.BORDER_SUBTLE)
	}

	fun footerButtonY(bottom: Int): Int = bottom - FOOTER_HEIGHT + (FOOTER_HEIGHT - XclipsenUiTokens.CONTROL_HEIGHT) / 2

	/** Places footer buttons right-aligned in reading order, so the primary action passed last ends up rightmost. */
	fun layoutFooter(right: Int, bottom: Int, vararg buttons: AbstractWidget) {
		val y = footerButtonY(bottom)
		var x = right - 8
		for (button in buttons.reversed()) {
			x -= FOOTER_BUTTON_WIDTH
			button.setRectangle(FOOTER_BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, x, y)
			x -= FOOTER_BUTTON_GAP
		}
	}

	fun drawStatus(context: GuiGraphicsExtractor, font: Font, text: String, x: Int, y: Int, maxWidth: Int, error: Boolean) {
		if (text.isBlank()) return
		val color = if (error) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED
		context.text(font, XclipsenControlRenderer.trimToWidth(font, text, maxWidth), x, y, color, false)
	}

	fun drawRow(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, selected: Boolean, hovered: Boolean) {
		if (selected) {
			context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_SELECTED)
			context.fill(left, top, left + 2, bottom, XclipsenUiTokens.ACCENT)
		} else if (hovered) {
			context.fill(left, top, right, bottom, XclipsenUiTokens.SURFACE_HOVER)
		}
	}

	fun drawScrollbar(context: GuiGraphicsExtractor, x: Int, top: Int, bottom: Int, scroll: Int, maxScroll: Int, visible: Int, total: Int) {
		val trackHeight = bottom - top
		if (maxScroll <= 0 || total <= 0 || trackHeight <= 0) return
		val thumbHeight = (trackHeight * visible / total).coerceIn(MIN_SCROLL_THUMB.coerceAtMost(trackHeight), trackHeight)
		val thumbTop = top + (trackHeight - thumbHeight) * scroll.coerceIn(0, maxScroll) / maxScroll
		context.fill(x, top, x + 2, bottom, XclipsenUiTokens.SWITCH_TRACK_OFF)
		context.fill(x, thumbTop, x + 2, thumbTop + thumbHeight, XclipsenUiTokens.ACCENT)
	}

	private fun drawBorder(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int) {
		context.fill(left, top, right, top + 1, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left, bottom - 1, right, bottom, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left, top + 1, left + 1, bottom - 1, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(right - 1, top + 1, right, bottom - 1, XclipsenUiTokens.BORDER_SUBTLE)
	}
}
