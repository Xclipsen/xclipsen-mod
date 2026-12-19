package de.xclipsen.ircbridge

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The shared chrome of every Nebula screen (the ClickGUI and its sub-screens): window geometry, the backdrop and glass
 * window with its open animation, the title block with breadcrumb and back arrow, search box, navigation and list rows,
 * scrollbars and footer buttons. Screens never draw their own copies of these; see `XclipsenNebulaSubScreen` for the
 * base that combines them.
 *
 * Everything here draws from cached, already trimmed strings and allocates nothing per frame.
 */
object XclipsenNebulaChrome {
	const val PAD = XclipsenUiTokens.SPACING_MD
	const val WINDOW_MAX_WIDTH = 760
	const val WINDOW_MAX_HEIGHT = 440
	const val MARGIN = 16
	const val SMALL_MARGIN = 6
	const val SMALL_SCREEN_WIDTH = 480
	const val SMALL_SCREEN_HEIGHT = 300
	/** The window slides up by this much while it opens. */
	const val OPEN_SLIDE = 8f
	/** Breadcrumb line plus title line. */
	const val TITLE_BLOCK_HEIGHT = 28
	/** Width of the back arrow before a breadcrumb. */
	const val BACK_WIDTH = 12
	const val SEARCH_HEIGHT = 18
	const val SCROLLBAR_SPACE = 6
	const val SCROLL_STEP = 18
	const val MIN_THUMB = 8
	const val BUTTON_HEIGHT = 18
	const val BUTTON_MIN_WIDTH = 52
	const val BUTTON_TEXT_PAD = 10
	const val BUTTON_GAP = 6
	private const val ELLIPSIS = "..."

	enum class ButtonStyle {
		/** The main action (Done, Save): accent gradient. */
		PRIMARY,
		/** Every other action: neutral surface. */
		SECONDARY,
		/** Irreversible actions (Delete): red text, two-step confirm. */
		DESTRUCTIVE,
	}

	/**
	 * The window rectangle for a screen of [width] x [height]: centred, at most [maxWidth] x [maxHeight] (by default
	 * [WINDOW_MAX_WIDTH] x [WINDOW_MAX_HEIGHT]).
	 */
	fun windowBounds(width: Int, height: Int, maxWidth: Int = WINDOW_MAX_WIDTH, maxHeight: Int = WINDOW_MAX_HEIGHT): XclipsenPickerBounds {
		val margin = if (width < SMALL_SCREEN_WIDTH || height < SMALL_SCREEN_HEIGHT) SMALL_MARGIN else MARGIN
		val windowWidth = (width - margin * 2).coerceIn(1, maxWidth)
		val windowHeight = (height - margin * 2).coerceIn(1, maxHeight)
		val left = (width - windowWidth) / 2
		val top = (height - windowHeight) / 2
		return XclipsenPickerBounds(left, top, left + windowWidth, top + windowHeight)
	}

	/**
	 * Draws the backdrop and the glass window, then pushes the pose that slides the window in while [open] (0..1, eased)
	 * runs; the caller draws the window content and then calls [endWindow].
	 */
	fun beginWindow(context: GuiGraphicsExtractor, screenWidth: Int, screenHeight: Int, window: XclipsenPickerBounds, accent: XclipsenAccentPalette, open: Float) {
		XclipsenNebulaBackdrop.draw(context, screenWidth, screenHeight, accent)
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(0f, (1f - open) * OPEN_SLIDE)
		XclipsenShapes.roundedRect(context, window.left, window.top, window.right, window.bottom, XclipsenUiTokens.RADIUS_WINDOW, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_WINDOW, open))
		XclipsenShapes.roundedFrame(context, window.left, window.top, window.right, window.bottom, XclipsenUiTokens.RADIUS_WINDOW, XclipsenUiTokens.NEBULA_BORDER)
	}

	fun endWindow(context: GuiGraphicsExtractor) {
		context.pose().popMatrix()
	}

	/**
	 * The title block at ([left], [top]): an optional back arrow ([backHover] >= 0; 0..1 is its hover amount) and the
	 * muted [breadcrumb] on the first line, the [title] below. Both strings come trimmed (see [trim]).
	 */
	fun drawTitleBlock(context: GuiGraphicsExtractor, font: Font, left: Int, top: Int, breadcrumb: String, title: String, backHover: Float) {
		var crumbLeft = left
		if (backHover >= 0f) {
			drawBack(context, left, top, backHover)
			crumbLeft += BACK_WIDTH
		}
		context.text(font, breadcrumb, crumbLeft, top, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		context.text(font, title, left, top + 13, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
	}

	/** The back arrow icon at ([x], [y]) (the breadcrumb's text line), brighter while hovered. */
	fun drawBack(context: GuiGraphicsExtractor, x: Int, y: Int, hover: Float) {
		val color = XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_TEXT_MUTED, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, hover)
		XclipsenIcons.draw(context, XclipsenIcon.BACK, x, y - 1, color)
	}

	/** Whether ([mouseX], [mouseY]) hits a back arrow drawn at ([x], [y]). */
	fun backHit(x: Int, y: Int, mouseX: Int, mouseY: Int): Boolean =
		mouseX >= x - 2 && mouseX < x + BACK_WIDTH && mouseY >= y - 3 && mouseY < y + XclipsenIcons.SIZE + 2

	/** The rounded field behind a borderless search [net.minecraft.client.gui.components.EditBox]. */
	fun drawSearchBox(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, focused: Boolean, accent: XclipsenAccentPalette) {
		XclipsenShapes.roundedRect(context, left, top, right, top + SEARCH_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_INPUT)
		XclipsenShapes.roundedFrame(context, left, top, right, top + SEARCH_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, if (focused) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER)
	}

	/**
	 * A navigation or list row: the active one with the accent gradient and an accent bar on its left edge, a hovered one
	 * with the hover surface faded in by [hover] (0..1). Used by the ClickGUI sidebar and every sub-screen list.
	 */
	fun drawNavRow(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, active: Boolean, hover: Float, accent: XclipsenAccentPalette) {
		if (active) {
			XclipsenShapes.roundedRectGradient(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, accent.selectedBorder, XclipsenMotion.fade(accent.gradientEnd, 0.08f))
			context.fill(left, top + 3, left + 2, bottom - 3, accent.accent)
		} else if (hover > 0f) {
			XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_CARD_HOVER, hover))
		}
	}

	/** A thin scrollbar at [x] for content of [total] height scrolled by [scroll] of [maxScroll]; nothing when it fits. */
	fun drawScrollbar(context: GuiGraphicsExtractor, x: Int, top: Int, bottom: Int, scroll: Int, maxScroll: Int, total: Int, accent: XclipsenAccentPalette) {
		val track = bottom - top
		if (maxScroll <= 0 || total <= 0 || track < MIN_THUMB) return
		val thumb = (track * track / total).coerceIn(MIN_THUMB, track)
		val thumbTop = top + (track - thumb) * scroll.coerceIn(0, maxScroll) / maxScroll
		context.fill(x, top, x + 2, bottom, XclipsenUiTokens.NEBULA_TRACK)
		context.fill(x, thumbTop, x + 2, thumbTop + thumb, accent.translucent)
	}

	/** The width of a button showing [label] (trimmed beforehand) and an optional icon. */
	fun buttonWidth(font: Font, label: String, icon: XclipsenIcon?): Int =
		maxOf(BUTTON_MIN_WIDTH, font.width(label) + BUTTON_TEXT_PAD * 2 + if (icon != null) XclipsenIcons.SIZE + 4 else 0)

	/**
	 * A footer or toolbar button in [style]. [hover] (0..1) fades in the hover state; [armed] shows a destructive button's
	 * confirm state (filled red); [selected] marks a toggle that is on (e.g. a view that is shown) with the accent surface;
	 * a disabled button is dimmed. An empty [label] with an [icon] draws an icon-only button.
	 */
	fun drawButton(
		context: GuiGraphicsExtractor,
		font: Font,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		label: String,
		icon: XclipsenIcon?,
		style: ButtonStyle,
		hover: Float,
		enabled: Boolean,
		armed: Boolean,
		accent: XclipsenAccentPalette,
		selected: Boolean = false,
	) {
		val radius = XclipsenUiTokens.RADIUS_CONTROL
		val textColor: Int
		when {
			!enabled -> {
				XclipsenShapes.roundedRect(context, left, top, right, bottom, radius, XclipsenUiTokens.NEBULA_CARD)
				XclipsenShapes.roundedFrame(context, left, top, right, bottom, radius, XclipsenUiTokens.NEBULA_BORDER)
				textColor = XclipsenUiTokens.NEBULA_TEXT_DISABLED
			}
			style == ButtonStyle.PRIMARY -> {
				val start = XclipsenMotion.lerpColor(accent.accent, accent.hover, hover)
				val end = XclipsenMotion.lerpColor(accent.gradientEnd, accent.hoverGradientEnd, hover)
				XclipsenShapes.roundedRectGradient(context, left, top, right, bottom, radius, start, end)
				textColor = XclipsenUiTokens.NEBULA_TEXT_ON_ACCENT
			}
			style == ButtonStyle.DESTRUCTIVE && armed -> {
				XclipsenShapes.roundedRect(context, left, top, right, bottom, radius, XclipsenUiTokens.NEBULA_DANGER_SURFACE)
				XclipsenShapes.roundedFrame(context, left, top, right, bottom, radius, XclipsenUiTokens.NEBULA_DANGER)
				textColor = XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			}
			selected -> {
				XclipsenShapes.roundedRect(context, left, top, right, bottom, radius, accent.selectedSurface)
				XclipsenShapes.roundedFrame(context, left, top, right, bottom, radius, if (hover > 0f) accent.hover else accent.selectedBorder)
				textColor = XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			}
			else -> {
				XclipsenShapes.roundedRect(context, left, top, right, bottom, radius, XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_CARD, XclipsenUiTokens.NEBULA_CARD_HOVER, hover))
				XclipsenShapes.roundedFrame(context, left, top, right, bottom, radius, if (hover > 0f) XclipsenUiTokens.NEBULA_BORDER_STRONG else XclipsenUiTokens.NEBULA_BORDER)
				textColor = if (style == ButtonStyle.DESTRUCTIVE) XclipsenUiTokens.NEBULA_DANGER else if (hover > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
			}
		}
		val iconWidth = if (icon != null) XclipsenIcons.SIZE + if (label.isEmpty()) 0 else 4 else 0
		val contentLeft = (left + right - iconWidth - font.width(label)) / 2
		if (icon != null) XclipsenIcons.draw(context, icon, contentLeft, top + (bottom - top - XclipsenIcons.SIZE) / 2, textColor)
		if (label.isNotEmpty()) context.text(font, label, contentLeft + iconWidth, top + (bottom - top - font.lineHeight) / 2 + 1, textColor, false)
	}

	/** [text] trimmed with an ellipsis to [maxWidth]; call on layout changes only, never per frame. */
	fun trim(font: Font, text: String, maxWidth: Int): String {
		if (maxWidth <= 0) return ""
		if (font.width(text) <= maxWidth) return text
		return font.plainSubstrByWidth(text, (maxWidth - font.width(ELLIPSIS)).coerceAtLeast(0)) + ELLIPSIS
	}
}

/**
 * A row of pill tabs (the groups of a settings form): laid out once per label set and width, then drawn and hit-tested
 * from cached positions. [targets] are stable per-index hover and click targets.
 */
class XclipsenNebulaTabs {
	var labels: Array<String> = emptyArray()
		private set
	private var lefts = IntArray(0)
	private var rights = IntArray(0)
	var targets: Array<Target> = emptyArray()
		private set

	val count: Int get() = labels.size

	/** One tab as a hover/click target. */
	class Target(val index: Int)

	/** Lays [source] out in [available] width: narrows the padding first so every label stays whole; trims only below that. */
	fun layout(font: Font, source: List<String>, available: Int) {
		if (source.isEmpty()) {
			labels = emptyArray()
			lefts = IntArray(0)
			rights = IntArray(0)
			targets = emptyArray()
			return
		}
		val gaps = GAP * (source.size - 1)
		val textWidth = source.sumOf { font.width(it) }
		val textPad = ((available - gaps - textWidth) / (source.size * 2)).coerceAtMost(TEXT_PAD)
		val fits = textPad >= MIN_TEXT_PAD
		val equalWidth = (available - gaps) / source.size
		lefts = IntArray(source.size)
		rights = IntArray(source.size)
		labels = Array(source.size) { "" }
		if (targets.size != source.size) targets = Array(source.size) { Target(it) }
		var x = 0
		for ((index, label) in source.withIndex()) {
			val tabWidth = if (fits) font.width(label) + textPad * 2 else equalWidth
			lefts[index] = x
			rights[index] = x + tabWidth
			labels[index] = XclipsenNebulaChrome.trim(font, label, tabWidth - 4)
			x += tabWidth + GAP
		}
	}

	fun left(index: Int): Int = lefts[index]

	fun right(index: Int): Int = rights[index]

	/** The tab under [mouseX] in a strip drawn at [left], [top]; null outside. */
	fun targetAt(left: Int, top: Int, mouseX: Int, mouseY: Int): Target? {
		if (mouseY < top || mouseY >= top + HEIGHT) return null
		for (index in labels.indices) if (mouseX >= left + lefts[index] && mouseX < left + rights[index]) return targets[index]
		return null
	}

	/** Draws the strip at ([left], [top]): [active] in the accent gradient, [hovered] with the hover surface, [focused] ringed. */
	fun draw(context: GuiGraphicsExtractor, font: Font, left: Int, top: Int, active: Int, hovered: Target?, focused: Int, accent: XclipsenAccentPalette) {
		for (index in labels.indices) {
			val tabLeft = left + lefts[index]
			val tabRight = left + rights[index]
			val isActive = index == active
			val isHovered = hovered === targets[index]
			if (isActive) {
				XclipsenShapes.roundedRectGradient(context, tabLeft, top, tabRight, top + HEIGHT, XclipsenUiTokens.RADIUS_PILL, accent.accent, accent.gradientEnd)
			} else if (isHovered) {
				XclipsenShapes.roundedRect(context, tabLeft, top, tabRight, top + HEIGHT, XclipsenUiTokens.RADIUS_PILL, XclipsenUiTokens.NEBULA_CARD_HOVER)
			}
			val color = when {
				isActive -> XclipsenUiTokens.NEBULA_TEXT_ON_ACCENT
				isHovered -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
				else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
			}
			val label = labels[index]
			context.text(font, label, (tabLeft + tabRight - font.width(label)) / 2, top + (HEIGHT - font.lineHeight) / 2 + 1, color, false)
			if (index == focused) XclipsenNebulaControls.drawFocus(context, tabLeft, top, tabRight, top + HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
	}

	companion object {
		const val HEIGHT = 16
		const val GAP = 4
		const val TEXT_PAD = 8
		const val MIN_TEXT_PAD = 3
	}
}
