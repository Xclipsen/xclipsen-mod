package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.hypixel.modapi.HypixelModAPI
import net.hypixel.modapi.packet.impl.clientbound.event.ClientboundLocationPacket
import java.util.Locale

/**
 * Tracks the player's current server-side area by reading the tab-list
 * (player-info) entries — exactly as LocationUtils does via
 * ClientboundPlayerInfoUpdatePacket.
 *
 * Galatea Island detection: an entry whose display-name starts with "Area: "
 * and contains "Galatea" (case-insensitive).
 *
 * [onTick] must be called every client tick (END_CLIENT_TICK).
 */
object LocationTracker {
	private var initialized = false
	private var modApiLocationReceived = false
	private var modApiSkyBlock = false

	@Volatile
	var currentIsland: IslandType = IslandType.NONE
		private set

	@Volatile
	var currentModeIdentifier: String = ""
		private set

	@Volatile
	var currentIslandSource: String = "none"
		private set

	/** True while `/xclipsen dev island` overrides the location (the dev test world): every island check passes there. */
	val isDevOverride: Boolean
		get() = currentIslandSource == DEV_OVERRIDE_SOURCE

	/** Hypixel server name from the Mod API location packet, e.g. "mini65AS". Empty when unknown. */
	@Volatile
	var currentServerName: String = ""
		private set

	/** Dev testmod only: pinned island and server name while a local singleplayer world is open. */
	private var devOverride: DevLocationOverride? = null

	/** Raw area string as shown in the tab list, e.g. "Galatea Island". Empty when unknown. */
	@Volatile
	var currentArea: String = ""
		private set

	/** Current Dwarven Mines zone from the sidebar, e.g. "Upper Mines". Empty when unknown or elsewhere. */
	@Volatile
	var currentZone: String = ""
		private set

	/** Raw scoreboard title, e.g. "SKYBLOCK". Empty when unknown. */
	@Volatile
	var scoreboardTitle: String = ""
		private set

	/** True while connected to a Hypixel server entry. */
	@Volatile
	var isOnHypixel: Boolean = false
		private set

	/** True while the client appears to be on Hypixel SkyBlock. */
	val isOnHypixelSkyBlock: Boolean
		get() = isOnHypixel && if (modApiLocationReceived) modApiSkyBlock else scoreboardTitle.contains("skyblock", ignoreCase = true)

	/** True while the player is anywhere on Galatea Island. */
	val isOnGalatea: Boolean
		get() = isOnHypixelSkyBlock && if (modApiLocationReceived) {
			currentIsland in GALATEA_ISLANDS
		} else {
			normalizedGalateaArea(currentArea) != null
		}

	/** True while the tab list reports the Safari area. */
	val isInSafariArea: Boolean
		get() = isOnHypixelSkyBlock && if (modApiLocationReceived) currentIsland == IslandType.SAFARI else currentArea.equals("Safari", ignoreCase = true)

	/** True while the player is on The End island or one of its sub-areas. */
	val isOnEndIsland: Boolean
		get() = isOnHypixelSkyBlock && if (modApiLocationReceived) currentIsland == IslandType.THE_END else normalizedEndArea(currentArea) != null

	/** True while the player is on The Garden or one of its plots. */
	val isOnGarden: Boolean
		get() = isOnHypixelSkyBlock && if (modApiLocationReceived) currentIsland in GARDEN_ISLANDS else normalizedGardenArea(currentArea) != null

	/** True only on the active profile's own Garden, excluding Garden guest visits. */
	val isOnOwnGarden: Boolean
		get() = isOnHypixelSkyBlock &&
			currentIsland == IslandType.GARDEN &&
			!scoreboardTitle.trim().endsWith("GUEST", ignoreCase = true)

	val isInMineshaft: Boolean
		get() = isOnHypixelSkyBlock && if (modApiLocationReceived) currentIsland == IslandType.MINESHAFT else currentArea.contains("mineshaft", ignoreCase = true)

	/** True while the Critter Safari event is listed in the Hypixel tab list. */
	@Volatile
	var isCritterSafariActive: Boolean = false
		private set

	// ── SavedTick ────────────────────────────────────────────────────────────

	private var tickCounter = 0
	private const val CHECK_INTERVAL = 20   // re-read tab list once per second
	private const val DEV_OVERRIDE_SOURCE = "dev-override"

	fun init() {
		if (initialized) return
		initialized = true
		val api = HypixelModAPI.getInstance()
		api.createHandler(ClientboundLocationPacket::class.java) { packet ->
			Minecraft.getInstance().execute { updateFromModApi(packet) }
		}
		api.subscribeToEventPacket(ClientboundLocationPacket::class.java)
	}

	fun reset() {
		tickCounter = 0
		currentArea = ""
		currentZone = ""
		scoreboardTitle = ""
		isOnHypixel = false
		isCritterSafariActive = false
		modApiLocationReceived = false
		modApiSkyBlock = false
		currentIsland = IslandType.NONE
		currentModeIdentifier = ""
		currentIslandSource = "none"
		currentServerName = ""
		devOverride = null
	}

	/**
	 * Dev testmod hook: pins the location to [island] and [serverName] while the client runs a local
	 * singleplayer world, so Hypixel-gated features can be exercised offline. Passing null clears it.
	 * The override is ignored and dropped as soon as no integrated server is running.
	 */
	fun applyDevOverride(island: IslandType?, serverName: String = "") {
		val client = Minecraft.getInstance()
		if (island == null || !client.hasSingleplayerServer()) {
			devOverride = null
			return
		}
		devOverride = DevLocationOverride(island, serverName.filterNot(Char::isISOControl).take(64))
		applyActiveDevOverride()
	}

	private fun applyActiveDevOverride() {
		val override = devOverride ?: return
		isOnHypixel = true
		modApiLocationReceived = true
		modApiSkyBlock = true
		currentModeIdentifier = override.island.modeIdentifier.orEmpty()
		currentIsland = override.island
		currentIslandSource = DEV_OVERRIDE_SOURCE
		currentServerName = override.serverName
		currentArea = ""
		currentZone = ""
	}

	private fun updateFromModApi(packet: ClientboundLocationPacket) {
		if (!isHypixelServer(Minecraft.getInstance())) return
		modApiLocationReceived = true
		isOnHypixel = true
		modApiSkyBlock = packet.serverType.map { it.name.equals("SKYBLOCK", ignoreCase = true) }.orElse(false)
		val mode = packet.mode.orElse("").trim().lowercase(Locale.ROOT)
		currentModeIdentifier = mode.filterNot(Char::isISOControl).take(64)
		currentServerName = packet.serverName.orEmpty().filterNot(Char::isISOControl).take(64)
		resolveIsland()
	}

	fun onTick(client: Minecraft) {
		if (devOverride != null) {
			if (client.hasSingleplayerServer() && client.level != null) {
				applyActiveDevOverride()
				return
			}
			devOverride = null
		}
		if (++tickCounter < CHECK_INTERVAL) return
		tickCounter = 0

		if (client.level == null || client.player == null) {
			currentArea = ""
			currentZone = ""
			scoreboardTitle = ""
			isOnHypixel = false
			isCritterSafariActive = false
			currentIsland = IslandType.NONE
			currentIslandSource = "none"
			return
		}

		isOnHypixel = isHypixelServer(client)
		scoreboardTitle = readScoreboardTitle(client) ?: ""
		// The Mod API location packet does not always carry the server name; the sidebar date line does (Hypixel only:
		// another server's sidebar may show a date line too).
		if (!isOnHypixel) {
			currentServerName = ""
		} else if (!modApiLocationReceived || currentServerName.isEmpty()) {
			currentServerName = readServerFromSidebar(client) ?: ""
		}
		currentArea = readAreaFromTabList(client) ?: ""
		isCritterSafariActive = hasTabListEntry(client, "Critter Safari")
		resolveIsland()
		currentZone = if (currentIsland == IslandType.DWARVEN_MINES) readZoneFromSidebar(client) ?: "" else ""
	}

	private fun resolveIsland() {
		if (!isOnHypixelSkyBlock) {
			currentIsland = IslandType.NONE
			currentIslandSource = "none"
			return
		}

		val apiIsland = if (modApiLocationReceived) IslandType.fromMode(currentModeIdentifier) else IslandType.NONE
		if (apiIsland != IslandType.NONE && apiIsland != IslandType.UNKNOWN) {
			currentIsland = apiIsland
			currentIslandSource = "mod-api"
			return
		}

		val areaIsland = islandFromArea(currentArea)
		currentIsland = areaIsland ?: IslandType.UNKNOWN
		currentIslandSource = if (areaIsland == null) "unknown" else "tab-area"
	}

	// ── Tab-list reader ─────────────────────────────────────────────────

	/**
	 * Searches the player-list (tab list) for an entry whose display name
	 * starts with "Area: " or "Dungeon: " and returns the area portion.
	 * Returns null if no such entry is found (e.g. not on a SkyBlock server).
	 */
	private fun readAreaFromTabList(client: Minecraft): String? {
		val playerList = client.player?.connection?.listedOnlinePlayers ?: return null

		for (entry in playerList) {
			val display = entry.tabListDisplayName?.string ?: continue

			for (prefix in AREA_PREFIXES) {
				if (display.startsWith(prefix, ignoreCase = true)) {
					return display.substring(prefix.length).trim()
				}
			}
		}
		return null
	}

	private fun hasTabListEntry(client: Minecraft, text: String): Boolean {
		return client.player?.connection?.listedOnlinePlayers?.any { entry ->
			entry.tabListDisplayName?.string?.contains(text, ignoreCase = true) == true
		} == true
	}

	/** The sidebar's lines (team prefix + suffix), cleaned of formatting codes and control characters; blank lines left out. */
	fun sidebarLines(client: Minecraft): List<String> {
		val scoreboard = client.level?.scoreboard ?: return emptyList()
		val objective = scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR) ?: return emptyList()
		return scoreboard.listPlayerScores(objective).mapNotNull { entry ->
			val team = scoreboard.getPlayersTeam(entry.owner) ?: return@mapNotNull null
			EspRule.cleanText(team.playerPrefix.string + team.playerSuffix.string, 160).takeIf(String::isNotBlank)
		}
	}

	private fun readScoreboardTitle(client: Minecraft): String? {
		val scoreboard = client.level?.scoreboard ?: return null
		val objective = scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR) ?: return null
		return objective.displayName?.string?.trim()?.takeUnless { it.isEmpty() }
	}

	/** The server ID after the date in the sidebar's first line, e.g. "m18CC" from "12/05/26 m18CC". */
	private fun readServerFromSidebar(client: Minecraft): String? {
		val scoreboard = client.level?.scoreboard ?: return null
		val objective = scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR) ?: return null
		return scoreboard.listPlayerScores(objective).firstNotNullOfOrNull { entry ->
			val team = scoreboard.getPlayersTeam(entry.owner) ?: return@firstNotNullOfOrNull null
			val raw = team.playerPrefix.string + team.playerSuffix.string
			val line = (net.minecraft.ChatFormatting.stripFormatting(raw) ?: raw).filterNot(Char::isISOControl)
			SIDEBAR_SERVER_PATTERN.find(line)?.groupValues?.get(1)?.take(MAX_SERVER_NAME_LENGTH)
		}
	}

	private fun readZoneFromSidebar(client: Minecraft): String? {
		val scoreboard = client.level?.scoreboard ?: return null
		val objective = scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR) ?: return null
		return scoreboard.listPlayerScores(objective).firstNotNullOfOrNull { entry ->
			val team = scoreboard.getPlayersTeam(entry.owner) ?: return@firstNotNullOfOrNull null
			val line = (team.playerPrefix.string + team.playerSuffix.string)
				.trim()
				.filterNot(Char::isISOControl)
			val markerIndex = line.indexOfFirst { char ->
				char == DWARVEN_ZONE_ICON || char == MODERN_ZONE_ICON || char == RIFT_ZONE_ICON
			}
			if (markerIndex < 0) return@firstNotNullOfOrNull null
			line.substring(markerIndex + 1).trim().take(MAX_ZONE_LENGTH).takeIf(String::isNotBlank)
		}
	}

	private fun isHypixelServer(client: Minecraft): Boolean {
		val address = client.currentServer?.ip?.trim()?.lowercase() ?: return false
		return address == "hypixel.net" || address.endsWith(".hypixel.net")
	}

	private fun normalizedEndArea(raw: String): String? {
		val normalized = raw.trim().lowercase()
		return END_ISLAND_AREAS.firstOrNull { area ->
			normalized == area || normalized.contains(area)
		}
	}

	private fun normalizedGalateaArea(raw: String): String? {
		val normalized = raw.trim().lowercase()
		return GALATEA_AREAS.firstOrNull { area -> normalized == area || normalized.contains(area) }
	}

	private fun normalizedGardenArea(raw: String): String? {
		val normalized = raw.trim().lowercase()
		if (normalized.isBlank()) {
			return null
		}
		if (normalized == "the garden" || normalized.startsWith("plot ")) {
			return normalized
		}
		return if (normalized.contains("garden")) normalized else null
	}

	private fun islandFromArea(raw: String): IslandType? {
		val area = raw.trim().lowercase(Locale.ROOT).replace('’', '\'')
		AREA_TO_ISLAND[area]?.let { return it }
		return when {
			normalizedGalateaArea(area) != null -> IslandType.GALATEA
			area.contains("mineshaft") -> IslandType.MINESHAFT
			area.contains("crystal hollows") -> IslandType.CRYSTAL_HOLLOWS
			area.contains("dwarven mines") || area.contains("glacite tunnels") || area.contains("great glacite lake") -> IslandType.DWARVEN_MINES
			area.contains("deep caverns") -> IslandType.DEEP_CAVERNS
			area.contains("gold mine") -> IslandType.GOLD_MINES
			else -> null
		}
	}

	private val AREA_PREFIXES = listOf("Area: ", "Dungeon: ")
	private const val DWARVEN_ZONE_ICON = '⏣'
	private const val MODERN_ZONE_ICON = '\uE067'
	private const val RIFT_ZONE_ICON = 'ф'
	private const val MAX_ZONE_LENGTH = 64
	private const val MAX_SERVER_NAME_LENGTH = 32
	private val SIDEBAR_SERVER_PATTERN = Regex("""\b\d{2}/\d{2}/\d{2}\s+([A-Za-z]{1,4}\d{1,4}[A-Za-z]{0,3})\b""")
	private val AREA_TO_ISLAND = mapOf(
		"private island" to IslandType.PRIVATE_ISLAND,
		"hub" to IslandType.HUB,
		"dark auction" to IslandType.DARK_AUCTION,
		"jerry's workshop" to IslandType.WINTER,
		"winter" to IslandType.WINTER,
		"the farming islands" to IslandType.THE_FARMING_ISLANDS,
		"garden" to IslandType.GARDEN,
		"the garden" to IslandType.GARDEN,
		"gold mine" to IslandType.GOLD_MINES,
		"gold mines" to IslandType.GOLD_MINES,
		"deep caverns" to IslandType.DEEP_CAVERNS,
		"dwarven mines" to IslandType.DWARVEN_MINES,
		"crystal hollows" to IslandType.CRYSTAL_HOLLOWS,
		"mineshaft" to IslandType.MINESHAFT,
		"backwater bayou" to IslandType.BACKWATER_BAYOU,
		"lotus atoll" to IslandType.LOTUS_ATOLL,
		"the park" to IslandType.THE_PARK,
		"galatea" to IslandType.GALATEA,
		"galatea island" to IslandType.GALATEA,
		"torrhus canyon" to IslandType.TORRHUS_CANYON,
		"spider's den" to IslandType.SPIDER_DEN,
		"spider den" to IslandType.SPIDER_DEN,
		"the end" to IslandType.THE_END,
		"crimson isle" to IslandType.CRIMSON_ISLE,
		"dungeon hub" to IslandType.DUNGEON_HUB,
		"catacombs" to IslandType.CATACOMBS,
		"kuudra" to IslandType.KUUDRA_ARENA,
		"the rift" to IslandType.THE_RIFT,
		"safari" to IslandType.SAFARI,
	)
	private val GALATEA_AREAS = setOf(
		"galatea",
		"ancient ruins",
		"bubbleboost column",
		"dive-ember pass",
		"drowned reliquary",
		"evergreen plateau",
		"forest temple",
		"fusion house",
		"kelpwoven tunnels",
		"moonglade marsh",
		"moonglade's edge",
		"north reaches",
		"red house",
		"reefguard pass",
		"side-ember way",
		"south reaches",
		"swampcut inc.",
		"tangleburg",
		"tangleburg bank",
		"tangleburg library",
		"tangleburg's path",
		"tranquil pass",
		"tranquility sanctum",
		"verdant summit",
		"west reaches",
		"wyrmgrove tomb",
		"torrhus canyon",
		"critter safari entrance",
		"safari",
	)
	private val GALATEA_ISLANDS = setOf(IslandType.GALATEA, IslandType.TORRHUS_CANYON, IslandType.SAFARI)
	private val GARDEN_ISLANDS = setOf(IslandType.GARDEN, IslandType.GARDEN_GUEST)
	private val END_ISLAND_AREAS = setOf(
		"the end",
		"dragon's nest",
		"zealot bruiser hideout",
		"void slate",
		"void sepulture",
		"forgotten skull",
		"dragontail",
	)
}

private data class DevLocationOverride(val island: IslandType, val serverName: String)
