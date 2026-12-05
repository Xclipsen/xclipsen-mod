package de.xclipsen.ircbridge

import net.minecraft.world.entity.EntityType
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory
import java.util.Locale
import net.minecraft.world.entity.EntityTypes

object MobModelCatalog {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mob_catalog")

	private val localTypesById: Map<String, EntityType<*>> = linkedMapOf(
		"minecraft:allay" to EntityTypes.ALLAY,
		"minecraft:armadillo" to EntityTypes.ARMADILLO,
		"minecraft:armor_stand" to EntityTypes.ARMOR_STAND,
		"minecraft:axolotl" to EntityTypes.AXOLOTL,
		"minecraft:bat" to EntityTypes.BAT,
		"minecraft:bee" to EntityTypes.BEE,
		"minecraft:blaze" to EntityTypes.BLAZE,
		"minecraft:bogged" to EntityTypes.BOGGED,
		"minecraft:breeze" to EntityTypes.BREEZE,
		"minecraft:camel" to EntityTypes.CAMEL,
		"minecraft:camel_husk" to EntityTypes.CAMEL_HUSK,
		"minecraft:cat" to EntityTypes.CAT,
		"minecraft:cave_spider" to EntityTypes.CAVE_SPIDER,
		"minecraft:chicken" to EntityTypes.CHICKEN,
		"minecraft:cod" to EntityTypes.COD,
		"minecraft:copper_golem" to EntityTypes.COPPER_GOLEM,
		"minecraft:cow" to EntityTypes.COW,
		"minecraft:creaking" to EntityTypes.CREAKING,
		"minecraft:creeper" to EntityTypes.CREEPER,
		"minecraft:dolphin" to EntityTypes.DOLPHIN,
		"minecraft:donkey" to EntityTypes.DONKEY,
		"minecraft:drowned" to EntityTypes.DROWNED,
		"minecraft:elder_guardian" to EntityTypes.ELDER_GUARDIAN,
		"minecraft:ender_dragon" to EntityTypes.ENDER_DRAGON,
		"minecraft:enderman" to EntityTypes.ENDERMAN,
		"minecraft:endermite" to EntityTypes.ENDERMITE,
		"minecraft:evoker" to EntityTypes.EVOKER,
		"minecraft:fox" to EntityTypes.FOX,
		"minecraft:frog" to EntityTypes.FROG,
		"minecraft:ghast" to EntityTypes.GHAST,
		"minecraft:giant" to EntityTypes.GIANT,
		"minecraft:glow_squid" to EntityTypes.GLOW_SQUID,
		"minecraft:goat" to EntityTypes.GOAT,
		"minecraft:guardian" to EntityTypes.GUARDIAN,
		"minecraft:happy_ghast" to EntityTypes.HAPPY_GHAST,
		"minecraft:hoglin" to EntityTypes.HOGLIN,
		"minecraft:horse" to EntityTypes.HORSE,
		"minecraft:husk" to EntityTypes.HUSK,
		"minecraft:illusioner" to EntityTypes.ILLUSIONER,
		"minecraft:iron_golem" to EntityTypes.IRON_GOLEM,
		"minecraft:llama" to EntityTypes.LLAMA,
		"minecraft:magma_cube" to EntityTypes.MAGMA_CUBE,
		"minecraft:mannequin" to EntityTypes.MANNEQUIN,
		"minecraft:mooshroom" to EntityTypes.MOOSHROOM,
		"minecraft:mule" to EntityTypes.MULE,
		"minecraft:nautilus" to EntityTypes.NAUTILUS,
		"minecraft:ocelot" to EntityTypes.OCELOT,
		"minecraft:panda" to EntityTypes.PANDA,
		"minecraft:parched" to EntityTypes.PARCHED,
		"minecraft:parrot" to EntityTypes.PARROT,
		"minecraft:phantom" to EntityTypes.PHANTOM,
		"minecraft:pig" to EntityTypes.PIG,
		"minecraft:piglin" to EntityTypes.PIGLIN,
		"minecraft:piglin_brute" to EntityTypes.PIGLIN_BRUTE,
		"minecraft:pillager" to EntityTypes.PILLAGER,
		"minecraft:polar_bear" to EntityTypes.POLAR_BEAR,
		"minecraft:pufferfish" to EntityTypes.PUFFERFISH,
		"minecraft:rabbit" to EntityTypes.RABBIT,
		"minecraft:ravager" to EntityTypes.RAVAGER,
		"minecraft:salmon" to EntityTypes.SALMON,
		"minecraft:sheep" to EntityTypes.SHEEP,
		"minecraft:shulker" to EntityTypes.SHULKER,
		"minecraft:silverfish" to EntityTypes.SILVERFISH,
		"minecraft:skeleton" to EntityTypes.SKELETON,
		"minecraft:skeleton_horse" to EntityTypes.SKELETON_HORSE,
		"minecraft:slime" to EntityTypes.SLIME,
		"minecraft:sniffer" to EntityTypes.SNIFFER,
		"minecraft:snow_golem" to EntityTypes.SNOW_GOLEM,
		"minecraft:spider" to EntityTypes.SPIDER,
		"minecraft:squid" to EntityTypes.SQUID,
		"minecraft:stray" to EntityTypes.STRAY,
		"minecraft:strider" to EntityTypes.STRIDER,
		"minecraft:tadpole" to EntityTypes.TADPOLE,
		"minecraft:trader_llama" to EntityTypes.TRADER_LLAMA,
		"minecraft:tropical_fish" to EntityTypes.TROPICAL_FISH,
		"minecraft:turtle" to EntityTypes.TURTLE,
		"minecraft:vex" to EntityTypes.VEX,
		"minecraft:villager" to EntityTypes.VILLAGER,
		"minecraft:vindicator" to EntityTypes.VINDICATOR,
		"minecraft:wandering_trader" to EntityTypes.WANDERING_TRADER,
		"minecraft:warden" to EntityTypes.WARDEN,
		"minecraft:witch" to EntityTypes.WITCH,
		"minecraft:wither" to EntityTypes.WITHER,
		"minecraft:wither_skeleton" to EntityTypes.WITHER_SKELETON,
		"minecraft:wolf" to EntityTypes.WOLF,
		"minecraft:zoglin" to EntityTypes.ZOGLIN,
		"minecraft:zombie" to EntityTypes.ZOMBIE,
		"minecraft:zombie_horse" to EntityTypes.ZOMBIE_HORSE,
		"minecraft:zombie_nautilus" to EntityTypes.ZOMBIE_NAUTILUS,
		"minecraft:zombie_villager" to EntityTypes.ZOMBIE_VILLAGER,
		"minecraft:zombified_piglin" to EntityTypes.ZOMBIFIED_PIGLIN,
	)

	private val sortedIds: List<String> = localTypesById.keys.sortedWith(compareBy({ displayName(it) }, { it }))

	fun ids(): List<String> = sortedIds

	fun count(): Int = localTypesById.size

	fun resolve(rawId: String?): EntityType<*>? {
		val normalized = normalize(rawId) ?: return null
		return localTypesById[normalized]
	}

	fun normalize(rawId: String?): String? {
		val trimmed = rawId.orEmpty().trim().lowercase(Locale.ROOT)
		if (trimmed.isBlank()) {
			return null
		}

		val namespaced = if (':' in trimmed) trimmed else "minecraft:$trimmed"
		return Identifier.tryParse(namespaced)?.toString()
	}

	fun displayName(rawId: String?): String {
		val id = Identifier.tryParse(rawId?.trim().orEmpty()) ?: return "Unknown"
		val baseName = id.path.substringAfterLast('/')
			.split('_', '-', '.')
			.filter { it.isNotBlank() }
			.joinToString(" ") { token -> token.replaceFirstChar { it.titlecase(Locale.ROOT) } }
			.ifBlank { id.toString() }
		return if (id.namespace == "minecraft") baseName else "$baseName (${id.namespace})"
	}

	fun logDiagnostics(reason: String) {
		LOGGER.debug(
			"MobModelCatalog[{}]: localCount={}, zombieAvailable={}, sample={}",
			reason,
			localTypesById.size,
			localTypesById.containsKey("minecraft:zombie"),
			sortedIds.take(8),
		)
	}
}
