package de.xclipsen.testmod

import de.xclipsen.testmod.mixin.MinecraftServerLevelsAccessor
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.biome.BiomeManager
import net.minecraft.world.level.dimension.LevelStem
import net.minecraft.world.level.storage.DerivedLevelData
import net.minecraft.world.phys.Vec3
import java.nio.file.Path

/**
 * The islands of one run in a travel world: the world's own one in its overworld, and with `XCLIPSEN_SIM_ISLANDS=the_park,the_end` more of
 * them, each in a dimension of its own that is made from its terrain when the player first goes there. `/warp` and the portals lead from
 * one to the other ([TravelSimulation.moveTo]). Server thread, except [islands].
 */
internal object SimIslands {
	/** An island with its level; a player who dies there, or is sent there without a place, stands at its [landing]. */
	class Place(val island: TravelIsland, val level: ServerLevel, val landing: Vec3)

	/** The names of the further ones, as their terrain folders and trip lists have them. */
	private val further: List<TravelIsland> by lazy {
		System.getenv("XCLIPSEN_SIM_ISLANDS").orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
			.map { name -> requireNotNull(TripList.load(name)) { "XCLIPSEN_SIM_ISLANDS: there is no island $name" } }
	}
	private val places = HashMap<String, Place>()

	/** Where the player is, or was before the way to another server. */
	var here: Place? = null
		private set

	/** All islands of the run, the world's own first; empty outside the travel worlds. */
	val islands: List<TravelIsland>
		get() = TestWorld.world?.travel?.let { own -> listOf(own) + further.filter { it.name != own.name } }.orEmpty()

	fun onJoin(player: ServerPlayer) {
		val own = TestWorld.world?.travel ?: return
		here = places.getOrPut(own.type) { Place(own, player.level().server.overworld(), TestWorld.landing) }
	}

	fun reset() {
		places.clear()
		here = null
	}

	/** The island of the mod's type [type]; null when it is none of the run's. */
	fun place(server: MinecraftServer, type: String): Place? =
		places[type] ?: islands.firstOrNull { it.type == type }?.let { island -> open(server, island).also { places[type] = it } }

	/** The player is sent to [place]. */
	fun arrive(place: Place) {
		here = place
	}

	/** The place beside the portal that leads back from [place] to where the player is now; its landing without one. */
	fun besidePortal(place: Place): Vec3 {
		val from = here?.island?.type ?: return place.landing
		val portal = place.island.pads.firstOrNull { it.leadsToIsland(from) } ?: return place.landing
		val floor = SimPortal.floorNear(place.level, portal.middle, BESIDE) { cell -> place.island.pads.none { it.touches(cell.x + 0.5, cell.y.toDouble(), cell.z + 0.5) } }
		return floor?.let(Vec3::atBottomCenterOf) ?: place.landing
	}

	/** The run's island behind the exit [player] stands on. */
	fun behindPortal(player: ServerPlayer): Place? {
		val pad = here?.island?.pads?.firstOrNull { it.kind == TravelPad.EXIT && it.touches(player.x, player.y, player.z) } ?: return null
		return islands.firstOrNull { pad.leadsToIsland(it.type) }?.let { place(player.level().server, it.type) }
	}

	private fun open(server: MinecraftServer, island: TravelIsland): Place {
		val key = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("xclipsen_testmod", island.name))
		TestWorld.importIsland(server, island, key)
		val access = server as MinecraftServerLevelsAccessor
		val registries = server.registryAccess()
		val type = registries.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(ResourceKey.create(Registries.DIMENSION_TYPE, Identifier.withDefaultNamespace(island.dimension)))
		val generator = requireNotNull(registries.lookupOrThrow(Registries.LEVEL_STEM).getValue(LevelStem.OVERWORLD)).generator()
		val data = server.worldData
		val level = ServerLevel(
			server, access.xclipsenSimExecutor(), access.xclipsenSimStorage(), DerivedLevelData(data, data.overworldData()), key, LevelStem(type, generator),
			false, BiomeManager.obfuscateSeed(server.worldGenSettings.options().seed()), emptyList(), false,
		)
		access.xclipsenSimLevels()[key] = level
		return Place(island, level, TestWorld.resolveLanding(level, island.spawn)).also {
			TestWorld.LOGGER.info("[SimIslands] {} is there, landing at {}", island.name, it.landing)
		}
	}

	/** Beside the terrain of the world's own island. */
	fun terrain(island: TravelIsland): Path? = System.getProperty(TestWorld.BOBBY_SOURCE_PROPERTY)?.takeIf(String::isNotBlank)?.let { Path.of(it).resolveSibling(island.name) }

	private const val BESIDE = 6
}
