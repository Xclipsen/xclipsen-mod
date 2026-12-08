package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ClientTimeChanger
import de.xclipsen.ircbridge.CustomCrosshairFeature
import de.xclipsen.ircbridge.MobModelCatalog
import de.xclipsen.ircbridge.MobModelVariantCatalog
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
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

	private val waypoints = moduleSettings(ConfigSection.WAYPOINTS) {
		group {
			button("Open editor", description = "Groups, routes, etherwarp waypoints, imports and options.") { context ->
				context.saveAndOpen { parent -> context.mod.openWaypointEditorScreen(parent) }
			}
		}
	}

	private val customEsp = moduleSettings(ConfigSection.CUSTOM_ESP) {
		group {
			button("Open editor", description = "The ESP rules: targets, islands, colours and sounds.") { context ->
				context.saveAndOpen { parent -> context.mod.openEspEditorScreen(parent) }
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

	val modules: List<ModuleSettings> = listOf(timeChanger, waypoints, customEsp, mobModel, crosshair, inventoryPreview)
}
