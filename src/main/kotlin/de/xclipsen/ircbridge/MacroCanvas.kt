package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.world.item.ItemStack

/** What of a macro's card was pressed. */
internal enum class MacroPart { MAIN, FINISH, PROFILE, LOADOUT, SETTINGS, MENU }

/** One macro of the canvas: its [card] and what it starts with. */
internal data class MacroEntry(val macro: LauncherMacro, val card: MacroCard, val profile: String, val loadout: String)

/**
 * The Macros window: the macro that runs (or was interrupted) as one wide card with its numbers, then a card per macro
 * that works here, then a short row per macro that works somewhere else. A click anywhere on a card that can start
 * starts it. Laid out when the entries or the area change, never per frame; [press] gets every press with the pointer.
 */
internal class MacroCanvas(
	private val font: Font,
	private val press: (MacroEntry, MacroPart, Int, Int) -> Unit,
) : XclipsenNebulaSubScreen.DetailCanvas {
	private class Zone(val part: MacroPart, val left: Int, val top: Int, val right: Int, val bottom: Int) {
		fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
	}

	private class Label(val text: String, val x: Int, val y: Int, val color: Int, val accent: Boolean = false, val part: MacroPart? = null)

	/** An entry on the page; all positions are relative to the scrolled page. */
	private class Box(val entry: MacroEntry, val left: Int, val top: Int, val right: Int, val bottom: Int) {
		val icon = ItemStack(entry.macro.icon)
		var iconX = 0
		var iconY = 0
		val labels = ArrayList<Label>()
		val zones = ArrayList<Zone>()

		/** A click on the card itself does what its button does, unless that ends or switches something. */
		val startsByClick: Boolean get() = entry.card.action == MacroAction.START || entry.card.action == MacroAction.CONTINUE

		fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
	}

	private class Heading(val text: String, val y: Int)

	private var entries: List<MacroEntry> = emptyList()
	private var area = XclipsenPickerBounds(0, 0, 0, 0)
	private var dirty = true
	private val boxes = ArrayList<Box>()
	private val headings = ArrayList<Heading>()
	private var contentHeight = 0
	private var scroll = 0
	/** The macro the arrow keys are on, by id; null until one is used. */
	private var selectedId: String? = null

	val selected: MacroEntry? get() = entries.firstOrNull { it.macro.id == selectedId }

	fun show(next: List<MacroEntry>) {
		entries = next
		dirty = true
	}

	// region Layout

	private fun layout(area: XclipsenPickerBounds) {
		this.area = area
		dirty = false
		boxes.clear()
		headings.clear()
		val width = area.right - area.left - SCROLLBAR
		var y = 0
		for (group in MacroGroup.entries) {
			val members = entries.filter { it.card.group == group }
			if (members.isEmpty()) continue
			if (group.title.isNotEmpty()) {
				if (y > 0) y += HEADING_GAP - GAP
				headings += Heading(group.title, y)
				y += font.lineHeight + HEADING_PAD
			}
			val minWidth = when (group) {
				MacroGroup.ACTIVE -> width
				MacroGroup.HERE -> CARD_MIN_WIDTH
				MacroGroup.ELSEWHERE -> ROW_MIN_WIDTH
			}
			val columns = ((width + GAP) / (minWidth + GAP)).coerceIn(1, MAX_COLUMNS)
			val cardWidth = (width - GAP * (columns - 1)) / columns
			val height = when (group) {
				MacroGroup.ACTIVE -> ACTIVE_HEIGHT
				MacroGroup.HERE -> if (cardWidth < CARD_WIDE) CARD_TALL_HEIGHT else CARD_HEIGHT
				MacroGroup.ELSEWHERE -> ROW_HEIGHT
			}
			members.forEachIndexed { index, entry ->
				val left = index % columns * (cardWidth + GAP)
				val top = y + index / columns * (height + GAP)
				val box = Box(entry, left, top, left + cardWidth, top + height)
				when (group) {
					MacroGroup.ACTIVE -> fillActive(box)
					MacroGroup.HERE -> fillCard(box)
					MacroGroup.ELSEWHERE -> fillRow(box)
				}
				boxes += box
			}
			y += (members.size + columns - 1) / columns * (height + GAP)
		}
		contentHeight = (y - GAP).coerceAtLeast(0)
		scroll = scroll.coerceIn(0, maxScroll())
	}

	private fun fillActive(box: Box) {
		val buttonLeft = button(box, MacroPart.MAIN, box.entry.card.action?.label, box.right - PAD, box.top + PAD)
		val finishLeft = if (box.entry.card.action == MacroAction.STOP || box.entry.card.action == MacroAction.CANCEL) buttonLeft
		else button(box, MacroPart.FINISH, "End run", box.right - PAD, box.bottom - PAD - BUTTON_HEIGHT)
		val right = minOf(buttonLeft, finishLeft) - PAD
		head(box, right, box.entry.card.line)
		var x = box.left + PAD
		val top = box.bottom - PAD - font.lineHeight * 2 - 2
		for ((label, value) in box.entry.card.facts) {
			val width = maxOf(font.width(label), font.width(value))
			if (x + width > right) break
			box.labels += Label(label, x, top, XclipsenUiTokens.NEBULA_TEXT_DISABLED)
			box.labels += Label(value, x, top + font.lineHeight + 2, XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			x += maxOf(width, FACT_MIN_WIDTH) + FACT_GAP
		}
	}

	/** A narrow card has the profile and the loadout on a row of their own, above the settings and the button. */
	private fun fillCard(box: Box) {
		val tall = box.right - box.left < CARD_WIDE
		val right = box.right - PAD
		val bottomRow = box.bottom - PAD - BUTTON_HEIGHT
		val textRow = bottomRow + (BUTTON_HEIGHT - font.lineHeight) / 2 + 1
		val buttonLeft = button(box, MacroPart.MAIN, box.entry.card.action?.label, right, bottomRow)
		val settings = font.width(SETTINGS)
		if (tall) link(box, MacroPart.SETTINGS, SETTINGS, box.left + PAD, textRow, XclipsenUiTokens.NEBULA_TEXT_DISABLED)
		else link(box, MacroPart.SETTINGS, SETTINGS, right - settings, box.top + PAD, XclipsenUiTokens.NEBULA_TEXT_DISABLED)
		head(box, if (tall) right else right - settings - PAD, box.entry.card.line, lineRight = right)
		val y = if (tall) box.top + PAD + font.lineHeight * 2 + 8 else textRow
		val loadout = font.width("Loadout ") + font.width(box.entry.loadout)
		var x = box.left + PAD
		val room = (if (tall) right else buttonLeft - PAD) - x - loadout - FACT_GAP
		x = choice(box, MacroPart.PROFILE, "Profile ", box.entry.profile, x, y, room)
		choice(box, MacroPart.LOADOUT, "Loadout ", box.entry.loadout, x + FACT_GAP, y, loadout)
	}

	private fun fillRow(box: Box) {
		val buttonLeft = button(box, MacroPart.MAIN, box.entry.card.action?.label, box.right - ROW_PAD, box.top + (ROW_HEIGHT - BUTTON_HEIGHT) / 2)
		box.iconX = box.left + ROW_PAD
		box.iconY = box.top + (ROW_HEIGHT - ICON) / 2
		val x = box.iconX + ICON + PAD
		val y = box.top + (ROW_HEIGHT - font.lineHeight) / 2 + 1
		val right = buttonLeft - PAD
		val name = XclipsenNebulaChrome.trim(font, box.entry.macro.label, right - x)
		box.labels += Label(name, x, y, XclipsenUiTokens.NEBULA_TEXT_MUTED)
		val placeX = x + font.width(name) + PAD
		box.labels += Label(XclipsenNebulaChrome.trim(font, box.entry.card.line, right - placeX), placeX, y, XclipsenUiTokens.NEBULA_TEXT_DISABLED)
	}

	private fun head(box: Box, right: Int, line: String, lineRight: Int = right) {
		box.iconX = box.left + PAD
		box.iconY = box.top + PAD
		val x = box.iconX + ICON + PAD
		box.labels += Label(XclipsenNebulaChrome.trim(font, box.entry.macro.label, right - x), x, box.top + PAD, XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
		box.labels += Label(XclipsenNebulaChrome.trim(font, line, lineRight - x), x, box.top + PAD + font.lineHeight + 2, XclipsenUiTokens.NEBULA_TEXT_MUTED)
	}

	/** A button ending at [right]; returns where it begins. Without a [label] there is none. */
	private fun button(box: Box, part: MacroPart, label: String?, right: Int, top: Int): Int {
		if (label == null) return right
		val left = right - XclipsenNebulaChrome.buttonWidth(font, label, null)
		box.zones += Zone(part, left, top, right, top + BUTTON_HEIGHT)
		box.labels += Label(label, left, top, 0, part = part)
		return left
	}

	private fun link(box: Box, part: MacroPart, text: String, x: Int, y: Int, color: Int) {
		box.zones += Zone(part, x - 2, y - 2, x + font.width(text) + 2, y + font.lineHeight + 1)
		box.labels += Label(text, x, y, color, accent = true, part = part)
	}

	/** A muted [name] and the chosen [value], which opens the choice; returns where it ends. */
	private fun choice(box: Box, part: MacroPart, name: String, value: String, x: Int, y: Int, room: Int): Int {
		val shown = XclipsenNebulaChrome.trim(font, value, room - font.width(name))
		if (shown.isEmpty()) return x
		box.labels += Label(name, x, y, XclipsenUiTokens.NEBULA_TEXT_DISABLED)
		link(box, part, shown, x + font.width(name), y, XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
		return x + font.width(name) + font.width(shown)
	}

	// endregion

	// region Drawing

	override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		if (dirty || area != this.area) layout(area)
		context.enableScissor(area.left, area.top, area.right, area.bottom)
		context.pose().pushMatrix()
		context.pose().translate(area.left.toFloat(), (area.top - scroll).toFloat())
		val inside = area.contains(mouseX, mouseY)
		val x = if (inside) mouseX - area.left else Int.MIN_VALUE
		val y = if (inside) mouseY - area.top + scroll else Int.MIN_VALUE
		for (heading in headings) context.text(font, heading.text, 0, heading.y, accent.accent, false)
		for (box in boxes) if (box.bottom > scroll && box.top < scroll + area.bottom - area.top) drawBox(context, box, accent, x, y)
		context.pose().popMatrix()
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, area.right - 2, area.top, area.bottom, scroll, maxScroll(), contentHeight, accent)
	}

	private fun drawBox(context: GuiGraphicsExtractor, box: Box, accent: XclipsenAccentPalette, x: Int, y: Int) {
		val hovered = if (box.contains(x, y)) box.zones.firstOrNull { it.contains(x, y) }?.part ?: MacroPart.MAIN.takeIf { box.startsByClick } else null
		val active = box.entry.card.group == MacroGroup.ACTIVE
		val radius = if (box.bottom - box.top > ROW_HEIGHT) XclipsenUiTokens.RADIUS_CARD else XclipsenUiTokens.RADIUS_CONTROL
		val onCard = box.startsByClick && hovered == MacroPart.MAIN
		XclipsenShapes.roundedRect(context, box.left, box.top, box.right, box.bottom, radius, if (active) accent.selectedSurface else if (onCard) XclipsenUiTokens.NEBULA_CARD_HOVER else XclipsenUiTokens.NEBULA_CARD)
		if (active) XclipsenShapes.roundedFrame(context, box.left, box.top, box.right, box.bottom, radius, accent.selectedBorder)
		if (box.entry.macro.id == selectedId) XclipsenNebulaControls.drawFocus(context, box.left, box.top, box.right, box.bottom, radius, accent)
		context.item(box.icon, box.iconX, box.iconY)
		for (label in box.labels) {
			if (label.part == MacroPart.MAIN || label.part == MacroPart.FINISH) {
				val zone = box.zones.first { it.part == label.part }
				val primary = label.part == MacroPart.MAIN && box.startsByClick
				XclipsenNebulaChrome.drawButton(
					context, font, zone.left, zone.top, zone.right, zone.bottom, label.text, null,
					if (primary) XclipsenNebulaChrome.ButtonStyle.PRIMARY else XclipsenNebulaChrome.ButtonStyle.SECONDARY,
					if (hovered == label.part) 1f else 0f, enabled = true, armed = false, accent = accent,
				)
			} else {
				context.text(font, label.text, label.x, label.y, if (label.accent && hovered == label.part) accent.accent else label.color, false)
			}
		}
	}

	// endregion

	// region Input

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val x = click.x().toInt() - area.left
		val y = click.y().toInt() - area.top + scroll
		val box = boxes.firstOrNull { it.contains(x, y) } ?: return false
		val part = when (click.button()) {
			InputConstants.MOUSE_BUTTON_RIGHT -> MacroPart.MENU
			InputConstants.MOUSE_BUTTON_LEFT -> box.zones.firstOrNull { it.contains(x, y) }?.part ?: MacroPart.MAIN.takeIf { box.startsByClick }
			else -> null
		} ?: return true
		press(box.entry, part, click.x().toInt(), click.y().toInt())
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean = false

	override fun mouseReleased(click: MouseButtonEvent): Boolean = false

	override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean {
		if (maxScroll() == 0) return false
		scroll = (scroll - amount * SCROLL_STEP).toInt().coerceIn(0, maxScroll())
		return true
	}

	/** An arrow key: the next card in the direction [dx], [dy]; the first one when none is selected yet. */
	fun move(dx: Int, dy: Int) {
		if (dirty) layout(area)
		val from = boxes.firstOrNull { it.entry.macro.id == selectedId }
		val next = if (from == null) boxes.firstOrNull() else boxes
			.filter { if (dy != 0) (it.top - from.top) * dy > 0 else it.top == from.top && (it.left - from.left) * dx > 0 }
			.minByOrNull { kotlin.math.abs(it.top - from.top) * ROW_WEIGHT + kotlin.math.abs(it.left - from.left) }
		selectedId = (next ?: from ?: return).entry.macro.id
		val shown = next ?: return
		val height = area.bottom - area.top
		val lowest = (shown.bottom - height).coerceAtLeast(0)
		// The first row takes its heading along.
		val highest = if (shown.top <= font.lineHeight + HEADING_PAD) 0 else shown.top
		scroll = scroll.coerceIn(lowest, maxOf(lowest, highest)).coerceIn(0, maxScroll())
	}

	/** Presses the selected card's button; false when none is selected. */
	fun pressSelected(): Boolean {
		val entry = selected ?: return false
		if (entry.card.action != null) press(entry, MacroPart.MAIN, 0, 0)
		return true
	}

	// endregion

	private fun maxScroll(): Int = (contentHeight - (area.bottom - area.top)).coerceAtLeast(0)

	private companion object {
		const val SETTINGS = "Settings"
		const val PAD = 8
		const val ROW_PAD = 5
		const val GAP = 6
		const val HEADING_GAP = 12
		const val HEADING_PAD = 4
		const val ICON = 16
		const val BUTTON_HEIGHT = 16
		const val ACTIVE_HEIGHT = 66
		const val CARD_HEIGHT = 56
		const val CARD_TALL_HEIGHT = 72
		/** From this width on a card has room for its button beside the profile and the loadout. */
		const val CARD_WIDE = 230
		const val CARD_MIN_WIDTH = 200
		const val ROW_HEIGHT = 22
		const val ROW_MIN_WIDTH = 290
		const val MAX_COLUMNS = 3
		const val FACT_MIN_WIDTH = 44
		const val FACT_GAP = 12
		const val SCROLLBAR = 5
		const val SCROLL_STEP = 24
		/** The nearest row counts before the nearest column. */
		const val ROW_WEIGHT = 1_000
	}
}
