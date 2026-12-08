package de.xclipsen.ircbridge.gametest

import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.TitleScreen

/** Vanilla title screen and the mod's settings screen; also the example for scripted shots. */
object CoreScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register("title", "Vanilla title screen") { TitleScreen() }

		screens.register(
			name = "config",
			description = "Xclipsen settings as opened by /xclipsen, over a world; also captures a search",
			needsWorld = true,
			script = {
				// The search box is the first visible text field of the settings screen.
				clickWidget { it is EditBox }
				type("waypoint")
				waitTicks(2)
				capture("search")
			},
		) {
			XclipsenConfigScreen(null, checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" })
		}

		screens.register(
			name = "config-status",
			description = "SYSTEM > Status settings: updates, update channel of the loader, versions",
			needsWorld = true,
			script = {
				onClient { client ->
					// The settings panel of a module opens through a private method; reflection keeps the screen API unchanged.
					val screen = client.gui.screen() as XclipsenConfigScreen
					val sectionClass = Class.forName("de.xclipsen.ircbridge.XclipsenConfigScreen\$ConfigSection")
					val status = sectionClass.enumConstants.first { (it as Enum<*>).name == "STATUS" }
					XclipsenConfigScreen::class.java.getDeclaredMethod("openSection", sectionClass)
						.apply { isAccessible = true }
						.invoke(screen, status)
				}
				waitTicks(2)
				capture("panel")
			},
		) {
			XclipsenConfigScreen(null, checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" })
		}
	}
}
