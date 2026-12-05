package de.xclipsen.ircbridge.foraging

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.entity.EntityTypeTest
import net.minecraft.world.phys.AABB
import org.slf4j.LoggerFactory
import java.util.IdentityHashMap
import java.util.function.Predicate
import kotlin.math.abs
import kotlin.math.roundToLong

/** Registry-path based classification of tree blocks, with identity caches per Block and BlockState. */
internal object TreeBlocks {
	private const val FLAG_TREE = 1
	private const val FLAG_STEM = 2
	private const val STATE_CACHE_LIMIT = 4096

	private val STEM_SUFFIXES = arrayOf("_log", "_wood", "_stem", "_hyphae")

	private val blockFlags = IdentityHashMap<Block, Int>()
	private val blockIds = IdentityHashMap<Block, String>()
	private val stateKeys = IdentityHashMap<BlockState, String>()

	/** Log-, wood-, stem-, hyphae-, leaves-like or mangrove_roots (registry path based, any namespace). */
	fun isTreeLike(state: BlockState): Boolean = (flags(state.block) and FLAG_TREE) != 0

	/** [isTreeLike] or a block of [extra] (e.g. a barrier hitbox used as connectable for the scan). */
	fun isTreeish(state: BlockState, extra: Block?): Boolean = isTreeLike(state) || (extra != null && state.block === extra)

	/** Log-, wood-, stem- or hyphae-like: candidates for the stem foot. */
	fun isStemLike(state: BlockState): Boolean = (flags(state.block) and FLAG_STEM) != 0

	/** "minecraft:stripped_spruce_log" */
	fun blockId(state: BlockState): String = blockId(state.block)

	/** [blockId] plus the existing properties axis, distance, persistent and waterlogged, sorted by name. */
	fun stateKey(state: BlockState): String {
		synchronized(stateKeys) { stateKeys[state]?.let { return it } }
		val key = buildStateKey(state)
		synchronized(stateKeys) {
			if (stateKeys.size >= STATE_CACHE_LIMIT) {
				stateKeys.clear()
			}
			stateKeys[state] = key
		}
		return key
	}

	private fun buildStateKey(state: BlockState): String {
		val id = blockId(state)
		val props = ArrayList<String>(4)
		if (state.hasProperty(BlockStateProperties.AXIS)) {
			props += "axis=" + state.getValue(BlockStateProperties.AXIS).serializedName
		}
		if (state.hasProperty(BlockStateProperties.DISTANCE)) {
			props += "distance=" + state.getValue(BlockStateProperties.DISTANCE)
		}
		if (state.hasProperty(BlockStateProperties.PERSISTENT)) {
			props += "persistent=" + state.getValue(BlockStateProperties.PERSISTENT)
		}
		if (state.hasProperty(BlockStateProperties.WATERLOGGED)) {
			props += "waterlogged=" + state.getValue(BlockStateProperties.WATERLOGGED)
		}
		return if (props.isEmpty()) id else props.joinToString(",", "$id[", "]")
	}

	private fun blockId(block: Block): String {
		synchronized(blockIds) { blockIds[block]?.let { return it } }
		val id = BuiltInRegistries.BLOCK.getKey(block).toString()
		synchronized(blockIds) { blockIds[block] = id }
		return id
	}

	private fun flags(block: Block): Int {
		synchronized(blockFlags) { blockFlags[block]?.let { return it } }
		val path = BuiltInRegistries.BLOCK.getKey(block).path
		val stem = STEM_SUFFIXES.any { path.endsWith(it) }
		val tree = stem || path.endsWith("_leaves") || path.endsWith("mangrove_roots")
		val value = (if (tree) FLAG_TREE else 0) or (if (stem) FLAG_STEM else 0)
		synchronized(blockFlags) { blockFlags[block] = value }
		return value
	}
}

/** Immutable after construction. Positions are BlockPos.asLong values. */
internal class TreeSnapshot(
	val clicked: Long,
	val foot: Long,
	val positions: LongArray,
	val stateKeys: Array<String>,
	val capped: Boolean,
	val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int,
	val displays: List<DisplaySnapshot>,
	val scanNanos: Long,
	val extra: Block?,
) {
	private val index = Long2IntOpenHashMap(positions.size).apply {
		defaultReturnValue(-1)
		for (i in positions.indices) put(positions[i], i)
	}

	/** -1 if absent. */
	fun indexOf(pos: Long): Int = index.get(pos)

	fun contains(pos: Long): Boolean = index.containsKey(pos)

	/** Inside the bounding box grown by [margin] blocks. */
	fun inBounds(x: Int, y: Int, z: Int, margin: Int): Boolean =
		x >= minX - margin && x <= maxX + margin &&
			y >= minY - margin && y <= maxY + margin &&
			z >= minZ - margin && z <= maxZ + margin

	/** dx,dy,dz relative to foot. */
	fun rel(pos: Long): IntArray = intArrayOf(
		BlockPos.getX(pos) - BlockPos.getX(foot),
		BlockPos.getY(pos) - BlockPos.getY(foot),
		BlockPos.getZ(pos) - BlockPos.getZ(foot),
	)

	fun toJson(): Map<String, Any?> {
		val palette = LinkedHashMap<String, Int>()
		val blocks = ArrayList<List<Int>>(positions.size)
		for (i in positions.indices) {
			val paletteIndex = palette.getOrPut(stateKeys[i]) { palette.size }
			val rel = rel(positions[i])
			blocks += listOf(rel[0], rel[1], rel[2], paletteIndex)
		}
		val json = LinkedHashMap<String, Any?>()
		json["clicked"] = absolute(clicked)
		json["foot"] = absolute(foot)
		json["count"] = positions.size
		json["capped"] = capped
		json["scanMs"] = round2(scanNanos / 1_000_000.0)
		json["bounds"] = linkedMapOf<String, Any?>("min" to listOf(minX, minY, minZ), "max" to listOf(maxX, maxY, maxZ))
		json["palette"] = palette.keys.toList()
		json["blocks"] = blocks
		json["displays"] = displays.map { it.toJson(foot) }
		return json
	}

	private fun absolute(pos: Long): List<Int> = listOf(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos))
}

internal class DisplaySnapshot(val id: Int, val x: Double, val y: Double, val z: Double, val state: String, val name: String?) {
	/** dx,dy,dz relative to [foot], 2 decimals. */
	fun toJson(foot: Long): Map<String, Any?> = linkedMapOf<String, Any?>(
		"id" to id,
		"dx" to round2(x - BlockPos.getX(foot)),
		"dy" to round2(y - BlockPos.getY(foot)),
		"dz" to round2(z - BlockPos.getZ(foot)),
		"state" to state,
		"name" to name,
	)
}

internal class TreeDiff(
	val removed: List<Long>,
	val changed: List<Pair<Long, String>>,
	val added: List<Pair<Long, String>>,
	val restored: Int,
	val displays: List<DisplaySnapshot>,
) {
	/** Positions relative to the snapshot foot. */
	fun toJson(snapshot: TreeSnapshot): Map<String, Any?> {
		val json = LinkedHashMap<String, Any?>()
		json["removed"] = removed.map { snapshot.rel(it).toList() }
		json["changed"] = changed.map { (pos, key) -> withKey(snapshot.rel(pos), key) }
		json["added"] = added.map { (pos, key) -> withKey(snapshot.rel(pos), key) }
		json["same"] = restored
		json["displays"] = displays.map { it.toJson(snapshot.foot) }
		return json
	}

	private fun withKey(rel: IntArray, key: String): List<Any> = listOf(rel[0], rel[1], rel[2], key)
}

/** One-shot tree flood fill and re-check; runs at session start, end and regrowth, never per frame. */
internal object TreeScanner {
	const val MAX_BLOCKS = 3000
	const val MAX_HORIZONTAL = 20
	const val MAX_VERTICAL = 40

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/tree_scanner")

	private const val SEED_RADIUS = 2
	private const val LOCATE_STEM_STEPS = 6
	private const val MAX_LEAF_DEPTH = 5
	private const val DISPLAY_MARGIN = 3.0
	private const val DISPLAY_LIMIT = 512
	private const val ADDED_MARGIN = 2
	private const val MAX_ADDED_VOLUME = 60_000L

	/** dx,dy,dz triples of the 26 neighbours. */
	private val NEIGHBOURS: IntArray = IntArray(26 * 3).also { offsets ->
		var i = 0
		for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
			if (dx == 0 && dy == 0 && dz == 0) continue
			offsets[i++] = dx
			offsets[i++] = dy
			offsets[i++] = dz
		}
	}

	/**
	 * Client thread. Two-phase 26-neighbour fill so touching leaves do not merge neighbouring trees:
	 * stem phase over stem-like blocks and [extraConnectable] (a leaf start first walks up to 6 tree-like steps to the
	 * nearest stem), then a leaf phase over non-stem tree-like blocks up to [MAX_LEAF_DEPTH] steps from the stem.
	 * Without a reachable stem it falls back to one fill over all tree-like blocks. Null if nothing tree-like is found.
	 */
	fun scan(level: ClientLevel, start: BlockPos, extraConnectable: Block?): TreeSnapshot? {
		val startNanos = System.nanoTime()
		val sx = start.x
		val sy = start.y
		val sz = start.z
		val cursor = BlockPos.MutableBlockPos()
		val accepted = LongOpenHashSet()
		val found = LongArrayList()
		val keys = ArrayList<String>()
		var treeLikeFound = false
		var capped = false
		var full = false

		fun stemOrExtra(state: BlockState): Boolean =
			TreeBlocks.isStemLike(state) || (extraConnectable != null && state.block === extraConnectable)

		fun inRange(x: Int, y: Int, z: Int): Boolean =
			abs(x - sx) <= MAX_HORIZONTAL && abs(z - sz) <= MAX_HORIZONTAL && abs(y - sy) <= MAX_VERTICAL

		fun stateAt(pos: Long): BlockState = level.getBlockState(cursor.set(pos))

		fun add(pos: Long, state: BlockState): Boolean {
			if (found.size >= MAX_BLOCKS) {
				capped = true
				full = true
				return false
			}
			accepted.add(pos)
			found.add(pos)
			keys += TreeBlocks.stateKey(state)
			if (TreeBlocks.isTreeLike(state)) treeLikeFound = true
			return true
		}

		// BFS from already accepted seeds; nodes at maxDepth are not expanded.
		fun flood(seeds: LongArray, accepts: (BlockState) -> Boolean, maxDepth: Int) {
			val queue = LongArrayFIFOQueue()
			val depths = IntArrayFIFOQueue()
			val checked = LongOpenHashSet()
			for (seed in seeds) {
				checked.add(seed)
				queue.enqueue(seed)
				depths.enqueue(0)
			}
			while (!queue.isEmpty()) {
				val pos = queue.dequeueLong()
				val depth = depths.dequeueInt()
				if (depth >= maxDepth) continue
				val px = BlockPos.getX(pos)
				val py = BlockPos.getY(pos)
				val pz = BlockPos.getZ(pos)
				var o = 0
				while (o < NEIGHBOURS.size) {
					val nx = px + NEIGHBOURS[o]
					val ny = py + NEIGHBOURS[o + 1]
					val nz = pz + NEIGHBOURS[o + 2]
					o += 3
					val next = BlockPos.asLong(nx, ny, nz)
					if (!checked.add(next) || accepted.contains(next) || !level.hasChunkAt(nx, nz)) continue
					val state = level.getBlockState(cursor.set(nx, ny, nz))
					if (!accepts(state)) continue
					if (!inRange(nx, ny, nz)) {
						capped = true
						continue
					}
					if (!add(next, state)) return
					queue.enqueue(next)
					depths.enqueue(depth + 1)
				}
			}
		}

		// Nearest stem-like/extra block within LOCATE_STEM_STEPS tree-like steps of a leaf, or null.
		fun locateStem(leaf: Long): Long? {
			val queue = LongArrayFIFOQueue()
			val depths = IntArrayFIFOQueue()
			val checked = LongOpenHashSet()
			checked.add(leaf)
			queue.enqueue(leaf)
			depths.enqueue(0)
			while (!queue.isEmpty()) {
				val pos = queue.dequeueLong()
				val depth = depths.dequeueInt() + 1
				val px = BlockPos.getX(pos)
				val py = BlockPos.getY(pos)
				val pz = BlockPos.getZ(pos)
				var o = 0
				while (o < NEIGHBOURS.size) {
					val nx = px + NEIGHBOURS[o]
					val ny = py + NEIGHBOURS[o + 1]
					val nz = pz + NEIGHBOURS[o + 2]
					o += 3
					val next = BlockPos.asLong(nx, ny, nz)
					if (!checked.add(next) || !level.hasChunkAt(nx, nz) || !inRange(nx, ny, nz)) continue
					val state = level.getBlockState(cursor.set(nx, ny, nz))
					if (stemOrExtra(state)) return next
					if (depth < LOCATE_STEM_STEPS && TreeBlocks.isTreeLike(state)) {
						queue.enqueue(next)
						depths.enqueue(depth)
					}
				}
			}
			return null
		}

		val startLong = start.asLong()
		var stemSeed: Long? = null
		var leafSeed: Long? = null
		if (level.hasChunkAt(sx, sz)) {
			val startState = level.getBlockState(start)
			when {
				stemOrExtra(startState) -> stemSeed = startLong
				TreeBlocks.isTreeLike(startState) -> leafSeed = startLong
				else -> {
					// Nearest stem/extra block within 2 blocks, otherwise the nearest other tree-like block.
					var stemDist = Int.MAX_VALUE
					var leafDist = Int.MAX_VALUE
					for (dx in -SEED_RADIUS..SEED_RADIUS) for (dz in -SEED_RADIUS..SEED_RADIUS) {
						if (!level.hasChunkAt(sx + dx, sz + dz)) continue
						for (dy in -SEED_RADIUS..SEED_RADIUS) {
							val state = level.getBlockState(cursor.set(sx + dx, sy + dy, sz + dz))
							val dist = dx * dx + dy * dy + dz * dz
							if (stemOrExtra(state)) {
								if (dist < stemDist) {
									stemDist = dist
									stemSeed = cursor.asLong()
								}
							} else if (TreeBlocks.isTreeLike(state) && dist < leafDist) {
								leafDist = dist
								leafSeed = cursor.asLong()
							}
						}
					}
				}
			}
		}

		val leaf = leafSeed
		if (stemSeed == null && leaf != null) stemSeed = locateStem(leaf)
		val stem = stemSeed
		if (stem != null) {
			add(stem, stateAt(stem))
			flood(longArrayOf(stem), ::stemOrExtra, Int.MAX_VALUE)
			if (!full) {
				flood(found.toLongArray(), { TreeBlocks.isTreeLike(it) && !TreeBlocks.isStemLike(it) }, MAX_LEAF_DEPTH)
			}
		} else if (leaf != null) {
			add(leaf, stateAt(leaf))
			flood(longArrayOf(leaf), { TreeBlocks.isTreeLike(it) || stemOrExtra(it) }, Int.MAX_VALUE)
		}

		if (!treeLikeFound) return null

		val positions = found.toLongArray()
		var minX = Int.MAX_VALUE
		var minY = Int.MAX_VALUE
		var minZ = Int.MAX_VALUE
		var maxX = Int.MIN_VALUE
		var maxY = Int.MIN_VALUE
		var maxZ = Int.MIN_VALUE
		var foot = startLong
		var footY = Int.MAX_VALUE
		var footDist = Long.MAX_VALUE
		for (pos in positions) {
			val x = BlockPos.getX(pos)
			val y = BlockPos.getY(pos)
			val z = BlockPos.getZ(pos)
			if (x < minX) minX = x
			if (y < minY) minY = y
			if (z < minZ) minZ = z
			if (x > maxX) maxX = x
			if (y > maxY) maxY = y
			if (z > maxZ) maxZ = z
			if (y > footY) continue
			if (!TreeBlocks.isStemLike(stateAt(pos))) continue
			val ddx = (x - sx).toLong()
			val ddz = (z - sz).toLong()
			val dist = ddx * ddx + ddz * ddz
			if (y < footY || dist < footDist) {
				foot = pos
				footY = y
				footDist = dist
			}
		}

		val displays = displaysIn(level, boundsBox(minX, minY, minZ, maxX, maxY, maxZ, DISPLAY_MARGIN), DISPLAY_LIMIT)
		return TreeSnapshot(
			clicked = startLong,
			foot = foot,
			positions = positions,
			stateKeys = keys.toTypedArray(),
			capped = capped,
			minX = minX, minY = minY, minZ = minZ, maxX = maxX, maxY = maxY, maxZ = maxZ,
			displays = displays,
			scanNanos = System.nanoTime() - startNanos,
			extra = extraConnectable,
		)
	}

	/**
	 * Client thread. Re-checks every snapshot position (unloaded ones are skipped) and scans the bounds grown by 2
	 * for added tree-like (or extra) blocks unless that volume exceeds 60k blocks. Also re-snapshots block displays.
	 */
	fun diff(level: ClientLevel, snapshot: TreeSnapshot): TreeDiff {
		val cursor = BlockPos.MutableBlockPos()
		val removed = ArrayList<Long>()
		val changed = ArrayList<Pair<Long, String>>()
		val added = ArrayList<Pair<Long, String>>()
		var restored = 0

		for (i in snapshot.positions.indices) {
			val pos = snapshot.positions[i]
			if (!level.hasChunkAt(BlockPos.getX(pos), BlockPos.getZ(pos))) continue
			cursor.set(pos)
			val state = level.getBlockState(cursor)
			val key = TreeBlocks.stateKey(state)
			when {
				key == snapshot.stateKeys[i] -> restored++
				TreeBlocks.isTreeish(state, snapshot.extra) -> changed += pos to key
				else -> removed += pos
			}
		}

		val m = ADDED_MARGIN
		val volume = (snapshot.maxX - snapshot.minX + 1L + 2 * m) *
			(snapshot.maxY - snapshot.minY + 1L + 2 * m) *
			(snapshot.maxZ - snapshot.minZ + 1L + 2 * m)
		if (volume <= MAX_ADDED_VOLUME) {
			for (x in snapshot.minX - m..snapshot.maxX + m) for (z in snapshot.minZ - m..snapshot.maxZ + m) {
				if (!level.hasChunkAt(x, z)) continue
				for (y in snapshot.minY - m..snapshot.maxY + m) {
					val pos = BlockPos.asLong(x, y, z)
					if (snapshot.contains(pos)) continue
					cursor.set(x, y, z)
					val state = level.getBlockState(cursor)
					if (TreeBlocks.isTreeish(state, snapshot.extra)) added += pos to TreeBlocks.stateKey(state)
				}
			}
		}

		val box = boundsBox(snapshot.minX, snapshot.minY, snapshot.minZ, snapshot.maxX, snapshot.maxY, snapshot.maxZ, DISPLAY_MARGIN)
		return TreeDiff(removed, changed, added, restored, displaysIn(level, box, DISPLAY_LIMIT))
	}

	/** Block displays (tree-like or not) whose position lies inside [box], at most [limit]. */
	fun displaysIn(level: ClientLevel, box: AABB, limit: Int): List<DisplaySnapshot> {
		if (limit <= 0) return emptyList()
		val entities = ArrayList<Display.BlockDisplay>()
		runCatching {
			level.getEntities(
				EntityTypeTest.forClass<Entity, Display.BlockDisplay>(Display.BlockDisplay::class.java),
				box,
				Predicate<Display.BlockDisplay> { entity -> !entity.isRemoved && box.contains(entity.x, entity.y, entity.z) },
				entities,
				limit,
			)
		}.onFailure { LOGGER.warn("Block display query failed", it) }

		val result = ArrayList<DisplaySnapshot>(entities.size)
		for (entity in entities) {
			runCatching {
				val state = entity.blockRenderState()?.blockState()
				DisplaySnapshot(
					id = entity.id,
					x = entity.x,
					y = entity.y,
					z = entity.z,
					state = state?.let(TreeBlocks::stateKey) ?: "none",
					name = entity.customName?.string,
				)
			}.onSuccess { result += it }
				.onFailure { LOGGER.warn("Reading block display {} failed", entity.id, it) }
		}
		return result
	}

	private fun boundsBox(minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int, margin: Double): AABB = AABB(
		minX - margin, minY - margin, minZ - margin,
		maxX + 1 + margin, maxY + 1 + margin, maxZ + 1 + margin,
	)
}

private fun round2(value: Double): Double = (value * 100.0).roundToLong() / 100.0
