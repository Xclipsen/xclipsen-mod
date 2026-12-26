package de.xclipsen.ircbridge.automation.travel.cross

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import net.minecraft.world.level.chunk.storage.RegionFileVersion
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Turns the region files of a stored island (`data/islands/<island>`) into the flat array [CrossTerrain] reads: `<key>.bin`,
 * two bytes a block as [y][z][x], and `<key>.json` with its corner and the names of the states. State 0 is a chunk nobody
 * ever saw. Heights without any block are left out. The region files are only read.
 */
internal object CrossMap {
	private class Section(val y: Int, val states: IntArray, val data: LongArray?)
	private class Chunk(val x: Int, val z: Int, val sections: List<Section>)

	/** Writes the island's array to [out] unless one is there that is newer than all of its region files. */
	fun prepare(maps: File, out: File, key: String) {
		val regions = File(maps, key).listFiles { file -> file.extension == "mca" } ?: emptyArray()
		val info = File(out, "$key.json")
		if (regions.isEmpty()) {
			require(info.exists()) { "no map of $key in $maps" }
			return
		}
		if (info.exists() && regions.all { it.lastModified() <= info.lastModified() }) return
		out.mkdirs()
		val names = LinkedHashMap<String, Int>()
		names["void"] = VOID
		names["air"] = AIR
		val chunks = regions.flatMap { chunks(it, names) }
		val minX = chunks.minOf { it.x }
		val minZ = chunks.minOf { it.z }
		val sizeX = (chunks.maxOf { it.x } - minX + 1) * 16
		val sizeZ = (chunks.maxOf { it.z } - minZ + 1) * 16
		val heights = chunks.flatMap { chunk -> chunk.sections.map { it.y } }
		val bottom = heights.min() * 16 - 2
		val sizeY = heights.max() * 16 + 20 - bottom
		RandomAccessFile(File(out, "$key.bin"), "rw").use { file ->
			file.setLength(0L)
			file.setLength(2L * sizeX * sizeY * sizeZ)
			val blocks = file.channel.map(FileChannel.MapMode.READ_WRITE, 0, file.length()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
			fun put(x: Int, y: Int, z: Int, state: Int) = blocks.put((y * sizeZ + z) * sizeX + x, state.toShort())
			for (chunk in chunks) {
				val x = (chunk.x - minX) * 16
				val z = (chunk.z - minZ) * 16
				for (y in 0 until sizeY) for (dz in 0..15) for (dx in 0..15) put(x + dx, y, z + dz, AIR)
				for (section in chunk.sections) {
					val y = section.y * 16 - bottom
					val bits = maxOf(4, 32 - Integer.numberOfLeadingZeros(section.states.size - 1))
					val each = 64 / bits
					for (i in 0 until 4096) {
						val state = if (section.data == null) 0 else (section.data[i / each] ushr (i % each * bits) and ((1L shl bits) - 1)).toInt()
						put(x + (i and 15), y + (i shr 8), z + (i shr 4 and 15), section.states[minOf(state, section.states.size - 1)])
					}
				}
			}
		}
		val json = JsonObject()
		json.addProperty("x0", minX * 16)
		json.addProperty("y0", bottom)
		json.addProperty("z0", minZ * 16)
		json.add("shape", JsonArray().also { it.add(sizeY); it.add(sizeZ); it.add(sizeX) })
		json.add("names", JsonArray().also { array -> names.keys.forEach(array::add) })
		info.writeText(json.toString())
	}

	private fun chunks(file: File, names: MutableMap<String, Int>): List<Chunk> = RandomAccessFile(file, "r").use { region ->
		if (region.length() < 2 * SECTOR) return emptyList()
		val places = IntArray(1024) { region.readInt() }
		places.filter { it != 0 }.mapNotNull { place ->
			region.seek((place ushr 8).toLong() * SECTOR)
			val length = region.readInt()
			val packing = region.readByte().toInt()
			if (length <= 1 || length > (place and 0xFF) * SECTOR) return@mapNotNull null
			val bytes = ByteArray(length - 1).also(region::readFully)
			val version = RegionFileVersion.fromId(packing) ?: return@mapNotNull null
			val tag = DataInputStream(version.wrap(ByteArrayInputStream(bytes))).use { NbtIo.read(it, NbtAccounter.unlimitedHeap()) }
			Chunk(tag.getIntOr("xPos", 0), tag.getIntOr("zPos", 0), sections(tag, names))
		}
	}

	private fun sections(chunk: CompoundTag, names: MutableMap<String, Int>): List<Section> = chunk.getListOrEmpty("sections").mapNotNull { entry ->
		val section = entry as? CompoundTag ?: return@mapNotNull null
		val blocks = section.getCompoundOrEmpty("block_states")
		val palette = blocks.getListOrEmpty("palette").map(::name)
		if (palette.all { it in NOTHING }) return@mapNotNull null
		Section(section.getIntOr("Y", 0), palette.map { name -> if (name in NOTHING) AIR else names.getOrPut(name) { names.size } }.toIntArray(), blocks.getLongArray("data").orElse(null)?.takeIf { it.isNotEmpty() })
	}

	/** `stone`, `oak_stairs[facing=north,half=bottom]`; the game wrote its palettes in several ways over time. */
	private fun name(entry: Tag): String {
		if (entry is StringTag) return entry.value().removePrefix(SPACE)
		val tag = entry as? CompoundTag ?: return "air"
		val base = NAMES.firstNotNullOfOrNull { tag.getString(it).orElse(null) } ?: return "air"
		val properties = PROPERTIES.firstNotNullOfOrNull { tag.getCompound(it).orElse(null) }?.takeIf { !it.isEmpty } ?: return base.removePrefix(SPACE)
		return base.removePrefix(SPACE) + properties.keySet().sorted().joinToString(",", "[", "]") { "$it=${properties.getStringOr(it, "")}" }
	}

	private const val VOID = 0
	private const val AIR = 1
	private const val SECTOR = 4096
	private const val SPACE = "minecraft:"
	private val NAMES = listOf("Name", "id", "")
	private val PROPERTIES = listOf("Properties", "properties")
	private val NOTHING = setOf("air", "cave_air", "void_air")
}
