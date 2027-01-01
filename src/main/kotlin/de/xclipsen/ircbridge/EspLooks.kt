package de.xclipsen.ircbridge

import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.EnumMap
import java.util.Locale

/** Reads the [EspLook] and the visible size of an entity. Allocates: call it on scans, never per frame. */
internal object EspLooks {
	private val SLOTS = mapOf(
		EspLook.Part.HEAD to EquipmentSlot.HEAD,
		EspLook.Part.HAND to EquipmentSlot.MAINHAND,
		EspLook.Part.OFF_HAND to EquipmentSlot.OFFHAND,
		EspLook.Part.CHEST to EquipmentSlot.CHEST,
		EspLook.Part.LEGS to EquipmentSlot.LEGS,
		EspLook.Part.FEET to EquipmentSlot.FEET,
	)

	/** Null for a real player: looks are for things and NPCs. */
	fun of(entity: Entity): EspLook? {
		if (entity is Player && !EspSkins.isNpc(entity)) return null
		val parts = EnumMap<EspLook.Part, EspLook.Shown>(EspLook.Part::class.java)
		for ((part, stack) in stacks(entity)) parts[part] = shown(stack)
		block(entity)?.let { parts[EspLook.Part.BLOCK] = EspLook.Shown(BuiltInRegistries.BLOCK.getKey(it.block).toString()) }
		return EspLook(typeId(entity), parts)
	}

	fun typeId(entity: Entity): String = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()

	fun entityType(look: EspLook): EntityType<*>? = Identifier.tryParse(look.type)
		?.takeIf(BuiltInRegistries.ENTITY_TYPE::containsKey)
		?.let(BuiltInRegistries.ENTITY_TYPE::getValue)

	/** Whether this game knows the type and everything [look] shows. */
	fun isKnown(look: EspLook): Boolean = entityType(look) != null && look.parts.all { (part, shown) ->
		val id = Identifier.tryParse(shown.id) ?: return@all false
		if (part == EspLook.Part.BLOCK) BuiltInRegistries.BLOCK.containsKey(id) else BuiltInRegistries.ITEM.containsKey(id)
	}

	/** The item that says most about [entity], as it is shown, or null when it shows none. */
	fun icon(entity: Entity): ItemStack? {
		val stack = stacks(entity).maxByOrNull { (part, stack) -> EspLook(typeId(entity), mapOf(part to shown(stack))).score }?.second
		return stack?.copyWithCount(1) ?: block(entity)?.block?.asItem()?.takeIf { it != Items.AIR }?.let(::ItemStack)
	}

	/** An icon for a stored [look]: the most telling item with its texture or model; custom model data is not rebuilt. */
	fun icon(look: EspLook): ItemStack? {
		val (part, shown) = look.parts.entries.sortedBy { it.key }.maxByOrNull { EspLook(look.type, mapOf(it.key to it.value)).score } ?: return null
		shown.texture?.let { return EspSkins.headStack(it) }
		val id = Identifier.tryParse(shown.id) ?: return null
		val item = when {
			part == EspLook.Part.BLOCK -> id.takeIf(BuiltInRegistries.BLOCK::containsKey)?.let { BuiltInRegistries.BLOCK.getValue(it).asItem() }
			else -> id.takeIf(BuiltInRegistries.ITEM::containsKey)?.let(BuiltInRegistries.ITEM::getValue)
		}
		if (item == null || item == Items.AIR) return null
		val stack = ItemStack(item)
		shown.model?.let(Identifier::tryParse)?.let { stack.set(DataComponents.ITEM_MODEL, it) }
		return stack
	}

	/**
	 * What one sees of [entity], relative to its position. Displays and marker armor stands have no hitbox, so their size
	 * comes from the display's transformation and from a normal armor stand.
	 */
	fun relativeBox(entity: Entity): AABB = when {
		entity is Display.BlockDisplay -> displayBox(entity, 0f, 1f)
		entity is Display.ItemDisplay -> displayBox(entity, -0.5f, 0.5f)
		entity is ArmorStand && entity.isMarker -> EntityTypes.ARMOR_STAND.dimensions.scale(if (entity.isSmall) 0.5f else 1f).makeBoundingBox(0.0, 0.0, 0.0)
		else -> entity.boundingBox.move(entity.position().reverse())
	}

	private fun displayBox(display: Display, from: Float, to: Float): AABB {
		val state = display.renderState() ?: return AABB(-0.25, -0.25, -0.25, 0.25, 0.25, 0.25)
		val matrix = Matrix4f()
		if (state.billboardConstraints() == Display.BillboardConstraints.FIXED) {
			matrix.rotate(Quaternionf().rotationYXZ(Math.toRadians(-display.yRot.toDouble()).toFloat(), Math.toRadians(display.xRot.toDouble()).toFloat(), 0f))
		}
		matrix.mul(state.transformation().get(1f).matrix)
		val min = Vector3f(Float.POSITIVE_INFINITY)
		val max = Vector3f(Float.NEGATIVE_INFINITY)
		val corner = Vector3f()
		for (index in 0 until 8) {
			corner.set(if (index and 1 == 0) from else to, if (index and 2 == 0) from else to, if (index and 4 == 0) from else to)
			matrix.transformPosition(corner)
			min.min(corner)
			max.max(corner)
		}
		// A server may send any numbers; a broken or huge box would cover the whole screen.
		if (!min.isFinite || !max.isFinite || min.distance(max) > MAX_DISPLAY_SIZE) return AABB(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5)
		return AABB(min.x.toDouble(), min.y.toDouble(), min.z.toDouble(), max.x.toDouble(), max.y.toDouble(), max.z.toDouble())
	}

	private fun stacks(entity: Entity): List<Pair<EspLook.Part, ItemStack>> {
		val item = when (entity) {
			is Display.ItemDisplay -> entity.itemRenderState()?.itemStack()
			is ItemEntity -> entity.item
			is ItemFrame -> entity.item
			is LivingEntity -> return SLOTS.mapNotNull { (part, slot) -> entity.getItemBySlot(slot).takeUnless(ItemStack::isEmpty)?.let { part to it } }
			else -> null
		}
		return if (item == null || item.isEmpty) emptyList() else listOf(EspLook.Part.ITEM to item)
	}

	private fun block(entity: Entity): BlockState? = when (entity) {
		is Display.BlockDisplay -> entity.blockRenderState()?.blockState()
		is FallingBlockEntity -> entity.blockState
		else -> null
	}?.takeUnless(BlockState::isAir)

	private fun shown(stack: ItemStack): EspLook.Shown = EspLook.Shown(
		id = BuiltInRegistries.ITEM.getKey(stack.item).toString(),
		texture = EspSkins.textureOf(stack),
		model = stack.get(DataComponents.ITEM_MODEL)
			?.takeIf { it != stack.prototype.get(DataComponents.ITEM_MODEL) }
			?.let { EspLook.value(it.toString()) },
		data = stack.get(DataComponents.CUSTOM_MODEL_DATA)?.let { EspLook.modelData(it.floats(), it.flags(), it.strings(), it.colors()) },
		color = stack.get(DataComponents.DYED_COLOR)?.let { String.format(Locale.ROOT, "%06x", it.rgb() and 0xFFFFFF) },
	)

	private const val MAX_DISPLAY_SIZE = 64f
}
