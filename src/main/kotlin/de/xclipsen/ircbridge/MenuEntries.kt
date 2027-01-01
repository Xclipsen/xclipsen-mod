package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.minigame.MinigameCatalog
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/** Something the menu's search finds on another tab, e.g. a waypoint; [key] names it there ([XclipsenNebulaSubScreen.openEntry]). */
internal class MenuEntry(val tab: XclipsenMenuTab, val name: String, val detail: String, val key: String) {
	/** Opens the tab with this entry selected. */
	fun open(mod: XclipsenIrcBridgeClient, parent: Screen?) {
		if (tab == XclipsenMenuTab.WAYPOINTS) mod.openWaypointEditorScreen(parent, key.substringBefore(':').toInt()) else tab.open(mod, parent)
		val client = Minecraft.getInstance()
		client.execute { (client.gui.screen() as? XclipsenNebulaSubScreen)?.openEntry(key) }
	}
}

/** What the menu's search finds besides modules and settings: waypoints, ESP rules, dailies, profiles and games. */
internal object MenuEntries {
	/** So many are shown; the best matches come first. */
	const val LIMIT = 6

	fun all(config: BridgeConfig, dailies: List<DailiesCatalog.Task>): List<MenuEntry> = buildList {
		config.waypointGroups.forEachIndexed { groupIndex, group ->
			val island = IslandType.entries.firstOrNull { it.name == group.island }?.displayName ?: group.island
			add(MenuEntry(XclipsenMenuTab.WAYPOINTS, group.name, "Waypoint group · $island", "$groupIndex:-1"))
			group.waypoints.forEachIndexed { index, point ->
				if (point.name.isNotBlank()) add(MenuEntry(XclipsenMenuTab.WAYPOINTS, point.name, "Waypoint · ${group.name} · $island", "$groupIndex:$index"))
			}
		}
		for (rule in config.espRules) add(MenuEntry(XclipsenMenuTab.ESP, rule.shownName(), "ESP rule", rule.id))
		for (task in dailies) add(MenuEntry(XclipsenMenuTab.DAILIES, task.name, "Daily · ${task.group.label}", task.id))
		for (profile in config.activityProfiles) add(MenuEntry(XclipsenMenuTab.PROFILES, profile.name, "Profile", profile.id))
		for (game in MinigameCatalog.all) add(MenuEntry(XclipsenMenuTab.GAMES, game.displayName, "Game", game.id))
	}

	/** The entries with [query] in their name; those that start with it come first. */
	fun find(entries: List<MenuEntry>, query: String): List<MenuEntry> {
		val needle = query.trim()
		if (needle.isEmpty()) return emptyList()
		return entries.filter { it.name.contains(needle, ignoreCase = true) }.sortedBy { !it.name.startsWith(needle, ignoreCase = true) }
	}
}
