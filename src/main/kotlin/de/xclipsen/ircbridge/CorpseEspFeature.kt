package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand

/** Glows the Frozen Corpses of a Glacite Mineshaft; detection and its lifecycle live in [FrozenCorpseDetector]. */
object CorpseEspFeature {
	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		return "enabled=${config.corpseEspModuleEnabled}, inMineshaft=${FrozenCorpseDetector.isInMineshaftArea()}, " +
			"loaded=${FrozenCorpseType.formatCounts(FrozenCorpseDetector.loadedCounts())}, " +
			"seen=${FrozenCorpseType.formatCounts(FrozenCorpseType.countByType(FrozenCorpseDetector.seenCorpses().values))}, " +
			"lapis=${config.corpseEspLapisEnabled}, tungsten=${config.corpseEspTungstenEnabled}, " +
			"umber=${config.corpseEspUmberEnabled}, vanguard=${config.corpseEspVanguardEnabled}"
	}

	fun shouldGlow(entity: Entity): Boolean {
		return matchingCorpseType(entity) != null
	}

	fun colorValue(entity: Entity): Int? {
		return matchingCorpseType(entity)?.colorRgb
	}

	/** Called by the glow hooks for every entity every frame, so it only reads the detector's tick cache. */
	private fun matchingCorpseType(entity: Entity): FrozenCorpseType? {
		if (entity !is ArmorStand) {
			return null
		}
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return null
		if (!config.corpseEspModuleEnabled) {
			return null
		}
		val type = FrozenCorpseDetector.loadedType(entity) ?: return null
		return type.takeIf { isTypeEnabled(config, it) }
	}

	private fun isTypeEnabled(config: BridgeConfig, type: FrozenCorpseType): Boolean {
		return when (type) {
			FrozenCorpseType.LAPIS -> config.corpseEspLapisEnabled
			FrozenCorpseType.TUNGSTEN -> config.corpseEspTungstenEnabled
			FrozenCorpseType.UMBER -> config.corpseEspUmberEnabled
			FrozenCorpseType.VANGUARD -> config.corpseEspVanguardEnabled
		}
	}
}
