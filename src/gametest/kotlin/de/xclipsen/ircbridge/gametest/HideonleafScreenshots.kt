package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.gui.components.EditBox

/** The Hideonleaf Helper and Hideonleaf Macro modules in the settings screen, found by the search, and their popups. */
object HideonleafScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "config-hideonleaf",
			description = "Settings searched for \"hideonleaf\", then the settings popups of the macro and helper modules",
			needsWorld = true,
			script = {
				clickWidget { it is EditBox }
				type("hideonleaf")
				waitTicks(2)
				capture("search")
				// Right-click positions (GUI-scaled "x,y;x,y") of the module rows found by the search, e.g. the macro then
				// the helper; each opens that module's settings popup and is captured as popup1, popup2, ...
				val clicks = System.getenv("XCLIPSEN_HIDEONLEAF_POPUPS").orEmpty().split(';').filter(String::isNotBlank)
				clicks.forEachIndexed { index, position ->
					val (x, y) = position.split(',').map { it.trim().toDouble() }
					if (index > 0) {
						pressKey(InputConstants.KEY_ESCAPE)
						waitTicks(2)
					}
					click(x, y, InputConstants.MOUSE_BUTTON_RIGHT)
					waitTicks(3)
					capture("popup${index + 1}")
				}
			},
		) {
			XclipsenConfigScreen(null, checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" })
		}
	}
}
