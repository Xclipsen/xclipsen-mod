package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.EntityLabels
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.MobNametag
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import java.util.IdentityHashMap

/**
 * The mobs of the loaded world, each with the rule it matches. [scan] goes through all entities once and pairs them with the labels
 * above them ([EntityLabels]), so callers run it every [INTERVAL_TICKS], never per frame. A match is kept until the names or the armor
 * of its entity change.
 */
internal class MobScanner {
	class Seen(val entity: Entity, val facts: MobFacts, val rule: MobKillingRule?) {
		val id: Int get() = entity.id
		val label: String get() = facts.displayName

		/** Health by its label, or null when it shows none. */
		val health: Double? get() = facts.nametag?.health

		/** Killed: the client may still show the body falling over. */
		val isDead: Boolean get() = isDead(entity) || health == 0.0
	}

	private class Match(val names: List<String>, val armorIds: List<String>, val seen: Seen)

	/** All mobs of the last scan that show a name or match a rule; those that died are left out. */
	var mobs: List<Seen> = emptyList()
		private set
	private var byId = Int2ObjectOpenHashMap<Match>()
	private var rules: List<MobKillingRule>? = null
	private val itemIds = IdentityHashMap<Item, String>()

	fun find(id: Int): Seen? = byId.get(id)?.seen

	fun scan(level: ClientLevel, own: Player, rules: List<MobKillingRule>) {
		val entities = level.entitiesForRendering().filter { it !== own && !it.isRemoved }
		val labels = EntityLabels.associate(entities)
		val known = if (rules === this.rules) byId else Int2ObjectOpenHashMap()
		val next = Int2ObjectOpenHashMap<Match>()
		fun add(entity: Entity, names: List<String>, body: MobFacts.Body) {
			val armor = armorIds(entity)
			val match = known.get(entity.id)?.takeIf { it.names == names && it.armorIds == armor && it.seen.entity === entity } ?: run {
				val facts = MobFacts(names, BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(), armor, body)
				Match(names, armor, Seen(entity, facts, MobMatcher.match(rules, facts)))
			}
			if (!match.seen.isDead) next.put(entity.id, match)
		}
		val labelled = IntOpenHashSet()
		for (entity in entities) {
			if (entity !is LivingEntity || entity is ArmorStand) continue
			val body = if (entity !is Player) MobFacts.Body.MOB else if (entity.uuid.version() == 4) MobFacts.Body.REAL_PLAYER else MobFacts.Body.PLAYER_SHAPED
			if (body == MobFacts.Body.REAL_PLAYER) continue
			val above = labels[entity.id].orEmpty()
			above.forEach { labelled.add(it.labelId) }
			val own = if (entity.hasCustomName() || entity is Player) EntityLabels.names(entity) else emptyList()
			add(entity, own + above.filterNot { isTypeName(level.getEntity(it.labelId), it.text) }.map { it.text }, body)
		}
		// A mob that is only a head on an armor stand: the label belongs to no living entity then.
		for (label in entities) {
			if (label !is ArmorStand || labelled.contains(label.id) || !label.hasCustomName()) continue
			val names = EntityLabels.names(label)
			if (names.none { MobNametag.parse(it)?.health != null }) continue
			val body = standBelow(entities, label) ?: continue
			add(body, names, MobFacts.Body.ARMOR_STAND)
		}
		this.rules = rules
		byId = next
		mobs = next.values.map { it.seen }
	}

	fun clear() {
		mobs = emptyList()
		byId = Int2ObjectOpenHashMap()
		rules = null
	}

	/** The armor stand with a head under [label], or that itself, which a click can hit. */
	private fun standBelow(entities: List<Entity>, label: ArmorStand): Entity? = entities
		.filter { it is ArmorStand && !it.isMarker && !it.getItemBySlot(EquipmentSlot.HEAD).isEmpty }
		.filter { label.y - it.y in -STAND_ABOVE..STAND_BELOW && horizontalSquared(it, label) <= STAND_BESIDE * STAND_BESIDE }
		.minByOrNull { horizontalSquared(it, label) + if (it === label) 0.0 else BESIDE_ITSELF }

	/** Whether [text] is no label but what every entity of this type is called ("Zombie", "Armor Stand"). */
	private fun isTypeName(entity: Entity?, text: String): Boolean =
		entity != null && !entity.hasCustomName() && text == EspRule.cleanText(entity.type.description.string, TYPE_NAME_LENGTH)

	private fun horizontalSquared(a: Entity, b: Entity): Double = (a.x - b.x) * (a.x - b.x) + (a.z - b.z) * (a.z - b.z)

	private fun armorIds(entity: Entity): List<String> {
		if (entity !is LivingEntity) return emptyList()
		return ARMOR_SLOTS.mapNotNull { slot ->
			entity.getItemBySlot(slot).takeUnless { it.isEmpty }?.item?.let { item -> itemIds.getOrPut(item) { BuiltInRegistries.ITEM.getKey(item).toString() } }
		}
	}

	companion object {
		const val INTERVAL_TICKS = 5L

		fun isDead(entity: Entity): Boolean = entity.isRemoved || (entity is LivingEntity && entity !is ArmorStand && entity.isDeadOrDying)

		private const val TYPE_NAME_LENGTH = 128
		private const val STAND_ABOVE = 0.5
		private const val STAND_BELOW = 3.0
		private const val STAND_BESIDE = 0.8
		private const val BESIDE_ITSELF = 1.0E-3
		private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
	}
}
