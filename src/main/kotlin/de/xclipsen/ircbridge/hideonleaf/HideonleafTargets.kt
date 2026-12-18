package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.automation.travel.RouteNoise
import de.xclipsen.ircbridge.automation.travel.TravelRays
import net.minecraft.core.BlockPos
import kotlin.math.sqrt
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
	/** Shulkers not to target again in this lobby; changed through [markDone] and [releaseSkipped]. */
	val doneShulkers = HashSet<UUID>()
	/**
	 * The [doneShulkers] that were skipped or whose fight was abandoned: the lobby wait's re-scout gives them all another
	 * try, also the ones out of tracking range then ([releaseSkipped]).
	 */
	private val skippedShulkers = HashSet<UUID>()
	private val failures = HashMap<String, Int>()
	/** [scoutCenters] of the current spawn knowledge: dropped when a point is learned or loaded, and per lobby. */
	private var scoutCentersCache: List<DoubleArray>? = null

	val spawnPointCount: Int
		get() = spawnPoints.size

	/** Loads the learned points; in the dev test world ([persistent] false) they start empty and are never saved. */
	fun load(config: BridgeConfig, persistent: Boolean) {
		this.persistent = persistent
		spawnPoints.clear()
		spotFailures.clear()
		spawnPointsDirty = false
		scoutCentersCache = null
		if (persistent) {
			for (entry in config.hideonleafSpawnPoints) parse(entry)?.let(spawnPoints::add)
		}
	}

	fun resetLobby() {
		doneShulkers.clear()
		skippedShulkers.clear()
		failures.clear()
		spots.clear()
		scoutCentersCache = null
		// Player occupancy belongs to the old lobby; terrain failures repeat in every lobby and keep their cooldown.
		spotFailures.values.removeIf { it.player }
	}

	/**
	 * Shulker [id] is done for this lobby. [releasable]: it was skipped or its fight abandoned, so the lobby wait's
	 * re-scout may give it another try ([releaseSkipped]); a won one, or one an in-lobby recovery skipped, stays done.
	 */
	fun markDone(id: UUID, releasable: Boolean) {
		doneShulkers += id
		if (releasable) skippedShulkers += id else skippedShulkers -= id
	}

	/**
	 * Takes every skipped or abandoned shulker of this lobby off [doneShulkers], wherever it is (their spot cooldowns
	 * still pace the retries; won ones despawn about a second after the win); returns them.
	 */
	fun releaseSkipped(): Set<UUID> {
		if (skippedShulkers.isEmpty()) return emptySet()
		val released = HashSet(skippedShulkers)
		doneShulkers -= released
		skippedShulkers.clear()
		return released
	}

	// ── Spawn spots: kills, respawns and failure cooldowns ────────────

	/** Per lobby: a spawn spot's last kill and whether it was observed empty since (then a reappearance is a respawn). */
	private class Spot {
		var killedMs = 0L
		var seenEmptyAfterKill = false
		var lastSeenEmptyMs = 0L
		var lastSeenOccupiedMs = 0L
	}

	private class SpotFailure(val untilMs: Long, val reason: String, val count: Int, val player: Boolean)

	private val spots = HashMap<Long, Spot>()
	/** Spot -> failure cooldown; terrain failures survive lobby hops (cleared on start), player occupancy does not. */
	private val spotFailures = HashMap<Long, SpotFailure>()

	/** Smoothed observed delay between a kill and the next Hideonleaf at the same spot (ms), or -1 until one was seen. */
	var respawnDelayMs = -1L
		private set
	var respawnSamples = 0
		private set

	/**
	 * Identity of the spawn spot [cell] belongs to: the nearest learned or default spawn point within
	 * [SPAWN_DEDUPE_RADIUS], else the cell itself. Respawns and failures are tracked per spot, not per entity.
	 */
	fun spotKey(cell: Long): Long {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		var best = cell
		var bestDistance = SPAWN_DEDUPE_RADIUS * SPAWN_DEDUPE_RADIUS + 1
		fun consider(point: Long) {
			val dx = BlockPos.getX(point) - x
			val dy = BlockPos.getY(point) - y
			val dz = BlockPos.getZ(point) - z
			val distance = dx * dx + dy * dy + dz * dz
			if (distance < bestDistance) {
				bestDistance = distance
				best = point
			}
		}
		for (point in spawnPoints) consider(point)
		for (point in DEFAULT_SPAWN_CELLS) consider(point)
		return best
	}

	/**
	 * Throttled observation of the live, not-done Hideonleafs' spots ([occupied]): a killed spot seen empty (within
	 * [SPOT_OBSERVE_RANGE] of the player) and occupied again later yields a respawn delay sample.
	 */
	fun observeSpots(occupied: Set<Long>, playerX: Double, playerZ: Double, nowMs: Long) {
		for (key in occupied) {
			val spot = spots.getOrPut(key, ::Spot)
			if (spot.killedMs > 0L && spot.seenEmptyAfterKill) {
				val delay = nowMs - spot.killedMs
				val sample = delay in MIN_RESPAWN_SAMPLE_MS..MAX_RESPAWN_SAMPLE_MS
				if (sample) {
					respawnDelayMs = if (respawnDelayMs < 0L) delay else (respawnDelayMs + (delay - respawnDelayMs) * RESPAWN_SMOOTHING).toLong()
					respawnSamples++
				}
				HideonleafDebug.log {
					"SPOT ${HideonleafDebug.cell(key)} respawned ${delay / 1000} s after its kill (${if (sample) "sample" else "ignored"}; " +
						"estimate ${respawnDelayMs / 1000} s from $respawnSamples)"
				}
			}
			spot.killedMs = 0L
			spot.seenEmptyAfterKill = false
			spot.lastSeenOccupiedMs = nowMs
		}
		for ((key, spot) in spots) {
			if (key in occupied) continue
			val dx = BlockPos.getX(key) + 0.5 - playerX
			val dz = BlockPos.getZ(key) + 0.5 - playerZ
			if (dx * dx + dz * dz > SPOT_OBSERVE_RANGE * SPOT_OBSERVE_RANGE) continue
			spot.lastSeenEmptyMs = nowMs
			if (spot.killedMs > 0L) spot.seenEmptyAfterKill = true
		}
	}

	/** A Hideonleaf at [key] was caught: starts its respawn clock and clears its failure cooldown. */
	fun markKilled(key: Long, nowMs: Long) {
		val spot = spots.getOrPut(key, ::Spot)
		spot.killedMs = nowMs
		spot.seenEmptyAfterKill = false
		spotFailures.remove(key)
	}

	/** Puts [key] on a failure cooldown that grows with repeated failures (capped at [SPOT_FAILURE_MAX_COOLDOWN_MS]). */
	fun recordFailure(key: Long, reason: String, nowMs: Long) {
		val previous = spotFailures[key]
		val count = if (previous != null && !previous.player && nowMs - previous.untilMs < SPOT_FAILURE_MEMORY_MS) previous.count + 1 else 1
		val cooldown = (SPOT_FAILURE_COOLDOWN_MS * count).coerceAtMost(SPOT_FAILURE_MAX_COOLDOWN_MS)
		spotFailures[key] = SpotFailure(nowMs + cooldown, reason, count, player = false)
		HideonleafDebug.log { "SPOT ${HideonleafDebug.cell(key)} failure #$count ($reason): not picked again for ${cooldown / 1000} s" }
	}

	/** Another player stands at [key]: skip it for [SPOT_PLAYER_COOLDOWN_MS] (no failure count). */
	fun recordOccupied(key: Long, who: String, nowMs: Long) {
		val previous = spotFailures[key]
		if (previous != null && !previous.player && previous.untilMs > nowMs + SPOT_PLAYER_COOLDOWN_MS) return
		spotFailures[key] = SpotFailure(nowMs + SPOT_PLAYER_COOLDOWN_MS, "player $who there", previous?.count ?: 0, player = true)
	}

	/** Why [key] is on cooldown ("reason, N s left"), or null when it may be targeted. */
	fun spotCooldown(key: Long, nowMs: Long): String? {
		val failure = spotFailures[key] ?: return null
		if (failure.untilMs <= nowMs) return null
		return "${failure.reason}, ${(failure.untilMs - nowMs + 999) / 1000} s left"
	}

	/** Earlier failures at [key] in this run (also expired ones); scoring adds a small risk penalty per failure. */
	fun failureCount(key: Long): Int = spotFailures[key]?.count ?: 0

	/**
	 * Milliseconds until the soonest expected respawn of a spot killed in this lobby (slightly negative: just overdue;
	 * spots overdue by more than [RESPAWN_OVERDUE_GRACE_MS] are ignored); null when unknown or none is expected.
	 */
	fun nextRespawnEtaMs(nowMs: Long): Long? {
		if (respawnDelayMs < 0L) return null
		var best: Long? = null
		for (spot in spots.values) {
			if (spot.killedMs <= 0L) continue
			val eta = spot.killedMs + respawnDelayMs - nowMs
			// A spot long overdue (out of sight, or it does not come back) says nothing about the next respawn: taking it
			// as the minimum kept the ETA negative and switched the respawn wait off for the rest of the lobby.
			if (eta < -RESPAWN_OVERDUE_GRACE_MS) continue
			if (best == null || eta < best) best = eta
		}
		return best
	}

	/**
	 * The expected respawns of the spots killed in this lobby ([HideonleafRespawnWait.Due]: ms from [nowMs], negative
	 * when overdue, and the horizontal distance from the player); empty while no respawn delay was observed.
	 */
	fun respawnDues(nowMs: Long, playerX: Double, playerZ: Double): List<HideonleafRespawnWait.Due> {
		if (respawnDelayMs < 0L) return emptyList()
		val result = ArrayList<HideonleafRespawnWait.Due>()
		for ((key, spot) in spots) {
			if (spot.killedMs <= 0L) continue
			val dx = BlockPos.getX(key) + 0.5 - playerX
			val dz = BlockPos.getZ(key) + 0.5 - playerZ
			result += HideonleafRespawnWait.Due(spot.killedMs + respawnDelayMs - nowMs, sqrt(dx * dx + dz * dz))
		}
		return result
	}

	fun spotStatus(nowMs: Long): String {
		val cooling = spotFailures.count { it.value.untilMs > nowMs }
		val killed = spots.values.count { it.killedMs > 0L }
		return "spots=${spots.size}, killedAwaitingRespawn=$killed, spotCooldowns=$cooling, " +
			"respawnDelay=${if (respawnDelayMs < 0L) "unknown" else "${respawnDelayMs / 1000}s/$respawnSamples"}"
	}

	/** Records a seen shulker position; returns true when it is new. */
	fun learn(pos: BlockPos, config: BridgeConfig?): Boolean {
		if (HideonleafNoGoZones.contains(pos.x, pos.z)) return false
		for (point in spawnPoints) {
			val dx = BlockPos.getX(point) - pos.x
			val dy = BlockPos.getY(point) - pos.y
			val dz = BlockPos.getZ(point) - pos.z
			if (dx * dx + dy * dy + dz * dz <= SPAWN_DEDUPE_RADIUS * SPAWN_DEDUPE_RADIUS) return false
		}
		if (spawnPoints.size >= MAX_SPAWN_POINTS) return false
		spawnPoints += pos.asLong()
		scoutCentersCache = null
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
		// A point learned in a no-go zone before the zone existed is dropped (no Hideonleaf spawns there).
		if (HideonleafNoGoZones.contains(x, z)) return null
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
	 * Computed once per lobby and spawn knowledge (the lobby wait asks on every look-around); callers must not change
	 * the arrays.
	 */
	fun scoutCenters(): List<DoubleArray> = scoutCentersCache ?: computeScoutCenters().also { scoutCentersCache = it }

	private fun computeScoutCenters(): List<DoubleArray> {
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
	 * [SCOUT_VANTAGE_RADIUS] columns of [center]; higher is better, distance costs a little. A [jitter] adds up to that
	 * much deterministic noise ([seed]) per cell to the score, so a slightly lower or farther open spot wins now and then
	 * (see [HideonleafVariation.scoutVantageJitter]). Null when the area is not captured yet (the bot then plans towards
	 * the centre column).
	 */
	fun scoutVantage(cells: WarpCells, center: DoubleArray, jitter: Double = 0.0, seed: Long = 0L): Long? {
		val centerX = kotlin.math.floor(center[0]).toInt()
		val centerZ = kotlin.math.floor(center[2]).toInt()
		val baseY = kotlin.math.floor(center[1]).toInt()
		var best: Long? = null
		var bestScore = Double.NEGATIVE_INFINITY
		// Debug only: the vantage without the jitter and the plain score of the chosen one.
		var plain = 0L
		var plainScore = Double.NEGATIVE_INFINITY
		var bestPlainScore = 0.0
		for (dx in -SCOUT_VANTAGE_RADIUS..SCOUT_VANTAGE_RADIUS) {
			for (dz in -SCOUT_VANTAGE_RADIUS..SCOUT_VANTAGE_RADIUS) {
				val horizontal = kotlin.math.sqrt((dx * dx + dz * dz).toDouble())
				if (horizontal > SCOUT_VANTAGE_RADIUS) continue
				val x = centerX + dx
				val z = centerZ + dz
				// Highest standable surface of the column within the scan band.
				for (y in baseY + SCOUT_SCAN_UP downTo baseY - SCOUT_SCAN_DOWN) {
					if (!TravelRays.isStandable(cells, x, y, z, HideonleafNoGoZones)) continue
					val water = (cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and WarpBlocks.WATER != 0
					var open = !water
					for (up in 2..SCOUT_SKY_CHECK) {
						if (!open) break
						val flags = cells.flags(x, y + up, z)
						if (flags and WarpBlocks.UNKNOWN != 0 || flags and WarpBlocks.PASSABLE == 0) open = false
					}
					if (open) {
						val score = y - horizontal * SCOUT_DISTANCE_WEIGHT
						val cell = BlockPos.asLong(x, y, z)
						if (jitter > 0.0 && score > plainScore) {
							plainScore = score
							plain = cell
						}
						val varied = if (jitter > 0.0) score + jitter * RouteNoise.unit(cell, seed) else score
						if (varied > bestScore) {
							bestScore = varied
							bestPlainScore = score
							best = cell
						}
					}
					break
				}
			}
		}
		val chosen = best
		if (chosen != null && chosen != plain && jitter > 0.0) {
			HideonleafDebug.log {
				"VARY scout vantage ${HideonleafDebug.cell(chosen)} (score ${HideonleafDebug.d2(bestPlainScore)}) instead of " +
					"${HideonleafDebug.cell(plain)} (${HideonleafDebug.d2(plainScore)}), jitter ${HideonleafDebug.d2(jitter)}"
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
	/** Horizontal range within which a spot without a Hideonleaf counts as observed empty (tracking range is larger). */
	private const val SPOT_OBSERVE_RANGE = 48.0
	private const val MIN_RESPAWN_SAMPLE_MS = 3_000L
	private const val MAX_RESPAWN_SAMPLE_MS = 10 * 60_000L
	private const val RESPAWN_SMOOTHING = 0.3
	/** A killed spot overdue by more than this is left out of [nextRespawnEtaMs]. */
	private const val RESPAWN_OVERDUE_GRACE_MS = 3_000L
	/** Cooldown after a failed approach / fight / fall at a spot, multiplied by the failures in a row. */
	private const val SPOT_FAILURE_COOLDOWN_MS = 90_000L
	private const val SPOT_FAILURE_MAX_COOLDOWN_MS = 5 * 60_000L
	/** A failure this long after the last cooldown ended starts counting from one again. */
	private const val SPOT_FAILURE_MEMORY_MS = 10 * 60_000L
	private const val SPOT_PLAYER_COOLDOWN_MS = 30_000L
}
