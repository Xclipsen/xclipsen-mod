package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.ItemStack
import java.util.EnumMap
import java.util.Locale

/**
 * Finds the Frozen Corpses of a Glacite Mineshaft for Corpse ESP and Mineshaft AutoWarp: one entity scan on a bounded
 * tick interval while either module is on, cached for the glow hooks (every entity, every frame) and the warp rule.
 */
object FrozenCorpseDetector {
	private var tickCounter = 0

	/** Corpse armor stands loaded right now; a few at most, so lookups scan it without allocating. */
	private var loadedCorpses: List<LoadedCorpse> = emptyList()

	/** Every corpse seen since entering this mineshaft, by position; kept while its entity is out of range. */
	private val seenCorpses = LinkedHashMap<BlockPos, FrozenCorpseType>()

	fun isInMineshaftArea(): Boolean {
		return LocationTracker.isInMineshaft
	}

	/** [active]: a module that needs corpses is on. Outside a mineshaft the cache is dropped. */
	fun onTick(client: Minecraft, active: Boolean) {
		val level = client.level
		if (!active || level == null || client.player == null || !isInMineshaftArea()) {
			reset()
			return
		}
		if (++tickCounter < SCAN_INTERVAL_TICKS) {
			return
		}
		tickCounter = 0
		scan(level)
	}

	fun onWorldChange() {
		reset()
	}

	/** The corpse type of [entity] from the last scan; cheap enough for per-frame hooks. */
	fun loadedType(entity: Entity): FrozenCorpseType? {
		val corpses = loadedCorpses
		val id = entity.id
		for (index in 0 until corpses.size) {
			val corpse = corpses[index]
			if (corpse.entityId == id) {
				return corpse.type
			}
		}
		return null
	}

	/** Corpses seen in this mineshaft, by position. */
	fun seenCorpses(): Map<BlockPos, FrozenCorpseType> = seenCorpses

	fun loadedCounts(): Map<FrozenCorpseType, Int> = FrozenCorpseType.countByType(loadedCorpses.map(LoadedCorpse::type))

	/**
	 * Whether a click on [entity] is a click on a corpse: on its armor stand or on another stand overlapping it, such as a
	 * label. Reads the world, so it works without the scan, but only for single clicks, never per frame.
	 */
	fun isCorpseClick(entity: Entity): Boolean {
		if (entity !is ArmorStand) return false
		return entity.level().getEntitiesOfClass(ArmorStand::class.java, entity.boundingBox) { stand ->
			looksLikeCorpseStand(stand) && resolveCorpseType(stand) != null
		}.isNotEmpty()
	}

	private fun scan(level: ClientLevel) {
		val previous = loadedCorpses
		val loaded = ArrayList<LoadedCorpse>(previous.size)
		for (entity in level.entitiesForRendering()) {
			val armorStand = entity as? ArmorStand ?: continue
			if (!looksLikeCorpseStand(armorStand)) {
				continue
			}
			// A stand stays the corpse it was; only new stands read their helmet's custom data.
			val type = previous.firstOrNull { it.entityId == armorStand.id }?.type
				?: resolveCorpseType(armorStand)
				?: continue
			loaded += LoadedCorpse(armorStand.id, type)
			seenCorpses[armorStand.blockPosition()] = type
		}
		loadedCorpses = loaded
	}

	private fun reset() {
		tickCounter = 0
		loadedCorpses = emptyList()
		seenCorpses.clear()
	}

	fun looksLikeCorpseStand(armorStand: ArmorStand): Boolean {
		if (!armorStand.isAlive || armorStand.isRemoved || armorStand.isInvisible) {
			return false
		}
		if (armorStand.showBasePlate()) {
			return false
		}
		if (!armorStand.showArms()) {
			return false
		}
		return armorStand.customName?.string?.trim().isNullOrEmpty()
	}

	fun resolveCorpseType(armorStand: ArmorStand): FrozenCorpseType? {
		return resolveCorpseType(armorStand.getItemBySlot(EquipmentSlot.HEAD))
	}

	fun resolveCorpseType(stack: ItemStack): FrozenCorpseType? {
		if (stack.isEmpty) {
			return null
		}

		val customData = stack.get(DataComponents.CUSTOM_DATA) ?: return null
		val id = customData.copyTag().getString("id").orElse("").trim()
		if (id.isEmpty()) {
			return null
		}
		return FrozenCorpseType.byInternalId(id)
	}

	private class LoadedCorpse(val entityId: Int, val type: FrozenCorpseType)

	enum class FrozenCorpseType(
		val shortCode: String,
		val displayName: String,
		val aliases: Set<String>,
		val internalIds: Set<String>,
		val colorRgb: Int,
	) {
		LAPIS(
			shortCode = "L",
			displayName = "Lapis",
			aliases = setOf("L", "LAPIS"),
			internalIds = setOf("LAPIS_ARMOR_HELMET"),
			colorRgb = 0x2563EB,
		),
		TUNGSTEN(
			shortCode = "T",
			displayName = "Tungsten",
			aliases = setOf("T", "TUNGSTEN"),
			internalIds = setOf("MINERAL_HELMET"),
			colorRgb = 0x9CA3AF,
		),
		UMBER(
			shortCode = "U",
			displayName = "Umber",
			aliases = setOf("U", "UMBER"),
			internalIds = setOf("ARMOR_OF_YOG_HELMET", "YOG_HELMET"),
			colorRgb = 0xF97316,
		),
		VANGUARD(
			shortCode = "V",
			displayName = "Vanguard",
			aliases = setOf("V", "VANGUARD"),
			internalIds = setOf("VANGUARD_HELMET"),
			colorRgb = 0x7DD3FC,
		),
		;

		companion object {
			fun byInternalId(id: String): FrozenCorpseType? {
				return entries.firstOrNull { id in it.internalIds }
			}

			fun byAlias(alias: String): FrozenCorpseType? {
				val normalized = alias.uppercase(Locale.ROOT)
				return entries.firstOrNull { normalized in it.aliases }
			}

			fun countByType(types: Iterable<FrozenCorpseType>): Map<FrozenCorpseType, Int> {
				val counts = EnumMap<FrozenCorpseType, Int>(FrozenCorpseType::class.java)
				for (type in types) {
					counts[type] = (counts[type] ?: 0) + 1
				}
				return counts
			}

			/** E.g. `2L 1U`, or `none`. */
			fun formatCounts(counts: Map<FrozenCorpseType, Int>): String {
				val summary = entries
					.mapNotNull { kind -> counts[kind]?.takeIf { it > 0 }?.let { "$it${kind.shortCode}" } }
					.joinToString(" ")
				return summary.ifBlank { "none" }
			}
		}
	}

	private const val SCAN_INTERVAL_TICKS = 5
}
