package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale

/**
 * The HUD editor as a full-canvas Nebula sub-screen (owner: System › Interface): every enabled HUD element is drawn with
 * its sample data over the game; dragging moves an element, the wheel scales the dragged one, or the one under the
 * pointer (0.5..4.0). A click selects an element (accent frame and a label with its name and scale), a right-click opens
 * its menu. The header and footer float above the canvas and hide while an element is dragged.
 *
 * Placements live in the live config's `hudElements` (the elements write them directly); Done, Back and Escape save the
 * config and return to the ClickGUI. The screen is local: nothing here sends packets.
 */
class XclipsenHudEditorScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.INTERFACE, "HUD Editor", hasList = false, fullCanvas = true) {
	/** The context of the last frame: the elements need it for the GUI size when a click or scroll moves them. */
	private var lastContext: GuiGraphicsExtractor? = null
	private var selected: XclipsenHudElement? = null
	// The selection label, formatted only when the element or its scale changed.
	private var labelElement: XclipsenHudElement? = null
	private var labelScale = Float.NaN
	private var labelText = ""

	private val canvas = object : DetailCanvas {
		override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
			lastContext = context
			for (element in XclipsenHudManager.elements) {
				element.drawEditor(context, mouseX, mouseY, element === selected, accent)
			}
			selected?.let { drawSelectionLabel(context, it) }
		}

		override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
			val context = lastContext ?: return false
			val x = click.x().toInt()
			val y = click.y().toInt()
			val element = elementAt(context, x, y)
			when (click.button()) {
				InputConstants.MOUSE_BUTTON_LEFT -> {
					select(element)
					element?.startDragging(context, x, y)
				}
				InputConstants.MOUSE_BUTTON_RIGHT -> {
					select(element)
					if (element != null) openElementMenu(element, x, y)
				}
			}
			return true
		}

		override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean =
			XclipsenHudManager.elements.any(XclipsenHudElement::isDragging)

		override fun mouseReleased(click: MouseButtonEvent): Boolean {
			val dragging = XclipsenHudManager.elements.any(XclipsenHudElement::isDragging)
			XclipsenHudManager.elements.forEach(XclipsenHudElement::stopDragging)
			if (dragging) refreshStatus()
			return dragging
		}

		override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean {
			val context = lastContext ?: return false
			val element = XclipsenHudManager.elements.firstOrNull(XclipsenHudElement::isDragging)
				?: elementAt(context, mouseX.toInt(), mouseY.toInt())
				?: return false
			if (!element.isDragging) select(element)
			element.scaleBy(context, (amount * SCALE_STEP).toFloat())
			refreshStatus()
			return true
		}

		override fun busy(): Boolean = XclipsenHudManager.elements.any(XclipsenHudElement::isDragging)
	}

	init {
		val shown = mod.config().let { config -> XclipsenHudManager.elements.count { it.isEnabled(config) } }
		setSubtitle(if (shown == 1) "1 element shown" else "$shown elements shown")
		refreshStatus()
	}

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Reset all",
			style = XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Move every HUD element back to its default place and size.",
			confirmLabel = "Confirm",
			confirmPrompt = { "Press Confirm to reset the position and size of every HUD element." },
			action = ::resetAll,
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Save the layout and return. Escape does the same.",
			action = ::onClose,
		),
	)

	override fun detailCanvas(): DetailCanvas = canvas

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_S && input.hasControlDown()) {
			if (save(closing = false)) setStatus("Saved.", error = false)
			return true
		}
		return false
	}

	override fun save(closing: Boolean): Boolean {
		try {
			mod.saveCurrentConfig()
		} catch (exception: IOException) {
			// The layout stays in the live config and is saved with the next config save; closing is not blocked.
			LOGGER.warn("Failed to save the HUD layout", exception)
			if (!closing) setStatus("Failed to save the HUD layout.", error = true)
		}
		notifyParentConfigChanged()
		return true
	}

	private fun elementAt(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int): XclipsenHudElement? {
		val config = mod.config()
		return XclipsenHudManager.elements.lastOrNull { it.isEnabled(config) && it.isHovered(context, mouseX, mouseY) }
	}

	private fun select(element: XclipsenHudElement?) {
		if (element === selected) return
		selected = element
		refreshStatus()
	}

	private fun openElementMenu(element: XclipsenHudElement, mouseX: Int, mouseY: Int) {
		val context = lastContext ?: return
		openContextMenu(
			mouseX,
			mouseY,
			listOf(
				XclipsenContextMenu.Action("Reset position and size") {
					element.reset(context)
					refreshStatus()
				},
				XclipsenContextMenu.Action("Scale 100%", enabled = element.editorPlacement(context).scale != 1f) {
					element.setScale(context, 1f)
					refreshStatus()
				},
			),
		)
	}

	private fun resetAll() {
		val context = lastContext ?: return
		XclipsenHudManager.elements.forEach { it.reset(context) }
		setStatus("Every HUD element is back at its default place.", error = false)
		refreshStatus()
	}

	/** The standing hint, or the selection's name and scale; called on selection, drop and scale changes, not per frame. */
	private fun refreshStatus() {
		val element = selected
		val context = lastContext
		if (element == null || context == null) {
			setIdleStatus(HINT, error = false)
			return
		}
		val placement = element.editorPlacement(context)
		setIdleStatus("${element.displayName} · ${formatScale(placement.scale)} · right-click for more", error = false)
	}

	/** The selected element's name and scale in a small pill above it (below it at the top edge). */
	private fun drawSelectionLabel(context: GuiGraphicsExtractor, element: XclipsenHudElement) {
		if (element.isDragging || !element.isEnabled(mod.config())) return
		val placement = element.editorPlacement(context)
		if (element !== labelElement || placement.scale != labelScale) {
			labelElement = element
			labelScale = placement.scale
			labelText = "${element.displayName} · ${formatScale(placement.scale)}"
		}
		val textWidth = font.width(labelText)
		val left = placement.x.toInt().coerceIn(0, (width - textWidth - LABEL_PAD * 2).coerceAtLeast(0))
		val elementBottom = (placement.y + element.height * placement.scale).toInt()
		val top = if (placement.y >= LABEL_HEIGHT + 3) placement.y.toInt() - LABEL_HEIGHT - 3 else elementBottom + 3
		XclipsenShapes.roundedRect(context, left, top, left + textWidth + LABEL_PAD * 2, top + LABEL_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_POPUP)
		context.text(font, labelText, left + LABEL_PAD, top + (LABEL_HEIGHT - font.lineHeight) / 2 + 1, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
	}

	private fun formatScale(scale: Float): String = String.format(Locale.ROOT, "%.0f%%", scale * 100f)

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenHudEditor")
		const val HINT = "Drag to move · wheel to scale · Esc saves"
		const val SCALE_STEP = 0.1
		const val LABEL_HEIGHT = 13
		const val LABEL_PAD = 5
	}
}
