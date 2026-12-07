package de.xclipsen.ircbridge.hideonleaf.bench

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.HideonleafSnapshotView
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
 * `XCLIPSEN_SIM_DUMP_TERRAIN`), classified exactly like the bot's snapshot and read through the bot's own
 * [HideonleafSnapshotView]. Inside the dumped box missing sections are air; outside it, and below the world, cells are
 * unknown (like unloaded chunks in game).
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
	private val sections: Map<Long, ShortArray>,
) {
	val sectionCount: Int
		get() = sections.size

	/** A single-thread view: the bot's [HideonleafSnapshotView] over these sections, counting cell reads. */
	fun view(): View = View()

	inner class View : WarpCells {
		private var view = HideonleafSnapshotView(sections, EMPTY, minY, maxY)

		/** Cell reads since creation or the last [resetReads]. */
		var reads = 0L
			private set

		/** Starts counting from zero with a fresh snapshot view (one per search, like the bot). */
		fun resetReads() {
			reads = 0L
			view = HideonleafSnapshotView(sections, EMPTY, minY, maxY)
		}

		override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
			reads++
			return view.info(x, y, z)
		}
	}

	companion object {
		private const val MAGIC = 0x484C5444
		/** 2: block flags carry WarpBlocks.HARMFUL; older dumps would plan coasts into fire as walls. */
		private const val VERSION = 2

		/** All-air section marker (the snapshot's EMPTY_SECTION). */
		private val EMPTY = ShortArray(0)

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
				// Same map type as the bot's snapshot; the dump's palette indices become WarpBlocks ids of this JVM.
				val ids = IntArray(infos.size) { WarpBlocks.register(infos[it]) }
				val sections = ConcurrentHashMap<Long, ShortArray>(count * 2)
				repeat(count) {
					val key = input.readLong()
					sections[key] = ShortArray(4096) { ids[input.readShort().toInt()].toShort() }
				}
				// Inside the dumped box every section the dump left out is air (the snapshot's empty section).
				for (sectionX in (minX shr 4)..(maxX shr 4)) {
					for (sectionZ in (minZ shr 4)..(maxZ shr 4)) {
						for (sectionY in (minY shr 4)..((maxY - 1) shr 4)) sections.putIfAbsent(SectionPos.asLong(sectionX, sectionY, sectionZ), EMPTY)
					}
				}
				return BenchTerrain(minX, maxX, minZ, maxZ, minY, maxY, landing, spawns, sections)
			}
		}
	}
}
