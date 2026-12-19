package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.LoadedChunks
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.block.state.BlockState
import java.util.IdentityHashMap

/**
 * Where the ores are around the player, cached per chunk section (client thread only). [tick] scans at most a budget of
 * 16³ sections per call within [RADIUS_CHUNKS] chunks and [RADIUS_SECTIONS] sections up and down of the player: sections
 * never scanned first (nearest first), then the oldest once older than [REFRESH_TICKS]. A section whose palette holds no
 * ore ([net.minecraft.world.level.chunk.LevelChunkSection.maybeHas]) costs one palette check. Only loaded chunks count
 * ([LoadedChunks]: never Bobby's cached ones). [ores] lists the positions of some families, each checked against the
 * live block once more, so a block mined since the last scan (bedrock now) never counts.
 *
 * [familyOf] names a block's ore family (e.g. [de.xclipsen.ircbridge.HypixelOres.family] for the Glacite Tunnels), cached
 * per block state.
 */
internal class OreIndex(private val familyOf: (BlockState) -> String?) {
	private class Section(var scannedAt: Long, var positions: LongArray, var families: ByteArray)

	private val sections = Long2ObjectOpenHashMap<Section>()
	private val stateFamily = IdentityHashMap<BlockState, Int>()
	private val familyIds = HashMap<String, Int>()
	private val familyNames = ArrayList<String>()
	private val positions = LongArrayList()
	private val families = ArrayList<Byte>()

	/** Sections scanned since [clear] (statistics). */
	var scans = 0L
		private set

	fun clear() {
		sections.clear()
		scans = 0
	}

	/** The family id of [name], registering it; ids stay stable for this index. */
	fun familyId(name: String): Int = familyIds.getOrPut(name) {
		familyNames += name
		familyNames.size - 1
	}

	private fun familyIdOf(state: BlockState): Int = stateFamily.getOrPut(state) { familyOf(state)?.let(::familyId) ?: -1 }

	/** Scans up to [budget] sections around block ([x], [y], [z]); returns how many it scanned. */
	fun tick(level: ClientLevel, x: Int, y: Int, z: Int, now: Long, budget: Int): Int {
		var scanned = 0
		while (scanned < budget) {
			val key = nextSection(level, x, y, z, now) ?: break
			scan(level, key, now)
			scanned++
		}
		return scanned
	}

	/** Every section within the radius has been scanned once (or is outside the loaded world). */
	fun covered(level: ClientLevel, x: Int, y: Int, z: Int): Boolean = nextSection(level, x, y, z, Long.MIN_VALUE / 2) == null

	private fun nextSection(level: ClientLevel, x: Int, y: Int, z: Int, now: Long): Long? {
		val cx = x shr 4
		val cy = y shr 4
		val cz = z shr 4
		var best: Long? = null
		var bestScore = Long.MAX_VALUE
		for (dx in -RADIUS_CHUNKS..RADIUS_CHUNKS) for (dz in -RADIUS_CHUNKS..RADIUS_CHUNKS) {
			if (LoadedChunks.get(level, cx + dx, cz + dz) == null) continue
			for (dy in -RADIUS_SECTIONS..RADIUS_SECTIONS) {
				val sy = cy + dy
				if (sy < level.minSectionY || sy > level.maxSectionY) continue
				val key = SectionPos.asLong(cx + dx, sy, cz + dz)
				val distance = (dx * dx + dz * dz + dy * dy).toLong()
				val section = sections.get(key)
				val score = when {
					section == null -> distance
					// Stale: after every unscanned one, the oldest first.
					now - section.scannedAt >= REFRESH_TICKS -> NEVER_PENALTY - (now - section.scannedAt).coerceAtMost(NEVER_PENALTY / 2)
					else -> continue
				}
				if (score < bestScore) {
					bestScore = score
					best = key
				}
			}
		}
		return best
	}

	private fun scan(level: ClientLevel, key: Long, now: Long) {
		scans++
		val chunk = LoadedChunks.get(level, SectionPos.x(key), SectionPos.z(key))
		val index = level.getSectionIndexFromSectionY(SectionPos.y(key))
		val section = chunk?.sections?.getOrNull(index)
		if (section == null || section.hasOnlyAir() || !section.maybeHas { familyIdOf(it) >= 0 }) {
			sections.put(key, Section(now, EMPTY_POSITIONS, EMPTY_FAMILIES))
			return
		}
		positions.clear()
		families.clear()
		val baseX = SectionPos.sectionToBlockCoord(SectionPos.x(key))
		val baseY = SectionPos.sectionToBlockCoord(SectionPos.y(key))
		val baseZ = SectionPos.sectionToBlockCoord(SectionPos.z(key))
		for (by in 0 until 16) for (bz in 0 until 16) for (bx in 0 until 16) {
			val family = familyIdOf(section.getBlockState(bx, by, bz))
			if (family < 0) continue
			positions.add(BlockPos.asLong(baseX + bx, baseY + by, baseZ + bz))
			families += family.toByte()
		}
		sections.put(key, Section(now, positions.toLongArray(), families.toByteArray()))
	}

	/**
	 * Indexed ores of the families in [wanted] (ids from [familyId]) inside the block box, re-checked against the live
	 * block, that also pass [keep] (e.g. an open face).
	 */
	fun ores(
		level: ClientLevel, wanted: Set<Int>, minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int, keep: (Long) -> Boolean,
	): LongArray {
		val result = LongArrayList()
		val mutable = BlockPos.MutableBlockPos()
		for (sx in (minX shr 4)..(maxX shr 4)) for (sy in (minY shr 4)..(maxY shr 4)) for (sz in (minZ shr 4)..(maxZ shr 4)) {
			val section = sections.get(SectionPos.asLong(sx, sy, sz)) ?: continue
			for (i in section.positions.indices) {
				if (section.families[i].toInt() !in wanted) continue
				val pos = section.positions[i]
				val x = BlockPos.getX(pos)
				val y = BlockPos.getY(pos)
				val z = BlockPos.getZ(pos)
				if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) continue
				if (familyIdOf(level.getBlockState(mutable.set(x, y, z))) !in wanted) continue
				if (keep(pos)) result.add(pos)
			}
		}
		return result.toLongArray()
	}

	/** Sections cached, and how many of them hold ores (status line). */
	fun statusText(): String = "sections=${sections.size} withOres=${sections.values.count { it.positions.isNotEmpty() }} scans=$scans"

	companion object {
		const val RADIUS_CHUNKS = 4
		const val RADIUS_SECTIONS = 2

		/** A scanned section is scanned again after this many ticks (ores regenerate, others mine them). */
		const val REFRESH_TICKS = 300L
		private const val NEVER_PENALTY = 1_000_000L
		private val EMPTY_POSITIONS = LongArray(0)
		private val EMPTY_FAMILIES = ByteArray(0)
	}
}
