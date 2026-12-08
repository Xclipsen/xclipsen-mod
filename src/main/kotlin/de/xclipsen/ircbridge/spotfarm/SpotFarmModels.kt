package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.EspHypixelMobGroup
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.EspTargetKind
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.WaypointFeature
import java.util.Locale
import java.util.UUID

/** How the bot hits: a left click (melee) or a right click (ability weapons such as staffs). */
enum class SpotFarmAttackMode(val label: String) {
	LEFT_CLICK("Left Click"),
	RIGHT_CLICK("Right Click"),
	;

	fun next(): SpotFarmAttackMode = entries[(ordinal + 1) % entries.size]
}

/** Which armor a farmed mob must wear: any, none, a material (by vanilla item id) or an item id part. */
enum class SpotFarmArmor(val label: String, val materialPrefix: String?) {
	ANY("Any", null),
	NONE("None", null),
	LEATHER("Leather", "leather_"),
	CHAINMAIL("Chainmail", "chainmail_"),
	IRON("Iron", "iron_"),
	GOLDEN("Golden", "golden_"),
	DIAMOND("Diamond", "diamond_"),
	NETHERITE("Netherite", "netherite_"),
	ITEM_ID("Item ID", null),
	;

	fun next(): SpotFarmArmor = entries[(ordinal + 1) % entries.size]
}

/**
 * One kind of mob the bot farms. A mob matches when every set part matches: the name (nametag or label above it, with
 * formatting codes, level, mob-type symbols and health stripped; case-insensitive, [nameMatchMode] as in Custom ESP),
 * the Hypixel mob group (its known names, as Custom ESP's Hypixel Mob kind), the entity type (blank: any living mob;
 * never real players or armor stands) and the armor. Higher [priority] wins over distance. An optional weapon override
 * replaces the global weapon slot and click mode for this mob.
 */
class SpotFarmMobRule {
	@JvmField var id: String = UUID.randomUUID().toString()
	@JvmField var enabled: Boolean = true
	@JvmField var label: String = "New Mob"
	@JvmField var nameFilter: String = ""
	@JvmField var nameMatchMode: EspNameMatchMode? = EspNameMatchMode.CONTAINS
	@JvmField var hypixelMobGroup: String = ""
	@JvmField var entityTypeId: String = ""
	@JvmField var armor: SpotFarmArmor? = SpotFarmArmor.ANY
	@JvmField var armorItemFilter: String = ""
	@JvmField var minArmorPieces: Int = 1
	@JvmField var priority: Int = DEFAULT_PRIORITY
	@JvmField var weaponOverride: Boolean = false
	@JvmField var weaponSlot: Int = 1
	@JvmField var attackMode: SpotFarmAttackMode? = SpotFarmAttackMode.LEFT_CLICK

	fun matchMode(): EspNameMatchMode = nameMatchMode ?: EspNameMatchMode.CONTAINS

	fun armorFilter(): SpotFarmArmor = armor ?: SpotFarmArmor.ANY

	fun attack(): SpotFarmAttackMode = attackMode ?: SpotFarmAttackMode.LEFT_CLICK

	fun group(): EspHypixelMobGroup? = EspHypixelMobGroup.fromId(hypixelMobGroup)

	/** Whether the rule can match anything specific; a rule without name, group, type and armor would farm every mob. */
	fun hasFilter(): Boolean =
		nameFilter.isNotBlank() || group() != null || entityTypeId.isNotBlank() || armorFilter() != SpotFarmArmor.ANY

	/** A copy; text fields Gson left null become empty. */
	fun copy(): SpotFarmMobRule = SpotFarmMobRule().also {
		it.id = id.orEmpty()
		it.enabled = enabled
		it.label = label.orEmpty()
		it.nameFilter = nameFilter.orEmpty()
		it.nameMatchMode = matchMode()
		it.hypixelMobGroup = hypixelMobGroup.orEmpty()
		it.entityTypeId = entityTypeId.orEmpty()
		it.armor = armorFilter()
		it.armorItemFilter = armorItemFilter.orEmpty()
		it.minArmorPieces = minArmorPieces
		it.priority = priority
		it.weaponOverride = weaponOverride
		it.weaponSlot = weaponSlot
		it.attackMode = attack()
	}

	companion object {
		const val MAX_RULES = 32
		const val MAX_LABEL_LENGTH = 32
		const val MAX_FILTER_LENGTH = 64
		const val MIN_PRIORITY = 0
		const val MAX_PRIORITY = 10
		const val DEFAULT_PRIORITY = 5

		/** Cleaned copies of [source]: unique ids, bounded texts and numbers, registry-style entity type, at most [MAX_RULES]. */
		fun normalize(source: List<SpotFarmMobRule?>?): MutableList<SpotFarmMobRule> {
			val seen = hashSetOf<String>()
			return source.orEmpty().filterNotNull().take(MAX_RULES).map { raw ->
				raw.copy().also { rule ->
					rule.id = uniqueId(rule.id, seen)
					rule.label = EspRule.cleanText(rule.label, MAX_LABEL_LENGTH).ifBlank { "Mob" }
					rule.nameFilter = EspRule.cleanText(rule.nameFilter, MAX_FILTER_LENGTH)
					rule.hypixelMobGroup = rule.group()?.id.orEmpty()
					rule.entityTypeId = EspRule.normalizeRegistryText(EspRule.cleanText(rule.entityTypeId, MAX_FILTER_LENGTH))
					rule.armorItemFilter = EspRule.cleanText(rule.armorItemFilter, MAX_FILTER_LENGTH)
					rule.minArmorPieces = rule.minArmorPieces.coerceIn(1, 4)
					rule.priority = rule.priority.coerceIn(MIN_PRIORITY, MAX_PRIORITY)
					rule.weaponSlot = rule.weaponSlot.coerceIn(1, 9)
				}
			}.toMutableList()
		}

		/**
		 * A farm rule from a Custom ESP rule of kind Name (name filter and match mode), Mob (entity type) or Hypixel Mob
		 * (its group); null for other kinds and for an empty filter (an ESP rule for every mob must not become a rule that
		 * farms every mob). The ESP rule's island list does not carry over: the farm spot decides where.
		 */
		fun fromEspRule(rule: EspRule): SpotFarmMobRule? {
			val farm = SpotFarmMobRule()
			farm.label = EspRule.cleanText(rule.name, MAX_LABEL_LENGTH).ifBlank { "Mob" }
			when (rule.kind()) {
				EspTargetKind.NAME -> {
					farm.nameFilter = EspRule.cleanText(rule.filterValue, MAX_FILTER_LENGTH).ifBlank { return null }
					farm.nameMatchMode = rule.matchMode()
				}
				EspTargetKind.MOB -> farm.entityTypeId = EspRule.normalizeRegistryText(rule.filterValue.orEmpty()).ifBlank { return null }
				EspTargetKind.HYPIXEL_MOB -> farm.hypixelMobGroup = EspHypixelMobGroup.fromId(rule.filterValue.orEmpty())?.id ?: return null
				else -> return null
			}
			return farm
		}

		/** Whether [rule] can be imported by [fromEspRule]. */
		fun importable(rule: EspRule): Boolean = fromEspRule(rule) != null

		private fun uniqueId(raw: String?, seen: MutableSet<String>): String {
			val parsed = runCatching { UUID.fromString(raw.orEmpty()).toString() }.getOrNull()
			return parsed?.takeIf(seen::add) ?: generateSequence { UUID.randomUUID().toString() }.first(seen::add)
		}
	}
}

/** One box of a farm spot: two inclusive block corners and an optional [name] ("crypt east"). */
class SpotFarmBoxCorners {
	@JvmField var name: String = ""
	@JvmField var x1: Int = 0
	@JvmField var y1: Int = 0
	@JvmField var z1: Int = 0
	@JvmField var x2: Int = 0
	@JvmField var y2: Int = 0
	@JvmField var z2: Int = 0

	fun box(): SpotFarmBox = SpotFarmBox.of(x1, y1, z1, x2, y2, z2)

	fun copy(): SpotFarmBoxCorners = of(x1, y1, z1, x2, y2, z2, name.orEmpty())

	companion object {
		const val MAX_NAME_LENGTH = 24

		fun of(x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int, name: String = ""): SpotFarmBoxCorners = SpotFarmBoxCorners().also {
			it.name = name
			it.x1 = x1
			it.y1 = y1
			it.z1 = z1
			it.x2 = x2
			it.y2 = y2
			it.z2 = z2
		}
	}
}

/**
 * A named farm area on one island ([IslandType] name): the union of one or more inclusive block [boxes] (two crypt
 * tunnels, say). One spot per island is [active]; the bot farms the active spot of the island it stands on. Corner
 * commands and the freecam picker edit the [selectedBox].
 */
class SpotFarmSpot {
	@JvmField var id: String = UUID.randomUUID().toString()
	@JvmField var name: String = "Spot"
	@JvmField var island: String = ""
	@JvmField var active: Boolean = true
	@JvmField var boxes: MutableList<SpotFarmBoxCorners> = mutableListOf()
	@JvmField var selectedBox: Int = 0

	fun area(): SpotFarmArea = SpotFarmArea(boxes.map(SpotFarmBoxCorners::box))

	fun islandType(): IslandType? = IslandType.entries.firstOrNull { it.name == island }

	fun islandName(): String = islandType()?.let(WaypointFeature::islandDisplayName) ?: island.ifBlank { "no island" }

	/** The box the corner commands edit, or null while the spot has none. */
	fun selected(): SpotFarmBoxCorners? = boxes.getOrNull(selectedBox.coerceIn(0, (boxes.size - 1).coerceAtLeast(0)))

	/** A deep copy; text fields and boxes Gson left null become empty or are dropped. */
	fun copy(): SpotFarmSpot = SpotFarmSpot().also {
		it.id = id.orEmpty()
		it.name = name.orEmpty()
		it.island = island.orEmpty()
		it.active = active
		it.boxes = boxes.orEmpty().filterNotNull().map(SpotFarmBoxCorners::copy).toMutableList()
		it.selectedBox = selectedBox
	}

	companion object {
		const val MAX_SPOTS = 32
		const val MAX_BOXES = 8
		const val MAX_NAME_LENGTH = 32
		/** Largest box edge in blocks; a farm box larger than this is a mistake (or a whole island). */
		const val MAX_EDGE = 128
		private const val COORDINATE_LIMIT = 30_000_000
		private const val MIN_Y = -2_048
		private const val MAX_Y = 2_048

		/**
		 * Cleaned copies of [source]: unique ids and names (case-insensitive), bounded coordinates, boxes clamped to
		 * [MAX_EDGE] from their first corner, a valid selected box, and at most one active spot per island (the first).
		 */
		fun normalize(source: List<SpotFarmSpot?>?): MutableList<SpotFarmSpot> {
			val seen = hashSetOf<String>()
			val names = hashSetOf<String>()
			val activeIslands = hashSetOf<String>()
			return source.orEmpty().filterNotNull().take(MAX_SPOTS).map { raw ->
				raw.copy().also { spot ->
					val parsed = runCatching { UUID.fromString(spot.id.orEmpty()).toString() }.getOrNull()
					spot.id = parsed?.takeIf(seen::add) ?: generateSequence { UUID.randomUUID().toString() }.first(seen::add)
					spot.name = uniqueName(EspRule.cleanText(spot.name, MAX_NAME_LENGTH).ifBlank { "Spot" }, names)
					spot.island = spot.island.orEmpty().trim().uppercase(Locale.ROOT).take(32)
					spot.boxes = spot.boxes.orEmpty().filterNotNull().take(MAX_BOXES).map(::clamped).toMutableList()
					spot.selectedBox = spot.selectedBox.coerceIn(0, (spot.boxes.size - 1).coerceAtLeast(0))
					if (spot.active && !activeIslands.add(spot.island)) spot.active = false
				}
			}.toMutableList()
		}

		private fun clamped(raw: SpotFarmBoxCorners): SpotFarmBoxCorners = raw.copy().also { box ->
			box.name = EspRule.cleanText(box.name, SpotFarmBoxCorners.MAX_NAME_LENGTH)
			box.x1 = box.x1.coerceIn(-COORDINATE_LIMIT, COORDINATE_LIMIT)
			box.y1 = box.y1.coerceIn(MIN_Y, MAX_Y)
			box.z1 = box.z1.coerceIn(-COORDINATE_LIMIT, COORDINATE_LIMIT)
			box.x2 = box.x2.coerceIn(box.x1 - MAX_EDGE + 1, box.x1 + MAX_EDGE - 1)
			box.y2 = box.y2.coerceIn(maxOf(MIN_Y, box.y1 - MAX_EDGE + 1), minOf(MAX_Y, box.y1 + MAX_EDGE - 1))
			box.z2 = box.z2.coerceIn(box.z1 - MAX_EDGE + 1, box.z1 + MAX_EDGE - 1)
		}

		private fun uniqueName(name: String, taken: MutableSet<String>): String {
			if (taken.add(name.lowercase(Locale.ROOT))) return name
			for (suffix in 2..MAX_SPOTS + 1) {
				val candidate = "${name.take(MAX_NAME_LENGTH - 3)} $suffix"
				if (taken.add(candidate.lowercase(Locale.ROOT))) return candidate
			}
			return name
		}

		/** The active spot of [island] in [spots], or null. */
		fun activeOn(spots: List<SpotFarmSpot>, island: IslandType): SpotFarmSpot? =
			spots.firstOrNull { it.active && it.island == island.name }

		/** The spot named [name] (case-insensitive) in [spots], or null. */
		fun named(spots: List<SpotFarmSpot>, name: String): SpotFarmSpot? =
			spots.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

		/** Makes [spot] the only active spot of its island in [spots]. */
		fun activate(spots: List<SpotFarmSpot>, spot: SpotFarmSpot) {
			spots.forEach { if (it.island == spot.island) it.active = it === spot }
		}
	}
}
