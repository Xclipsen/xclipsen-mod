package de.xclipsen.ircbridge.automation.travel.cross

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet
import net.minecraft.core.SectionPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel

/** A stored island (`<key>.bin` and `<key>.json`, written by terrain.py) as blocks. */
internal class CrossTerrain(dir: File, val key: String) : BlockWorld() {
	private val meta = JsonParser.parseString(File(dir, "$key.json").readText()).asJsonObject
	private val x0 = meta["x0"].asInt
	private val y0 = meta["y0"].asInt
	private val z0 = meta["z0"].asInt
	private val sizeY = meta["shape"].asJsonArray[0].asInt
	private val sizeZ = meta["shape"].asJsonArray[1].asInt
	private val sizeX = meta["shape"].asJsonArray[2].asInt
	private val air = Blocks.AIR.defaultBlockState()
	private val wall = Blocks.BEDROCK.defaultBlockState()
	private val states: Array<BlockState> = meta["names"].asJsonArray.map { parse(it.asString) }.toTypedArray()
	private val ids: ShortBuffer = RandomAccessFile(File(dir, "$key.bin"), "r").use {
		it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
	}

	private val palettes = HashMap<Long, Set<BlockState>>()

	val lowest: Int get() = y0

	/** Corner and size: x, y, z, x, y, z. */
	fun box(): IntArray = intArrayOf(x0, y0, z0, sizeX, sizeY, sizeZ)

	/** The block, air over and under the stored heights, bedrock where nobody ever saw a chunk. */
	override fun state(x: Int, y: Int, z: Int): BlockState {
		val b = z - z0
		val c = x - x0
		if (b !in 0 until sizeZ || c !in 0 until sizeX) return wall
		val a = y - y0
		if (a !in 0 until sizeY) return air
		val id = ids.get((a * sizeZ + b) * sizeX + c).toInt() and 0xFFFF
		return if (id == 0) wall else states[id]
	}

	/** The different blocks of the 16³ section around the block, as a section's palette names them. */
	fun palette(x: Int, y: Int, z: Int): Set<BlockState> = palettes.getOrPut(SectionPos.asLong(x shr 4, y shr 4, z shr 4)) {
		val found = ReferenceOpenHashSet<BlockState>()
		for (by in 0 until 16) for (bz in 0 until 16) for (bx in 0 until 16) found.add(state((x and -16) + bx, (y and -16) + by, (z and -16) + bz))
		found
	}

	/** The chunk was seen by someone (also an empty one). */
	fun hasChunk(chunkX: Int, chunkZ: Int): Boolean {
		val b = (chunkZ shl 4) - z0
		val c = (chunkX shl 4) - x0
		return b in 0 until sizeZ && c in 0 until sizeX && ids.get(b * sizeX + c).toInt() != 0
	}

	private fun parse(name: String): BlockState {
		if (name == "void") return wall
		val base = RENAMED[name.substringBefore('[')] ?: name.substringBefore('[')
		val block = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(base))
		var state = block.defaultBlockState()
		if ('[' in name) for (entry in name.substringAfter('[').dropLast(1).split(',')) {
			val property = block.stateDefinition.getProperty(entry.substringBefore('=')) ?: continue
			state = with(state, property, entry.substringAfter('='))
		}
		return state
	}

	private fun <T : Comparable<T>> with(state: BlockState, property: Property<T>, value: String): BlockState =
		property.getValue(value).map { state.setValue(property, it) }.orElse(state)

	private companion object {
		/** Names of older recordings. */
		val RENAMED = mapOf("chain" to "iron_chain", "grass" to "short_grass")
	}
}
