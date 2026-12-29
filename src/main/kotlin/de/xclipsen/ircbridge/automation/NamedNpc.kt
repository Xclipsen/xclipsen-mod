package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player

/** Finds an NPC of Hypixel's by the armor stand that carries its name. Looks at every loaded entity: not every tick. Client thread. */
internal object NamedNpc {
	/** The body under the name [isNamed] knows, or the name stand itself when none stands within [BODY_RADIUS] of it; null while neither is loaded. */
	fun find(level: ClientLevel, isNamed: (String) -> Boolean): Entity? {
		val name = level.entitiesForRendering().firstOrNull { it is ArmorStand && it.customName?.string?.let(isNamed) == true } ?: return null
		return level.entitiesForRendering().filter { isBody(it, name) }.minByOrNull { apart(it, name) } ?: name
	}

	/** An NPC, not a player who stands in it. */
	private fun isBody(entity: Entity, name: Entity): Boolean =
		entity is LivingEntity && entity !is ArmorStand && !(entity is Player && BotFailsafe.isRealPlayer(entity.uuid)) &&
			apart(entity, name) <= BODY_RADIUS * BODY_RADIUS && entity.y in name.y - NAME_HEIGHT..name.y + 0.5

	private fun apart(entity: Entity, name: Entity): Double {
		val dx = entity.x - name.x
		val dz = entity.z - name.z
		return dx * dx + dz * dz
	}

	private const val BODY_RADIUS = 1.0

	/** The feet of a body are at most so far below its name. */
	private const val NAME_HEIGHT = 3.5
}
