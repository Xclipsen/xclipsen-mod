package de.xclipsen.ircbridge.fairysouls

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** The armor stand with a head that a Fairy Soul is in the world. Client thread. */
internal object SoulStand {
	/** The armor stand of [soul], one of the island's [souls]; null while none is loaded there. */
	fun find(level: ClientLevel, soul: FairySoul, souls: List<FairySoul>): Entity? {
		val place = Vec3.atCenterOf(soul.at)
		return level.getEntitiesOfClass(ArmorStand::class.java, AABB(soul.at).inflate(NEAR)) { isAt(it, soul, souls) }
			.minByOrNull { it.boundingBox.distanceToSqr(place) }
	}

	/** Whether [entity] is a stand that can be clicked and hangs at [soul]'s place, not nearer to another one's. */
	fun isAt(entity: Entity, soul: FairySoul, souls: List<FairySoul>): Boolean =
		entity is ArmorStand && !entity.isMarker && entity.getItemBySlot(EquipmentSlot.HEAD).`is`(Items.PLAYER_HEAD) && belongs(entity.boundingBox, soul, souls)

	/** Whether [box] is within [NEAR] blocks of [soul]'s place and no other of the [souls] is nearer to it. Pure. */
	internal fun belongs(box: AABB, soul: FairySoul, souls: List<FairySoul>): Boolean {
		val distance = box.distanceToSqr(Vec3.atCenterOf(soul.at))
		return distance <= NEAR * NEAR && souls.none { it !== soul && box.distanceToSqr(Vec3.atCenterOf(it.at)) < distance }
	}

	private const val NEAR = 3.0

	/** Heads that two other mods know a soul by; only a hint for the log. */
	val TEXTURES = setOf(
		"299ea120bd83d0c81a3c4627f5bce1b12fb03bcb57779c63dcc77e3f4ae8a793",
		"b96923ad247310007f6ae5d326d847ad53864cf16c3565a181dc8e6b20be2387",
	)
}
