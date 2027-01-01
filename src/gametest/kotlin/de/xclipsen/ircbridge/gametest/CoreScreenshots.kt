package de.xclipsen.ircbridge.gametest

import de.xclipsen.ircbridge.ReleaseNotesFeature
import de.xclipsen.ircbridge.WaypointScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenWaypoint
import de.xclipsen.ircbridge.XclipsenWaypointGroup
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.TitleScreen

/** Vanilla title screen and the mod's ClickGUI as `/xclipsen` opens it; also the example for scripted shots. */
object CoreScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register("title", "Vanilla title screen") { TitleScreen() }

		screens.register(
			name = "config",
			description = "The ClickGUI as opened by /xclipsen, over a world; a favorite by its star, one dragged up, one put in front and one " +
				"taken out again, then a search that finds a waypoint and opens it on its tab",
			needsWorld = true,
			script = { configTour() },
		) { client ->
			val mod = mod()
			val config = mod.config().copy()
			config.uiLastCategory = "ALL"
			config.uiLastSection = ""
			config.menuFavorites = mutableListOf()
			config.waypointGroups = mutableListOf(
				XclipsenWaypointGroup().also { it.name = "Gold route"; it.waypoints = mutableListOf(XclipsenWaypoint().also { point -> point.name = "Waypoint by the gold" }) },
			)
			mod.saveAndApplyConfig(config)
			XclipsenNebulaScreen(client.gui.screen(), mod)
		}

		screens.register(
			name = "config-status",
			description = "SYSTEM > Status settings: updates, update channel of the loader, versions",
			needsWorld = true,
		) { client -> openStatus(client, backendSync = false) }

		screens.register(
			name = "config-backend-sync",
			description = "SYSTEM > Status with Backend Sync on, without a sign-in",
			needsWorld = true,
		) { client -> openStatus(client, backendSync = true) }

		screens.register(
			name = "release-notes",
			description = "The release notes block in the open chat, as a SkyBlock join posts it",
			needsWorld = true,
		) { client ->
			ReleaseNotesFeature.chatMessage(mod().config().uiAccentColor)?.let(client.gui.hud.chat::addClientSystemMessage)
			ChatScreen("", false)
		}
	}

	private fun openStatus(client: Minecraft, backendSync: Boolean): XclipsenNebulaScreen {
		mod().saveAndApplyConfig(mod().config().copy().also { it.backendSyncEnabled = backendSync })
		return openOn(client, "SYSTEM", "STATUS")
	}

	private fun ScreenshotDriver.configTour() {
		val sections = nebula { it.cardSections() }
		val (first, second, third) = listOf(sections[2], sections[0], sections[1])

		val star = nebula { it.revealRow(first) }
		click(nebula { it.starX() }, star.centerY)
		expectFavorites(first)

		// Dragged onto the upper half of the first favorite it goes in front of it.
		val from = nebula { it.revealRow(second) }
		drag(from.left + 60.0 to from.centerY, from.left + 60.0 to nebula { it.rowBoxOf(first) }.top + 3.0) { capture("drag") }
		expectFavorites(second, first)
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture("favorites")

		val out = nebula { it.rowBoxOf(first) }
		drag(out.left + 60.0 to out.centerY, out.left + 60.0 to nebula { it.rowBoxOf(third) }.centerY)
		expectFavorites(second)

		// With the favorites scrolled away a field above the list takes it.
		val last = nebula { it.revealRow(sections.last()) }
		drag(last.left + 60.0 to last.centerY, last.left + 60.0 to nebula { Reflect.int(it.field("listClip")!!, "top") } + 6.0) { capture("drop-field") }
		expectFavorites(second, sections.last())

		// The search box is the first visible text field of the ClickGUI.
		clickWidget { it is EditBox }
		type("waypoint")
		waitTicks(2)
		capture("search")
		val entry = nebula { it.entryBox("Waypoint by the gold") }
		click(entry.left + 60.0, entry.centerY)
		waitTicks(5)
		val title = onClient { client -> (client.gui.screen() as? WaypointScreen)?.let { (Reflect.get(it, "list") as XclipsenNebulaList).selected?.key as? XclipsenWaypoint }?.name }
		if (title != "Waypoint by the gold") throw AssertionError("The result opened ${onClient { it.gui.screen() }} on $title")
		capture("entry")
	}

	private fun ScreenshotDriver.expectFavorites(vararg sections: String) {
		waitTicks(2)
		val favorites = onClient { mod().config().menuFavorites.toList() }
		if (favorites != sections.toList()) throw AssertionError("The favorites are $favorites instead of ${sections.toList()}")
	}

	private fun <T> ScreenshotDriver.nebula(read: (NebulaProbe) -> T): T = onClient { client ->
		read(NebulaProbe(client.gui.screen() as? XclipsenNebulaScreen ?: throw AssertionError("Expected the ClickGUI, found ${client.gui.screen()}")))
	}

	/** Opens the ClickGUI on [category] with the module [section] (a `ConfigSection` name) selected, as it reopens. */
	private fun openOn(client: Minecraft, category: String, section: String): XclipsenNebulaScreen {
		val mod = mod()
		val config = mod.config().copy()
		config.uiLastCategory = category
		config.uiLastSection = section
		mod.saveAndApplyConfig(config)
		return XclipsenNebulaScreen(client.gui.screen(), mod)
	}

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
}
