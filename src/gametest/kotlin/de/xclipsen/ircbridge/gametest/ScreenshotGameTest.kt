package de.xclipsen.ircbridge.gametest

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Opens the screens named in `XCLIPSEN_SCREENSHOTS` and saves one PNG per screen and GUI scale.
 * Screens that need a player share one flat singleplayer world. Fails the run (non-zero exit) when any
 * target failed, after all other targets were still captured.
 */
class ScreenshotGameTest : FabricClientGameTest {
	override fun runTest(context: ClientGameTestContext) {
		val settings = ScreenshotSettings.fromEnvironment(FabricLoader.getInstance().gameDir)
		ScreenshotScreens.loadProviders()
		if (settings.listOnly) {
			ScreenshotScreens.all.forEach { target ->
				val stage = if (target.needsWorld) " (world)" else ""
				LOGGER.info("Screenshot target {}{}: {}", target.name, stage, target.description)
			}
			return
		}

		val targets = resolveTargets(settings.names)
		Files.createDirectories(settings.outputDir)
		context.input.resizeWindow(settings.windowWidth, settings.windowHeight)
		val session = Session(context, settings)

		targets.filterNot { it.needsWorld }.forEach { session.shoot(it, idleScreen = { TitleScreen() }) }
		val worldTargets = targets.filter { it.needsWorld }
		if (worldTargets.isNotEmpty()) {
			context.worldBuilder().create().use { world ->
				// Pin the time so world backdrops look the same in every run.
				world.server.runCommand("time set noon")
				worldTargets.forEach { target -> session.shoot(target, idleScreen = { null }) }
			}
		}
		context.setScreen { TitleScreen() }
		session.finish()
	}

	private fun resolveTargets(names: List<String>): List<ScreenshotTarget> {
		if (names == listOf(ScreenshotSettings.ALL)) return ScreenshotScreens.all.toList()
		val unknown = names.filter { ScreenshotScreens[it] == null }
		require(unknown.isEmpty()) {
			"Unknown screenshot target(s) $unknown. Registered: ${ScreenshotScreens.all.joinToString { it.name }}"
		}
		return names.distinct().map { ScreenshotScreens[it]!! }
	}

	private class Session(private val context: ClientGameTestContext, private val settings: ScreenshotSettings) {
		private val saved = mutableListOf<Path>()
		private val failures = mutableListOf<String>()

		fun shoot(target: ScreenshotTarget, idleScreen: () -> Screen?) {
			val shotScales = mutableSetOf<Int>()
			for (requestedScale in settings.guiScales) {
				try {
					val scale = applyGuiScale(requestedScale)
					if (!shotScales.add(scale)) continue
					context.setScreen { target.open(Minecraft.getInstance()) }
					parkCursor()
					context.waitTicks(settings.settleTicks)
					capture(target.name, scale)
					target.script?.let { script ->
						ScreenshotDriver(context) { label -> capture("${target.name}-$label", scale) }.script()
					}
				} catch (e: Exception) {
					fail(target, requestedScale, e)
				} catch (e: AssertionError) {
					fail(target, requestedScale, e)
				} finally {
					context.setScreen { idleScreen() }
				}
			}
		}

		fun finish() {
			LOGGER.info("Saved {} screenshot(s) to {}", saved.size, settings.outputDir)
			if (failures.isNotEmpty()) throw AssertionError("Screenshot failures:\n" + failures.joinToString("\n"))
		}

		/** Returns the scale that actually applies; a scale too large for the window falls back to the largest fitting one. */
		private fun applyGuiScale(requested: Int): Int {
			val applied = context.computeOnClient<Int, RuntimeException> { client ->
				val window = client.window
				val maxScale = window.calculateScale(0, client.isEnforceUnicode)
				client.options.guiScale().set(if (requested == 0) 0 else requested.coerceAtMost(maxScale))
				client.resizeGui()
				window.guiScale
			}
			if (requested != 0 && applied != requested) {
				LOGGER.warn("GUI scale {} does not fit {}x{}, using {}", requested, settings.windowWidth, settings.windowHeight, applied)
			}
			return applied
		}

		/** Moves the cursor off every widget so base shots show no hover state. */
		private fun parkCursor() = context.input.setCursorPos(-1.0, -1.0)

		private fun capture(name: String, scale: Int): Path {
			val path = context.takeScreenshot(
				TestScreenshotOptions.of("${name}_gui$scale")
					.disableCounterPrefix()
					.withDestinationDir(settings.outputDir),
			)
			LOGGER.info("Saved screenshot {}", path)
			saved.add(path)
			return path
		}

		private fun fail(target: ScreenshotTarget, scale: Int, error: Throwable) {
			LOGGER.error("Screenshot target {} failed at GUI scale {}", target.name, scale, error)
			failures.add("${target.name} (gui $scale): $error")
		}
	}

	private companion object {
		val LOGGER = LoggerFactory.getLogger("xclipsen_mod_gametest")
	}
}
