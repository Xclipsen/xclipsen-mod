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

/** The Galatea test world: identity, terrain import from the Bobby cache, game rules and landing spots. */
object TestWorld {
	val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_testmod")

	const val LEVEL_ID = "galatea_test"
	const val LEVEL_NAME = "Galatea Test"
	const val SEED = 2_026_120_5L

	/** Override with `-Dxclipsen.testmod.bobbyRegionDir=/path/to/region/dir`. */
	const val BOBBY_SOURCE_PROPERTY = "xclipsen.testmod.bobbyRegionDir"
	const val DEFAULT_BOBBY_SOURCE =
		"/home/la/.local/share/PrismLauncher/instances/26.3 Normal für clippy/minecraft/.bobby/mc.hypixel.net/0/minecraft/overworld/54/"
	private const val IMPORT_MARKER = "xclipsen_galatea_imported"

	// Galatea proper (block coordinates, inclusive).
	const val GALATEA_MIN_X = -1009
	const val GALATEA_MAX_X = -408
	const val GALATEA_MIN_Z = -127
	const val GALATEA_MAX_Z = 212

	/** Measured on Hypixel: `/warp galatea` lands at (-547.5, 109.0, -22.5). */
	private val GALATEA_LANDING_HINT = BlockPos(-548, 109, -23)
	private val HUB_PLATFORM_CENTER = BlockPos(0, 100, 0)
	private const val HUB_PLATFORM_RADIUS = 10

	/** True while the running server is the Galatea test world. */
	@Volatile
	var active: Boolean = false
		private set

	var galateaLanding: Vec3 = Vec3.atBottomCenterOf(GALATEA_LANDING_HINT)
		private set

	fun worldRoot(server: MinecraftServer): Path = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()

	fun onServerStarting(server: MinecraftServer) {
		val root = worldRoot(server)
		active = root.fileName?.toString() == LEVEL_ID
		if (!active) return
		LOGGER.info("[HideonleafSim] Test world detected at {}", root)
		importTerrainIfNeeded(root)
	}

	fun onServerStarted(server: MinecraftServer) {
		if (!active) return
		applyGameRules(server)
		val level = server.overworld()
		galateaLanding = resolveLanding(level)
		level.setRespawnData(LevelData.RespawnData.of(Level.OVERWORLD, BlockPos.containing(galateaLanding), 0f, 0f))
		LOGGER.info("[HideonleafSim] Galatea landing at {}", galateaLanding)
	}

	fun onServerStopped() {
		active = false
	}

	/** Copies the Bobby region files once; the marker is only written after every file copied. */
	private fun importTerrainIfNeeded(root: Path) {
		val marker = root.resolve(IMPORT_MARKER)
		if (Files.exists(marker)) return

		val source = Path.of(System.getProperty(BOBBY_SOURCE_PROPERTY) ?: DEFAULT_BOBBY_SOURCE)
		if (!Files.isDirectory(source)) {
			LOGGER.warn("[HideonleafSim] Bobby region source {} not found; Galatea terrain not imported", source)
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
				LOGGER.warn("[HideonleafSim] No r.*.mca files in {}; Galatea terrain not imported", source)
				return
			}
			Files.writeString(marker, "Imported $copied region files from $source\n")
			LOGGER.info("[HideonleafSim] Imported {} Galatea region files into {}", copied, target)
		} catch (exception: IOException) {
			LOGGER.error("[HideonleafSim] Failed to import Galatea terrain from {}", source, exception)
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

	/** Finds a standable spot (solid below, two free blocks) near the Galatea landing hint. */
	private fun resolveLanding(level: ServerLevel): Vec3 {
		val hint = GALATEA_LANDING_HINT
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
