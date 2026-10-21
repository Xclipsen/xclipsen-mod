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
		context.fill(x, y, x + SWITCH_WIDTH, y + SWITCH_HEIGHT, if (activeColor) XclipsenUiTokens.ACCENT_TRANSLUCENT else XclipsenUiTokens.TEXT_DISABLED)
		val knobX = x + if (on) SWITCH_WIDTH - SWITCH_KNOB_SIZE else 0
		context.fill(knobX, y - 1, knobX + SWITCH_KNOB_SIZE, y + SWITCH_HEIGHT + 1, if (activeColor) XclipsenUiTokens.ACCENT else XclipsenUiTokens.TEXT_DISABLED)
	}

	fun drawSliderBar(context: GuiGraphicsExtractor, left: Int, right: Int, y: Int, progress: Float, enabled: Boolean) {
		val fillRight = left + ((right - left) * progress.coerceIn(0.0f, 1.0f)).toInt()
		context.fill(left, y, right, y + 3, ClientColor.argb(XclipsenUiTokens.TEXT_DISABLED, 120))
		context.fill(left, y, fillRight, y + 3, if (enabled) XclipsenUiTokens.ACCENT else XclipsenUiTokens.TEXT_DISABLED)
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

/** A flat, focusable push button that can also act as a selectable chip with an optional item icon or color swatch. */
class XclipsenChipButton(
	private val label: () -> String,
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

	override fun onPress(input: InputWithModifiers) {
		onPress()
	}

	override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val isSelected = selected()
		val base = if (style == Style.PRIMARY) XclipsenUiTokens.ACCENT_TRANSLUCENT else XclipsenUiTokens.SURFACE_SETTING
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
		val text = label()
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
		message = Component.literal(label())
		defaultButtonNarrationText(output)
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
