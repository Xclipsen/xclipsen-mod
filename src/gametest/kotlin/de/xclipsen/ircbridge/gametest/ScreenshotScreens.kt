package de.xclipsen.ircbridge.gametest

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * A named screen the headless screenshot run can open.
 *
 * [open] runs on the client thread and must not block. [script] runs on the game-test thread after the
 * base shot was saved; it can click, type and [ScreenshotDriver.capture] further states of the screen.
 */
class ScreenshotTarget(
	val name: String,
	val description: String,
	val needsWorld: Boolean,
	val open: (Minecraft) -> Screen,
	val script: (ScreenshotDriver.() -> Unit)? = null,
)

/**
 * Contributes screenshot targets. Implementations are listed under the `xclipsen-screenshots` entrypoint in
 * `src/gametest/resources/fabric.mod.json`, so new screens never need changes to the runner.
 */
fun interface ScreenshotProvider {
	fun registerScreenshots(screens: ScreenshotScreens)
}

/** Registry of every screen that `XCLIPSEN_SCREENSHOTS` can name. */
object ScreenshotScreens {
	const val ENTRYPOINT = "xclipsen-screenshots"
	private val NAME_PATTERN = Regex("^[a-z0-9][a-z0-9-]{0,47}$")

	private val targets = linkedMapOf<String, ScreenshotTarget>()
	private var providersLoaded = false

	val all: Collection<ScreenshotTarget>
		get() = targets.values

	operator fun get(name: String): ScreenshotTarget? = targets[name]

	fun register(target: ScreenshotTarget) {
		require(NAME_PATTERN.matches(target.name)) { "Invalid screenshot name '${target.name}': use a-z, 0-9 and '-'" }
		require(targets.putIfAbsent(target.name, target) == null) { "Screenshot '${target.name}' is registered twice" }
	}

	fun register(
		name: String,
		description: String,
		needsWorld: Boolean = false,
		script: (ScreenshotDriver.() -> Unit)? = null,
		open: (Minecraft) -> Screen,
	) = register(ScreenshotTarget(name, description, needsWorld, open, script))

	internal fun loadProviders() {
		if (providersLoaded) return
		providersLoaded = true
		FabricLoader.getInstance()
			.getEntrypoints(ENTRYPOINT, ScreenshotProvider::class.java)
			.forEach { it.registerScreenshots(this) }
	}
}
