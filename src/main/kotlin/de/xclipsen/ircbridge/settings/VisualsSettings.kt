package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.ClientTimeChanger
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.CustomCrosshairFeature
import de.xclipsen.ircbridge.MobModelCatalog
import de.xclipsen.ircbridge.MobModelVariantCatalog
import de.xclipsen.ircbridge.XclipsenWaypointType
import de.xclipsen.ircbridge.spotify.SpotifyLyricsOptions
import java.util.Locale

/** Settings of the Visuals category modules. */
internal object VisualsSettings {
	/** The classic ClickGUI's crosshair cell size; narrower detail columns shrink it. */
	private const val CROSSHAIR_CELL_SIZE = 18
	private const val DEFAULT_MOB = "minecraft:zombie"
	private const val MIN_MOB_SCALE = 0.25
	private const val MAX_MOB_SCALE = 4.0
	private const val MOB_SCALE_STEP = 0.05

	private val TIME_MODES: List<Int> = (0 until ClientTimeChanger.modeCount).toList()

	// The decoded crosshair pattern, so the grid reads its cells without decoding the string per cell and frame.
	private var decodedPattern: String? = null
	private var decodedCells = BooleanArray(0)

	private fun crosshairCells(config: BridgeConfig): BooleanArray {
		val pattern = config.customCrosshairPattern
		if (pattern !== decodedPattern) {
			decodedPattern = pattern
			decodedCells = CustomCrosshairFeature.decode(pattern)
		}
		return decodedCells
	}

	/** Turn time ranges (ms) of the etherwarp look, fastest first; [CUSTOM] stands for any other range. */
	private enum class TurnSpeed(val title: String, val minMs: Int, val maxMs: Int) {
		VERY_FAST("Very fast", 50, 90),
		FAST("Fast", 90, 150),
		NORMAL("Normal", 150, 250),
		RELAXED("Relaxed", 250, 400),
		CUSTOM("Custom", -1, -1),
		;

		val label: String = if (minMs < 0) title else "$title · $minMs-$maxMs ms"

		companion object {
			val PRESETS: List<TurnSpeed> = entries.filter { it != CUSTOM }

			fun of(config: BridgeConfig): TurnSpeed =
				PRESETS.firstOrNull { it.minMs == config.waypointEtherwarpLookMinMs && it.maxMs == config.waypointEtherwarpLookMaxMs } ?: CUSTOM
		}
	}

	private const val TICK_MS = 50

	private fun clickDelayText(ticks: Int): String = when (ticks) {
		0 -> "None"
		1 -> "1 tick · $TICK_MS ms"
		else -> "$ticks ticks · ${ticks * TICK_MS} ms"
	}

	private fun chainPauseText(ticks: Int): String =
		if (ticks == 0) "0-1 tick" else "$ticks-${ticks + 1} ticks"

	private fun blocksText(value: Double): String = if (value % 1.0 == 0.0) "${value.toInt()} blocks" else String.format(Locale.ROOT, "%.1f blocks", value)

	private val waypoints = moduleSettings(ConfigSection.WAYPOINTS) {
		group("General") {
			button("Open editor", description = "Groups, ordered routes, etherwarp waypoints, the map, imports and exports.") { context ->
				context.saveAndOpen { parent -> context.mod.openWaypointEditorScreen(parent) }
			}
			dropdown(
				"Default Type",
				XclipsenWaypointType.entries,
				XclipsenWaypointType::displayName,
				{ XclipsenWaypointType.from(it.waypointDefaultType) },
				{ config, value -> config.waypointDefaultType = value.serializedName },
				description = "The waypoint type of new groups.",
			)
			toggle(
				"Chat Waypoints",
				{ it.waypointChatEnabled },
				{ config, value -> config.waypointChatEnabled = value },
				description = "Offer a waypoint when coordinates are posted in chat.",
			)
		}
		group("Routes") {
			toggle(
				"Allow Skipping",
				{ it.waypointAllowSkipping },
				{ config, value -> config.waypointAllowSkipping = value },
				description = "Reaching a later waypoint moves the route there, skipping the ones in between.",
			)
			toggle(
				"Allow Backwards",
				{ it.waypointAllowGoingBackwards },
				{ config, value -> config.waypointAllowGoingBackwards = value },
				description = "Reaching an earlier waypoint moves the route back to it.",
			)
			slider(
				"Reach Radius", 1.0, 10.0, 0.5,
				{ it.waypointActivationRadius.toDouble() }, { config, value -> config.waypointActivationRadius = value.toFloat() },
				format = ::blocksText,
				description = "How close you must get for a route waypoint to count as reached.",
			)
			toggle(
				"Show Line",
				{ it.waypointRenderLine },
				{ config, value -> config.waypointRenderLine = value },
				description = "Draw a line from your crosshair to the next waypoint of each ordered route.",
			)
			color("Line Color", { it.waypointLineColorHex }, { config, value -> config.waypointLineColorHex = value }, visibleWhen = { it.waypointRenderLine })
			slider(
				"Line Opacity", 0.0, 1.0, 0.05,
				{ it.waypointLineAlpha.toDouble() }, { config, value -> config.waypointLineAlpha = value.toFloat() },
				visibleWhen = { it.waypointRenderLine },
			)
			slider(
				"Line Width", 1.0, 15.0, 0.5,
				{ it.waypointLineWidth.toDouble() }, { config, value -> config.waypointLineWidth = value.toFloat() },
				format = { String.format(Locale.ROOT, "%.1f", it) },
				visibleWhen = { it.waypointRenderLine },
			)
		}
		group("Etherwarp") {
			toggle(
				"Etherwarp Assist",
				{ it.waypointEtherwarpEnabled },
				{ config, value -> config.waypointEtherwarpEnabled = value },
				description = "The Etherwarp waypoint keybind in Profiles looks at the next etherwarp waypoint, sneaks and warps there.",
			)
			val assist: (BridgeConfig) -> Boolean = { it.waypointEtherwarpEnabled }
			color("Waypoint Color", { it.waypointEtherwarpColorHex }, { config, value -> config.waypointEtherwarpColorHex = value }, visibleWhen = assist)
			dropdown(
				"Turn Speed",
				TurnSpeed.PRESETS,
				TurnSpeed::label,
				{ TurnSpeed.of(it) },
				{ config, value ->
					config.waypointEtherwarpLookMinMs = value.minMs
					config.waypointEtherwarpLookMaxMs = value.maxMs
				},
				description = "How fast the camera turns to the waypoint. Each warp picks a random time in the range.",
				visibleWhen = assist,
			)
			intSlider(
				"Fastest Turn", BridgeConfigManager.ETHERWARP_LOOK_MIN_MS, BridgeConfigManager.ETHERWARP_LOOK_MAX_MS, 10,
				{ it.waypointEtherwarpLookMinMs },
				{ config, value ->
					config.waypointEtherwarpLookMinMs = value
					if (config.waypointEtherwarpLookMaxMs < value) config.waypointEtherwarpLookMaxMs = value
				},
				{ "$it ms" },
				visibleWhen = assist,
			)
			intSlider(
				"Slowest Turn", BridgeConfigManager.ETHERWARP_LOOK_MIN_MS, BridgeConfigManager.ETHERWARP_LOOK_MAX_MS, 10,
				{ it.waypointEtherwarpLookMaxMs },
				{ config, value ->
					config.waypointEtherwarpLookMaxMs = value
					if (config.waypointEtherwarpLookMinMs > value) config.waypointEtherwarpLookMinMs = value
				},
				{ "$it ms" },
				visibleWhen = assist,
			)
			toggle(
				"Overshoot",
				{ it.waypointEtherwarpOvershoot },
				{ config, value -> config.waypointEtherwarpOvershoot = value },
				description = "Now and then the camera swings slightly past the target and corrects, like a real flick. Off is a little faster.",
				visibleWhen = assist,
			)
			intSlider(
				"Wait Before Click", 0, BridgeConfigManager.ETHERWARP_CLICK_DELAY_MAX_TICKS, 1,
				{ it.waypointEtherwarpClickDelayTicks }, { config, value -> config.waypointEtherwarpClickDelayTicks = value },
				::clickDelayText,
				visibleWhen = assist,
			)
			toggle(
				"Switch Slot Back",
				{ it.waypointEtherwarpRestoreSlot },
				{ config, value -> config.waypointEtherwarpRestoreSlot = value },
				description = "After the warp, switch back to the item you held before.",
				visibleWhen = assist,
			)
			toggle(
				"Keep Held Keys",
				{ it.waypointEtherwarpKeepHeldKeys },
				{ config, value -> config.waypointEtherwarpKeepHeldKeys = value },
				description = "Keys you hold (left click, sneak) stay pressed during the warp instead of being let go. Right click stays " +
					"blocked so it cannot warp early or twice.",
				visibleWhen = assist,
			)
			toggle(
				"Look Back After",
				{ it.waypointEtherwarpLookBack },
				{ config, value -> config.waypointEtherwarpLookBack = value },
				description = "After the warp, turn the camera back to where you looked before pressing the key (same turn speed).",
				visibleWhen = assist,
			)
			intSlider(
				"Chain Pause", 0, BridgeConfigManager.ETHERWARP_CHAIN_PAUSE_MAX_TICKS, 1,
				{ it.waypointEtherwarpChainPauseTicks }, { config, value -> config.waypointEtherwarpChainPauseTicks = value },
				::chainPauseText,
				description = "The pause between two warps of an etherwarp chain.",
				visibleWhen = assist,
			)
			slider(
				"Counts As Reached", 1.0, 10.0, 0.5,
				{ it.waypointEtherwarpReachRadius.toDouble() }, { config, value -> config.waypointEtherwarpReachRadius = value.toFloat() },
				format = ::blocksText,
				description = "How close a warp must land for the etherwarp waypoint to count as reached.",
				visibleWhen = assist,
			)
		}
		normalize { config ->
			config.waypointEtherwarpLookMinMs = config.waypointEtherwarpLookMinMs.coerceIn(BridgeConfigManager.ETHERWARP_LOOK_MIN_MS, BridgeConfigManager.ETHERWARP_LOOK_MAX_MS)
			config.waypointEtherwarpLookMaxMs = config.waypointEtherwarpLookMaxMs.coerceIn(config.waypointEtherwarpLookMinMs, BridgeConfigManager.ETHERWARP_LOOK_MAX_MS)
		}
	}

	private val customEsp = moduleSettings(ConfigSection.CUSTOM_ESP) {
		group {
			button("Open editor", description = "The ESP rules: targets, islands, colours and sounds.") { context ->
				context.saveAndOpen { parent -> context.mod.openEspEditorScreen(parent) }
			}
		}
	}

	private val soundManager = moduleSettings(ConfigSection.SOUND_MANAGER) {
		group {
			button("Open editor", description = "Every sound of the game with its level, the ones you just heard and the ones you changed.") { context ->
				context.saveAndOpen { parent -> context.mod.openSoundManagerScreen(parent) }
			}
		}
	}

	private val particleManager = moduleSettings(ConfigSection.PARTICLE_MANAGER) {
		group {
			button("Open editor", description = "Every particle of the game with its amount, the ones you just saw and the ones you changed.") { context ->
				context.saveAndOpen { parent -> context.mod.openParticleManagerScreen(parent) }
			}
		}
	}

	private val crosshair = moduleSettings(ConfigSection.CROSSHAIR) {
		group {
			toggle("Custom Crosshair", { it.customCrosshairShowInFirstPerson }, { config, value -> config.customCrosshairShowInFirstPerson = value })
			toggle("Visible In F5", { it.customCrosshairVisibleInF5 }, { config, value -> config.customCrosshairVisibleInF5 = value })
			button("Reset Grid") { context -> context.config.customCrosshairPattern = CustomCrosshairFeature.resetPattern() }
			cellGrid(
				"Crosshair Grid",
				CustomCrosshairFeature.GRID_SIZE,
				CROSSHAIR_CELL_SIZE,
				{ null },
				{ config, index -> crosshairCells(config).getOrElse(index) { false } },
				{ config, index ->
					config.customCrosshairPattern = CustomCrosshairFeature.toggleCell(
						config.customCrosshairPattern,
						index / CustomCrosshairFeature.GRID_SIZE,
						index % CustomCrosshairFeature.GRID_SIZE,
					)
				},
				description = "Click cells to draw the crosshair.",
			)
		}
		normalize { config -> config.customCrosshairPattern = CustomCrosshairFeature.normalizePattern(config.customCrosshairPattern) }
	}

	private val inventoryPreview = moduleSettings(ConfigSection.INVENTORY_PREVIEW) {
		group {
			toggle("Show Armor", { it.inventoryPreviewShowArmor }, { config, value -> config.inventoryPreviewShowArmor = value })
		}
	}

	private val mobModel = moduleSettings(ConfigSection.MOB_MODEL) {
		group {
			searchList(
				"Mob Model",
				{ MobModelCatalog.ids() },
				MobModelCatalog::displayName,
				{ entityId, query -> entityId.contains(query) || MobModelCatalog.displayName(entityId).lowercase(Locale.ROOT).contains(query) },
				{ it.mobModelEntityType },
				{ config, entityId ->
					config.mobModelEntityType = entityId
					// A variant of the previous mob does not fit the new one.
					if (MobModelVariantCatalog.validate(entityId, config.mobModelVariant) != null) config.mobModelVariant = ""
				},
				searchHint = "Search mobs...",
			)
			searchList(
				"Variant",
				{ config -> MobModelCatalog.normalize(config.mobModelEntityType)?.let(MobModelVariantCatalog::options).orEmpty() },
				{ variant -> if (variant == MobModelVariantCatalog.DEFAULT_OPTION) "Default" else variant },
				{ variant, query -> variant.contains(query) },
				{ it.mobModelVariant.ifBlank { MobModelVariantCatalog.DEFAULT_OPTION } },
				{ config, variant -> config.mobModelVariant = if (variant == MobModelVariantCatalog.DEFAULT_OPTION) "" else variant },
				searchHint = "Search variants...",
				emptyMessage = "This mob has no configurable variants.",
			)
			toggle("Baby Variant", { it.mobModelBaby }, { config, value -> config.mobModelBaby = value })
			toggle("Show Armor", { it.mobModelShowArmor }, { config, value -> config.mobModelShowArmor = value })
			toggle("Show Held Items", { it.mobModelShowHeldItems }, { config, value -> config.mobModelShowHeldItems = value })
			slider(
				"Scale", MIN_MOB_SCALE, MAX_MOB_SCALE, MOB_SCALE_STEP,
				{ it.mobModelScale.toDouble() }, { config, value -> config.mobModelScale = value.toFloat() },
			)
		}
		normalize { config ->
			// Only list picks reach the working copy; an unknown stored mob falls back to the zombie, an unfitting variant to the default.
			val entityId = MobModelCatalog.normalize(config.mobModelEntityType)
			config.mobModelEntityType = entityId?.takeIf { MobModelCatalog.resolve(it) != null } ?: DEFAULT_MOB
			config.mobModelVariant = MobModelVariantCatalog.normalize(config.mobModelVariant)
			if (MobModelVariantCatalog.validate(config.mobModelEntityType, config.mobModelVariant) != null) config.mobModelVariant = ""
			config.mobModelScale = config.mobModelScale.coerceIn(MIN_MOB_SCALE.toFloat(), MAX_MOB_SCALE.toFloat())
		}
	}

	private val timeChanger = moduleSettings(ConfigSection.TIME_CHANGER) {
		group {
			dropdown(
				"Time",
				TIME_MODES,
				ClientTimeChanger::displayName,
				{ it.timeChangerMode.coerceIn(0, ClientTimeChanger.modeCount - 1) },
				{ config, value -> config.timeChangerMode = value },
			)
		}
		normalize { config -> config.timeChangerMode = config.timeChangerMode.coerceIn(0, ClientTimeChanger.modeCount - 1) }
	}

	private val spotifyLyrics = moduleSettings(ConfigSection.SPOTIFY_LYRICS) {
		group {
			intSlider(
				"Lyrics Offset", SpotifyLyricsOptions.MIN_OFFSET_MS, SpotifyLyricsOptions.MAX_OFFSET_MS, SpotifyLyricsOptions.OFFSET_STEP_MS,
				{ it.spotifyLyricsOffsetMs }, { config, value -> config.spotifyLyricsOffsetMs = value },
				SpotifyLyricsOptions::offsetText,
				description = "Moves the lyrics against the music: positive shows each line earlier, negative later.",
			)
			dropdown(
				"Visible Lines",
				SpotifyLyricsOptions.VISIBLE_LINE_CHOICES,
				{ "$it lines" },
				{ SpotifyLyricsOptions.normalizeVisibleLines(it.spotifyLyricsVisibleLines) },
				{ config, value -> config.spotifyLyricsVisibleLines = value },
				description = "How many lyric lines the card shows around the one being sung.",
			)
			toggle(
				"Show Cover",
				{ it.spotifyLyricsShowCover },
				{ config, value -> config.spotifyLyricsShowCover = value },
				description = "Shows the album cover beside the title.",
			)
		}
	}

	val modules: List<ModuleSettings> = listOf(timeChanger, waypoints, customEsp, mobModel, crosshair, inventoryPreview, spotifyLyrics, soundManager, particleManager)
}
