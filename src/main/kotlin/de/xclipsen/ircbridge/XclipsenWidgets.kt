package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Shared Nebula control renderers in the accent gradient: the pill switch, the slider rail and the colour swatch. The
 * Nebula ClickGUI and the sub-screens draw their controls through them.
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
			if (enabled) XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_KNOB, accent.onAccent, amount) else XclipsenUiTokens.NEBULA_KNOB_DISABLED,
		)
	}

	/** A slider rail from [left] to [right] centred on [centerY], filled to [progress] (0..1) with a round knob. */
	fun drawSlider(context: GuiGraphicsExtractor, left: Int, right: Int, centerY: Int, progress: Float, enabled: Boolean, hovered: Boolean, accent: XclipsenAccentPalette, mark: Float = -1f) {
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
		if (mark >= 0f) {
			val markX = left + ((right - left) * mark.coerceIn(0f, 1f)).toInt()
			context.fill(markX, top - 2, markX + 1, bottom + 2, XclipsenUiTokens.NEBULA_TEXT_DISABLED)
		}
		XclipsenShapes.disc(
			context,
			fillRight.toFloat(),
			centerY + 0.5f,
			SLIDER_KNOB_RADIUS,
			if (enabled) XclipsenUiTokens.NEBULA_KNOB else XclipsenUiTokens.NEBULA_KNOB_DISABLED,
		)
	}

	/** The play button beside a sound field: a small box with a triangle. */
	fun drawPlayButton(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, hovered: Boolean, enabled: Boolean, accent: XclipsenAccentPalette) {
		XclipsenShapes.roundedRect(context, left, top, right, bottom, 3, if (hovered) accent.selectedSurface else XclipsenUiTokens.NEBULA_CARD)
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, 3, if (hovered) accent.hover else XclipsenUiTokens.NEBULA_BORDER_STRONG)
		val color = if (enabled) accent.hover else XclipsenUiTokens.NEBULA_TEXT_DISABLED
		val centerY = (top + bottom) / 2
		for (step in 0 until 4) {
			val x = (left + right) / 2 - 2 + step
			context.fill(x, centerY - 3 + step, x + 1, centerY + 4 - step, color)
		}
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
		val mark = if (enabled) accent.onAccent else XclipsenUiTokens.NEBULA_TEXT_DISABLED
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
