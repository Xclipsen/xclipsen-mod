package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.EspSkins
import de.xclipsen.ircbridge.LoaderBridge
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * For the first tests in the game, only in private builds or with the developer mode: what hangs at the listed places the player
 * comes by, and which particles are around them, with whether the soul is known to be found. (A mod from 2020 says: portal
 * particles where it is missing, crit where it is found.) One line per soul and world into the log. Only looks on. Client thread.
 */
internal object SoulProbe {
	private class Seen(val soul: FairySoul) {
		val particles = HashMap<String, Int>()
		var entities = "nothing"
		var ticks = 0
	}

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/fairysouls")
	private val seen = LinkedHashMap<String, Seen>()
	private val reported = HashSet<String>()
	private var near: List<Seen> = emptyList()
	private var ticks = 0

	val isOn: Boolean
		get() {
			val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
			return config.autoFairySoulsModuleEnabled && (config.devModeEnabled || LoaderBridge.hasPrivateBuild)
		}

	val wantsParticles: Boolean get() = near.isNotEmpty()

	fun onParticles(packet: ClientboundLevelParticlesPacket) {
		val at = near.firstOrNull { Vec3.atCenterOf(it.soul.at).distanceToSqr(packet.x, packet.y, packet.z) <= AROUND * AROUND } ?: return
		val type = BuiltInRegistries.PARTICLE_TYPE.getKey(packet.particle.type)?.path ?: return
		// A packet with the count 0 is one particle that flies somewhere.
		if (at.particles.size < MOST_TYPES || type in at.particles) at.particles.merge(type, packet.count.coerceAtLeast(1), Int::plus)
	}

	fun onTick(client: Minecraft) {
		if (++ticks % LOOK_TICKS != 0) return
		val player = client.player
		val level = client.level
		if (player == null || level == null || !isOn) {
			near = emptyList()
			return
		}
		val before = near
		near = FairySouls.on(LocationTracker.currentIsland)
			.filter { it.id !in reported && Vec3.atCenterOf(it.at).distanceToSqr(player.position()) <= NEAR * NEAR }
			.map { seen.getOrPut(it.id) { Seen(it) } }
		for (entry in near) {
			entry.ticks += LOOK_TICKS
			val entities = level.getEntities(player, AABB(entry.soul.at).inflate(AROUND))
			// The heads first: with many particles' or labels' entities around, the soul itself must not be cut off.
			if (entities.isNotEmpty()) entry.entities = entities.sortedBy { EspSkins.textureOf(it) == null }.take(MOST_ENTITIES).joinToString { describe(it, entry.soul) }
		}
		for (entry in before) if (entry !in near) report(entry)
	}

	/** Its type, head, whether a click can hit it (a marker has no box), and its feet from the listed place. */
	private fun describe(entity: Entity, soul: FairySoul): String {
		val box = entity.boundingBox
		val flags = listOfNotNull("marker".takeIf { entity is ArmorStand && entity.isMarker }, "invisible".takeIf { entity.isInvisible })
		return listOfNotNull(
			BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).path,
			EspSkins.textureOf(entity)?.take(TEXTURE_LETTERS),
			flags.joinToString("+").ifEmpty { null },
			String.format(Locale.ROOT, "box %.2fx%.2f at %.2f %.2f %.2f", box.maxX - box.minX, box.maxY - box.minY, entity.x - soul.at.x, entity.y - soul.at.y, entity.z - soul.at.z),
		).joinToString(" ")
	}

	/** Writes down what is still open, at the end of a run. */
	fun report() {
		for (entry in seen.values.toList()) report(entry)
		near = emptyList()
	}

	private fun report(entry: Seen) {
		seen.remove(entry.soul.id)
		// Too short a look says nothing about the particles; the next time counts.
		if (entry.ticks < LEAST_TICKS || !reported.add(entry.soul.id)) return
		val status = FairySoulTracker.souls(entry.soul.island)
		val known = when (entry.soul) {
			in status.found -> "found"
			in status.missing -> "missing"
			else -> "unsure"
		}
		LOGGER.info("Fairy Soul place {}: {}, seen for {} ticks, entities [{}], particles {}", entry.soul.id, known, entry.ticks, entry.entities, entry.particles)
	}

	/** Another world: everything may be looked at once more. */
	fun clear() {
		report()
		reported.clear()
	}

	private const val LOOK_TICKS = 20
	private const val LEAST_TICKS = 40
	private const val NEAR = 16.0
	private const val AROUND = 3.0
	private const val MOST_TYPES = 12
	private const val MOST_ENTITIES = 6
	private const val TEXTURE_LETTERS = 8
}
