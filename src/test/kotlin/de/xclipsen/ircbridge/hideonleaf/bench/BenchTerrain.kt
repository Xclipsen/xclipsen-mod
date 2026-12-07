package de.xclipsen.ircbridge.hideonleaf.bench

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * Galatea terrain from the testmod's terrain dump (`TerrainDump`, written by `scripts/sim-autotest.sh` with
 * `XCLIPSEN_SIM_DUMP_TERRAIN`), classified exactly like the bot's snapshot. Inside the dumped box missing sections are
 * air; outside it, and below the world, cells are unknown (like unloaded chunks in game).
 */
internal class BenchTerrain private constructor(
	val minX: Int,
	val maxX: Int,
	val minZ: Int,
	val maxZ: Int,
	private val minY: Int,
	private val maxY: Int,
	/** Galatea warp landing (feet). */
	val landing: DoubleArray,
	/** Ground blocks of the sim's spawn points (the shulker sits in the cell above). */
	val spawns: LongArray,
	private val infos: Array<WarpBlockInfo>,
	private val sections: Map<Long, ShortArray>,
) {
	val sectionCount: Int
		get() = sections.size

	/** A single-thread view with the same lookup path as the bot's `HideonleafSnapshotView`; counts cell reads. */
	fun view(): View = View()

	inner class View : WarpCells {
		private var lastKey = Long.MIN_VALUE
		private var lastSection: ShortArray? = null

		/** Cell reads since creation or the last [resetReads]. */
		var reads = 0L
			private set

		fun resetReads() {
			reads = 0L
		}

		override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
			reads++
			if (y < minY) return WarpBlocks.UNKNOWN_INFO
			if (y >= maxY) return AIR
			if (x < minX || x > maxX || z < minZ || z > maxZ) return WarpBlocks.UNKNOWN_INFO
			val key = SectionPos.asLong(x shr 4, y shr 4, z shr 4)
			val section = if (key == lastKey) {
				lastSection
			} else {
				val found = sections[key]
				lastKey = key
				lastSection = found
				found
			} ?: return AIR
			return infos[section[((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)].toInt()]
		}
	}

	companion object {
		private const val MAGIC = 0x484C5444
		private const val VERSION = 1
		private val AIR: WarpBlockInfo = WarpBlocks.info(0)

		/** Default dump location, relative to the project directory. */
		const val DEFAULT_PATH = "data/galatea-terrain.hltd"

		fun load(path: Path): BenchTerrain {
			DataInputStream(BufferedInputStream(GZIPInputStream(Files.newInputStream(path), 1 shl 16), 1 shl 16)).use { input ->
				require(input.readInt() == MAGIC) { "$path is not a terrain dump" }
				val version = input.readInt()
				require(version == VERSION) { "$path has dump version $version, expected $VERSION" }
				val minX = input.readInt()
				val maxX = input.readInt()
				val minZ = input.readInt()
				val maxZ = input.readInt()
				val minY = input.readInt()
				val maxY = input.readInt()
				val landing = doubleArrayOf(input.readDouble(), input.readDouble(), input.readDouble())
				val spawns = LongArray(input.readInt()) { BlockPos.asLong(input.readInt(), input.readInt(), input.readInt()) }
				val infos = Array(input.readInt()) {
					val flags = input.readInt()
					val aotv = input.readInt()
					val boxes = DoubleArray(input.readInt()) { input.readDouble() }
					WarpBlockInfo(flags, aotv, boxes, input.readUTF())
				}
				val count = input.readInt()
				// Same map type as the bot's snapshot (boxed keys), so lookups cost the same.
				val sections = ConcurrentHashMap<Long, ShortArray>(count * 2)
				repeat(count) {
					val key = input.readLong()
					sections[key] = ShortArray(4096) { input.readShort() }
				}
				return BenchTerrain(minX, maxX, minZ, maxZ, minY, maxY, landing, spawns, infos, sections)
			}
		}
	}
}
