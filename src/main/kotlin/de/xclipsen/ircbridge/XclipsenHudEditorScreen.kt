package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.io.IOException

class XclipsenHudEditorScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Xclipsen HUD Editor")) {
	override fun init() {
		super.init()
		val resetButton = XclipsenChipButton.text("Reset HUD") {
			val context = MinecraftDrawContextHolder.current ?: return@text
			XclipsenHudManager.elements.forEach { element -> element.reset(context) }
		}
		resetButton.setRectangle(
			XclipsenUiTokens.BUTTON_WIDTH,
			XclipsenUiTokens.CONTROL_HEIGHT,
			width / 2 - XclipsenUiTokens.BUTTON_WIDTH / 2,
			height - 56,
		)
		addRenderableWidget(resetButton)
	}

	override fun isPauseScreen(): Boolean = false

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		MinecraftDrawContextHolder.current = context
		XclipsenScreenChrome.drawBackdrop(context, width, height)

		XclipsenHudManager.elements.forEach { element ->
			element.drawEditor(context, mouseX, mouseY)
		}

		val dragged = XclipsenHudManager.elements.firstOrNull { it.isDragging }
		context.centeredText(
			font,
			dragged?.displayName ?: "HUD Editor",
			width / 2,
			XclipsenUiTokens.SCREEN_MARGIN,
			XclipsenUiTokens.TEXT_WHITE,
		)
		context.centeredText(
			font,
			"Drag elements | Scroll while dragging to scale | ESC saves",
			width / 2,
			height - 26,
			XclipsenUiTokens.TEXT_MUTED,
		)

		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (click.button() < 0) {
			return false
		}

		if (super.mouseClicked(click, doubled)) {
			return true
		}

		if (click.button() == LEFT_MOUSE_BUTTON) {
			val context = MinecraftDrawContextHolder.current ?: return false
			XclipsenHudManager.elements.asReversed().forEach { element ->
				if (element.startDragging(context, click.x().toInt(), click.y().toInt())) {
					return true
				}
			}
		}

		return false
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		XclipsenHudManager.elements.forEach { element -> element.stopDragging() }
		if (click.button() < 0) {
			return false
		}
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val context = MinecraftDrawContextHolder.current ?: return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		XclipsenHudManager.elements.forEach { element ->
			if (element.isDragging) {
				element.scaleBy(context, (verticalAmount * 0.1).toFloat())
				return true
			}
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun onClose() {
		try {
			mod.saveCurrentConfig()
		} catch (_: IOException) {
		}
		minecraft.gui.setScreen(parent)
	}

	private object MinecraftDrawContextHolder {
		var current: GuiGraphicsExtractor? = null
	}

	companion object {
		private const val LEFT_MOUSE_BUTTON = InputConstants.MOUSE_BUTTON_LEFT
	}
}
