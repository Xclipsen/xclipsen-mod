package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.world.level.ChunkPos
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * What is known of an island: the places of its chunks ([ChunkStands]) and the ladders between them, the same for every body, as they were
 * loaded since it was entered ([put]) or as they are remembered from before ([recall]). What was loaded always counts for more.
 * No way is planned over it. It only tells what the way on to a goal costs from where the loaded world ends ([way]), so the worst an old
 * memory can do is to send the feet the wrong way until the chunks there are loaded. [way] is for the planner's thread, the rest for any.
 */
internal class IslandMap(remembered: Collection<Known> = emptyList()) {
	/** One chunk: [ladders] has the cells every climb leads from and to, one after the other. */
	class Known(val stands: ChunkStands, val ladders: LongArray)

	/** The last goal, from which so much was known. */
	private class Asked(val goals: LongArray, val physics: WalkPhysics, val warps: ClimbWarps.Gear?, val water: GoalField.Water?, val beyondPrice: Double, val revision: Int, val at: Long, val way: Way?)

	/** What the way to a goal costs by [field]. [isSure]: it leads all the way there, not to the edge of what is remembered. */
	class Way(val field: GoalField, val isSure: Boolean)

	private val chunks = ConcurrentHashMap<Long, Known>().also { for (known in remembered) it.put(ChunkPos.pack(known.stands.chunkX, known.stands.chunkZ), known) }
	private var asked: Asked? = null

	/** Those of [chunks] that were loaded, with all around them. */
	private val loaded: MutableSet<Long> = ConcurrentHashMap.newKeySet()
	/** And those that were at the edge of the loaded world. */
	private val glimpsed: MutableSet<Long> = ConcurrentHashMap.newKeySet()

	/** Counts what turned out to be otherwise than was remembered, or was not known. */
	private val revision = AtomicInteger()
	/** A block changed in a loaded chunk after the last [way]. */
	@Volatile
	private var isStale = false

	val size: Int get() = chunks.size

	/** Others have a map of all of it, and it is not here: a chunk that is not known may be anything then. */
	@Volatile
	var lacksMap = false

	/** Places looked at for all ways so far. */
	var looked = 0
		private set

	fun known(key: Long): Known? = chunks[key]

	/**
	 * The chunk is loaded and looks like this. [cameNew]: it was not loaded before; a block that changes under way is no reason to think again at once.
	 * Without all chunks around it ([isWhole]) what lies along its borders is judged half blind: then only its places and the air over them count.
	 */
	fun put(stands: ChunkStands, cameNew: Boolean, isWhole: Boolean) {
		val key = ChunkPos.pack(stands.chunkX, stands.chunkZ)
		(if (isWhole) loaded else glimpsed).add(key)
		var isOther = false
		chunks.compute(key) { _, known ->
			isOther = known == null || known.stands !== stands && !(if (isWhole) known.stands.sameAs(stands) else known.stands.looksLike(stands))
			if (isOther) Known(stands, known?.ladders ?: NO_LADDERS) else known
		}
		if (isOther) if (cameNew) revision.incrementAndGet() else isStale = true
	}

	/** The climbs of any body that begin in the chunk, which is loaded with all around it. */
	fun put(chunkX: Int, chunkZ: Int, ladders: LongArray) {
		var isOther = false
		chunks.computeIfPresent(ChunkPos.pack(chunkX, chunkZ)) { _, known ->
			isOther = !known.ladders.contentEquals(ladders)
			if (isOther) Known(known.stands, ladders) else known
		}
		if (isOther) revision.incrementAndGet()
	}

	/** This is known from before, of the chunks that were not loaded yet. [again]: it is newer than what was recalled already. */
	fun recall(remembered: Collection<Known>, again: Boolean = false) {
		for (known in remembered) {
			val key = ChunkPos.pack(known.stands.chunkX, known.stands.chunkZ)
			chunks.compute(key) { _, before ->
				when {
					before == null -> known
					key in loaded -> before
					key in glimpsed -> if (known.stands.looksLike(before.stands)) known else before
					else -> if (again) known else before
				}
			}
		}
		revision.incrementAndGet()
	}

	/** What was recalled is of another island: only what was loaded counts. */
	fun forget() {
		lacksMap = false
		chunks.keys.removeIf { it !in loaded && it !in glimpsed }
		revision.incrementAndGet()
	}

	/** The chunks that were loaded with all around them, as they were last. */
	fun learned(): List<Known> = loaded.mapNotNull(chunks::get)

	/**
	 * What the way costs from everywhere to [goals], over ground that is remembered; [begin] starts a field, with its goals or (false) at the edge
	 * of what is known. Null when none leads near [start]. Of [warps] only the range counts, not the mana of the moment. [pause] is called
	 * over and over and may end it with an exception: then nothing of it is kept.
	 */
	fun way(
		goals: LongArray, start: Long, physics: WalkPhysics, warps: ClimbWarps.Gear?, water: GoalField.Water?, beyondPrice: Double, pause: () -> Unit = {},
		begin: (StandMap, isSure: Boolean) -> GoalField,
	): Way? {
		val now = revision.get()
		val asked = asked?.takeIf { it.revision == now && it.goals.contentEquals(goals) && it.physics.sameAs(physics) && it.warps?.range == warps?.range && it.water == water && it.beyondPrice == beyondPrice && !(isStale && System.nanoTime() - it.at > STALE_NANOS) }
		if (asked != null) return asked.way?.also { run(it.field, start, pause) }
		this.asked = null
		isStale = false
		val map = map(physics, warps?.let { ClimbWarps.Gear(it.range, it.ticks, MOST_WARPS) })
		val way = sequenceOf(true, false).map { Way(begin(map, it).also { field -> run(field, start, pause) }, it) }.firstOrNull { it.field.least(start).let { cost -> cost > 0.0 && cost < Double.POSITIVE_INFINITY } }
		this.asked = Asked(goals, physics, warps, water, beyondPrice, now, System.nanoTime(), way)
		return way
	}

	private fun run(field: GoalField, start: Long, pause: () -> Unit) {
		val before = field.settled
		field.runTo(start, pause = pause)
		looked += field.settled - before
	}

	private fun map(physics: WalkPhysics, warps: ClimbWarps.Gear?): StandMap {
		// Others put chunks in meanwhile, and one beyond the first ones would have no place in here.
		val known = ArrayList(chunks.values)
		var fromX = Int.MAX_VALUE
		var fromZ = Int.MAX_VALUE
		var toX = Int.MIN_VALUE
		var toZ = Int.MIN_VALUE
		for (chunk in known) {
			fromX = minOf(fromX, chunk.stands.chunkX)
			fromZ = minOf(fromZ, chunk.stands.chunkZ)
			toX = maxOf(toX, chunk.stands.chunkX)
			toZ = maxOf(toZ, chunk.stands.chunkZ)
		}
		val width = minOf(toX - fromX + 1, MOST_WIDE)
		val stands = arrayOfNulls<ChunkStands>(width * minOf(toZ - fromZ + 1, MOST_WIDE))
		for (chunk in known) {
			val index = (chunk.stands.chunkZ - fromZ) * width + chunk.stands.chunkX - fromX
			if (chunk.stands.chunkX - fromX < width && index < stands.size) stands[index] = chunk.stands
		}
		val cells = WarpCells { x, _, z -> if (chunks.containsKey(ChunkPos.pack(x shr 4, z shr 4))) WarpBlocks.AIR_INFO else WarpBlocks.UNKNOWN_INFO }
		return StandMap(cells, physics, fromX, fromZ, width, stands, ladders = { chunks[ChunkPos.pack(it.chunkX, it.chunkZ)]?.ladders ?: NO_LADDERS }, warps = warps)
	}

	private companion object {
		val NO_LADDERS = LongArray(0)
		/** Chunks in a row: no island is larger, and a [StandMap] counts no further. */
		const val MOST_WIDE = 160
		/** As many as any ladder takes. */
		const val MOST_WARPS = 16
		/** A changed block does not matter to a way before so long. */
		const val STALE_NANOS = 5_000_000_000L
	}
}
