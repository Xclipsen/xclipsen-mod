package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.DungeonAutoKickFeature
import de.xclipsen.ircbridge.MortDoorBarrierFeature
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection

/** Settings of the Dungeon category modules migrated to the declarative model. */
internal object DungeonSettings {
	/** One Dungeon AutoKick floor choice; [floor] is the stored floor number, [master] the Master Mode flag. */
	private class FloorOption(val master: Boolean, val floor: String) {
		val label: String = (if (master) "M" else "F") + floor
	}

	private val FLOOR_OPTIONS: List<FloorOption> =
		listOf(false, true).flatMap { master -> (1..7).map { FloorOption(master, it.toString()) } }

	private val DOOR_MODES: List<Int> = (0 until MortDoorBarrierFeature.modeCount).toList()

	/** The stored floor as an option, found without allocating; a floor outside F1..M7 shows as the first option. */
	private fun floorOf(config: BridgeConfig): FloorOption {
		for (option in FLOOR_OPTIONS) if (option.master == config.dungeonAutoKickMasterMode && option.floor == config.dungeonAutoKickFloor) return option
		return FLOOR_OPTIONS.first()
	}

	/** Like the classic ClickGUI's `text.trim().toIntOrNull()`. */
	private fun parseTrimmedInt(raw: String): Long? = raw.trim().toIntOrNull()?.toLong()

	private val m5 = moduleSettings(ConfigSection.M5) {
		group {
			toggle("Livid Finder", { it.m5LividFinderEnabled }, { config, value -> config.m5LividFinderEnabled = value })
			toggle("Tracer", { it.m5TracerEnabled }, { config, value -> config.m5TracerEnabled = value })
			toggle("Ice Spray Timer", { it.m5IceSprayTimerEnabled }, { config, value -> config.m5IceSprayTimerEnabled = value })
			toggle("Rag Axe Alert", { it.m5RagAxeAlertEnabled }, { config, value -> config.m5RagAxeAlertEnabled = value })
		}
	}

	private val dungeonAutoKick = moduleSettings(ConfigSection.DUNGEON_AUTOKICK) {
		group("Kick") {
			toggle("Stats Display", { it.dungeonAutoKickStatsDisplayEnabled }, { config, value -> config.dungeonAutoKickStatsDisplayEnabled = value })
			toggle("Send Kick Line", { it.dungeonAutoKickSendKickLineEnabled }, { config, value -> config.dungeonAutoKickSendKickLineEnabled = value })
			toggle("Auto Kick", { it.dungeonAutoKickAutoKickEnabled }, { config, value -> config.dungeonAutoKickAutoKickEnabled = value })
			toggle("Kick API Off", { it.dungeonAutoKickApiOffKickEnabled }, { config, value -> config.dungeonAutoKickApiOffKickEnabled = value })
			toggle("Inform Kicked", { it.dungeonAutoKickInformKickedEnabled }, { config, value -> config.dungeonAutoKickInformKickedEnabled = value })
			toggle("Kick Cache", { it.dungeonAutoKickCacheEnabled }, { config, value -> config.dungeonAutoKickCacheEnabled = value })
			button("Clear Cache") { context ->
				DungeonAutoKickFeature.clearKickCache()
				context.showStatus("Dungeon AutoKick cache cleared.")
			}
		}
		group("Limits") {
			dropdown(
				"Floor",
				FLOOR_OPTIONS,
				FloorOption::label,
				::floorOf,
				{ config, option ->
					config.dungeonAutoKickMasterMode = option.master
					config.dungeonAutoKickFloor = option.floor
				},
			)
			number(
				"Max S+ PB (s)", 60L, 900L,
				{ it.dungeonAutoKickMaxPbSeconds.toLong() }, { config, value -> config.dungeonAutoKickMaxPbSeconds = value.toInt() },
				placeholder = "400",
				invalidMessage = "Dungeon AutoKick PB must be seconds or m:ss.",
				rangeMessage = "Dungeon AutoKick PB must be between 60 and 900 seconds.",
				parse = { raw -> parseDurationSeconds(raw)?.toLong() },
				description = "Seconds, or minutes and seconds as m:ss.",
			)
			number(
				"Min Secrets (k)", 0L, 200L,
				{ it.dungeonAutoKickMinSecretsThousands.toLong() }, { config, value -> config.dungeonAutoKickMinSecretsThousands = value.toInt() },
				placeholder = "0",
				invalidMessage = "Dungeon AutoKick secrets must be a number.",
				rangeMessage = "Dungeon AutoKick secrets must be between 0 and 200k.",
				parse = ::parseTrimmedInt,
			)
			number(
				"Min MP", 0L, 2_500L,
				{ it.dungeonAutoKickMinMagicalPower.toLong() }, { config, value -> config.dungeonAutoKickMinMagicalPower = value.toInt() },
				placeholder = "1300",
				invalidMessage = "Dungeon AutoKick MP must be a number.",
				rangeMessage = "Dungeon AutoKick MP must be between 0 and 2500.",
				parse = ::parseTrimmedInt,
			)
		}
		group("Party Finder") {
			toggle("PF GUI Stats", { it.partyFinderGuiStatsEnabled }, { config, value -> config.partyFinderGuiStatsEnabled = value })
			toggle("PF Highlights", { it.partyFinderHighlightsEnabled }, { config, value -> config.partyFinderHighlightsEnabled = value })
			toggle("PF Member Count", { it.partyFinderMemberCountEnabled }, { config, value -> config.partyFinderMemberCountEnabled = value })
			toggle("PF Right Click", { it.partyFinderRightClickEnabled }, { config, value -> config.partyFinderRightClickEnabled = value })
		}
	}

	private val door = moduleSettings(ConfigSection.DOOR) {
		group {
			toggle("Mort Door Barrier", { it.dungeonDoorEnabled }, { config, value -> config.dungeonDoorEnabled = value })
			toggle("Debug", { it.dungeonDoorDebugEnabled }, { config, value -> config.dungeonDoorDebugEnabled = value })
			dropdown(
				"Mode",
				DOOR_MODES,
				MortDoorBarrierFeature::displayName,
				{ it.dungeonDoorMode.coerceIn(0, MortDoorBarrierFeature.modeCount - 1) },
				{ config, value -> config.dungeonDoorMode = value },
			)
		}
		normalize { config -> config.dungeonDoorMode = config.dungeonDoorMode.coerceIn(0, MortDoorBarrierFeature.modeCount - 1) }
	}

	private val redVignette = moduleSettings(ConfigSection.RED_VIGNETTE) {
		group {
			toggle("Fix Red Vignette", { it.dungeonRedVignetteEnabled }, { config, value -> config.dungeonRedVignetteEnabled = value })
		}
	}

	val modules: List<ModuleSettings> = listOf(m5, dungeonAutoKick, door, redVignette)
}
