package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.Interaction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.SpawnEggItem
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB

/** One thing around the player, with the rule that would find it and everything like it. */
data class EspNearbyThing(
	/** The entity that identifies the thing; [EspNearby.boxOf] and its position in the world give the live distance. */
	val entityId: Int,
	val distance: Double,
	val label: String,
	val what: EspNearbyWhat,
	/** How many equal things are around, this one included. */
	val count: Int,
	val lookedAt: Boolean,
	val icon: ItemStack,
	/** Null when nothing tells the thing from others of its type, e.g. a bare armor stand. */
	val suggestion: EspSuggestion?,
)

/** A scan: the distinct things around the player, and the skins and worn heads among them, both nearest first. */
class EspNearbyScan(val things: List<EspNearbyThing>, val skins: List<EspSkins.Sample>)

/**
 * Lists what is around the player for the ESP editor, also things without a name. A scan reads every entity in the
 * radius: run it when a list opens or every few ticks while it is shown, never per frame.
 */
object EspNearby {
	const val SCAN_RADIUS = 48.0
	private val NOTHING = EspNearbyScan(emptyList(), emptyList())
	private const val MAX_SKINS = 48
	private const val MAX_PARTS = 768
	private const val MAX_THINGS = 96
	private const val MIN_LOOK_SIZE = 0.3
	private const val LOOK_TOLERANCE = 0.1
	private const val LOOK_BEHIND_BLOCK = 1.0

	/** Real players and the player are left out. Client thread only. */
	fun scan(radius: Double = SCAN_RADIUS): EspNearbyScan {
		val client = Minecraft.getInstance()
		val level = client.level ?: return NOTHING
		val player = client.player ?: return NOTHING
		val parts = parts(client, radius)
		val lookedAt = lookedAt(player, parts.mapNotNull { level.getEntity(it.entityId) }, radius)
		val things = EspNearbyGroups.rows(parts, lookedAt, MAX_THINGS).mapNotNull { row ->
			val entity = level.getEntity(row.part.entityId) ?: return@mapNotNull null
			EspNearbyThing(row.part.entityId, row.part.distance, row.label, row.part.what, row.count, row.lookedAt, icon(entity, row.part.texture), row.suggestion)
		}
		return EspNearbyScan(things, EspNearbyGroups.skins(parts).take(MAX_SKINS))
	}

	/** The box in the world around what one sees of an entity, or null when it is gone; for a highlight. */
	fun boxOf(entityId: Int, partialTick: Float): AABB? {
		val entity = Minecraft.getInstance().level?.getEntity(entityId)?.takeUnless(Entity::isRemoved) ?: return null
		return EspLooks.relativeBox(entity).move(XclipsenWorldRenderUtils.interpolatedPosition(entity, partialTick))
	}

	private fun parts(client: Minecraft, radius: Double): List<EspNearbyPart> {
		val level = client.level ?: return emptyList()
		val player = client.player ?: return emptyList()
		val entities = level.entitiesForRendering()
			.filter { it !== player && it.isAlive && !it.isRemoved && it.distanceToSqr(player) <= radius * radius }
			.filter { it !is Player || EspSkins.isNpc(it) }
			.sortedBy { it.distanceToSqr(player) }
			.take(MAX_PARTS)
		val labels = EntityLabels.associate(entities)
		val labelOwners = labels.entries.flatMap { (owner, texts) -> texts.map { it.labelId to owner } }.toMap()
		// EntityLabels names a text display without a custom name by its type, too; that is no nametag.
		val labelTypeName = EntityTypes.TEXT_DISPLAY.description.string
		return entities.map { entity ->
			val typeName = entity.type.description.string
			val names = labels[entity.id].orEmpty().map { it.text } + ownNames(entity)
			EspNearbyPart(
				entityId = entity.id,
				rootId = entity.rootVehicle.id,
				what = what(entity),
				x = entity.x,
				y = entity.y,
				z = entity.z,
				distance = entity.distanceTo(player).toDouble(),
				typeName = typeName,
				names = names.filter { it.isNotBlank() && it != typeName && it != labelTypeName }.distinct(),
				look = EspLooks.of(entity),
				texture = EspSkins.textureOf(entity),
				invisible = entity.isInvisible,
				labelOf = labelOwners[entity.id],
			)
		}
	}

	private fun what(entity: Entity): EspNearbyWhat = when (entity) {
		is Player -> EspNearbyWhat.NPC
		is ArmorStand -> EspNearbyWhat.ARMOR_STAND
		is LivingEntity -> EspNearbyWhat.MOB
		is Display -> EspNearbyWhat.DISPLAY
		is Interaction -> EspNearbyWhat.INTERACTION
		is ItemEntity -> EspNearbyWhat.ITEM
		else -> EspNearbyWhat.OTHER
	}

	/** The type's own name is taken out again by [parts]. Names that Hypixel gives its NPC profiles ("!B7k2...") are no names. */
	private fun ownNames(entity: Entity): List<String> = when {
		entity is ItemEntity -> listOf(EspRule.cleanText(entity.item.hoverName.string, 128))
		entity.customName != null || entity is Display.TextDisplay -> EntityLabels.names(entity)
		entity is Player -> EntityLabels.names(entity).filterNot { it.startsWith("!") }
		else -> emptyList()
	}

	/** The id of the entity under the crosshair, also of those the game cannot click, such as displays. */
	private fun lookedAt(player: LocalPlayer, entities: List<Entity>, radius: Double): Int? {
		val eye = player.eyePosition
		val end = eye.add(player.getViewVector(1f).scale(radius))
		val block = player.level().clip(ClipContext(eye, end, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player))
		// Things are often set into a block, so what is just behind the surface still counts.
		val reach = eye.distanceTo(block.location) + LOOK_BEHIND_BLOCK
		return entities.mapNotNull { entity ->
			val box = EspLooks.relativeBox(entity).move(entity.position()).let {
				if (it.size < MIN_LOOK_SIZE) AABB.ofSize(it.center, MIN_LOOK_SIZE, MIN_LOOK_SIZE, MIN_LOOK_SIZE) else it.inflate(LOOK_TOLERANCE)
			}
			if (box.contains(eye)) return@mapNotNull null
			val distance = box.clip(eye, end).orElse(null)?.distanceTo(eye) ?: return@mapNotNull null
			if (distance <= reach) entity.id to distance else null
		}.minByOrNull { it.second }?.first
	}

	private fun icon(entity: Entity, texture: String?): ItemStack {
		if (texture != null) return EspSkins.headStack(texture)
		EspLooks.icon(entity)?.let { return it }
		return ItemStack(
			when (entity) {
				is Player -> Items.PLAYER_HEAD
				is ArmorStand -> Items.ARMOR_STAND
				is Display.TextDisplay -> Items.NAME_TAG
				is LivingEntity -> SpawnEggItem.byId(entity.type).map { it.value() }.orElse(Items.ZOMBIE_HEAD)
				else -> BuiltInRegistries.ITEM.getOptional(BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)).orElse(Items.ITEM_FRAME)
			},
		)
	}
}
