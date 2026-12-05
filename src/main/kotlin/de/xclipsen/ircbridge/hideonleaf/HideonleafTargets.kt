package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.core.BlockPos
import java.util.UUID

/**
 * Learned Hideonleaf spawn points (persisted in the shared config, runtime-only in the dev test world) plus measured
 * defaults, used to pick scouting vantages (the bot only targets visible shulkers), and the per-lobby bookkeeping of
 * what was already done.
 */
internal object HideonleafTargets {
	/** Learned shulker positions (packed BlockPos), deduplicated within [SPAWN_DEDUPE_RADIUS]. */
	private val spawnPoints = ArrayList<Long>()
	var spawnPointsDirty = false
		private set
	private var persistent = true

	// Per lobby.
	val doneShulkers = HashSet<UUID>()
	private val failures = HashMap<String, Int>()

	val spawnPointCount: Int
		get() = spawnPoints.size

	/** Loads the learned points; in the dev test world ([persistent] false) they start empty and are never saved. */
	fun load(config: BridgeConfig, persistent: Boolean) {
		this.persistent = persistent
		spawnPoints.clear()
		spawnPointsDirty = false
		if (persistent) {
			for (entry in config.hideonleafSpawnPoints) parse(entry)?.let(spawnPoints::add)
		}
	}

	fun resetLobby() {
		doneShulkers.clear()
		failures.clear()
	}

	/** Records a seen shulker position; returns true when it is new. */
	fun learn(pos: BlockPos, config: BridgeConfig?): Boolean {
		for (point in spawnPoints) {
			if (pos.distSqr(BlockPos.of(point)) <= SPAWN_DEDUPE_RADIUS * SPAWN_DEDUPE_RADIUS) return false
		}
		if (spawnPoints.size >= MAX_SPAWN_POINTS) return false
		spawnPoints += pos.asLong()
		if (persistent && config != null) {
			config.hideonleafSpawnPoints = spawnPoints.map(::format).toMutableList()
			spawnPointsDirty = true
		}
		return true
	}

	fun markSaved() {
		spawnPointsDirty = false
	}

	/** Copies the live learned points into a config that is about to be saved from the ClickGUI. */
	fun adoptLiveState(live: BridgeConfig, target: BridgeConfig) {
		if (live === target) return
		target.hideonleafSpawnPoints = live.hideonleafSpawnPoints.toMutableList()
	}

	/** Counts a planning failure for [key]; returns the new count. */
	fun fail(key: String): Int {
		val count = (failures[key] ?: 0) + 1
		failures[key] = count
		return count
	}

	fun normalize(points: List<String?>?): MutableList<String> {
		val result = ArrayList<Long>()
		for (entry in points.orEmpty()) {
			val pos = parse(entry ?: continue) ?: continue
			val position = BlockPos.of(pos)
			if (result.none { BlockPos.of(it).distSqr(position) <= SPAWN_DEDUPE_RADIUS * SPAWN_DEDUPE_RADIUS }) result += pos
			if (result.size >= MAX_SPAWN_POINTS) break
		}
		return result.map(::format).toMutableList()
	}

	private fun parse(entry: String): Long? {
		val parts = entry.split(',')
		if (parts.size != 3) return null
		val x = parts[0].trim().toIntOrNull() ?: return null
		val y = parts[1].trim().toIntOrNull() ?: return null
		val z = parts[2].trim().toIntOrNull() ?: return null
		if (x !in -30_000_000..30_000_000 || y !in -2048..2048 || z !in -30_000_000..30_000_000) return null
		return BlockPos.asLong(x, y, z)
	}

	private fun format(point: Long): String = "${BlockPos.getX(point)},${BlockPos.getY(point)},${BlockPos.getZ(point)}"

	/** Learned points plus the measured defaults, deduplicated: everything known about where Hideonleafs spawn. */
	private fun knownPoints(): List<Long> {
		val result = ArrayList<Long>(spawnPoints)
		for (point in DEFAULT_SPAWN_CELLS) {
			val position = BlockPos.of(point)
			if (result.none { BlockPos.of(it).distSqr(position) <= SPAWN_DEDUPE_RADIUS * SPAWN_DEDUPE_RADIUS }) result += point
		}
		return result
	}

	/**
	 * Scouting centres: the known spawn points split into one to three groups along x (the area is about 230 blocks
	 * wide), each refined by a few k-means passes. Returns (x, y, z) centroids, or empty without any known point.
	 */
	fun scoutCenters(): List<DoubleArray> {
		val points = knownPoints()
		if (points.isEmpty()) return emptyList()
		val minX = points.minOf { BlockPos.getX(it) }
		val maxX = points.maxOf { BlockPos.getX(it) }
		val span = maxX - minX
		val groups = when {
			span > SCOUT_SPLIT_THREE -> 3
			span > SCOUT_SPLIT_TWO -> 2
			else -> 1
		}.coerceAtMost(points.size)
		val sorted = points.sortedBy { BlockPos.getX(it) }
		var centers = List(groups) { group -> centroid(sorted.subList(group * sorted.size / groups, (group + 1) * sorted.size / groups)) }
		repeat(KMEANS_PASSES) {
			val members = List(groups) { ArrayList<Long>() }
			for (point in points) {
				val nearest = centers.indices.minBy { index -> horizontalSqr(centers[index], point) }
				members[nearest] += point
			}
			centers = centers.indices.map { index -> if (members[index].isEmpty()) centers[index] else centroid(members[index]) }
		}
		return centers
	}

	private fun centroid(points: List<Long>): DoubleArray {
		var x = 0.0
		var y = 0.0
		var z = 0.0
		for (point in points) {
			x += BlockPos.getX(point) + 0.5
			y += BlockPos.getY(point).toDouble()
			z += BlockPos.getZ(point) + 0.5
		}
		return doubleArrayOf(x / points.size, y / points.size, z / points.size)
	}

	private fun horizontalSqr(center: DoubleArray, point: Long): Double {
		val dx = center[0] - (BlockPos.getX(point) + 0.5)
		val dz = center[2] - (BlockPos.getZ(point) + 0.5)
		return dx * dx + dz * dz
	}

	/**
	 * A high, dry, standable feet cell with open sky (no solid block in the [SCOUT_SKY_CHECK] cells above) within
	 * [SCOUT_VANTAGE_RADIUS] columns of [center]; higher is better, distance costs a little. Null when the area is not
	 * captured yet (the bot then plans towards the centre column).
	 */
	fun scoutVantage(cells: HideonleafCells, center: DoubleArray): Long? {
		val centerX = kotlin.math.floor(center[0]).toInt()
		val centerZ = kotlin.math.floor(center[2]).toInt()
		val baseY = kotlin.math.floor(center[1]).toInt()
		var best: Long? = null
		var bestScore = Double.NEGATIVE_INFINITY
		for (dx in -SCOUT_VANTAGE_RADIUS..SCOUT_VANTAGE_RADIUS) {
			for (dz in -SCOUT_VANTAGE_RADIUS..SCOUT_VANTAGE_RADIUS) {
				val horizontal = kotlin.math.sqrt((dx * dx + dz * dz).toDouble())
				if (horizontal > SCOUT_VANTAGE_RADIUS) continue
				val x = centerX + dx
				val z = centerZ + dz
				// Highest standable surface of the column within the scan band.
				for (y in baseY + SCOUT_SCAN_UP downTo baseY - SCOUT_SCAN_DOWN) {
					if (!HideonleafRays.isStandable(cells, x, y, z)) continue
					val water = (cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and HideonleafBlocks.WATER != 0
					var open = !water
					for (up in 2..SCOUT_SKY_CHECK) {
						if (!open) break
						val flags = cells.flags(x, y + up, z)
						if (flags and HideonleafBlocks.UNKNOWN != 0 || flags and HideonleafBlocks.PASSABLE == 0) open = false
					}
					if (open) {
						val score = y - horizontal * SCOUT_DISTANCE_WEIGHT
						if (score > bestScore) {
							bestScore = score
							best = BlockPos.asLong(x, y, z)
						}
					}
					break
				}
			}
		}
		return best
	}

	/**
	 * Hideonleaf shulker cells measured on Hypixel (the ground is the block below). Seed for scouting; learned points
	 * add to them. The area spans about x -762..-532, z -76..96.
	 */
	private val DEFAULT_SPAWN_CELLS: LongArray = longArrayOf(
		BlockPos.asLong(-532, 121, 41), BlockPos.asLong(-542, 114, -32), BlockPos.asLong(-542, 122, -12),
		BlockPos.asLong(-549, 116, -33), BlockPos.asLong(-578, 126, 24), BlockPos.asLong(-582, 117, -46),
		BlockPos.asLong(-590, 122, -51), BlockPos.asLong(-596, 112, -39), BlockPos.asLong(-601, 113, 14),
		BlockPos.asLong(-634, 115, 53), BlockPos.asLong(-660, 97, 62), BlockPos.asLong(-677, 120, 64),
		BlockPos.asLong(-698, 102, 31), BlockPos.asLong(-562, 121, -3), BlockPos.asLong(-563, 108, 18),
		BlockPos.asLong(-592, 95, 39), BlockPos.asLong(-594, 119, -47), BlockPos.asLong(-596, 113, 23),
		BlockPos.asLong(-536, 122, 70), BlockPos.asLong(-559, 124, 79), BlockPos.asLong(-592, 95, 91),
		BlockPos.asLong(-618, 96, 96), BlockPos.asLong(-666, 88, 49), BlockPos.asLong(-670, 114, -76),
		BlockPos.asLong(-707, 117, 64), BlockPos.asLong(-712, 119, 83), BlockPos.asLong(-741, 114, -42),
		BlockPos.asLong(-762, 119, -15), BlockPos.asLong(-688, 95, 57), BlockPos.asLong(-676, 131, -78),
		BlockPos.asLong(-672, 115, -73), BlockPos.asLong(-609, 113, -36), BlockPos.asLong(-603, 99, 20),
		BlockPos.asLong(-550, 118, -3), BlockPos.asLong(-745, 119, -13), BlockPos.asLong(-592, 95, 83),
		BlockPos.asLong(-591, 113, 38), BlockPos.asLong(-582, 97, 57),
	)

	private const val MAX_SPAWN_POINTS = 256
	private const val SPAWN_DEDUPE_RADIUS = 3
	/** x span of the known points above which scouting uses two / three centres (the client sees shulkers ~200 blocks away). */
	private const val SCOUT_SPLIT_TWO = 60
	private const val SCOUT_SPLIT_THREE = 260
	private const val KMEANS_PASSES = 4
	private const val SCOUT_VANTAGE_RADIUS = 12
	private const val SCOUT_SCAN_UP = 30
	private const val SCOUT_SCAN_DOWN = 12
	private const val SCOUT_SKY_CHECK = 6
	private const val SCOUT_DISTANCE_WEIGHT = 0.5
}
