package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.MouseButtonInfo
import java.nio.file.Path

/**
 * Scripted interaction for a [ScreenshotTarget]. Coordinates are GUI-scaled, exactly what a screen receives
 * in its mouse events, so scripts work unchanged at every GUI scale. Input goes through the real mouse and
 * keyboard handlers, like a player's.
 */
class ScreenshotDriver internal constructor(
	/** The full Fabric client game-test API, for anything not wrapped here. */
	val context: ClientGameTestContext,
	private val captureLabel: (String) -> Path,
) {
	fun waitTicks(ticks: Int = 1) = context.waitTicks(ticks)

	fun hover(x: Double, y: Double) {
		val (windowX, windowY) = onClient { client ->
			val window = client.window
			Pair(
				x * window.screenWidth / window.guiScaledWidth,
				y * window.screenHeight / window.guiScaledHeight,
			)
		}
		context.input.setCursorPos(windowX, windowY)
	}

	fun click(x: Double, y: Double, button: Int = InputConstants.MOUSE_BUTTON_LEFT) {
		hover(x, y)
		context.input.pressMouse(button)
	}

	/**
	 * Clicks with [modifiers] (`InputConstants.MOD_*`) held. Fabric's test input never passes modifiers on, so this goes
	 * straight to the screen.
	 */
	fun clickWith(modifiers: Int, x: Double, y: Double) {
		hover(x, y)
		val event = mouseEvent(x, y, modifiers)
		toScreen { it.mouseClicked(event, false) }
		toScreen { it.mouseReleased(event) }
	}

	/** Two quick clicks; the second one is passed on as a double-click, whatever time a tick takes here. */
	fun doubleClick(x: Double, y: Double) {
		click(x, y)
		val event = mouseEvent(x, y, 0)
		toScreen { it.mouseClicked(event, true) }
		toScreen { it.mouseReleased(event) }
	}

	/** Presses at [from], moves to [to] in a few steps, runs [midway] with the button still down and releases. */
	fun drag(from: Pair<Double, Double>, to: Pair<Double, Double>, modifiers: Int = 0, midway: () -> Unit = {}) {
		hover(from.first, from.second)
		if (modifiers == 0) context.input.holdMouse(InputConstants.MOUSE_BUTTON_LEFT)
		else toScreen { it.mouseClicked(mouseEvent(from.first, from.second, modifiers), false) }
		for (step in 1..DRAG_STEPS) {
			val part = step / DRAG_STEPS.toDouble()
			val x = from.first + (to.first - from.first) * part
			val y = from.second + (to.second - from.second) * part
			hover(x, y)
			if (modifiers != 0) {
				toScreen { it.mouseDragged(mouseEvent(x, y, modifiers), (to.first - from.first) / DRAG_STEPS, (to.second - from.second) / DRAG_STEPS) }
			}
			context.waitTick()
		}
		midway()
		if (modifiers == 0) context.input.releaseMouse(InputConstants.MOUSE_BUTTON_LEFT)
		else toScreen { it.mouseReleased(mouseEvent(to.first, to.second, modifiers)) }
	}

	/** Presses [key] (a scancode) printing [letter] with [modifiers] held. */
	fun pressKeyWith(modifiers: Int, key: Int, letter: Char) = toScreen { it.keyPressed(KeyEvent(key, letter.code, modifiers)) }

	private fun mouseEvent(x: Double, y: Double, modifiers: Int) =
		MouseButtonEvent(x, y, MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, modifiers))

	private fun toScreen(send: (Screen) -> Unit) = onClient { client -> client.gui.screen()?.let(send) ?: throw AssertionError("No screen is open") }

	/** Clicks the centre of the first visible top-level widget of the current screen matching [predicate]. */
	fun clickWidget(predicate: (AbstractWidget) -> Boolean) {
		val center = onClient { client ->
			client.gui.screen()?.children()
				?.filterIsInstance<AbstractWidget>()
				?.firstOrNull { it.visible && predicate(it) }
				?.let { Pair(it.x + it.width / 2.0, it.y + it.height / 2.0) }
		} ?: throw AssertionError("No visible widget matches on ${onClient { it.gui.screen()?.javaClass?.name }}")
		click(center.first, center.second)
	}

	/** Presses a key by its SDL scancode, e.g. [InputConstants.KEY_RETURN]. */
	fun pressKey(key: Int) = context.input.pressKey(key)

	fun type(text: String) = context.input.typeChars(text)

	/** Presses the vanilla button or cycle button labelled [label]. Custom-drawn mod controls need [click]. */
	fun clickButton(label: String) = context.clickScreenButton(label)

	fun <T> onClient(block: (Minecraft) -> T): T = context.computeOnClient<T, RuntimeException> { block(it) }

	/** Saves the current frame as `<target>-<label>_gui<scale>.png`. */
	fun capture(label: String): Path = captureLabel(label)

	private companion object {
		const val DRAG_STEPS = 6
	}
}
