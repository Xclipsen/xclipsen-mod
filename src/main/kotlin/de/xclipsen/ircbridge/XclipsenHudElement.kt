package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.max

typealias Tuple<A, B> = Pair<A, B>

/**
 * A movable HUD element. Its saved place ([HudElementPlacement]) changes only when it is edited in the HUD editor, and an
 * element that was never moved has none: it follows [defaultX] and [defaultY], below whatever else stands there
 * ([makeRoom]). Where it is drawn ([position]) follows from that for the current window, so a window that is small for a
 * while moves nothing for good.
 */
abstract class XclipsenHudElement(
	val id: String,
	val displayName: String,
) {
	var width: Float = 80f
		private set
	var height: Float = 20f
		private set
	/** While the HUD editor moves or scales it. */
	var isDragging: Boolean = false
		internal set

	/** How far below its default place an element that was never moved stands, see [makeRoom]. */
	private var stackShift = 0f

	/** Where the element was drawn last, for clicks outside the HUD editor and for hit boxes set while drawing. */
	protected val shownPosition = HudPosition()

	open fun isEnabled(config: BridgeConfig): Boolean = true

	open fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config)

	open fun defaultX(context: GuiGraphicsExtractor): Float = XclipsenUiTokens.SPACING_XL.toFloat()

	open fun defaultY(context: GuiGraphicsExtractor): Float = XclipsenUiTokens.SPACING_XL.toFloat()

	fun renderElement(context: GuiGraphicsExtractor, example: Boolean) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!example && !shouldDraw(config)) {
			return
		}

		val position = position(context)
		val matrices = context.pose()
		matrices.pushMatrix()
		matrices.translate(position.x, position.y)
		matrices.scale(position.scale)
		val size = draw(context, example)
		width = max(1f, size.first)
		height = max(1f, size.second)
		matrices.popMatrix()
		anchorOldPlacement(context)
	}

	/** Draws the element with its sample data in the HUD editor, framed so it can be grabbed; [selected] frames it in the accent. */
	fun drawEditor(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, selected: Boolean, accent: XclipsenAccentPalette) {
		drawEditorBackground(context, mouseX, mouseY, selected, accent)
		renderElement(context, example = true)
	}

	/** Whether the player put the element somewhere; without that it may make room for others. */
	internal fun isPlaced(): Boolean = savedPlacement() != null

	/** Where the element stands on this window, with the size it was drawn in last. */
	internal fun box(context: GuiGraphicsExtractor): HudBox {
		val position = position(context)
		return HudBox(position.x, position.y, position.x + width * position.scale, position.y + height * position.scale)
	}

	/** An element that was never moved goes below those of [taken] that stand at its default place. */
	internal fun makeRoom(context: GuiGraphicsExtractor, taken: List<HudBox>) {
		stackShift = 0f
		if (taken.isNotEmpty() && !isPlaced()) stackShift = HudLayout.stackBelow(box(context), taken, context.guiHeight())
	}

	fun scaleBy(context: GuiGraphicsExtractor, delta: Float) = setScale(context, position(context).scale + delta)

	/** Back to the default place and size, which follow the window again. */
	fun reset() {
		savedPlacements()?.remove(id)
	}

	/** Where the element is on the screen (position and scale), for the HUD editor's labels. */
	fun editorPlacement(context: GuiGraphicsExtractor): HudPosition = position(context)

	/** Sets the scale (clamped to 0.5..4.0), e.g. back to 1.0 from the HUD editor. */
	fun setScale(context: GuiGraphicsExtractor, scale: Float) {
		editablePlacement(context).scale = HudElementPlacement.safeScale(scale)
	}

	protected abstract fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float>

	/** A faint Nebula surface with a frame: accent while selected or dragged, the selection border while hovered. */
	private fun drawEditorBackground(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, selected: Boolean, accent: XclipsenAccentPalette) {
		val position = position(context)
		val left = position.x.toInt() - EDITOR_FRAME_INSET
		val top = position.y.toInt() - EDITOR_FRAME_INSET
		val right = (position.x + width * position.scale).toInt() + EDITOR_FRAME_INSET
		val bottom = (position.y + height * position.scale).toInt() + EDITOR_FRAME_INSET
		val borderColor = when {
			isDragging || selected -> accent.accent
			isHovered(context, mouseX, mouseY) -> accent.selectedBorder
			else -> XclipsenUiTokens.NEBULA_BORDER
		}
		XclipsenShapes.roundedRect(context, left, top, right, bottom, EDITOR_RADIUS, if (isDragging || selected) accent.selectedSurface else XclipsenUiTokens.NEBULA_HUD_ELEMENT)
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, EDITOR_RADIUS, borderColor)
	}

	fun isHovered(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int): Boolean {
		position(context)
		return isShownAt(mouseX, mouseY)
	}

	/** Whether the pointer is over the element where it was drawn last. */
	protected fun isShownAt(mouseX: Int, mouseY: Int): Boolean =
		mouseX >= shownPosition.x &&
			mouseX <= shownPosition.x + width * shownPosition.scale &&
			mouseY >= shownPosition.y &&
			mouseY <= shownPosition.y + height * shownPosition.scale

	private fun savedPlacements(): MutableMap<String, HudElementPlacement>? = XclipsenIrcBridgeClient.instance?.config()?.hudElements

	private fun savedPlacement(): HudElementPlacement? = savedPlacements()?.get(id)?.takeIf(HudElementPlacement::isValid)

	/** The place on the current window, updated in [shownPosition]. */
	private fun position(context: GuiGraphicsExtractor): HudPosition {
		val saved = savedPlacement()
		if (saved != null) {
			saved.showOn(context.guiWidth(), context.guiHeight(), shownPosition)
		} else {
			shownPosition.x = defaultX(context)
			shownPosition.y = defaultY(context) + stackShift
			shownPosition.scale = 1f
		}
		shownPosition.keepOn(context.guiWidth(), context.guiHeight(), width, height)
		return shownPosition
	}

	/** The saved placement to edit; an element that was never moved gets one where it is shown. */
	private fun editablePlacement(context: GuiGraphicsExtractor): HudElementPlacement {
		savedPlacement()?.let { return it }
		val shown = position(context)
		val placement = HudElementPlacement(shown.x, shown.y, 1f)
		placement.anchorTo(context.guiWidth(), context.guiHeight(), width, height)
		savedPlacements()?.set(id, placement)
		return placement
	}

	/** Puts the element there (the HUD editor), kept on the screen. */
	internal fun moveTo(context: GuiGraphicsExtractor, x: Float, y: Float) {
		val placement = editablePlacement(context)
		shownPosition.x = x
		shownPosition.y = y
		shownPosition.scale = HudElementPlacement.safeScale(placement.scale)
		shownPosition.keepOn(context.guiWidth(), context.guiHeight(), width, height)
		placement.x = shownPosition.x
		placement.y = shownPosition.y
		placement.anchorTo(context.guiWidth(), context.guiHeight(), width, height)
	}

	/**
	 * A placement from before the anchors does not say which window it was set in. It counts as set in the first window
	 * about as large as the monitor it is drawn in, and is shown as it was until then.
	 */
	private fun anchorOldPlacement(context: GuiGraphicsExtractor) {
		val saved = savedPlacement() ?: return
		if (!saved.isAnchored() && MonitorSizedWindow.check()) {
			saved.anchorTo(context.guiWidth(), context.guiHeight(), width, height)
		}
	}

	companion object {
		/** The editor frame sits this far outside the element, so it does not cover the element's own pixels. */
		private const val EDITOR_FRAME_INSET = 1
		private const val EDITOR_RADIUS = 3
	}
}

/** Whether the window fills its monitor, apart from a bar, gaps or a title; asked again only when its size changes. */
private object MonitorSizedWindow {
	private const val MIN_WIDTH_SHARE = 0.9f
	private const val MIN_HEIGHT_SHARE = 0.85f

	private var width = -1
	private var height = -1
	private var fills = false

	fun check(): Boolean {
		val window = Minecraft.getInstance().window
		if (window.screenWidth != width || window.screenHeight != height) {
			width = window.screenWidth
			height = window.screenHeight
			val monitor = window.findBestMonitor()
			fills = monitor != null && width >= monitor.w() * MIN_WIDTH_SHARE && height >= monitor.h() * MIN_HEIGHT_SHARE
		}
		return fills
	}
}
