package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Difficulty
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.dimension.BuiltinDimensionTypes
import net.minecraft.world.level.dimension.DimensionType
import net.minecraft.world.level.gamerules.GameRule
import net.minecraft.world.level.gamerules.GameRules
import net.minecraft.world.level.storage.LevelData
import net.minecraft.world.level.storage.LevelResource
import net.minecraft.world.phys.Vec3
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The test worlds: identity, terrain import from a Bobby cache, game rules and landing spots. The Galatea world runs the
 * Hideonleaf sim, the Dwarven Mines world the mining sim ([MiningSimulation]). Every island with a trip list also has a
 * world that is only there to travel in ([TravelSimulation], [travels]). `-Dxclipsen.testmod.world` says which one the client
 * opens.
 */
object TestWorld {
	val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_testmod")

	const val LEVEL_ID = "galatea_test"
	const val LEVEL_NAME = "Galatea Test"
	const val SEED = 2_026_120_5L

	/** Override with `-Dxclipsen.testmod.bobbyRegionDir=/path/to/region/dir`. */
	const val BOBBY_SOURCE_PROPERTY = "xclipsen.testmod.bobbyRegionDir"
	const val DEFAULT_BOBBY_SOURCE =
		"/home/la/.local/share/PrismLauncher/instances/26.3 Normal für clippy/minecraft/.bobby/mc.hypixel.net/0/minecraft/overworld/42/"

	/** Dwarven Mines regions (merged with scripts/merge-bobby-regions.py, see docs/testing.md); no default. */
	const val DWARVEN_SOURCE_PROPERTY = "xclipsen.testmod.dwarvenRegionDir"

	/** Which world the client opens: `galatea` (default), `dwarven` or `travel_<island>` ([TripList]). */
	const val WORLD_PROPERTY = "xclipsen.testmod.world"
	private const val TRAVEL_PREFIX = "travel_"

	/** [island]: what the client is told ([LocationBridge]). [landingHint]: about where a joining player lands. */
	class World(
		val levelId: String, val levelName: String, val sourceProperty: String, val defaultSource: String?, val importMarker: String,
		val island: String, val landingHint: BlockPos, val dimension: ResourceKey<DimensionType> = BuiltinDimensionTypes.OVERWORLD,
		/** The island of a world that is only there to travel in, null for the ones with their own simulation. */
		val travel: TravelIsland? = null,
	) {
		override fun toString(): String = levelId
	}

	/** Measured on Hypixel: `/warp galatea` lands at (-547.5, 109.0, -22.5). */
	val GALATEA = World(
		LEVEL_ID, LEVEL_NAME, BOBBY_SOURCE_PROPERTY, DEFAULT_BOBBY_SOURCE, "xclipsen_galatea_imported", LocationBridge.Island.GALATEA,
		BlockPos(-548, 109, -23),
	)

	/** Above the Dwarven Village floor at (37, 201, -123) of the cached Dwarven Mines (scripts/bobby-island-report.py). */
	val DWARVEN_MINES = World(
		"dwarven_test", "Dwarven Mines Test", DWARVEN_SOURCE_PROPERTY, null, "xclipsen_dwarven_imported", LocationBridge.Island.DWARVEN_MINES,
		BlockPos(37, 202, -123),
	)

	private fun travelWorld(island: TravelIsland) = World(
		TRAVEL_PREFIX + island.name, "Travel ${island.name}", BOBBY_SOURCE_PROPERTY, null, "xclipsen_travel_imported", island.type, island.spawn,
		ResourceKey.create(Registries.DIMENSION_TYPE, Identifier.withDefaultNamespace(island.dimension)), island,
	)

	private fun byLevelId(id: String): World? = when {
		id == GALATEA.levelId -> GALATEA
		id == DWARVEN_MINES.levelId -> DWARVEN_MINES
		id.startsWith(TRAVEL_PREFIX) -> TripList.load(id.removePrefix(TRAVEL_PREFIX))?.let(::travelWorld)
		else -> null
	}

	/** The world [WORLD_PROPERTY] asks the client to open. */
	fun requested(): World {
		val name = System.getProperty(WORLD_PROPERTY, "galatea").trim().lowercase()
		return byLevelId(name) ?: if (name in setOf("dwarven", "dwarven_mines", "mining")) DWARVEN_MINES else GALATEA
	}

	// Galatea proper (block coordinates, inclusive).
	const val GALATEA_MIN_X = -1009
	const val GALATEA_MAX_X = -408
	const val GALATEA_MIN_Z = -127
	const val GALATEA_MAX_Z = 212

	private val HUB_PLATFORM_CENTER = BlockPos(0, 100, 0)
	private const val HUB_PLATFORM_RADIUS = 10

	/** True while the running server is one of the test worlds ([world]). */
	@Volatile
	var active: Boolean = false
		private set

	/** The running test world, or null outside them. */
	@Volatile
	var world: World? = null
		private set

	/** The world is there to travel in: no Hideonleafs, no mining ([TravelSimulation] runs it). */
	val travels: Boolean get() = world?.travel != null
	val isGalatea: Boolean get() = world === GALATEA
	val isDwarven: Boolean get() = world === DWARVEN_MINES

	/** Where a joining player lands in the running world (resolved on server start). */
	var landing: Vec3 = Vec3.atBottomCenterOf(GALATEA.landingHint)
		private set

	fun worldRoot(server: MinecraftServer): Path = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()

	fun onServerStarting(server: MinecraftServer) {
		val root = worldRoot(server)
		world = root.fileName?.toString()?.let(::byLevelId)
		active = world != null
		val current = world ?: return
		LOGGER.info("[HideonleafSim] Test world {} detected at {}", current, root)
		importTerrainIfNeeded(root, current)
	}

	fun onServerStarted(server: MinecraftServer) {
		if (!active) return
		applyGameRules(server)
		val level = server.overworld()
		landing = resolveLanding(level, (world ?: GALATEA).landingHint)
		level.setRespawnData(LevelData.RespawnData.of(Level.OVERWORLD, BlockPos.containing(landing), 0f, 0f))
		LOGGER.info("[HideonleafSim] {} landing at {}", world, landing)
	}

	fun onServerStopped() {
		active = false
		world = null
	}

	/** Copies the Bobby region files once; the marker is only written after every file copied. */
	private fun importTerrainIfNeeded(root: Path, world: World) {
		val marker = root.resolve(world.importMarker)
		if (Files.exists(marker)) return

		val configured = System.getProperty(world.sourceProperty)?.takeIf { it.isNotBlank() } ?: world.defaultSource
		if (configured == null) {
			LOGGER.warn("[HideonleafSim] No terrain for {}: set -D{} to a region folder", world, world.sourceProperty)
			return
		}
		val source = Path.of(configured)
		if (!Files.isDirectory(source)) {
			LOGGER.warn("[HideonleafSim] Bobby region source {} not found; {} terrain not imported", source, world)
			return
		}
		copyRegions(source, DimensionType.getStorageFolder(Level.OVERWORLD, root).resolve("region"), world.levelId, marker)
	}

	/** The terrain of a further island of the run, before its level [key] is made. */
	fun importIsland(server: MinecraftServer, island: TravelIsland, key: ResourceKey<Level>) {
		val source = SimIslands.terrain(island)?.takeIf(Files::isDirectory) ?: return LOGGER.warn("[HideonleafSim] No terrain for {} beside the one of {}", island.name, world)
		copyRegions(source, DimensionType.getStorageFolder(key, worldRoot(server)).resolve("region"), island.name, null)
	}

	private fun copyRegions(source: Path, target: Path, world: String, marker: Path?) {
		try {
			Files.createDirectories(target)
			var copied = 0
			Files.newDirectoryStream(source, "r.*.mca").use { files ->
				for (file in files) {
					Files.copy(file, target.resolve(file.fileName.toString()), StandardCopyOption.REPLACE_EXISTING)
					copied++
				}
			}
			if (copied == 0) {
				LOGGER.warn("[HideonleafSim] No r.*.mca files in {}; {} terrain not imported", source, world)
				return
			}
			if (marker != null) Files.writeString(marker, "Imported $copied region files from $source\n")
			LOGGER.info("[HideonleafSim] Imported {} {} region files into {}", copied, world, target)
		} catch (exception: IOException) {
			LOGGER.error("[HideonleafSim] Failed to import {} terrain from {}", world, source, exception)
		}
	}

	private fun applyGameRules(server: MinecraftServer) {
		val rules = server.getGameRules()
		fun <T : Any> set(rule: GameRule<T>, value: T) = rules.set(rule, value, server)
		// Fall damage, time and weather follow the sim settings, see applySettings.
		set(GameRules.DROWNING_DAMAGE, false)
		set(GameRules.SPAWN_MOBS, false)
		set(GameRules.SPAWN_MONSTERS, false)
		set(GameRules.SPAWN_PHANTOMS, false)
		set(GameRules.SPAWN_PATROLS, false)
		set(GameRules.SPAWN_WANDERING_TRADERS, false)
		set(GameRules.KEEP_INVENTORY, true)
		set(GameRules.RESPAWN_RADIUS, 0)
		// Hypixel terrain never changes: no leaf decay, ice melting, grass or vine spread.
		set(GameRules.RANDOM_TICK_SPEED, 0)
		set(GameRules.SPREAD_VINES, false)
		// Shulkers and their bullets are discarded on Peaceful.
		if (server.overworld().difficulty == Difficulty.PEACEFUL) server.setDifficulty(Difficulty.NORMAL, true)
	}

	/**
	 * Applies the world part of [SimSettings]: the fall damage rule, the time lock and the weather lock. A fixed time
	 * or weather stops its cycle and is set through the vanilla commands, which know the world clock.
	 */
	fun applySettings(server: MinecraftServer) {
		if (!active) return
		val rules = server.getGameRules()
		fun <T : Any> set(rule: GameRule<T>, value: T) = rules.set(rule, value, server)
		set(GameRules.FALL_DAMAGE, SimSettings.FALL_DAMAGE.value)
		val time = SimSettings.TIME_LOCK.value
		set(GameRules.ADVANCE_TIME, time == SimSettings.TimeLock.CYCLE)
		time.dayTime?.let { runCommand(server, "time set $it") }
		val weather = SimSettings.WEATHER_LOCK.value
		set(GameRules.ADVANCE_WEATHER, weather == SimSettings.WeatherLock.CYCLE)
		weather.command?.let { runCommand(server, it) }
	}

	private fun runCommand(server: MinecraftServer, command: String) {
		try {
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command)
		} catch (exception: Exception) {
			LOGGER.warn("[HideonleafSim] World setting command '{}' failed", command, exception)
		}
	}

	/** Finds a standable spot (solid below, two free blocks) near [hint]. */
	internal fun resolveLanding(level: ServerLevel, hint: BlockPos): Vec3 {
		for (radius in 0..16) {
			for (dx in -radius..radius) {
				for (dz in -radius..radius) {
					if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dz)) != radius) continue
					level.getChunk((hint.x + dx) shr 4, (hint.z + dz) shr 4)
					for (dy in 0..30) {
						for (sign in if (dy == 0) intArrayOf(1) else intArrayOf(-1, 1)) {
							val feet = BlockPos(hint.x + dx, hint.y + dy * sign, hint.z + dz)
							if (isStandable(level, feet)) return Vec3.atBottomCenterOf(feet)
						}
					}
				}
			}
		}
		LOGGER.warn("[HideonleafSim] No standable landing near {}; using the hint unchanged", hint)
		return Vec3.atBottomCenterOf(hint)
	}

	fun isStandable(level: ServerLevel, feet: BlockPos): Boolean {
		val below = feet.below()
		val belowState = level.getBlockState(below)
		if (belowState.getCollisionShape(level, below).isEmpty || !belowState.fluidState.isEmpty) return false
		for (pos in arrayOf(feet, feet.above())) {
			val state = level.getBlockState(pos)
			if (!state.getCollisionShape(level, pos).isEmpty || !state.fluidState.isEmpty) return false
		}
		return true
	}

	/** Builds the hub glass platform if missing and returns the hub landing position. */
	fun hubLanding(level: ServerLevel): Vec3 {
		val center = HUB_PLATFORM_CENTER
		level.getChunk(center.x shr 4, center.z shr 4)
		if (!level.getBlockState(center).`is`(Blocks.GLASS)) {
			val glass = Blocks.GLASS.defaultBlockState()
			for (dx in -HUB_PLATFORM_RADIUS..HUB_PLATFORM_RADIUS) {
				for (dz in -HUB_PLATFORM_RADIUS..HUB_PLATFORM_RADIUS) {
					level.setBlockAndUpdate(center.offset(dx, 0, dz), glass)
				}
			}
			LOGGER.info("[HideonleafSim] Built hub platform at {}", center)
		}
		return Vec3.atBottomCenterOf(center.above())
	}
}
