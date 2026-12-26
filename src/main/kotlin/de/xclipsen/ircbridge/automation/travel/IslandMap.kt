package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import net.minecraft.world.level.ChunkPos
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * What is remembered of an island: the places of every chunk that was loaded once ([ChunkStands]) and the ladders between them, the same for
 * every body. No way is planned over it. It only tells what the way on to a goal costs from where the loaded world ends ([field]),
 * so the worst an old memory can do is to send the feet the wrong way until the chunks there are loaded. The planner's thread, but for [put].
 */
internal class IslandMap(remembered: Collection<Known> = emptyList()) {
	/** One chunk: [ladders] has the cells every climb leads from and to, one after the other. */
	class Known(val stands: ChunkStands, val ladders: LongArray)

	/** The last goal, from which so much was known. */
	private class Asked(val goals: LongArray, val physics: WalkPhysics, val water: GoalField.Water?, val beyondPrice: Double, val revision: Int, val way: Way?)

	/** What the way to a goal costs by [field]. [isSure]: it leads all the way there, not to the edge of what is remembered. */
	class Way(val field: GoalField, val isSure: Boolean)

	private val chunks = ConcurrentHashMap<Long, Known>().also { for (known in remembered) it.put(ChunkPos.pack(known.stands.chunkX, known.stands.chunkZ), known) }
	private var asked: Asked? = null

	/** Counts what turned out to be otherwise than was remembered, or was not known. */
	private val revision = AtomicInteger()

	val size: Int get() = chunks.size

	/** Places looked at for all ways so far. */
	var looked = 0
		private set

	fun known(key: Long): Known? = chunks[key]

	/** The chunk is loaded and looks like this. [cameNew]: it was not loaded before; a block that changes under way is no reason to think again. */
	fun put(stands: ChunkStands, cameNew: Boolean) {
		val key = ChunkPos.pack(stands.chunkX, stands.chunkZ)
		val known = chunks[key]
		if (known != null && (known.stands === stands || known.stands.sameAs(stands))) return
		chunks.put(key, Known(stands, known?.ladders ?: NO_LADDERS))
		if (cameNew) revision.incrementAndGet()
	}

	/** The climbs of any body that begin in the chunk. */
	fun put(chunkX: Int, chunkZ: Int, ladders: LongArray) {
		val key = ChunkPos.pack(chunkX, chunkZ)
		val known = chunks[key] ?: return
		if (known.ladders.contentEquals(ladders)) return
		chunks.put(key, Known(known.stands, ladders))
		revision.incrementAndGet()
	}

	/**
	 * What the way costs from everywhere to [goals], over ground that is remembered; [begin] starts a field, with its goals or (false) at the edge
	 * of what is known. Null when none leads near [start].
	 */
	fun way(goals: LongArray, start: Long, physics: WalkPhysics, water: GoalField.Water?, beyondPrice: Double, begin: (StandMap, isSure: Boolean) -> GoalField): Way? {
		val now = revision.get()
		val asked = asked?.takeIf { it.revision == now && it.goals.contentEquals(goals) && it.physics.sameAs(physics) && it.water == water && it.beyondPrice == beyondPrice }
		if (asked != null) return asked.way?.also { run(it.field, start) }
		val map = map(physics)
		val way = sequenceOf(true, false).map { Way(begin(map, it).also { field -> run(field, start) }, it) }.firstOrNull { it.field.least(start).let { cost -> cost > 0.0 && cost < Double.POSITIVE_INFINITY } }
		this.asked = Asked(goals, physics, water, beyondPrice, now, way)
		return way
	}

	private fun run(field: GoalField, start: Long) {
		val before = field.settled
		field.runTo(start)
		looked += field.settled - before
	}

	private fun map(physics: WalkPhysics): StandMap {
		var fromX = Int.MAX_VALUE
		var fromZ = Int.MAX_VALUE
		var toX = Int.MIN_VALUE
		var toZ = Int.MIN_VALUE
		for (known in chunks.values) {
			fromX = minOf(fromX, known.stands.chunkX)
			fromZ = minOf(fromZ, known.stands.chunkZ)
			toX = maxOf(toX, known.stands.chunkX)
			toZ = maxOf(toZ, known.stands.chunkZ)
		}
		val width = minOf(toX - fromX + 1, MOST_WIDE)
		val stands = arrayOfNulls<ChunkStands>(width * minOf(toZ - fromZ + 1, MOST_WIDE))
		for (known in chunks.values) {
			val index = (known.stands.chunkZ - fromZ) * width + known.stands.chunkX - fromX
			if (known.stands.chunkX - fromX < width && index < stands.size) stands[index] = known.stands
		}
		return StandMap({ x, _, z -> if (chunks.containsKey(ChunkPos.pack(x shr 4, z shr 4))) WarpBlocks.AIR_INFO else WarpBlocks.UNKNOWN_INFO }, physics, fromX, fromZ, width, stands, ladders = { chunks[ChunkPos.pack(it.chunkX, it.chunkZ)]?.ladders ?: NO_LADDERS })
	}

	private companion object {
		val NO_LADDERS = LongArray(0)
		/** Chunks in a row: no island is larger, and a [StandMap] counts no further. */
		const val MOST_WIDE = 160
	}
}
