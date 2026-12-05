package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.core.BlockPos
import java.util.UUID

/**
 * Where the bot looks for Hideonleafs: learned spawn points (persisted in the shared config, runtime-only in the dev
 * test world), a coarse exploration grid over Galatea, and the per-lobby bookkeeping of what was already done.
 */
internal object HideonleafTargets {
	/** Learned shulker positions (packed BlockPos), deduplicated within [SPAWN_DEDUPE_RADIUS]. */
	private val spawnPoints = ArrayList<Long>()
	var spawnPointsDirty = false
		private set
	private var persistent = true

	// Per lobby.
	val doneShulkers = HashSet<UUID>()
	private val checkedSpawnPoints = HashSet<Long>()
	private val visitedExplore = HashSet<Long>()
	private val failures = HashMap<String, Int>()

	val spawnPointCount: Int
		get() = spawnPoints.size

	val checkedCount: Int
		get() = checkedSpawnPoints.size

	val exploredCount: Int
		get() = visitedExplore.size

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
		checkedSpawnPoints.clear()
		visitedExplore.clear()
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

	/** Marks spawn points and exploration points near the player as checked for this lobby. */
	fun markNearby(x: Double, z: Double) {
		for (point in spawnPoints) {
			if (point in checkedSpawnPoints) continue
			if (horizontalDistanceSqr(point, x, z) <= SPAWN_CHECK_RADIUS * SPAWN_CHECK_RADIUS) checkedSpawnPoints += point
		}
		for (point in EXPLORE_GRID) {
			if (point in visitedExplore) continue
			if (horizontalDistanceSqr(point, x, z) <= EXPLORE_VISIT_RADIUS * EXPLORE_VISIT_RADIUS) visitedExplore += point
		}
	}

	fun nearestOpenSpawnPoint(x: Double, y: Double, z: Double): Long? =
		spawnPoints.asSequence()
			.filter { it !in checkedSpawnPoints }
			.minByOrNull { BlockPos.of(it).distToCenterSqr(x, y, z) }

	fun nearestOpenExplorePoint(x: Double, z: Double): Long? =
		EXPLORE_GRID.asSequence()
			.filter { it !in visitedExplore }
			.minByOrNull { horizontalDistanceSqr(it, x, z) }

	fun markSpawnPointChecked(point: Long) {
		checkedSpawnPoints += point
	}

	fun markExploreVisited(point: Long) {
		visitedExplore += point
	}

	/** Counts a planning failure for [key]; returns the new count. */
	fun fail(key: String): Int {
		val count = (failures[key] ?: 0) + 1
		failures[key] = count
		return count
	}

	/** Highest standable cell of the column (x, z) in the snapshot, or null when the column is not known. */
	fun resolveColumn(cells: HideonleafCells, x: Int, z: Int, minY: Int, maxY: Int): Int? {
		var known = false
		var y = maxY
		while (y > minY) {
			val flags = cells.flags(x, y, z)
			if (flags and HideonleafBlocks.UNKNOWN == 0) known = true
			if (known && HideonleafRays.isStandable(cells, x, y, z)) return y
			y--
		}
		return null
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

	private fun horizontalDistanceSqr(point: Long, x: Double, z: Double): Double {
		val dx = BlockPos.getX(point) + 0.5 - x
		val dz = BlockPos.getZ(point) + 0.5 - z
		return dx * dx + dz * dz
	}

	private const val MAX_SPAWN_POINTS = 256
	private const val SPAWN_DEDUPE_RADIUS = 3
	private const val SPAWN_CHECK_RADIUS = 16.0
	private const val EXPLORE_VISIT_RADIUS = 32.0
	private const val EXPLORE_STEP = 64
	private const val GALATEA_MIN_X = -1009
	private const val GALATEA_MAX_X = -408
	private const val GALATEA_MIN_Z = -127
	private const val GALATEA_MAX_Z = 212

	/** Grid cell centres over the Galatea bounds; y is 0 and resolved from the snapshot when visited. */
	private val EXPLORE_GRID: List<Long> = buildList {
		var x = GALATEA_MIN_X + EXPLORE_STEP / 2
		while (x <= GALATEA_MAX_X) {
			var z = GALATEA_MIN_Z + EXPLORE_STEP / 2
			while (z <= GALATEA_MAX_Z) {
				add(BlockPos.asLong(x, 0, z))
				z += EXPLORE_STEP
			}
			x += EXPLORE_STEP
		}
	}
}
