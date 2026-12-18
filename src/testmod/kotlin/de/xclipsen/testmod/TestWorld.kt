package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Difficulty
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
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
import java.util.Locale

/**
 * The test worlds of the fake Hypixel: identity, terrain import from a Bobby cache, game rules and landing spots.
 * Galatea and the Hub overlap in x/z, so each has its own singleplayer world ([Kind]); the client opens the one picked
 * with `-Dxclipsen.testmod.world=galatea|hub` ([selected], default Galatea), the server recognises it by its folder.
 */
object TestWorld {
	val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_testmod")

	const val SEED = 2_026_120_5L

	/** Override with `-Dxclipsen.testmod.bobbyRegionDir=/path/to/region/dir` (terrain of the world being built). */
	const val BOBBY_SOURCE_PROPERTY = "xclipsen.testmod.bobbyRegionDir"
	const val DEFAULT_BOBBY_SOURCE =
		"/home/la/.local/share/PrismLauncher/instances/26.3 Normal für clippy/minecraft/.bobby/mc.hypixel.net/0/minecraft/overworld/42/"

	/** `-Dxclipsen.testmod.world=galatea|hub`: the world the client opens (or creates) at launch. */
	const val WORLD_PROPERTY = "xclipsen.testmod.world"

	// Galatea proper (block coordinates, inclusive).
	const val GALATEA_MIN_X = -1009
	const val GALATEA_MAX_X = -408
	const val GALATEA_MIN_Z = -127
	const val GALATEA_MAX_Z = 212

	/** Block box (inclusive) of a world's terrain: the terrain dump and the region merge use it. */
	class Bounds(val minX: Int, val maxX: Int, val minZ: Int, val maxZ: Int)

	/**
	 * One test world. [landingHint] is where `/warp` lands on Hypixel; the landing is the nearest standable cell
	 * ([findStandable]). [logTag] keeps the Galatea world's log lines as they always were.
	 */
	enum class Kind(
		val id: String,
		val levelId: String,
		val levelName: String,
		val label: String,
		val island: LocationBridge.Island,
		val defaultBobbySource: String?,
		val importMarker: String,
		val bounds: Bounds,
		val landingHint: BlockPos,
		val logTag: String,
	) {
		/** Measured on Hypixel: `/warp galatea` lands at (-547.5, 109.0, -22.5). */
		GALATEA(
			"galatea", "galatea_test", "Galatea Test", "Galatea", LocationBridge.Island.GALATEA, DEFAULT_BOBBY_SOURCE,
			"xclipsen_galatea_imported", Bounds(GALATEA_MIN_X, GALATEA_MAX_X, GALATEA_MIN_Z, GALATEA_MAX_Z), BlockPos(-548, 109, -23),
			"HideonleafSim",
		),

		/**
		 * The Hub from la's Bobby cache (folders 3 and 495 of mc.hypixel.net merged into `data/hub-region`; Gradle passes
		 * that folder). The bounds are the chunks that hold terrain. Hypixel's `/hub` lands at about (-2.5, 70, -69.5);
		 * in the cached terrain that column is a low andesite wall with a slab on top, so the hint is the floor beside it.
		 */
		HUB(
			"hub", "hub_test", "Hub Test", "Hub", LocationBridge.Island.HUB, null,
			"xclipsen_hub_imported", Bounds(-416, 191, -448, 207), HubMap.SPAWN.cell,
			"HubSim",
		),
		;

		companion object {
			fun byId(id: String?): Kind? = entries.firstOrNull { it.id == id?.trim()?.lowercase(Locale.ROOT) }
		}
	}

	/** Client: the world this launch opens; an unknown value falls back to Galatea with a warning. */
	val selected: Kind by lazy {
		val value = System.getProperty(WORLD_PROPERTY)
		Kind.byId(value) ?: Kind.GALATEA.also {
			if (!value.isNullOrBlank()) LOGGER.warn("[Testmod] Unknown {} '{}'; using galatea", WORLD_PROPERTY, value)
		}
	}

	private val HUB_PLATFORM_CENTER = BlockPos(0, 100, 0)
	private const val HUB_PLATFORM_RADIUS = 10

	/** Server: the running test world, null in any other world. */
	@Volatile
	var current: Kind? = null
		private set

	/** True while the running server is one of the test worlds. */
	val active: Boolean get() = current != null

	val isGalatea: Boolean get() = current == Kind.GALATEA
	val isHub: Boolean get() = current == Kind.HUB

	/** Where `/warp` and joins land in the running world. */
	var landing: Vec3 = Vec3.atBottomCenterOf(Kind.GALATEA.landingHint)
		private set

	fun worldRoot(server: MinecraftServer): Path = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()

	fun onServerStarting(server: MinecraftServer) {
		val root = worldRoot(server)
		val folder = root.fileName?.toString()
		val world = Kind.entries.firstOrNull { it.levelId == folder }
		current = world
		if (world == null) return
		LOGGER.info("[{}] Test world detected at {}", world.logTag, root)
		importTerrainIfNeeded(world, root)
	}

	fun onServerStarted(server: MinecraftServer) {
		val world = current ?: return
		applyGameRules(server, world)
		val level = server.overworld()
		landing = resolveLanding(level, world)
		level.setRespawnData(LevelData.RespawnData.of(Level.OVERWORLD, BlockPos.containing(landing), 0f, 0f))
		LOGGER.info("[{}] {} landing at {}", world.logTag, world.label, landing)
	}

	fun onServerStopped() {
		current = null
	}

	/** Copies the Bobby region files once; the marker is only written after every file copied. */
	private fun importTerrainIfNeeded(world: Kind, root: Path) {
		val marker = root.resolve(world.importMarker)
		if (Files.exists(marker)) return

		val configured = System.getProperty(BOBBY_SOURCE_PROPERTY) ?: world.defaultBobbySource
		if (configured == null) {
			LOGGER.warn(
				"[{}] No {} terrain source; set -D{} (Gradle: -PtestmodBobbyRegionDir, default data/hub-region)",
				world.logTag, world.label, BOBBY_SOURCE_PROPERTY,
			)
			return
		}
		val source = Path.of(configured)
		if (!Files.isDirectory(source)) {
			LOGGER.warn("[{}] Bobby region source {} not found; {} terrain not imported", world.logTag, source, world.label)
			return
		}
		val target = DimensionType.getStorageFolder(Level.OVERWORLD, root).resolve("region")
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
				LOGGER.warn("[{}] No r.*.mca files in {}; {} terrain not imported", world.logTag, source, world.label)
				return
			}
			Files.writeString(marker, "Imported $copied region files from $source\n")
			LOGGER.info("[{}] Imported {} {} region files into {}", world.logTag, copied, world.label, target)
		} catch (exception: IOException) {
			LOGGER.error("[{}] Failed to import {} terrain from {}", world.logTag, world.label, source, exception)
		}
	}

	private fun applyGameRules(server: MinecraftServer, world: Kind) {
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
		// SkyBlock mobs drop coins (the sidebar purse), never vanilla loot or experience.
		if (world == Kind.HUB) set(GameRules.MOB_DROPS, false)
		// Shulkers and their bullets are discarded on Peaceful; so are the hub's ghouls.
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
			LOGGER.warn("[{}] World setting command '{}' failed", current?.logTag ?: "Testmod", command, exception)
		}
	}

	/** Finds a standable spot (solid below, two free blocks) near the world's landing hint. */
	private fun resolveLanding(level: ServerLevel, world: Kind): Vec3 {
		val hint = world.landingHint
		findStandable(level, hint, 16, 30)?.let { return Vec3.atBottomCenterOf(it) }
		LOGGER.warn("[{}] No standable landing near {}; using the hint unchanged", world.logTag, hint)
		return Vec3.atBottomCenterOf(hint)
	}

	/**
	 * The standable feet cell nearest to [hint]: rings of growing Chebyshev [radius] around it, in each column the
	 * hint's height first, then alternately below and above it up to [maxDy]. Loads the chunks it reads.
	 */
	fun findStandable(level: ServerLevel, hint: BlockPos, radius: Int, maxDy: Int): BlockPos? {
		for (ring in 0..radius) {
			for (dx in -ring..ring) {
				for (dz in -ring..ring) {
					if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dz)) != ring) continue
					level.getChunk((hint.x + dx) shr 4, (hint.z + dz) shr 4)
					for (dy in 0..maxDy) {
						for (sign in if (dy == 0) intArrayOf(1) else intArrayOf(-1, 1)) {
							val feet = BlockPos(hint.x + dx, hint.y + dy * sign, hint.z + dz)
							if (isStandable(level, feet)) return feet
						}
					}
				}
			}
		}
		return null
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

	/**
	 * The hub landing: the Hub world's own landing, or in the Galatea world a glass platform far from Galatea (built if
	 * missing), where `/warp hub` waits until the bot warps back.
	 */
	fun hubLanding(level: ServerLevel): Vec3 {
		if (isHub) return landing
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
