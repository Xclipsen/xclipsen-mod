package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.EntityLabels
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player

/**
 * The bot's view of the mobs around the farm area, rebuilt on a tick interval ([SCAN_INTERVAL_TICKS]; label
 * association every [LABEL_INTERVAL_TICKS]), never per frame. Each living entity near the player or the area gets its
 * [SpotFarmMobFacts], the rule it matches (or why none) and whether it stands in the area.
 */
internal object SpotFarmScanner {
	const val SCAN_INTERVAL_TICKS = 4
	const val LABEL_INTERVAL_TICKS = 10
	/** Entities this far from the player are scanned (and entities this far from the area). */
	const val SCAN_RADIUS = 40.0
	/** A target the bot already fights may stand this far outside the area. */
	const val CHASE_MARGIN = 2.0
	/** Rounding tolerance for "inside the area" (feet on a box edge). */
	const val AREA_TOLERANCE = 0.3

	class Seen(
		val entity: LivingEntity,
		val facts: SpotFarmMobFacts,
		val rule: SpotFarmMobRule?,
		/** Why no rule matches (the first rule's reason), empty when one does. */
		val why: String,
		val inArea: Boolean,
		val inChaseArea: Boolean,
	) {
		val label: String get() = rule?.label ?: SpotFarmMatcher.displayName(facts)
	}

	var seen: List<Seen> = emptyList()
		private set
	private var labels: Map<Int, List<EntityLabels.Label>> = emptyMap()
	private var lastScanTick = Long.MIN_VALUE / 2
	private var lastLabelTick = Long.MIN_VALUE / 2

	/** Rescans when [SCAN_INTERVAL_TICKS] passed since the last scan (or [force]). */
	fun tick(level: ClientLevel, player: LocalPlayer, rules: List<SpotFarmMobRule>, area: SpotFarmArea?, tick: Long, force: Boolean = false) {
		if (!force && tick - lastScanTick < SCAN_INTERVAL_TICKS) return
		lastScanTick = tick
		val radiusSquared = SCAN_RADIUS * SCAN_RADIUS
		val nearby = ArrayList<Entity>()
		for (entity in level.entitiesForRendering()) {
			if (!entity.isAlive || entity.isRemoved || entity === player) continue
			val near = entity.distanceToSqr(player) <= radiusSquared ||
				(area != null && area.distanceSquared(entity.x, entity.y, entity.z) <= radiusSquared)
			if (near) nearby += entity
		}
		if (force || tick - lastLabelTick >= LABEL_INTERVAL_TICKS) {
			labels = EntityLabels.associate(nearby)
			lastLabelTick = tick
		}
		val result = ArrayList<Seen>()
		for (entity in nearby) {
			if (entity !is LivingEntity || entity is ArmorStand) continue
			val facts = facts(entity, labels[entity.id].orEmpty())
			val rule = SpotFarmMatcher.match(rules, facts)
			val why = if (rule != null) "" else rules.firstOrNull()?.let { SpotFarmMatcher.mismatch(it, facts) } ?: "no mob rules"
			val inArea = area?.contains(entity.x, entity.y, entity.z, AREA_TOLERANCE) == true
			val inChase = area?.contains(entity.x, entity.y, entity.z, CHASE_MARGIN) == true
			result += Seen(entity, facts, rule, why, inArea, inChase)
		}
		seen = result
	}

	/** The scanned entry of entity [id], or null. */
	fun find(id: Int): Seen? = seen.firstOrNull { it.entity.id == id }

	fun facts(entity: LivingEntity, labels: List<EntityLabels.Label>): SpotFarmMobFacts {
		val names = EntityLabels.names(entity).filter(String::isNotBlank) + labels.map(EntityLabels.Label::text)
		val armor = ARMOR_SLOTS.mapNotNull { slot ->
			entity.getItemBySlot(slot).takeUnless { it.isEmpty }?.let { BuiltInRegistries.ITEM.getKey(it.item).toString() }
		}
		val player = entity as? Player
		return SpotFarmMobFacts(
			names = names,
			typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(),
			armorIds = armor,
			living = true,
			armorStand = false,
			realPlayer = player != null && player.uuid.version() == 4,
			playerShaped = player != null && player.uuid.version() != 4,
		)
	}

	fun reset() {
		seen = emptyList()
		labels = emptyMap()
		lastScanTick = Long.MIN_VALUE / 2
		lastLabelTick = Long.MIN_VALUE / 2
	}

	private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
}
