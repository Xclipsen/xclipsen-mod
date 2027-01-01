package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale
import kotlin.math.abs

/**
 * The HUD editor, the HUD tab of the menu on a full canvas: every enabled HUD element is drawn with its sample data over
 * the game. Dragging moves an element, or all marked ones together, and snaps to the edges and middles of the others and
 * of the screen (not with Alt); a corner of the marked one or the wheel scales it. Ctrl+click and Shift+drag mark several,
 * the arrow keys move by a pixel, a right-click opens the menu. The tabs and the footer hide during a drag.
 *
 * Placements live in the live config's `hudElements` (the elements write them directly) and are saved shortly after each
 * change, which can be undone ([EditSteps]). The screen is local: nothing here sends packets.
 */
class XclipsenHudEditorScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.INTERFACE, "HUD Editor", hasList = false, fullCanvas = true, menuTab = XclipsenMenuTab.HUD) {
	/** The context of the last frame: the elements need it for the GUI size when a click or scroll moves them. */
	private var lastContext: GuiGraphicsExtractor? = null
	/** The marked elements, [selected] among them: the one clicked last. */
	private val marked = LinkedHashSet<XclipsenHudElement>()
	private var selected: XclipsenHudElement? = null
	private var action: Action? = null
	private val steps = EditSteps(::layoutText, lastHistory) { persist() }.also { lastHistory = it.history }

	// The selection label, formatted only when the element or its scale changed.
	private var labelElement: XclipsenHudElement? = null
	private var labelScale = Float.NaN
	private var labelText = ""

	/** What the held button does; [startX] and [startY] are where it went down. */
	private sealed class Action(val startX: Double, val startY: Double) {
		var moved = false
	}

	private class Move(x: Double, y: Double, val from: Map<XclipsenHudElement, HudBox>, val clicked: XclipsenHudElement) : Action(x, y) {
		var lineX: Float? = null
		var lineY: Float? = null
	}

	private class Resize(x: Double, y: Double, val element: XclipsenHudElement, val corner: HudCorner, val from: HudBox) : Action(x, y)

	private class Frame(x: Double, y: Double) : Action(x, y) {
		var toX = x
		var toY = y
		val box: HudBox get() = HudBox(minOf(startX, toX).toFloat(), minOf(startY, toY).toFloat(), maxOf(startX, toX).toFloat(), maxOf(startY, toY).toFloat())
	}

	private val canvas = object : DetailCanvas {
		override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
			lastContext = context
			if (!busy()) XclipsenHudManager.makeRoom(context) { it.isEnabled(mod.config()) }
			for (element in shownElements()) element.drawEditor(context, mouseX, mouseY, element in marked, accent)
			val current = action
			if (current is Move) drawLines(context, accent, current)
			if (current is Frame) drawFrame(context, accent, current.box)
			selected?.takeIf { it in marked && current !is Move }?.let {
				if (marked.size == 1) drawCorners(context, accent, it)
				drawSelectionLabel(context, it)
			}
		}

		override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
			val context = lastContext ?: return false
			// Another button during a drag does nothing.
			if (action != null) return true
			val x = click.x()
			val y = click.y()
			val corner = selected?.takeIf { marked.size == 1 }?.let { cornerAt(it.box(context), x, y) }
			val element = elementAt(context, x, y)
			when (click.button()) {
				InputConstants.MOUSE_BUTTON_LEFT -> when {
					corner != null -> selected?.let { begin(Resize(x, y, it, corner, it.box(context))) }
					element == null -> {
						if (!click.hasShiftDown() && !click.hasControlDown()) mark(null)
						begin(Frame(x, y))
					}
					click.hasControlDown() || click.hasShiftDown() -> toggle(element)
					else -> {
						if (element in marked) selected = element else mark(element)
						begin(Move(x, y, marked.associateWith { it.box(context) }, element))
					}
				}
				InputConstants.MOUSE_BUTTON_RIGHT -> {
					if (element !in marked) mark(element)
					if (element != null) openElementMenu(x.toInt(), y.toInt())
				}
			}
			return true
		}

		override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
			val context = lastContext ?: return false
			val current = action ?: return false
			if (!current.moved && abs(click.x() - current.startX) < DRAG_START && abs(click.y() - current.startY) < DRAG_START) return true
			current.moved = true
			val x = (click.x() - current.startX).toFloat()
			val y = (click.y() - current.startY).toFloat()
			when (current) {
				is Move -> move(context, current, x, y, snap = !click.hasAltDown())
				is Resize -> resize(context, current, x, y)
				is Frame -> {
					current.toX = click.x()
					current.toY = click.y()
				}
			}
			return true
		}

		override fun mouseReleased(click: MouseButtonEvent): Boolean {
			val current = action ?: return false
			if (click.button() != InputConstants.MOUSE_BUTTON_LEFT) return true
			action = null
			for (element in XclipsenHudManager.elements) element.isDragging = false
			when {
				current is Frame -> if (current.moved) markInside(current.box)
				current.moved -> changed()
				// A click on one of several marked elements, without dragging them, marks only that one.
				current is Move -> mark(current.clicked)
			}
			refreshStatus()
			return true
		}

		override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean {
			val context = lastContext ?: return false
			if (action != null) return true
			val element = elementAt(context, mouseX, mouseY) ?: return false
			if (element !in marked) mark(element)
			edit(EditSteps.LONG_DELAY_TICKS) { for (each in marked) each.scaleBy(context, (amount * SCALE_STEP).toFloat()) }
			return true
		}

		override fun busy(): Boolean = action?.moved == true
	}

	init {
		refreshStatus()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Undo",
			tooltip = "Take back the last change (Ctrl+Z). Ctrl+Y brings it back.",
			enabled = { steps.canUndo },
			action = { onUndo(redo = false) },
		),
		FooterAction(
			"Reset all",
			style = XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Move every HUD element back to its default place and size. Ctrl+Z undoes it.",
			enabled = { mod.config().hudElements.isNotEmpty() },
			action = {
				edit { XclipsenHudManager.elements.forEach(XclipsenHudElement::reset) }
				setStatus("Every HUD element is back at its default place. Ctrl+Z undoes it.", error = false)
			},
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Changes are saved on their own. Escape does the same.",
			action = ::onClose,
		),
	)

	override fun detailCanvas(): DetailCanvas = canvas

	override fun tick() {
		super.tick()
		steps.tick()
	}

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		val distance = if (input.hasShiftDown()) FAR_STEP else 1f
		when {
			key == InputConstants.KEY_S && input.hasControlDown() -> if (save(closing = false)) setStatus("Saved.", error = false)
			key == InputConstants.KEY_ESCAPE && action != null -> cancelAction()
			key == InputConstants.KEY_ESCAPE && marked.isNotEmpty() -> mark(null)
			input.isSelectAll() -> {
				marked += shownElements()
				selected = selected ?: marked.lastOrNull()
				refreshStatus()
			}
			marked.isEmpty() || action != null -> return false
			key == InputConstants.KEY_LEFT -> nudge(-distance, 0f)
			key == InputConstants.KEY_RIGHT -> nudge(distance, 0f)
			key == InputConstants.KEY_UP -> nudge(0f, -distance)
			key == InputConstants.KEY_DOWN -> nudge(0f, distance)
			key == InputConstants.KEY_DELETE -> resetMarked()
			else -> return false
		}
		return true
	}

	override fun onUndo(redo: Boolean): Boolean {
		if (action != null) return true
		val state = steps.step(redo)
		if (state == null) {
			setStatus(if (redo) "Nothing to redo." else "Nothing to undo.", error = false)
			return true
		}
		restore(state)
		persist()
		refreshStatus()
		setStatus(if (redo) "Redone." else "Undone. Ctrl+Y brings it back.", error = false)
		return true
	}

	override fun save(closing: Boolean): Boolean {
		steps.begin()
		steps.record()
		if (!persist() && !closing) setStatus("Failed to save the HUD layout.", error = true)
		notifyParentConfigChanged()
		return true
	}

	// endregion

	// region Marking

	private fun shownElements(): List<XclipsenHudElement> = mod.config().let { config -> XclipsenHudManager.elements.filter { it.isEnabled(config) } }

	private fun elementAt(context: GuiGraphicsExtractor, mouseX: Double, mouseY: Double): XclipsenHudElement? =
		shownElements().lastOrNull { it.box(context).contains(mouseX, mouseY) }

	private fun cornerAt(box: HudBox, mouseX: Double, mouseY: Double): HudCorner? =
		HudCorner.entries.lastOrNull { abs(it.x(box) - mouseX) <= CORNER_REACH && abs(it.y(box) - mouseY) <= CORNER_REACH }

	private fun mark(element: XclipsenHudElement?) {
		marked.clear()
		selected = element
		element?.let(marked::add)
		refreshStatus()
	}

	private fun toggle(element: XclipsenHudElement) {
		if (!marked.add(element)) marked.remove(element)
		selected = if (element in marked) element else marked.lastOrNull()
		refreshStatus()
	}

	private fun markInside(frame: HudBox) {
		val context = lastContext ?: return
		marked += shownElements().filter { it.box(context).overlaps(frame) }
		selected = marked.lastOrNull()
	}

	// endregion

	// region Changes

	private fun begin(next: Action) {
		steps.flush()
		steps.begin()
		action = next
		if (next is Move) next.from.keys.forEach { it.isDragging = true }
		if (next is Resize) next.element.isDragging = true
	}

	private fun move(context: GuiGraphicsExtractor, move: Move, x: Float, y: Float, snap: Boolean) {
		val others = shownElements().filter { it !in move.from }.map { it.box(context) }
		val way = HudLayout.drag(HudBox.around(move.from.values), x, y, others, width, height, snap)
		for ((element, box) in move.from) element.moveTo(context, box.left + way.x, box.top + way.y)
		move.lineX = way.lineX
		move.lineY = way.lineY
	}

	private fun resize(context: GuiGraphicsExtractor, resize: Resize, x: Float, y: Float) {
		val element = resize.element
		val from = resize.from
		val scale = resize.corner.scaleFor(from, element.width, element.height, resize.corner.x(from) + x, resize.corner.y(from) + y, this.width, this.height)
		val (left, top) = resize.corner.originFor(from, element.width, element.height, scale)
		element.setScale(context, scale)
		element.moveTo(context, left, top)
	}

	private fun cancelAction() {
		val context = lastContext ?: return
		val current = action ?: return
		action = null
		for (element in XclipsenHudManager.elements) element.isDragging = false
		// Back to the state of the last step, which is what it was when the button went down.
		if (current !is Frame && current.moved && steps.hasEdits()) restore(steps.history.current)
		XclipsenHudManager.makeRoom(context) { it.isEnabled(mod.config()) }
		refreshStatus()
	}

	private fun nudge(x: Float, y: Float) {
		val context = lastContext ?: return
		val boxes = marked.associateWith { it.box(context) }
		val way = HudLayout.drag(HudBox.around(boxes.values), x, y, emptyList(), width, height, snap = false)
		edit(EditSteps.LONG_DELAY_TICKS) { for ((element, box) in boxes) element.moveTo(context, box.left + way.x, box.top + way.y) }
	}

	private fun resetMarked() = edit { marked.forEach(XclipsenHudElement::reset) }

	/** Changes the layout as one step; with a longer [delay] the next changes join it. */
	private fun edit(delay: Int = 1, change: () -> Unit) {
		steps.begin()
		change()
		changed(delay)
	}

	private fun changed(delay: Int = 1) {
		steps.changed(delay)
		refreshStatus()
	}

	private fun openElementMenu(mouseX: Int, mouseY: Int) {
		val context = lastContext ?: return
		openContextMenu(
			mouseX,
			mouseY,
			listOf(
				XclipsenContextMenu.Action("Reset position and size", enabled = marked.any { it.isPlaced() }, run = ::resetMarked),
				XclipsenContextMenu.Action("Scale 100%", enabled = marked.any { it.editorPlacement(context).scale != 1f }) {
					edit { for (element in marked) element.setScale(context, 1f) }
				},
				XclipsenContextMenu.Separator,
				XclipsenContextMenu.Action("Mark all") {
					marked += shownElements()
					refreshStatus()
				},
			),
		)
	}

	/** The saved places as text, the state of an undo step; sorted, so the same layout is the same text. */
	private fun layoutText(): String = GSON.toJson(mod.config().hudElements.toSortedMap())

	private fun restore(state: String) {
		mod.config().hudElements = GSON.fromJson(state, LAYOUT_TYPE)
	}

	private fun persist(): Boolean = try {
		mod.saveCurrentConfig()
		true
	} catch (exception: IOException) {
		// The layout stays in the live config and is saved with the next config save; closing is not blocked.
		LOGGER.warn("Failed to save the HUD layout", exception)
		false
	}

	// endregion

	// region Drawing

	/** The standing hint, or what is marked; called on selection, drop and scale changes, not per frame. */
	private fun refreshStatus() {
		val element = selected
		val context = lastContext
		setIdleStatus(
			when {
				element == null || context == null -> HINT
				marked.size > 1 -> "${marked.size} marked · they move together"
				else -> "Drag a corner or use the wheel to scale"
			},
			error = false,
		)
	}

	private fun drawLines(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, move: Move) {
		move.lineX?.let { context.fill(it.toInt().coerceAtMost(width - 1), 0, it.toInt().coerceAtMost(width - 1) + 1, height, accent.translucent) }
		move.lineY?.let { context.fill(0, it.toInt().coerceAtMost(height - 1), width, it.toInt().coerceAtMost(height - 1) + 1, accent.translucent) }
	}

	private fun drawFrame(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, box: HudBox) {
		XclipsenShapes.roundedRect(context, box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt(), FRAME_RADIUS, accent.selectedSurface)
		XclipsenShapes.roundedFrame(context, box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt(), FRAME_RADIUS, accent.accent)
	}

	private fun drawCorners(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, element: XclipsenHudElement) {
		val box = element.box(context)
		for (corner in HudCorner.entries) XclipsenShapes.disc(context, corner.x(box), corner.y(box), CORNER_RADIUS, accent.accent)
	}

	/** The selected element's name and scale in a small pill above it (below it at the top edge). */
	private fun drawSelectionLabel(context: GuiGraphicsExtractor, element: XclipsenHudElement) {
		if (!element.isEnabled(mod.config())) return
		val placement = element.editorPlacement(context)
		if (element !== labelElement || placement.scale != labelScale) {
			labelElement = element
			labelScale = placement.scale
			labelText = "${element.displayName} · ${formatScale(placement.scale)}"
		}
		val textWidth = font.width(labelText)
		val left = placement.x.toInt().coerceIn(0, (width - textWidth - LABEL_PAD * 2).coerceAtLeast(0))
		val elementBottom = (placement.y + element.height * placement.scale).toInt()
		val top = if (placement.y >= LABEL_HEIGHT + LABEL_GAP) placement.y.toInt() - LABEL_HEIGHT - LABEL_GAP else elementBottom + LABEL_GAP
		XclipsenShapes.roundedRect(context, left, top, left + textWidth + LABEL_PAD * 2, top + LABEL_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_POPUP)
		context.text(font, labelText, left + LABEL_PAD, top + (LABEL_HEIGHT - font.lineHeight) / 2 + 1, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
	}

	private fun formatScale(scale: Float): String = String.format(Locale.ROOT, "%.0f%%", scale * 100f)

	// endregion

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenHudEditor")
		val GSON = Gson()
		val LAYOUT_TYPE: TypeToken<MutableMap<String, HudElementPlacement>> = object : TypeToken<MutableMap<String, HudElementPlacement>>() {}
		const val HINT = "Drag to move, Ctrl+click marks several"
		const val SCALE_STEP = 0.1
		/** The pointer has to move this far before a press becomes a drag. */
		const val DRAG_START = 2.0
		const val FAR_STEP = 10f
		const val CORNER_REACH = 5.0
		const val CORNER_RADIUS = 2.5f
		const val FRAME_RADIUS = 3
		const val LABEL_HEIGHT = 13
		const val LABEL_PAD = 5
		const val LABEL_GAP = 5

		/** The undo steps go on when the editor opens again with the layout it left. */
		var lastHistory: UndoHistory<String>? = null
	}
}
