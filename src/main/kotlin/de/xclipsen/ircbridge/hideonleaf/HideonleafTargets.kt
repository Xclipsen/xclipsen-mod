package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.core.BlockPos
import java.util.UUID

/**
 * Learned Hideonleaf spawn points (persisted in the shared config, runtime-only in the dev test world; recorded for
 * reference, the bot only targets visible shulkers) and the per-lobby bookkeeping of what was already done.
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

	private const val MAX_SPAWN_POINTS = 256
	private const val SPAWN_DEDUPE_RADIUS = 3
}
