package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.EntityLabels
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.phys.AABB
import java.util.IdentityHashMap

/**
 * The bot's view of the mobs in the farm area, rebuilt every [SCAN_INTERVAL_TICKS], never per frame. A scan asks the
 * level's entity sections only for the spot's boxes grown by [QUERY_MARGIN] (and [LABEL_HEADROOM] more above, for the
 * name labels), pairs the label entities found there with their mobs on the same interval ([EntityLabels.associate],
 * shared with Custom ESP) and gives each living entity its [SpotFarmMobFacts], the rule it matches (or why none) and
 * whether it stands in the area. Match results are cached per entity id and reused while its type, names (health
 * aside) and armor stay the same; an entity that was removed or left the boxes loses its entry, and a rule change
 * clears the cache.
 */
internal object SpotFarmScanner {
	const val SCAN_INTERVAL_TICKS = 4
	/** A target the bot already fights may stand this far outside the area. */
	const val CHASE_MARGIN = 2.0
	/** Rounding tolerance for "inside the area" (feet on a box edge). */
	const val AREA_TOLERANCE = 0.3
	/** The boxes are searched this far around, beyond the chase margin, so a chased mob stays in view. */
	const val QUERY_MARGIN = CHASE_MARGIN + 1.0
	/** Hypixel's name, level and health labels float up to this far above a mob's feet beyond its box. */
	const val LABEL_HEADROOM = 3.0
	/** Without a farm area, and for the status command: this far around the player. */
	const val PLAYER_SCAN_RADIUS = 16.0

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

	/**
	 * The Revenant slayer's say over a scan ([SpotFarmSlayer]): its own boss and minibosses come in even outside the
	 * query boxes ([extra]), get their synthetic rule and count as inside the area wherever they stand (the bot chases
	 * them up to its own limit); other players' slayer mobs get no rule at all, whatever the farm rules say.
	 */
	interface Override {
		fun extra(): Collection<LivingEntity>
		fun ruleFor(id: Int): SpotFarmMobRule?
		fun excluded(id: Int): Boolean
	}

	/** Where a matched mob stood at the last scan that saw it ([gone]: Cleave credit, patrol death points). */
	class Last(val id: Int, val rule: SpotFarmMobRule, val x: Double, val y: Double, val z: Double, val inArea: Boolean)

	/** One cached match: reused while [type], [armorIds] and the raw names (else the bare names) are unchanged. */
	private class Match(
		val type: EntityType<*>,
		val rawNames: List<String>,
		val armorIds: List<String>,
		val facts: SpotFarmMobFacts,
		val bareNames: List<String>,
		val rule: SpotFarmMobRule?,
		val why: String,
	)

	var seen: List<Seen> = emptyList()
		private set
	/** Scans so far (a new value: [seen] and [gone] are fresh). */
	var scans = 0L
		private set
	/**
	 * The matched mobs of the previous scan that this one no longer sees alive, at their positions of the previous scan
	 * (dead, removed, or walked out of the query boxes; the bot tells these apart).
	 */
	var gone: List<Last> = emptyList()
		private set
	private var lastMatched = Int2ObjectOpenHashMap<Last>()
	private var byId = Int2ObjectOpenHashMap<Seen>()
	private val matches = Int2ObjectOpenHashMap<Match>()
	private var matchedRules: List<SpotFarmMobRule>? = null
	private var queryArea: SpotFarmArea? = null
	private var queryBoxes: List<AABB> = emptyList()
	private val itemIds = IdentityHashMap<Item, String>()
	private var lastScanTick = Long.MIN_VALUE / 2

	/**
	 * Rescans when [SCAN_INTERVAL_TICKS] passed since the last scan (or [force]): the boxes of [area], and the player's
	 * surroundings without an area or with [aroundPlayer] (the status command).
	 */
	fun tick(
		level: ClientLevel,
		player: LocalPlayer,
		rules: List<SpotFarmMobRule>,
		area: SpotFarmArea?,
		tick: Long,
		force: Boolean = false,
		aroundPlayer: Boolean = false,
		override: Override? = null,
	) {
		if (!force && tick - lastScanTick < SCAN_INTERVAL_TICKS) return
		lastScanTick = tick
		if (rules !== matchedRules) {
			matches.clear()
			matchedRules = rules
		}
		val entities = query(level, player, area, aroundPlayer, override)
		val labels = EntityLabels.associate(entities)
		val result = ArrayList<Seen>()
		val index = Int2ObjectOpenHashMap<Seen>()
		for (entity in entities) {
			if (entity !is LivingEntity || entity is ArmorStand || !entity.isAlive) continue
			val match = match(entity, labels[entity.id], rules)
			val inArea = area?.contains(entity.x, entity.y, entity.z, AREA_TOLERANCE) == true
			val inChase = inArea || area?.contains(entity.x, entity.y, entity.z, CHASE_MARGIN) == true
			val own = override?.ruleFor(entity.id)
			val entry = when {
				own != null -> Seen(entity, match.facts, own, "", inArea = true, inChaseArea = true)
				override?.excluded(entity.id) == true -> Seen(entity, match.facts, null, "another player's slayer mob", inArea, inChase)
				else -> Seen(entity, match.facts, match.rule, match.why, inArea, inChase)
			}
			result += entry
			index.put(entity.id, entry)
		}
		matches.keys.retainAll(index.keys)
		val matched = Int2ObjectOpenHashMap<Last>()
		for (entry in result) {
			val rule = entry.rule ?: continue
			val entity = entry.entity
			matched.put(entity.id, Last(entity.id, rule, entity.x, entity.y, entity.z, entry.inArea))
		}
		var vanished: ArrayList<Last>? = null
		for (last in lastMatched.values) {
			if (matched.containsKey(last.id)) continue
			(vanished ?: ArrayList<Last>(4).also { vanished = it }).add(last)
		}
		gone = vanished ?: emptyList()
		lastMatched = matched
		seen = result
		byId = index
		scans++
	}

	/** The scanned entry of entity [id], or null. */
	fun find(id: Int): Seen? = byId.get(id)

	fun reset() {
		seen = emptyList()
		gone = emptyList()
		lastMatched = Int2ObjectOpenHashMap()
		byId = Int2ObjectOpenHashMap()
		matches.clear()
		matchedRules = null
		queryArea = null
		queryBoxes = emptyList()
		lastScanTick = Long.MIN_VALUE / 2
	}

	/** Living entities and label entities in the query boxes, each once (the boxes may overlap); never the player. */
	private fun query(level: ClientLevel, player: LocalPlayer, area: SpotFarmArea?, aroundPlayer: Boolean, override: Override?): List<Entity> {
		val found = ArrayList<Entity>()
		val ids = IntOpenHashSet()
		for (box in boxesOf(area)) collect(level, player, box, found, ids)
		if (area == null || aroundPlayer) collect(level, player, player.boundingBox.inflate(PLAYER_SCAN_RADIUS), found, ids)
		if (override != null) for (entity in override.extra()) if (entity.isAlive && ids.add(entity.id)) found += entity
		return found
	}

	private fun collect(level: ClientLevel, player: LocalPlayer, box: AABB, found: MutableList<Entity>, ids: IntOpenHashSet) {
		for (entity in level.getEntities(player, box) { it.isAlive }) {
			if (ids.add(entity.id)) found += entity
		}
	}

	/** The query boxes of [area] (cached while the area is the same object). */
	private fun boxesOf(area: SpotFarmArea?): List<AABB> {
		if (area == null) return emptyList()
		if (area !== queryArea) {
			queryArea = area
			queryBoxes = area.boxes.map {
				AABB(
					it.minX - QUERY_MARGIN, it.minY - QUERY_MARGIN, it.minZ - QUERY_MARGIN,
					it.maxX + 1 + QUERY_MARGIN, it.maxY + 1 + QUERY_MARGIN + LABEL_HEADROOM, it.maxZ + 1 + QUERY_MARGIN,
				)
			}
		}
		return queryBoxes
	}

	/** The cached match of [entity] when still valid, else a fresh one (the rule only re-evaluated when needed). */
	private fun match(entity: LivingEntity, labels: List<EntityLabels.Label>?, rules: List<SpotFarmMobRule>): Match {
		val rawNames = rawNames(entity, labels)
		val armor = armorIds(entity)
		val cached = matches.get(entity.id)?.takeIf { it.type === entity.type && it.armorIds == armor }
		if (cached != null && cached.rawNames == rawNames) return cached
		val facts = facts(entity, rawNames, armor)
		val bareNames = facts.nametags.map { it.name }
		val next = if (cached != null && cached.bareNames == bareNames) {
			// Only the health in a label changed: same rule, fresh facts.
			Match(entity.type, rawNames, armor, facts, bareNames, cached.rule, cached.why)
		} else {
			val rule = SpotFarmMatcher.match(rules, facts)
			val why = if (rule != null) "" else rules.firstOrNull()?.let { SpotFarmMatcher.mismatch(it, facts) } ?: "no mob rules"
			Match(entity.type, rawNames, armor, facts, bareNames, rule, why)
		}
		matches.put(entity.id, next)
		return next
	}

	private fun facts(entity: LivingEntity, names: List<String>, armorIds: List<String>): SpotFarmMobFacts {
		val player = entity as? Player
		return SpotFarmMobFacts(
			names = names,
			typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(),
			armorIds = armorIds,
			living = true,
			armorStand = false,
			realPlayer = player != null && player.uuid.version() == 4,
			playerShaped = player != null && player.uuid.version() != 4,
		)
	}

	/** The entity's own names and the texts of the labels above it, blanks left out. */
	private fun rawNames(entity: LivingEntity, labels: List<EntityLabels.Label>?): List<String> {
		val own = EntityLabels.names(entity)
		val names = ArrayList<String>(own.size + (labels?.size ?: 0))
		for (name in own) if (name.isNotBlank()) names += name
		if (labels != null) for (label in labels) names += label.text
		return names
	}

	/** Registry ids of the worn armor, empty slots left out. */
	private fun armorIds(entity: LivingEntity): List<String> {
		var ids: ArrayList<String>? = null
		for (slot in ARMOR_SLOTS) {
			val stack = entity.getItemBySlot(slot)
			if (stack.isEmpty) continue
			val id = itemIds.getOrPut(stack.item) { BuiltInRegistries.ITEM.getKey(stack.item).toString() }
			(ids ?: ArrayList<String>(ARMOR_SLOTS.size).also { ids = it }).add(id)
		}
		return ids ?: emptyList()
	}

	private val ARMOR_SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
}
