package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.max

typealias Tuple<A, B> = Pair<A, B>

abstract class XclipsenHudElement(
	val id: String,
	val displayName: String,
) {
	var width: Float = 80f
		private set
	var height: Float = 20f
		private set
	var isDragging: Boolean = false
		private set

	private var dragOffsetX = 0f
	private var dragOffsetY = 0f

	open fun isEnabled(config: BridgeConfig): Boolean = true

	open fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config)

	open fun defaultX(context: GuiGraphicsExtractor): Float = XclipsenUiTokens.SPACING_XL.toFloat()

	open fun defaultY(context: GuiGraphicsExtractor): Float = XclipsenUiTokens.SPACING_XL.toFloat()

	fun renderElement(context: GuiGraphicsExtractor, example: Boolean) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!example && !shouldDraw(config)) {
			return
		}

		val placement = placement(context)
		val matrices = context.pose()
		matrices.pushMatrix()
		matrices.translate(placement.x, placement.y)
		matrices.scale(placement.scale)
		val size = draw(context, example)
		width = max(1f, size.first)
		height = max(1f, size.second)
		matrices.popMatrix()
		clampPlacement(context, placement)
	}

	/** Draws the element with its sample data in the HUD editor, framed so it can be grabbed; [selected] frames it in the accent. */
	fun drawEditor(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, selected: Boolean, accent: XclipsenAccentPalette) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!isEnabled(config)) {
			return
		}

		val placement = placement(context)
		if (isDragging) {
			val maxX = (context.guiWidth() - width * placement.scale).coerceAtLeast(0f)
			val maxY = (context.guiHeight() - height * placement.scale).coerceAtLeast(0f)
			placement.x = (mouseX - dragOffsetX).coerceIn(0f, maxX)
			placement.y = (mouseY - dragOffsetY).coerceIn(0f, maxY)
		}

		drawEditorBackground(context, mouseX, mouseY, selected, accent)
		renderElement(context, example = true)
	}

	fun startDragging(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int): Boolean {
		val placement = placement(context)
		if (!isHovered(context, mouseX, mouseY)) {
			return false
		}

		isDragging = true
		dragOffsetX = mouseX - placement.x
		dragOffsetY = mouseY - placement.y
		return true
	}

	fun stopDragging() {
		isDragging = false
	}

	fun scaleBy(context: GuiGraphicsExtractor, delta: Float) {
		val placement = placement(context)
		placement.scale = (placement.scale + delta).coerceIn(MIN_SCALE, MAX_SCALE)
		clampPlacement(context, placement)
	}

	fun reset(context: GuiGraphicsExtractor) {
		val placement = placement(context)
		placement.x = defaultX(context)
		placement.y = defaultY(context)
		placement.scale = 1f
		clampPlacement(context, placement)
	}

	protected fun currentPlacement(context: GuiGraphicsExtractor): HudElementPlacement = placement(context)

	/** The stored placement (position and scale), for the HUD editor's labels. */
	fun editorPlacement(context: GuiGraphicsExtractor): HudElementPlacement = placement(context)

	/** Sets the scale (clamped to 0.5..4.0), e.g. back to 1.0 from the HUD editor. */
	fun setScale(context: GuiGraphicsExtractor, scale: Float) {
		val placement = placement(context)
		placement.scale = scale.coerceIn(MIN_SCALE, MAX_SCALE)
		clampPlacement(context, placement)
	}

	protected abstract fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float>

	/** A faint Nebula surface with a frame: accent while selected or dragged, the selection border while hovered. */
	private fun drawEditorBackground(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, selected: Boolean, accent: XclipsenAccentPalette) {
		val placement = placement(context)
		val left = placement.x.toInt() - EDITOR_FRAME_INSET
		val top = placement.y.toInt() - EDITOR_FRAME_INSET
		val right = (placement.x + width * placement.scale).toInt() + EDITOR_FRAME_INSET
		val bottom = (placement.y + height * placement.scale).toInt() + EDITOR_FRAME_INSET
		val borderColor = when {
			isDragging || selected -> accent.accent
			isHovered(context, mouseX, mouseY) -> accent.selectedBorder
			else -> XclipsenUiTokens.NEBULA_BORDER
		}
		XclipsenShapes.roundedRect(context, left, top, right, bottom, EDITOR_RADIUS, if (isDragging || selected) accent.selectedSurface else XclipsenUiTokens.NEBULA_HUD_ELEMENT)
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, EDITOR_RADIUS, borderColor)
	}

	fun isHovered(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int): Boolean {
		val placement = placement(context)
		val scaledWidth = width * placement.scale
		val scaledHeight = height * placement.scale
		return mouseX >= placement.x &&
			mouseX <= placement.x + scaledWidth &&
			mouseY >= placement.y &&
			mouseY <= placement.y + scaledHeight
	}

	private fun placement(context: GuiGraphicsExtractor): HudElementPlacement {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val map = config?.hudElements
		val current = map?.get(id)
		if (current != null && current.x.isFinite() && current.y.isFinite() && current.x >= 0f && current.y >= 0f) {
			current.scale = current.scale.takeIf { it.isFinite() }?.coerceIn(0.5f, 4f) ?: 1f
			clampPlacement(context, current)
			return current
		}

		val fallback = HudElementPlacement(defaultX(context), defaultY(context), 1f)
		clampPlacement(context, fallback)
		map?.set(id, fallback)
		return fallback
	}

	private fun clampPlacement(context: GuiGraphicsExtractor, placement: HudElementPlacement) {
		placement.scale = placement.scale.takeIf { it.isFinite() }?.coerceIn(0.5f, 4f) ?: 1f
		val maxX = (context.guiWidth() - width * placement.scale).coerceAtLeast(0f)
		val maxY = (context.guiHeight() - height * placement.scale).coerceAtLeast(0f)
		placement.x = placement.x.takeIf { it.isFinite() }?.coerceIn(0f, maxX) ?: 0f
		placement.y = placement.y.takeIf { it.isFinite() }?.coerceIn(0f, maxY) ?: 0f
	}

	companion object {
		const val MIN_SCALE = 0.5f
		const val MAX_SCALE = 4f
		/** The editor frame sits this far outside the element, so it does not cover the element's own pixels. */
		private const val EDITOR_FRAME_INSET = 1
		private const val EDITOR_RADIUS = 3
	}
}
