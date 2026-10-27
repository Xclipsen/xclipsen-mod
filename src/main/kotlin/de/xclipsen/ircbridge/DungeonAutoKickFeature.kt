package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Component
import net.minecraft.ChatFormatting
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap

object DungeonAutoKickFeature {
	private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-dungeon-autokick").apply { isDaemon = true }
	}
	private val kickedCache = ConcurrentHashMap.newKeySet<String>()
	private val pendingLookups = ConcurrentHashMap.newKeySet<String>()
	private var lastCommandSentAt = 0L
	private var lastStatus = "Idle"

	fun onTick(client: Minecraft) {
		return
	}

	fun onIncomingMessage(message: Component?) {
		val normalized = normalize(message?.string ?: return)
		if (normalized.isBlank()) {
			return
		}

		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.dungeonAutoKickModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) {
			return
		}
		val playerName = PARTY_FINDER_JOIN_PATTERN.matchEntire(normalized)?.groupValues?.getOrNull(1) ?: return
		if (playerName.equals(localPlayerName(), ignoreCase = true)) {
			return
		}
		onPartyFinderJoin(playerName, config.copy())
	}

	fun onDisconnect() {
		pendingLookups.clear()
		kickedCache.clear()
		lastCommandSentAt = 0L
		lastStatus = "Disconnected"
	}

	fun shutdown() {
		onDisconnect()
		executor.shutdownNow()
	}

	fun clearKickCache() {
		kickedCache.clear()
		lastStatus = "Kick cache cleared"
	}

	fun showCataStats(playerName: String) {
		val safePlayerName = cleanPlayerName(playerName)
		if (!USERNAME_PATTERN.matches(safePlayerName)) {
			XclipsenChat.error(CATA_FEATURE, "Usage: /xclipsen cata <player>")
			return
		}

		val generation = ClientSessionLifecycle.snapshot()
		executor.execute {
			val client = Minecraft.getInstance()
			try {
				val response = XclipsenIrcBridgeClient.instance?.backendBridge()?.fetchDungeonStats(safePlayerName)
				client.execute {
					if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
					if (response == null) {
						XclipsenChat.error(CATA_FEATURE, "Backend unreachable for $safePlayerName.")
						return@execute
					}
					if (!response.ok) {
						XclipsenChat.error(CATA_FEATURE, response.error.ifBlank { "Stats unavailable for $safePlayerName." })
						return@execute
					}
					sendOdinStatsCard(response, XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig(), includeKickLine = false)
				}
			} catch (exception: Exception) {
				LOGGER.warn("Dungeon stats lookup for {} failed", safePlayerName, exception)
				client.execute {
					if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
					XclipsenChat.error(CATA_FEATURE, "Could not check $safePlayerName. Try again later.")
				}
			}
		}
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		if (!config.dungeonAutoKickModuleEnabled) {
			return "Disabled"
		}
		return "Cache: ${kickedCache.size} | $lastStatus"
	}

	private fun onPartyFinderJoin(playerName: String, config: BridgeConfig) {
		val generation = ClientSessionLifecycle.snapshot()
		val key = playerName.lowercase(Locale.ROOT)
		if (!pendingLookups.add(key)) {
			return
		}
		lastStatus = "Checking $playerName"

		executor.execute {
			try {
				val client = Minecraft.getInstance()
				if (config.dungeonAutoKickAutoKickEnabled && config.dungeonAutoKickCacheEnabled && kickedCache.contains(key)) {
					client.execute {
						if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
						sendCommand(client, "party kick $playerName", forceDelay = true)
						XclipsenChat.warn(FEATURE_NAME, "Kicked $playerName because they are in the AutoKick cache.")
					}
					return@execute
				}

				val response = XclipsenIrcBridgeClient.instance?.backendBridge()?.fetchDungeonStats(playerName)
				client.execute {
					if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
					if (response == null) {
						lastStatus = "Backend unreachable for $playerName"
						XclipsenChat.error(FEATURE_NAME, "Backend unreachable for $playerName.")
						return@execute
					}
					if (!response.ok) {
						lastStatus = response.error.ifBlank { "Stats unavailable for $playerName" }
						XclipsenChat.error(FEATURE_NAME, lastStatus)
						return@execute
					}

					if (config.dungeonAutoKickStatsDisplayEnabled) {
						sendOdinStatsCard(response, config)
					}

					val reasons = kickReasons(response, config)
					if (reasons.isEmpty()) {
						lastStatus = "$playerName passed"
						return@execute
					}

					lastStatus = "$playerName failed ${reasons.size} requirement(s)"
					if (!config.dungeonAutoKickAutoKickEnabled) {
						return@execute
					}

					if (config.dungeonAutoKickInformKickedEnabled) {
						sendCommand(client, "pc Kicked $playerName for: ${reasons.joinToString(", ")}", forceDelay = true)
						executor.execute {
							Thread.sleep(COMMAND_GAP_MS + 250L)
							client.execute {
								if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
								sendCommand(client, "party kick $playerName", forceDelay = true)
							}
						}
					} else {
						sendCommand(client, "party kick $playerName", forceDelay = true)
					}
					if (config.dungeonAutoKickCacheEnabled) {
						kickedCache += key
					}
					XclipsenChat.warn(FEATURE_NAME, "Kicking $playerName for: ${reasons.joinToString("; ")}")
				}
			} catch (exception: Exception) {
				lastStatus = "Stats check failed for $playerName"
				LOGGER.warn("Dungeon AutoKick stats check for {} failed", playerName, exception)
				Minecraft.getInstance().execute {
					if (!ClientSessionLifecycle.isCurrent(generation)) return@execute
					XclipsenChat.error(FEATURE_NAME, "Could not check $playerName. Try again later.")
				}
			} finally {
				if (ClientSessionLifecycle.isCurrent(generation)) pendingLookups.remove(key)
			}
		}
	}

	private fun kickReasons(response: BackendDungeonStatsResponse, config: BridgeConfig): List<String> {
		val stats = response.stats
		val floor = config.dungeonAutoKickFloor
		val floorStats = if (config.dungeonAutoKickMasterMode) stats.floors.master[floor] else stats.floors.normal[floor]
		val floorLabel = "${if (config.dungeonAutoKickMasterMode) "M" else "F"}$floor"
		val reasons = mutableListOf<String>()
		val pbMs = floorStats?.sPlusPbMs ?: 0L
		if (pbMs <= 0L) {
			reasons += "Couldn't confirm completion status for ${floorLabel.lowercase(Locale.ROOT)}"
		} else if (pbMs > config.dungeonAutoKickMaxPbSeconds * 1000L) {
			reasons += "Did not meet time req for ${floorLabel.lowercase(Locale.ROOT)}: ${formatTime(pbMs)}/${formatTime(config.dungeonAutoKickMaxPbSeconds * 1000L, 0)}"
		}

		val requiredSecrets = config.dungeonAutoKickMinSecretsThousands * 1000L
		if (stats.adjustedSecrets < requiredSecrets) {
			reasons += "Did not meet secret req: ${formatNumber(stats.adjustedSecrets)}/${config.dungeonAutoKickMinSecretsThousands}k"
		}

		if (stats.inventoryApi) {
			if (stats.magicalPower < config.dungeonAutoKickMinMagicalPower) {
				reasons += "Did not meet mp req: ${stats.magicalPower}/${config.dungeonAutoKickMinMagicalPower}"
			}
		} else if (config.dungeonAutoKickApiOffKickEnabled) {
			reasons += "Inventory API is off"
		}

		return reasons
	}

	private fun sendOdinStatsCard(response: BackendDungeonStatsResponse, config: BridgeConfig, includeKickLine: Boolean = config.dungeonAutoKickSendKickLineEnabled) {
		val stats = response.stats
		val card = Component.empty()
			.append(styled("           ", ChatFormatting.LIGHT_PURPLE, ChatFormatting.STRIKETHROUGH))
			.append(Component.literal(" "))
			.append(styled(response.username, ChatFormatting.AQUA))
			.append(Component.literal(" "))
			.append(styled("           ", ChatFormatting.LIGHT_PURPLE, ChatFormatting.STRIKETHROUGH))
			.append(Component.literal("\n"))
			.append(buildCataSecretsBloodLine(stats))
			.append(buildClassLevelsLine(stats))
			.append(buildFloorTimesLine(stats))
			.apply {
				if (stats.armor.isNotEmpty()) append(buildArmorLine(stats.armor))
				if (stats.missingItems.isNotEmpty()) append(buildMissingItemsLine(stats.missingItems))
			}
			.append(styled("                           ", ChatFormatting.LIGHT_PURPLE, ChatFormatting.STRIKETHROUGH))

		XclipsenChat.send(card)

		if (includeKickLine) {
			XclipsenChat.send(
				styled("Press to kick ${response.username}", ChatFormatting.GREEN).withStyle {
					it.withClickEvent(ClickEvent.RunCommand("/party kick ${response.username}"))
				},
			)
		}
	}

	private fun buildCataSecretsBloodLine(stats: BackendDungeonStats): MutableComponent {
		val totalRuns = stats.totalRuns.coerceAtLeast(0)
		val watcherKills = stats.watcherKills.takeIf { it > 0L } ?: stats.bloodMobKills
		return hover(
			label("Cata: ").append(styled(formatFixed(stats.catacombsLevel), ChatFormatting.YELLOW)),
			label("Catacombs Level\nXP: ").append(styled(formatNumber(stats.catacombsXp), ChatFormatting.AQUA)),
		).append(hover(
			separator()
				.append(label("Secrets: "))
				.append(styled(formatNumber(stats.secrets), ChatFormatting.YELLOW))
				.append(styled(" (", ChatFormatting.DARK_GRAY))
				.append(styled(formatFixed(stats.averageSecrets, 1), ChatFormatting.AQUA))
				.append(styled(")", ChatFormatting.DARK_GRAY)),
			label("Total Secrets: ").append(styled(formatNumber(stats.secrets), ChatFormatting.YELLOW))
				.append(label("\nTotal Runs: ")).append(styled(totalRuns.toString(), ChatFormatting.AQUA))
				.append(label("\nAverage: ")).append(styled(formatFixed(stats.averageSecrets), ChatFormatting.GREEN)),
		)).append(hover(
			separator().append(label("Blood: ")).append(styled(formatNumber(watcherKills), ChatFormatting.RED)),
			label("Total Watcher Kills: ").append(styled(formatNumber(watcherKills), ChatFormatting.RED))
				.append(label("\nBlood Mobs Killed: ")).append(styled(formatNumber(stats.bloodMobKills), ChatFormatting.DARK_PURPLE)),
		)).append(Component.literal("\n"))
	}

	private fun buildClassLevelsLine(stats: BackendDungeonStats): MutableComponent {
		val classEntries = listOf(
			ClassDisplay("archer", "Archer", ChatFormatting.GOLD),
			ClassDisplay("berserk", "Berserk", ChatFormatting.DARK_RED),
			ClassDisplay("healer", "Healer", ChatFormatting.LIGHT_PURPLE),
			ClassDisplay("mage", "Mage", ChatFormatting.AQUA),
			ClassDisplay("tank", "Tank", ChatFormatting.DARK_GREEN),
		)
		val classLevels = classEntries.map { stats.classes[it.key]?.level ?: 0.0 }
		val classAvg = stats.classAverage.takeIf { it > 0.0 } ?: classLevels.average().takeUnless { it.isNaN() } ?: 0.0
		val totalClassXp = stats.totalClassXp.takeIf { it > 0.0 } ?: classEntries.sumOf { stats.classes[it.key]?.xp ?: 0.0 }
		return label("Classes: ").apply {
			classEntries.forEachIndexed { index, entry ->
				val classStats = stats.classes[entry.key] ?: BackendDungeonClassStats()
				append(hover(
					styled(formatFixed(classStats.level), entry.color),
					styled("${entry.displayName} Level", entry.color)
						.append(label("\nXP: ")).append(styled(formatNumber(classStats.xp), ChatFormatting.AQUA)),
				))
				if (index < classEntries.lastIndex) append(styled("/", ChatFormatting.DARK_GRAY))
			}
			append(hover(
				styled(" (", ChatFormatting.DARK_GRAY)
					.append(label("Avg: "))
					.append(styled(formatFixed(classAvg, 1), ChatFormatting.GREEN))
					.append(styled(")", ChatFormatting.DARK_GRAY)),
				label("Class Average\nTotal Class XP: ").append(styled(formatNumber(totalClassXp), ChatFormatting.AQUA)),
			))
			append(Component.literal("\n"))
		}
	}

	private fun buildFloorTimesLine(stats: BackendDungeonStats): MutableComponent {
		return label("Floors: ")
			.append(hover(styled("Normal", ChatFormatting.GOLD), buildFloorHover(stats.floors.normal, "Normal Floors", ChatFormatting.GOLD, "F", ChatFormatting.YELLOW)))
			.append(separator())
			.append(hover(styled("Master", ChatFormatting.RED), buildFloorHover(stats.floors.master, "Master Floors", ChatFormatting.RED, "M", ChatFormatting.RED)))
			.append(separator())
			.append(hover(
				label("MP: ").append(styled(formatNumber(stats.magicalPower.toLong()), ChatFormatting.LIGHT_PURPLE)),
				styled("Tunings", ChatFormatting.AQUA).apply {
					stats.tunings.forEach { tuning -> append(label("\n- ")).append(styled(tuning, ChatFormatting.YELLOW)) }
				},
			))
			.append(Component.literal("\n"))
	}

	private fun buildFloorHover(
		floors: Map<String, BackendDungeonFloorStats>,
		title: String,
		titleColor: ChatFormatting,
		floorPrefix: String,
		floorColor: ChatFormatting,
	): Component {
		return styled(title, titleColor, ChatFormatting.BOLD).apply {
			for (floor in 1..7) {
				val floorStats = floors[floor.toString()]
				val sPlusMs = floorStats?.sPlusPbMs ?: 0L
				val bestMs = floorStats?.bestTimeMs ?: 0L
				val completions = floorStats?.completions ?: 0
				val time = when {
					sPlusMs > 0L -> styled(formatTime(sPlusMs, 2), ChatFormatting.GREEN)
					bestMs > 0L -> label(formatTime(bestMs, 2))
					else -> styled("None", ChatFormatting.DARK_GRAY)
				}
				// Reset the bold title style so the floor lines render in their own plain colours.
				append(Component.literal("\n").withStyle { it.withBold(false) })
				append(styled("$floorPrefix$floor: ", floorColor).withStyle { it.withBold(false) })
				append(time.withStyle { it.withBold(false) })
				append(
					styled(" (", ChatFormatting.DARK_GRAY)
						.append(styled(completions.toString(), ChatFormatting.AQUA))
						.append(styled(")", ChatFormatting.DARK_GRAY))
						.withStyle { it.withBold(false) },
				)
			}
		}
	}

	private fun buildArmorLine(armor: List<BackendDungeonArmorPiece>): MutableComponent {
		return label("Armor: ").apply {
			armor.take(4).forEachIndexed { index, piece ->
				val slotLabel = when (piece.slot.lowercase(Locale.ROOT)) {
					"helmet" -> "⛑"
					"chestplate" -> "🛡"
					"leggings" -> "👖"
					"boots" -> "👢"
					else -> piece.slot.ifBlank { "?" }
				}
				// Item names and lore come from Hypixel with their own legacy colour codes, so they stay literal.
				val hoverText = (if (piece.displayName.isBlank()) styled("Empty Slot", ChatFormatting.DARK_GRAY) else Component.literal(piece.displayName)).apply {
					piece.lore.forEach { loreLine -> append(Component.literal("\n$loreLine")) }
				}
				append(hover(Component.literal(slotLabel), hoverText))
				if (index < armor.take(4).lastIndex) append(separator())
			}
			append(Component.literal("\n"))
		}
	}

	private fun buildMissingItemsLine(missing: List<BackendDungeonMissingItem>): MutableComponent {
		return label("Missing: ").apply {
			missing.forEachIndexed { index, item ->
				append(hover(
					styled("✖ ${item.shortName.ifBlank { item.name }}", ChatFormatting.RED),
					styled("Missing ${item.name.ifBlank { item.shortName }}", ChatFormatting.RED),
				))
				if (index < missing.lastIndex) append(separator())
			}
			append(Component.literal("\n"))
		}
	}

	private fun styled(text: String, vararg formats: ChatFormatting): MutableComponent = Component.literal(text).withStyle(*formats)

	private fun label(text: String): MutableComponent = styled(text, ChatFormatting.GRAY)

	private fun separator(): MutableComponent = styled(" | ", ChatFormatting.DARK_GRAY)

	private fun hover(text: MutableComponent, hoverText: Component): MutableComponent {
		return text.withStyle { it.withHoverEvent(HoverEvent.ShowText(hoverText)) }
	}

	private fun sendCommand(client: Minecraft, command: String, forceDelay: Boolean = false): Boolean {
		val networkHandler = client.player?.connection ?: return false
		val now = System.currentTimeMillis()
		if (now - lastCommandSentAt < COMMAND_GAP_MS) {
			if (!forceDelay) {
				return false
			}
			val delay = COMMAND_GAP_MS - (now - lastCommandSentAt) + 100L
			executor.execute {
				Thread.sleep(delay)
				client.execute {
					sendCommand(client, command, forceDelay = false)
				}
			}
			return true
		}
		networkHandler.sendCommand(command)
		lastCommandSentAt = now
		return true
	}

	private fun normalize(raw: String): String {
		return ChatFormatting.stripFormatting(raw).orEmpty()
			.replace('\r', ' ')
			.replace('\n', ' ')
			.replace(WHITESPACE_PATTERN, " ")
			.trim()
	}

	private fun cleanPlayerName(raw: String): String {
		var current = normalize(raw)
		while (current.startsWith("[")) {
			val closing = current.indexOf(']')
			if (closing <= 0) break
			current = current.substring(closing + 1).trimStart()
		}
		return USERNAME_PATTERN.findAll(current).lastOrNull()?.value ?: current.trim()
	}

	private fun localPlayerName(): String = Minecraft.getInstance().user.name

	private fun formatNumber(value: Long): String = formatNumber(value.toDouble())

	private fun formatNumber(value: Int): String = formatNumber(value.toDouble())

	private fun formatNumber(value: Double): String {
		val abs = kotlin.math.abs(value)
		return when {
			abs >= 1_000_000_000.0 -> "%.2fB".format(Locale.US, value / 1_000_000_000.0)
			abs >= 1_000_000.0 -> "%.2fM".format(Locale.US, value / 1_000_000.0)
			abs >= 1_000.0 -> "%.2fK".format(Locale.US, value / 1_000.0)
			else -> "%.0f".format(Locale.US, value)
		}
	}

	private fun formatFixed(value: Double, decimals: Int = 2): String {
		return "%.${decimals}f".format(Locale.US, value)
	}

	private fun formatTime(ms: Long, decimalPlaces: Int = 2): String {
		if (ms <= 0L) return "0s"
		var remaining = ms
		val hours = (remaining / 3_600_000L).toInt()
		remaining -= hours * 3_600_000L
		val minutes = (remaining / 60_000L).toInt()
		remaining -= minutes * 60_000L
		return buildString {
			if (hours > 0) append(hours).append("h ")
			if (minutes > 0) append(minutes).append("m ")
			append(formatFixed(remaining / 1000.0, decimalPlaces)).append("s")
		}
	}

	private data class ClassDisplay(val key: String, val displayName: String, val color: ChatFormatting)

	private val PARTY_FINDER_JOIN_PATTERN = Regex("^Party Finder > (?:\\[[^]]{1,7}])? ?([A-Za-z0-9_]{3,16}) joined the dungeon group! \\(.*\\)$")
	private val USERNAME_PATTERN = Regex("[A-Za-z0-9_]{3,16}")
	private val WHITESPACE_PATTERN = Regex("\\s+")
	private const val COMMAND_GAP_MS = 1_250L
	private const val FEATURE_NAME = "Dungeon AutoKick"
	private const val CATA_FEATURE = "Cata"
	private val LOGGER = LoggerFactory.getLogger("xclipsen_dungeon_autokick")
}
