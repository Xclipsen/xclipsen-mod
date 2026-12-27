package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.BufferUnderflowException
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * What an [IslandMap] knows, packed for a file: a head ([MAGIC], [VERSION], length and SHA-256 of what follows) and the numbers of
 * [ChunkStands] of all chunks, kind by kind and small, deflated. Whatever is not as it should be in there is an [IOException]: such a
 * file is worth nothing, and the island is learned again.
 */
internal object IslandFile {
	/**
	 * Goes up with every change of what is written, or of what a block is taken for: a file of another version is not read.
	 * `IslandFileTest` notices both.
	 */
	const val VERSION = 1

	/** More than any island takes, packed and as it is. */
	const val MOST_BYTES = 8 shl 20
	private const val MOST_CONTENT = 96 shl 20

	private const val MAGIC = 0x5849534C
	private const val HEAD = 4 + 4 + 4 + 32
	/** More chunks than any island has. */
	private const val MOST_CHUNKS = 160 * 160
	private const val CHUNKS = ChunkStands.KINDS
	private const val LADDERS = CHUNKS + 1
	private const val KINDS = LADDERS + 1

	/** Numbers of one kind one after the other: small ones take one byte. */
	class Sink {
		val bytes = ByteArrayOutputStream()

		/** Not below 0. */
		fun put(value: Int) {
			var rest = value
			while (rest and 0x7F.inv() != 0) {
				bytes.write(rest and 0x7F or 0x80)
				rest = rest ushr 7
			}
			bytes.write(rest)
		}

		fun putSigned(value: Int) = put(value shl 1 xor (value shr 31))
	}

	/** Reads what a [Sink] has. */
	class Source(private val bytes: ByteBuffer) {
		val isDone: Boolean get() = !bytes.hasRemaining()

		fun take(most: Int): Int {
			var value = 0
			for (shift in 0..28 step 7) {
				val byte = bytes.get().toInt()
				value = value or (byte and 0x7F shl shift)
				if (byte >= 0) return if (value in 0..most) value else throw IOException("$value is more than $most")
			}
			throw IOException("a number does not end")
		}

		fun takeSigned(most: Int): Int = take(2 * most + 1).let { it ushr 1 xor -(it and 1) }
	}

	fun write(chunks: Collection<IslandMap.Known>): ByteArray = pack(content(chunks))

	fun pack(content: ByteArray): ByteArray {
		val packed = deflate(content)
		return ByteBuffer.allocate(HEAD + packed.size).putInt(MAGIC).putInt(VERSION).putInt(content.size).put(sha256(packed, 0, packed.size)).put(packed).array()
	}

	/** The same before it is packed: always the same bytes for the same places. */
	fun content(chunks: Collection<IslandMap.Known>): ByteArray {
		val sinks = Array(KINDS) { Sink() }
		var lastX = 0
		var lastZ = 0
		for (known in chunks.sortedWith(compareBy({ it.stands.chunkZ }, { it.stands.chunkX }))) {
			sinks[CHUNKS].putSigned(known.stands.chunkX - lastX)
			sinks[CHUNKS].putSigned(known.stands.chunkZ - lastZ)
			lastX = known.stands.chunkX
			lastZ = known.stands.chunkZ
			known.stands.write(sinks)
			sinks[LADDERS].put(known.ladders.size / 2)
			var beforeX = lastX shl 4
			var beforeY = 0
			var beforeZ = lastZ shl 4
			for (cell in known.ladders) {
				sinks[LADDERS].putSigned(BlockPos.getX(cell) - beforeX)
				sinks[LADDERS].putSigned(BlockPos.getY(cell) - beforeY)
				sinks[LADDERS].putSigned(BlockPos.getZ(cell) - beforeZ)
				beforeX = BlockPos.getX(cell)
				beforeY = BlockPos.getY(cell)
				beforeZ = BlockPos.getZ(cell)
			}
		}
		val whole = ByteArrayOutputStream()
		val out = DataOutputStream(whole)
		out.writeInt(chunks.size)
		sinks.forEach { out.writeInt(it.bytes.size()) }
		sinks.forEach { it.bytes.writeTo(out) }
		return whole.toByteArray()
	}

	@Throws(IOException::class)
	fun read(file: ByteArray): List<IslandMap.Known> {
		if (file.size !in HEAD..MOST_BYTES) throw IOException("${file.size} bytes")
		val head = ByteBuffer.wrap(file)
		if (head.getInt() != MAGIC) throw IOException("no island")
		val version = head.getInt()
		if (version != VERSION) throw IOException("version $version, not $VERSION")
		val size = head.getInt()
		if (size !in 0..MOST_CONTENT) throw IOException("$size bytes unpacked")
		if (!sha256(file, HEAD, file.size - HEAD).contentEquals(ByteArray(32).also { head.get(it) })) throw IOException("damaged")
		return try {
			unpack(ByteBuffer.wrap(inflate(file, size)))
		} catch (error: BufferUnderflowException) {
			throw IOException("it ends too soon", error)
		} catch (error: DataFormatException) {
			throw IOException("not packed as it should be", error)
		}
	}

	private fun unpack(whole: ByteBuffer): List<IslandMap.Known> {
		val count = whole.getInt()
		if (count !in 0..MOST_CHUNKS) throw IOException("$count chunks")
		val sizes = IntArray(KINDS) { whole.getInt() }
		if (sizes.any { it < 0 } || sizes.sumOf(Int::toLong) != whole.remaining().toLong()) throw IOException("its parts do not fit")
		val sources = sizes.map { size -> Source(whole.slice(whole.position(), size)).also { whole.position(whole.position() + size) } }
		var chunkX = 0
		var chunkZ = 0
		val seen = HashSet<Long>()
		val chunks = List(count) {
			chunkX += sources[CHUNKS].takeSigned(MOST_AWAY)
			chunkZ += sources[CHUNKS].takeSigned(MOST_AWAY)
			if (chunkX !in -MOST_AWAY..MOST_AWAY || chunkZ !in -MOST_AWAY..MOST_AWAY) throw IOException("a chunk far away")
			if (!seen.add(chunkX.toLong() shl 32 or (chunkZ.toLong() and 0xFFFFFFFFL))) throw IOException("a chunk twice")
			val stands = ChunkStands.read(sources, chunkX, chunkZ)
			var x = chunkX shl 4
			var y = 0
			var z = chunkZ shl 4
			val ladders = LongArray(2 * sources[LADDERS].take(MOST_LADDERS)) {
				x += sources[LADDERS].takeSigned(MOST_HEIGHT)
				y += sources[LADDERS].takeSigned(MOST_HEIGHT)
				z += sources[LADDERS].takeSigned(MOST_HEIGHT)
				BlockPos.asLong(x, y, z)
			}
			IslandMap.Known(stands, ladders)
		}
		if (sources.any { !it.isDone }) throw IOException("there is more than chunks in it")
		return chunks
	}

	private fun deflate(content: ByteArray): ByteArray {
		val deflater = Deflater(Deflater.BEST_COMPRESSION)
		try {
			deflater.setInput(content)
			deflater.finish()
			val out = ByteArrayOutputStream(content.size / 4 + 64)
			val part = ByteArray(1 shl 16)
			while (!deflater.finished()) out.write(part, 0, deflater.deflate(part))
			return out.toByteArray()
		} finally {
			deflater.end()
		}
	}

	private fun inflate(file: ByteArray, size: Int): ByteArray {
		val inflater = Inflater()
		try {
			inflater.setInput(file, HEAD, file.size - HEAD)
			val content = ByteArray(size)
			var at = 0
			while (at < size) {
				val more = inflater.inflate(content, at, size - at)
				if (more == 0) throw IOException("shorter than it says")
				at += more
			}
			if (inflater.inflate(ByteArray(1)) != 0 || !inflater.finished()) throw IOException("longer than it says")
			return content
		} finally {
			inflater.end()
		}
	}

	private fun sha256(bytes: ByteArray, from: Int, size: Int): ByteArray = MessageDigest.getInstance("SHA-256").run {
		update(bytes, from, size)
		digest()
	}

	/** Chunks from the middle of the world. */
	private const val MOST_AWAY = 1 shl 16
	private const val MOST_HEIGHT = 1 shl 12
	private const val MOST_LADDERS = 1 shl 14
}
