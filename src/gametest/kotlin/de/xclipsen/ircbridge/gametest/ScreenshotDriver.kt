package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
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

	/** Runs [block] with Ctrl held. */
	fun withControl(block: () -> Unit) {
		context.input.holdControl()
		block()
		context.input.releaseControl()
	}

	/** Presses at [from], moves to [to] in a few steps, runs [midway] with the button still down and releases. */
	fun drag(from: Pair<Double, Double>, to: Pair<Double, Double>, midway: () -> Unit = {}) {
		hover(from.first, from.second)
		context.input.holdMouse(InputConstants.MOUSE_BUTTON_LEFT)
		for (step in 1..DRAG_STEPS) {
			val part = step / DRAG_STEPS.toDouble()
			hover(from.first + (to.first - from.first) * part, from.second + (to.second - from.second) * part)
			context.waitTick()
		}
		midway()
		context.input.releaseMouse(InputConstants.MOUSE_BUTTON_LEFT)
	}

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
