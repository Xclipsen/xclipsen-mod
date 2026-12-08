package de.xclipsen.testmod

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.block.state.BlockState
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.IdentityHashMap
import java.util.zip.GZIPOutputStream

/**
 * Dev-only dump of the test terrain exactly as the Hideonleaf planner classifies it, for the offline planner
 * benchmark (`./gradlew plannerBenchmark`, see docs/hideonleaf-planner.md). AutoTest runs it once per launch when
 * `-Dxclipsen.autotest.dumpTerrain=<file>` is set, before the bot starts.
 *
 * Three steps on the threads that own the data: the server thread copies the block states of every section within
 * [MARGIN] blocks of the world's targets into palette indices, the client thread classifies the palette with
 * [WarpBlocks] (its ids are client-thread only), and a background thread writes the gzip file. Targets: on Galatea
 * the sim's Hideonleaf spawn grounds, in the hub the floors of every named point ([HubMap.POINTS]: travel points and
 * ghoul spots), which spans the whole walkable hub.
 *
 * Format (big endian): magic `HLTD`, version, block box minX maxX minZ maxZ (chunk aligned, inclusive), world minY
 * and maxY (exclusive), the world's landing (3 doubles), target grounds (count, x y z each), block infos (count, then
 * flags, aotv, box double count, the doubles and the block name each) and sections (count, then the packed section
 * position and 4096 shorts of info indices in y-z-x order each). Sections not in the file but inside the box are air.
 */
object TerrainDump {
	private val LOGGER = TestWorld.LOGGER
	private const val MAGIC = 0x484C5444
	/** 2: block flags carry WarpBlocks.HARMFUL. */
	private const val VERSION = 2
	private const val MARGIN = 64

	/** Starts the dump; [done] runs on the client thread with whether the file was written. */
	fun start(client: Minecraft, file: Path, done: (Boolean) -> Unit) {
		val server = client.singleplayerServer ?: run {
			LOGGER.warn("[TerrainDump] no integrated server; nothing dumped")
			done(false)
			return
		}
		server.execute {
			val capture = try {
				capture(server)
			} catch (exception: RuntimeException) {
				LOGGER.error("[TerrainDump] capturing the terrain failed", exception)
				null
			}
			client.execute {
				if (capture == null) {
					done(false)
					return@execute
				}
				// Classification ids belong to the client thread; the infos themselves are immutable.
				val infos = capture.palette.map { WarpBlocks.info(it) }
				val writer = Thread({
					val ok = try {
						write(file, capture, infos)
						true
					} catch (exception: Exception) {
						LOGGER.error("[TerrainDump] writing {} failed", file, exception)
						false
					}
					client.execute { done(ok) }
				}, "xclipsen-terrain-dump")
				writer.isDaemon = true
				writer.start()
			}
		}
	}

	private class Capture(
		val minX: Int, val maxX: Int, val minZ: Int, val maxZ: Int, val minY: Int, val maxY: Int,
		val landingX: Double, val landingY: Double, val landingZ: Double,
		val spawns: List<BlockPos>, val palette: List<BlockState>, val sections: LinkedHashMap<Long, ShortArray>,
	)

	/** Server thread: palette indices of every non-empty section in the box around the targets. */
	private fun capture(server: MinecraftServer): Capture? {
		val level = server.overworld()
		val spawns = if (TestWorld.isHub) HubMap.POINTS.map { it.cell.below() } else HideonleafSimulation.spawnGrounds()
		if (spawns.isEmpty()) {
			LOGGER.warn("[TerrainDump] the sim has no spawn points; nothing dumped")
			return null
		}
		val minChunkX = (spawns.minOf { it.x } - MARGIN) shr 4
		val maxChunkX = (spawns.maxOf { it.x } + MARGIN) shr 4
		val minChunkZ = (spawns.minOf { it.z } - MARGIN) shr 4
		val maxChunkZ = (spawns.maxOf { it.z } + MARGIN) shr 4
		val palette = ArrayList<BlockState>()
		val indices = IdentityHashMap<BlockState, Int>()
		val sections = LinkedHashMap<Long, ShortArray>()
		val started = System.nanoTime()
		for (chunkX in minChunkX..maxChunkX) {
			for (chunkZ in minChunkZ..maxChunkZ) {
				val chunk = level.getChunk(chunkX, chunkZ)
				for (index in 0 until level.sectionsCount) {
					val section = chunk.getSection(index)
					if (section.hasOnlyAir()) continue
					val cells = ShortArray(4096)
					var cell = 0
					for (y in 0 until 16) {
						for (z in 0 until 16) {
							for (x in 0 until 16) {
								val state = section.getBlockState(x, y, z)
								val id = indices.getOrPut(state) {
									palette += state
									palette.size - 1
								}
								cells[cell++] = id.toShort()
							}
						}
					}
					sections[SectionPos.asLong(chunkX, level.getSectionYFromSectionIndex(index), chunkZ)] = cells
				}
			}
		}
		LOGGER.info(
			"[TerrainDump] captured {} sections, {} block states in chunks x {}..{} z {}..{} in {} ms",
			sections.size, palette.size, minChunkX, maxChunkX, minChunkZ, maxChunkZ, (System.nanoTime() - started) / 1_000_000L,
		)
		val landing = TestWorld.landing
		return Capture(
			minChunkX shl 4, (maxChunkX shl 4) + 15, minChunkZ shl 4, (maxChunkZ shl 4) + 15, level.minY, level.maxY + 1,
			landing.x, landing.y, landing.z, spawns.toList(), palette, sections,
		)
	}

	private fun write(file: Path, capture: Capture, infos: List<WarpBlockInfo>) {
		Files.createDirectories(file.toAbsolutePath().parent)
		val temporary = file.resolveSibling("${file.fileName}.tmp")
		DataOutputStream(BufferedOutputStream(GZIPOutputStream(Files.newOutputStream(temporary), 1 shl 16), 1 shl 16)).use { out ->
			out.writeInt(MAGIC)
			out.writeInt(VERSION)
			out.writeInt(capture.minX)
			out.writeInt(capture.maxX)
			out.writeInt(capture.minZ)
			out.writeInt(capture.maxZ)
			out.writeInt(capture.minY)
			out.writeInt(capture.maxY)
			out.writeDouble(capture.landingX)
			out.writeDouble(capture.landingY)
			out.writeDouble(capture.landingZ)
			out.writeInt(capture.spawns.size)
			for (spawn in capture.spawns) {
				out.writeInt(spawn.x)
				out.writeInt(spawn.y)
				out.writeInt(spawn.z)
			}
			out.writeInt(infos.size)
			for (info in infos) {
				out.writeInt(info.flags)
				out.writeInt(info.aotv)
				out.writeInt(info.boxes.size)
				for (value in info.boxes) out.writeDouble(value)
				out.writeUTF(info.name)
			}
			out.writeInt(capture.sections.size)
			for ((key, cells) in capture.sections) {
				out.writeLong(key)
				for (value in cells) out.writeShort(value.toInt())
			}
		}
		Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
		LOGGER.info("[TerrainDump] wrote {} ({} KiB)", file, Files.size(file) / 1024)
	}
}
