package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.AutoSetSpawnFeature
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.FarmingKeySlot
import de.xclipsen.ircbridge.MousematFarmingKeybinds
import de.xclipsen.ircbridge.PestTimerFeature
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Settings of the Garden category modules migrated to the declarative model. */
internal object GardenSettings {
	/** The classic ClickGUI's plot cell size; narrower detail columns shrink it. */
	private const val PLOT_CELL_SIZE = 22
	/** A stored or current height that is not there, for [heightStateKey]; outside every Y level. */
	private const val NO_HEIGHT = Int.MIN_VALUE

	private val autoLock: ConfigCondition = { it.mousematAutoLockEnabled }
	private val farmingKeybinds: ConfigCondition = { it.mousematFarmingKeybindsEnabled }
	private val customCooldown: ConfigCondition = { it.pestTimerCustomCooldownEnabled }

	private val pestTimer = moduleSettings(ConfigSection.PEST_TIMER) {
		group("Timer") {
			intSlider(
				"Warn Before (s)", PestTimerFeature.MIN_WARN_SECONDS, PestTimerFeature.MAX_WARN_SECONDS, 1,
				{ it.pestTimerWarnSeconds }, { config, value -> config.pestTimerWarnSeconds = value },
			)
			toggle("Custom Cooldown", { it.pestTimerCustomCooldownEnabled }, { config, value -> config.pestTimerCustomCooldownEnabled = value })
			toggle(
				"Finnegan Perk (-60s)",
				{ it.pestTimerFinneganEnabled },
				{ config, value ->
					config.pestTimerFinneganEnabled = value
					config.pestTimerCustomCooldownSeconds = PestTimerFeature.cooldownAfterFinneganToggle(config.pestTimerCustomCooldownSeconds, value)
				},
				enabledWhen = customCooldown,
			)
			intSlider(
				"Cooldown (s)", PestTimerFeature.SLIDER_MIN_SECONDS, PestTimerFeature.SLIDER_MAX_SECONDS, PestTimerFeature.COOLDOWN_STEP_SECONDS,
				{ it.pestTimerCustomCooldownSeconds },
				{ config, value -> config.pestTimerCustomCooldownSeconds = PestTimerFeature.normalizeCooldownSeconds(value, config.pestTimerFinneganEnabled) },
				enabledWhen = customCooldown,
			)
			toggle("Repeat Until Loadouts", { it.pestTimerRepeatUntilLoadout }, { config, value -> config.pestTimerRepeatUntilLoadout = value })
			toggle("Show HUD", { it.pestTimerHudEnabled }, { config, value -> config.pestTimerHudEnabled = value })
		}
		group("Alerts") {
			toggle("Title Alerts", { it.pestTimerTitleEnabled }, { config, value -> config.pestTimerTitleEnabled = value })
			toggle("Spawn Alert", { it.pestTimerSpawnAlertEnabled }, { config, value -> config.pestTimerSpawnAlertEnabled = value })
			sound(
				"Sound",
				{ it.pestTimerSoundId }, { config, value -> config.pestTimerSoundId = value },
				{ it.pestTimerSoundVolume }, { config, value -> config.pestTimerSoundVolume = value },
				{ it.pestTimerSoundPitch }, { config, value -> config.pestTimerSoundPitch = value },
			)
			button("Test Sound") { context ->
				PestTimerFeature.playPreview(context.config)
				context.showStatus("Played the pest timer sound.")
			}
		}
	}

	private val visitorHelper = moduleSettings(ConfigSection.VISITOR_HELPER) {
		group("Markers") {
			toggle("ESP", { it.visitorHelperEspEnabled }, { config, value -> config.visitorHelperEspEnabled = value })
			toggle("Tracer", { it.visitorHelperTracerEnabled }, { config, value -> config.visitorHelperTracerEnabled = value })
			toggle(
				"Only Nearest Tracer",
				{ it.visitorHelperNearestTracerOnly },
				{ config, value -> config.visitorHelperNearestTracerOnly = value },
				enabledWhen = { it.visitorHelperTracerEnabled },
			)
		}
		group("Logbook") {
			toggle("Logbook Checkmarks", { it.visitorHelperLogbookChecksEnabled }, { config, value -> config.visitorHelperLogbookChecksEnabled = value })
			toggle("Include Unread Visitors", { it.visitorHelperIncludeUnknown }, { config, value -> config.visitorHelperIncludeUnknown = value })
		}
	}

	private val mousemat = moduleSettings(ConfigSection.MOUSEMAT) {
		group("Lock") {
			toggle("Auto Lock", { it.mousematAutoLockEnabled }, { config, value -> config.mousematAutoLockEnabled = value })
			toggle("Unlock on Hotbar Change", { it.mousematUnlockOnHotbarChange }, { config, value -> config.mousematUnlockOnHotbarChange = value }, enabledWhen = autoLock)
		}
		group("Keybinds") {
			toggle("Farming Keybinds", { it.mousematFarmingKeybindsEnabled }, { config, value -> config.mousematFarmingKeybindsEnabled = value })
			toggle(
				"Include Mousemat",
				{ it.mousematFarmingKeybindsIncludeMousemat },
				{ config, value -> config.mousematFarmingKeybindsIncludeMousemat = value },
				enabledWhen = farmingKeybinds,
			)
			toggle(
				"Include Sun's Grasp",
				{ it.mousematFarmingKeybindsIncludeSunsGrasp },
				{ config, value -> config.mousematFarmingKeybindsIncludeSunsGrasp = value },
				enabledWhen = farmingKeybinds,
			)
			toggle(
				"Exclude Barn",
				{ it.mousematFarmingKeybindsExcludeBarn },
				{ config, value -> config.mousematFarmingKeybindsExcludeBarn = value },
				enabledWhen = farmingKeybinds,
			)
		}
		group("Keys") {
			for (slot in FarmingKeySlot.entries) {
				keybind(
					slot.label,
					{ slot.get(it).orEmpty() },
					{ config, value -> slot.set(config, value) },
					MousematFarmingKeybinds::keyDisplayName,
					MousematFarmingKeybinds::bindableKeyName,
					MousematFarmingKeybinds.UNBOUND_KEY,
					enabledWhen = farmingKeybinds,
				)
			}
		}
		normalize { config ->
			for (slot in FarmingKeySlot.entries) slot.set(config, MousematFarmingKeybinds.normalizeKeyName(slot.get(config), slot.defaultKey))
		}
	}

	private val autoSetSpawn = moduleSettings(ConfigSection.AUTO_SET_SPAWN) {
		group("Plots") {
			cellGrid(
				"Allowed Plots",
				AutoSetSpawnFeature.PLOT_GRID_SIZE,
				PLOT_CELL_SIZE,
				{ index -> plotIdAt(index).let { if (it == AutoSetSpawnFeature.BARN_PLOT_ID) "B" else it.toString() } },
				{ config, index -> plotIdAt(index) in config.autoSetSpawnPlots },
				{ config, index ->
					val plotId = plotIdAt(index)
					if (!config.autoSetSpawnPlots.remove(plotId)) config.autoSetSpawnPlots.add(plotId)
					config.autoSetSpawnPlots = AutoSetSpawnFeature.normalizePlots(config.autoSetSpawnPlots)
				},
				markedCell = AutoSetSpawnFeature::currentPlotCell,
				hintKey = { it.autoSetSpawnPlots.size.toLong() },
				hint = { config -> if (config.autoSetSpawnPlots.isEmpty()) "none = all" else "${config.autoSetSpawnPlots.size} picked" },
				description = "The spawn is only set in the picked plots (B = Barn); none picked allows all. The outlined plot is the one you stand in.",
			)
		}
		group("Heights") {
			for (index in 0 until AutoSetSpawnFeature.MAX_HEIGHTS) {
				actionValue(
					"Height ${index + 1}",
					{ config -> heightStateKey(config, index) },
					{ config ->
						val height = config.autoSetSpawnHeights.getOrNull(index)
						val current = AutoSetSpawnFeature.currentHeight()
						when {
							height != null -> "Y $height"
							current != null -> "Off (click: Y $current)"
							else -> "Off"
						}
					},
					{ config -> index < config.autoSetSpawnHeights.size },
					description = "Click an unset height to take your current Y level; click a set one to clear it.",
				) { context ->
					// A height is picked by standing at it: clicking an empty row takes your Y level, clicking a set row clears it.
					val heights = context.config.autoSetSpawnHeights
					if (index < heights.size) heights.removeAt(index) else AutoSetSpawnFeature.currentHeight()?.let(heights::add)
					context.config.autoSetSpawnHeights = AutoSetSpawnFeature.normalizeHeights(heights)
				}
			}
		}
	}

	val modules: List<ModuleSettings> = listOf(pestTimer, visitorHelper, mousemat, autoSetSpawn)

	private fun plotIdAt(index: Int): Int =
		AutoSetSpawnFeature.plotIdAtCell(index / AutoSetSpawnFeature.PLOT_GRID_SIZE, index % AutoSetSpawnFeature.PLOT_GRID_SIZE)

	/** The stored height at [index] and the current Y level in one key, so the row text is formatted only when either changes. */
	private fun heightStateKey(config: BridgeConfig, index: Int): Long {
		val heights = config.autoSetSpawnHeights
		val stored = if (index < heights.size) heights[index] else NO_HEIGHT
		val current = AutoSetSpawnFeature.currentHeightOr(NO_HEIGHT)
		return (stored.toLong() shl 32) or (current.toLong() and 0xFFFFFFFFL)
	}
}
