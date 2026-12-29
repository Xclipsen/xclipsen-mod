package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3

/** Finds an NPC of Hypixel's by the armor stand that carries its name. Looks at every loaded entity: not every tick. Client thread. */
internal object NamedNpc {
	/** The body under the name [isNamed] knows, or the name stand itself when none stands within [BODY_RADIUS] of it; null while neither is loaded. */
	fun find(level: ClientLevel, isNamed: (String) -> Boolean): Entity? = named(level, isNamed).firstOrNull()?.let { bodyUnder(level, it) }

	/** All of them, for a name several NPCs have. */
	fun findAll(level: ClientLevel, isNamed: (String) -> Boolean): List<Entity> = named(level, isNamed).map { bodyUnder(level, it) }.toList()

	/** The NPC nearest to [place], at most [radius] away, whatever its name is; but none with a name that is [notNamed]. */
	fun at(level: ClientLevel, place: Vec3, radius: Double, notNamed: (String) -> Boolean): Entity? {
		val others = named(level, notNamed).toList()
		return level.entitiesForRendering()
			.filter { isNpc(it) && it.position().distanceTo(place) <= radius && others.none { name -> isUnder(it, name) } }
			.minByOrNull { it.position().distanceToSqr(place) }
	}

	private fun named(level: ClientLevel, isNamed: (String) -> Boolean): Sequence<Entity> =
		level.entitiesForRendering().asSequence().filter { it is ArmorStand && it.customName?.string?.let(isNamed) == true }

	private fun bodyUnder(level: ClientLevel, name: Entity): Entity =
		level.entitiesForRendering().filter { isNpc(it) && isUnder(it, name) }.minByOrNull { apart(it, name) } ?: name

	/** Not a player who stands in it. */
	private fun isNpc(entity: Entity): Boolean = entity is LivingEntity && entity !is ArmorStand && !(entity is Player && BotFailsafe.isRealPlayer(entity.uuid))

	private fun isUnder(entity: Entity, name: Entity): Boolean =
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
