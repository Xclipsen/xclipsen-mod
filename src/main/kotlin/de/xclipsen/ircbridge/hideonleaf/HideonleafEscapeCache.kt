package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.TravelStepKind
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.monster.Shulker
import org.slf4j.LoggerFactory
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Escapes that worked before, per Hideonleaf spawn spot (the shulker cell; Hypixel spawns them at fixed positions).
 * At escape time the bot first re-checks these from the live feet ([lookup], a few predictions via
 * [HideonleafEscape.revalidate]) and only falls back to the full background search when none still qualifies. An escape
 * is learned once it landed as predicted and the fight began ([learn]); one that failed is demoted and, failing again,
 * evicted ([fail]); one whose fight broke off from its stand is evicted at once ([forget]).
 * `/xclipsen dev hideonleaf escapes precompute` seeds spots with unverified full-search results.
 *
 * A cache, not a setting: persisted to its own versioned file [PATH] (bounded, validated and clamped on load, written
 * atomically on a background thread; older versions are migrated by [decode]), shared by all accounts like the learned
 * spawn points. All in-memory state is client-thread only.
 */
internal object HideonleafEscapeCache {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")
	private val GSON: Gson = GsonBuilder().setPrettyPrinting().create()
	/** Lazy: the pure parts ([decode], the in-memory state) work without a running Fabric loader (unit tests). */
	private val PATH: Path by lazy { FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve(FILE_NAME) }
	private val io = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		ArrayBlockingQueue(IO_QUEUE),
		{ runnable -> Thread(runnable, "xclipsen-hideonleaf-escape-io").apply { isDaemon = true } },
		// Every write carries the full state, so an older queued write may be dropped.
		ThreadPoolExecutor.DiscardOldestPolicy(),
	)

	/** Spot (shulker cell) -> remembered escapes, least recently used first. */
	private val spots = LinkedHashMap<Long, Spot>(64, 0.75f, true)
	private var loaded = false
	private var loadRequested = false
	/** Cleared by command before the file arrived: the late load must not bring the entries back. */
	private var discardLoad = false
	private var dirty = false
	private var lastSaveMs = 0L
	private var lastSaveResult = "never"

	// Counters since the client started (status only).
	private var hits = 0
	private var misses = 0
	private var learned = 0
	private var failed = 0
	private var evicted = 0
	private var seeded = 0

	/** One remembered escape; [streak] counts failures since its last success. */
	class Memory(
		val kind: TravelStepKind,
		var yaw: Float,
		var pitch: Float,
		val target: Long,
		var landingX: Double,
		var landingY: Double,
		var landingZ: Double,
		val band: HideonleafEscapeBand,
		var walkPath: LongArray?,
		var successes: Int,
		var failures: Int,
		var streak: Int,
		var source: String,
		var updatedMs: Long,
	) {
		val landingCell: Long
			get() = BlockPos.asLong(floor(landingX).toInt(), floor(landingY + 1.0E-6).toInt(), floor(landingZ).toInt())

		fun matches(aim: HideonleafEscapeAim): Boolean =
			kind == aim.kind && landingCell == cellOf(aim) && (kind != TravelStepKind.ETHER || target == aim.target)

		fun toAim(): HideonleafEscapeAim = HideonleafEscapeAim(kind, yaw, pitch, landingX, landingY, landingZ, target, band, walkPath)

		fun describe(): String =
			"$kind[${band.name}] ${HideonleafDebug.rot(yaw, pitch)} cell=${HideonleafDebug.cell(landingCell)}" +
				(if (target != EtherwarpRays.NONE) " target=${HideonleafDebug.cell(target)}" else "") +
				" ok=$successes fail=$failures streak=$streak $source"
	}

	internal class Spot(val cell: Long) {
		val escapes = ArrayList<Memory>(MAX_PER_SPOT + 1)
	}

	/** A re-checked remembered escape: the aim to use now and the memory it came from. */
	class Hit(val aim: HideonleafEscapeAim, val memory: Memory, val check: HideonleafEscapeCheck, val checked: Int, val micros: Long)

	/** The spot key of a shulker: the cell of its box bottom centre (as the bot's target cell). */
	fun spotOf(shulker: Shulker): Long =
		shulker.boundingBox.let { BlockPos.containing(it.center.x, it.minY + 1.0E-4, it.center.z).asLong() }

	fun cellOf(aim: HideonleafEscapeAim): Long =
		BlockPos.asLong(floor(aim.landingX).toInt(), floor(aim.landingY + 1.0E-6).toInt(), floor(aim.landingZ).toInt())

	fun describeSpot(spot: Long): String {
		val entry = spots[spot] ?: return "no entries"
		return "${entry.escapes.size} entries: " + entry.escapes.joinToString("; ") { it.describe() }
	}

	/**
	 * Client thread: the best remembered escape of [spot] that still qualifies from the live feet, or null (a miss).
	 * Entries are checked best band and track record first, all within [VALIDATE_BUDGET_NANOS].
	 */
	fun lookup(
		spot: Long,
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		eyeHeight: Double,
		shulkerX: Double,
		shulkerY: Double,
		shulkerZ: Double,
		aotvRange: Double,
		etherRange: Double,
		blocked: LongOpenHashSet,
		allowEther: Boolean,
	): Hit? {
		val entry = spots[spot]
		if (entry == null || entry.escapes.isEmpty()) {
			misses++
			return null
		}
		val started = System.nanoTime()
		val deadline = started + VALIDATE_BUDGET_NANOS
		var best: Hit? = null
		var bestRank = Double.MAX_VALUE
		var checked = 0
		for (memory in entry.escapes.sortedWith(compareBy({ HideonleafEscape.BANDS.indexOf(it.band) }, { it.failures - it.successes }))) {
			if (checked > 0 && System.nanoTime() > deadline) break
			checked++
			val check = HideonleafEscape.revalidate(
				cells, memory.toAim(), feetX, feetY, feetZ, eyeHeight, shulkerX, shulkerY, shulkerZ, aotvRange, etherRange, blocked, allowEther, deadline,
			) ?: continue
			val rank = HideonleafEscape.BANDS.indexOf(memory.band) * BAND_RANK_COST + check.score + memory.failures * FAILURE_RANK_COST -
				min(memory.successes, MAX_SUCCESS_BONUS) * SUCCESS_RANK_BONUS
			if (rank < bestRank) {
				bestRank = rank
				best = Hit(check.aim, memory, check, checked, 0L)
			}
		}
		val micros = (System.nanoTime() - started) / 1000
		val found = best ?: run {
			misses++
			HideonleafDebug.throttled("escapeCacheInvalid", 10) {
				"ESCAPE cache: none of ${entry.escapes.size} entries for ${HideonleafDebug.cell(spot)} qualifies from " +
					"${HideonleafDebug.xyz(feetX, feetY, feetZ)} ($checked checked, $micros us)"
			}
			return null
		}
		hits++
		return Hit(found.aim, found.memory, found.check, checked, micros)
	}

	/** Client thread: the clicked escape [aim] landed as predicted at [spot] and the fight began. */
	fun learn(spot: Long, aim: HideonleafEscapeAim): String {
		ensureLoaded()
		val entry = spots.getOrPut(spot) { Spot(spot) }
		val now = System.currentTimeMillis()
		val existing = entry.escapes.firstOrNull { it.matches(aim) }
		val result = if (existing != null) {
			existing.successes = (existing.successes + 1).coerceAtMost(MAX_COUNT)
			existing.streak = 0
			existing.yaw = Mth.wrapDegrees(aim.yaw)
			existing.pitch = aim.pitch.coerceIn(-90.0f, 90.0f)
			existing.landingX = aim.landingX
			existing.landingY = aim.landingY
			existing.landingZ = aim.landingZ
			existing.walkPath = aim.walkPath?.copyOf()
			existing.source = "learned"
			existing.updatedMs = now
			"confirmed (${existing.describe()})"
		} else {
			val memory = memoryOf(aim, successes = 1, source = "learned", now = now)
			insert(entry, memory)
			"new (${memory.describe()})"
		}
		learned++
		trimSpots()
		markDirty()
		return result
	}

	/** Client thread: seeds [spot] with an unverified full-search result (precompute); never overrides a known entry. */
	fun seed(spot: Long, aim: HideonleafEscapeAim): String {
		ensureLoaded()
		val entry = spots.getOrPut(spot) { Spot(spot) }
		val existing = entry.escapes.firstOrNull { it.matches(aim) }
		if (existing != null) return "already known (${existing.describe()})"
		val memory = memoryOf(aim, successes = 0, source = "precompute", now = System.currentTimeMillis())
		insert(entry, memory)
		seeded++
		trimSpots()
		markDirty()
		return "seeded (${memory.describe()})"
	}

	/**
	 * Client thread: the clicked escape [aim] failed at [spot] (no teleport, landed at the shell, deviated or fell).
	 * Demotes a matching entry; evicts it after [EVICT_STREAK] failures in a row, an unverified one at once, or one that
	 * failed [EVICT_MARGIN] more often than it worked. Returns what happened, or null when no entry matched.
	 */
	fun fail(spot: Long, aim: HideonleafEscapeAim): String? {
		val entry = spots[spot] ?: return null
		val memory = entry.escapes.firstOrNull { it.matches(aim) } ?: return null
		failed++
		memory.failures = (memory.failures + 1).coerceAtMost(MAX_COUNT)
		memory.streak++
		memory.updatedMs = System.currentTimeMillis()
		markDirty()
		if (memory.streak >= EVICT_STREAK || memory.successes == 0 || memory.failures >= memory.successes + EVICT_MARGIN) {
			entry.escapes.remove(memory)
			if (entry.escapes.isEmpty()) spots.remove(spot)
			evicted++
			return "evicted (${memory.describe()})"
		}
		return "demoted (${memory.describe()})"
	}

	/**
	 * Client thread: the fight from the stand [aim] reached at [spot] broke off without another player involved (the
	 * rally failed, bullets went through the shell). Unlike [fail], a matching entry is evicted at once whatever its
	 * track record, so the next escape for the spot searches again instead of returning to that stand. Returns what
	 * happened, or null when no entry matched.
	 */
	fun forget(spot: Long, aim: HideonleafEscapeAim): String? {
		val entry = spots[spot] ?: return null
		val memory = entry.escapes.firstOrNull { it.matches(aim) } ?: return null
		failed++
		entry.escapes.remove(memory)
		if (entry.escapes.isEmpty()) spots.remove(spot)
		evicted++
		markDirty()
		return "evicted after a failed rally (${memory.describe()})"
	}

	private fun memoryOf(aim: HideonleafEscapeAim, successes: Int, source: String, now: Long): Memory = Memory(
		aim.kind, Mth.wrapDegrees(aim.yaw), aim.pitch.coerceIn(-90.0f, 90.0f),
		if (aim.kind == TravelStepKind.ETHER) aim.target else EtherwarpRays.NONE,
		aim.landingX, aim.landingY, aim.landingZ, aim.band, aim.walkPath?.copyOf(), successes, 0, 0, source, now,
	)

	/** Adds [memory]; a full spot drops its worst entry (fewest net successes, then the oldest). */
	private fun insert(entry: Spot, memory: Memory) {
		entry.escapes += memory
		if (entry.escapes.size > MAX_PER_SPOT) {
			val worst = entry.escapes.filter { it !== memory }
				.minWithOrNull(compareBy<Memory>({ it.successes - it.failures }, { it.updatedMs })) ?: return
			entry.escapes.remove(worst)
			evicted++
			HideonleafDebug.log { "ESCAPE cache evict (spot full) ${worst.describe()}" }
		}
	}

	private fun trimSpots() {
		while (spots.size > MAX_SPOTS) {
			val eldest = spots.keys.iterator().next()
			spots.remove(eldest)
			evicted++
		}
	}

	// ── Persistence ────────────────────────────────────────────────────

	/** Client init: loads the file on the IO thread; the result is merged on the client thread. */
	fun load() {
		if (loadRequested) return
		loadRequested = true
		try {
			io.execute {
				val result = readFile()
				Minecraft.getInstance().execute { onLoaded(result) }
			}
		} catch (_: RejectedExecutionException) {
			loaded = true
		}
	}

	private fun ensureLoaded() {
		if (!loadRequested) load()
	}

	/**
	 * Client thread: merges the file's spots ([readFile]) into the live cache. A migrated file that lost entries is
	 * marked dirty, so it is written back in the current version.
	 */
	internal fun onLoaded(result: Decoded?) {
		loaded = true
		if (result == null || discardLoad) return
		var added = 0
		for (spot in result.spots) {
			val entry = spots[spot.cell]
			if (entry == null) {
				spots[spot.cell] = spot
				added += spot.escapes.size
				continue
			}
			// Learned before the file arrived: keep the live entries, add the remembered ones that are new.
			for (memory in spot.escapes) {
				if (entry.escapes.size >= MAX_PER_SPOT) break
				if (entry.escapes.none { it.kind == memory.kind && it.landingCell == memory.landingCell && it.target == memory.target }) {
					entry.escapes += memory
					added++
				}
			}
		}
		trimSpots()
		if (result.dropped > 0) markDirty()
		LOGGER.info("Loaded {} remembered Hideonleaf escapes for {} spots", added, spots.size)
		HideonleafDebug.log {
			"ESCAPE cache loaded $added entries, ${spots.size} spots from config/Xclipsen/$FILE_NAME" +
				if (result.dropped > 0) " (dropped ${result.dropped} entries of an older version)" else ""
		}
	}

	private fun markDirty() {
		dirty = true
	}

	/** Client thread, every tick: writes a dirty cache at most every [SAVE_INTERVAL_MS]. */
	fun tick() {
		if (dirty && loaded && System.currentTimeMillis() - lastSaveMs >= SAVE_INTERVAL_MS) save()
	}

	/** Client thread: writes a dirty cache now (bot stop). */
	fun flush() {
		if (dirty && loaded) save()
	}

	/** Client stop: flushes and waits briefly for the IO thread. */
	fun shutdown() {
		flush()
		io.shutdown()
		try {
			io.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}

	private fun save() {
		dirty = false
		lastSaveMs = System.currentTimeMillis()
		val file = toFile()
		try {
			io.execute { writeFile(file) }
		} catch (_: RejectedExecutionException) {
			lastSaveResult = "rejected (shutting down)"
		}
	}

	private fun toFile(): FileDto {
		val file = FileDto()
		file.version = FILE_VERSION
		file.spots = spots.values.map { spot ->
			SpotDto().also { dto ->
				dto.cell = cellArray(spot.cell)
				dto.escapes = spot.escapes.map { memory ->
					EscapeDto().also {
						it.kind = memory.kind.name
						it.band = memory.band.name
						it.yaw = memory.yaw
						it.pitch = memory.pitch
						it.target = if (memory.target == EtherwarpRays.NONE) null else cellArray(memory.target)
						it.landing = doubleArrayOf(memory.landingX, memory.landingY, memory.landingZ)
						it.walkPath = memory.walkPath?.map(::cellArray)
						it.successes = memory.successes
						it.failures = memory.failures
						it.streak = memory.streak
						it.source = memory.source
						it.updated = memory.updatedMs
					}
				}
			}
		}
		return file
	}

	/** IO thread. */
	private fun writeFile(file: FileDto) {
		val temporary = PATH.resolveSibling("${PATH.fileName}.tmp")
		val result = try {
			Files.createDirectories(PATH.parent)
			Files.newBufferedWriter(temporary).use { writer -> GSON.toJson(file, writer) }
			try {
				Files.move(temporary, PATH, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, PATH, StandardCopyOption.REPLACE_EXISTING)
			}
			"ok (${file.spots?.size ?: 0} spots)"
		} catch (exception: Exception) {
			LOGGER.warn("Failed to save Hideonleaf escape cache {}", PATH, exception)
			"failed: ${exception.javaClass.simpleName}"
		} finally {
			try {
				Files.deleteIfExists(temporary)
			} catch (_: Exception) {
			}
		}
		Minecraft.getInstance().execute { lastSaveResult = result }
	}

	/** IO thread: the validated spots of the file, or null when there is none or it is unusable. */
	private fun readFile(): Decoded? {
		if (!Files.isRegularFile(PATH)) return null
		val file = try {
			if (Files.size(PATH) > MAX_FILE_BYTES) {
				LOGGER.warn("Ignoring oversized Hideonleaf escape cache {}", PATH)
				return null
			}
			Files.newBufferedReader(PATH).use { reader -> GSON.fromJson(reader, FileDto::class.java) } ?: return null
		} catch (exception: Exception) {
			LOGGER.warn("Ignoring unreadable Hideonleaf escape cache {}", PATH, exception)
			return null
		}
		val decoded = decode(file)
		if (decoded == null) {
			LOGGER.warn("Ignoring Hideonleaf escape cache {} with unknown version {}", PATH, file.version)
			return null
		}
		if (decoded.dropped > 0) {
			LOGGER.info(
				"Dropped {} remembered Hideonleaf escapes from version-{} cache {} (re-learned at Click Distance)",
				decoded.dropped, file.version, PATH,
			)
		}
		return decoded
	}

	/** The validated spots of a file and the number of entries the version migration dropped. */
	internal class Decoded(val spots: List<Spot>, val dropped: Int)

	/**
	 * Any thread, no IO: the validated, clamped spots of [file], or null for an unknown version. Versions 1 to 3 were
	 * learned under older landing rules (the right-click fight 5.5–6.5 blocks out, then Click Distance 2 without the
	 * walk): all their entries are dropped (counted in [Decoded.dropped]), so every spot is searched afresh.
	 */
	internal fun decode(file: FileDto): Decoded? {
		if (file.version < FILE_VERSION && file.version >= LEVEL_SCORING_VERSION) {
			return Decoded(emptyList(), file.spots.orEmpty().sumOf { it?.escapes.orEmpty().size })
		}
		if (file.version != FILE_VERSION) return null
		val result = ArrayList<Spot>()
		val seen = HashSet<Long>()
		var dropped = 0
		for (dto in file.spots.orEmpty()) {
			if (result.size >= MAX_SPOTS) break
			val cell = cellOf(dto?.cell) ?: continue
			if (!seen.add(cell)) continue
			val spot = Spot(cell)
			for (escape in dto?.escapes.orEmpty()) {
				if (spot.escapes.size >= MAX_PER_SPOT) break
				val memory = memoryOf(cell, escape ?: continue) ?: continue
				if (spot.escapes.none { it.kind == memory.kind && it.landingCell == memory.landingCell && it.target == memory.target }) {
					spot.escapes += memory
				}
			}
			if (spot.escapes.isNotEmpty()) result += spot
		}
		return Decoded(result, dropped)
	}

	/** A validated, clamped memory from the file; null when it is unusable or implausible for [spot]. */
	private fun memoryOf(spot: Long, dto: EscapeDto): Memory? {
		val kind = when (dto.kind) {
			TravelStepKind.AOTV.name -> TravelStepKind.AOTV
			TravelStepKind.ETHER.name -> TravelStepKind.ETHER
			else -> return null
		}
		val band = HideonleafEscape.bandByName(dto.band) ?: return null
		if (!dto.yaw.isFinite() || !dto.pitch.isFinite()) return null
		val landing = dto.landing ?: return null
		if (landing.size != 3 || landing.any { !it.isFinite() }) return null
		val spotX = BlockPos.getX(spot) + 0.5
		val spotY = BlockPos.getY(spot).toDouble()
		val spotZ = BlockPos.getZ(spot) + 0.5
		val horizontal = sqrt((landing[0] - spotX) * (landing[0] - spotX) + (landing[2] - spotZ) * (landing[2] - spotZ))
		if (horizontal > MAX_LANDING_DISTANCE || abs(landing[1] - spotY) > MAX_LANDING_HEIGHT) return null
		val target = if (kind == TravelStepKind.ETHER) {
			val cell = cellOf(dto.target) ?: return null
			if (abs(BlockPos.getX(cell) - spotX) > MAX_LANDING_DISTANCE + 1 || abs(BlockPos.getZ(cell) - spotZ) > MAX_LANDING_DISTANCE + 1) return null
			cell
		} else {
			EtherwarpRays.NONE
		}
		val path = dto.walkPath
		var walk: LongArray? = null
		if (path != null) {
			if (path.size > MAX_WALK_CELLS) return null
			val cells = LongArray(path.size)
			for (index in path.indices) {
				val cell = cellOf(path[index]) ?: return null
				if (abs(BlockPos.getX(cell) + 0.5 - landing[0]) > MAX_WALK_REACH || abs(BlockPos.getZ(cell) + 0.5 - landing[2]) > MAX_WALK_REACH) return null
				cells[index] = cell
			}
			walk = cells
		}
		// The walk path is informational: the re-check computes it afresh from the landing predicted at use time.
		return Memory(
			kind, Mth.wrapDegrees(dto.yaw), dto.pitch.coerceIn(-90.0f, 90.0f), target, landing[0], landing[1], landing[2], band,
			if (band.walkOut) walk else null,
			dto.successes.coerceIn(0, MAX_COUNT), dto.failures.coerceIn(0, MAX_COUNT), dto.streak.coerceIn(0, EVICT_STREAK - 1),
			if (dto.source == "precompute") "precompute" else "learned",
			dto.updated.coerceAtLeast(0L),
		)
	}

	private fun cellArray(cell: Long): IntArray = intArrayOf(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	private fun cellOf(array: IntArray?): Long? {
		if (array == null || array.size != 3) return null
		if (abs(array[0]) > MAX_COORDINATE || abs(array[2]) > MAX_COORDINATE || array[1] !in MIN_Y..MAX_Y) return null
		return BlockPos.asLong(array[0], array[1], array[2])
	}

	@Suppress("unused")
	internal class FileDto {
		var version: Int = 0
		var spots: List<SpotDto?>? = null
	}

	@Suppress("unused")
	internal class SpotDto {
		var cell: IntArray? = null
		var escapes: List<EscapeDto?>? = null
	}

	@Suppress("unused")
	internal class EscapeDto {
		var kind: String? = null
		var band: String? = null
		var yaw: Float = Float.NaN
		var pitch: Float = Float.NaN
		var target: IntArray? = null
		var landing: DoubleArray? = null
		var walkPath: List<IntArray>? = null
		var successes: Int = 0
		var failures: Int = 0
		var streak: Int = 0
		var source: String? = null
		var updated: Long = 0L
	}

	// ── Commands ───────────────────────────────────────────────────────

	/** `/xclipsen dev hideonleaf escapes status|clear [confirm]|precompute`, merged into the shared hideonleaf node. */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("hideonleaf").then(
			ClientCommandManager.literal("escapes")
				.then(ClientCommandManager.literal("status").executes { context -> if (requireDevMode(context)) status(context) else 0 })
				.then(
					ClientCommandManager.literal("clear")
						.executes { context -> if (requireDevMode(context)) warnClear(context) else 0 }
						.then(ClientCommandManager.literal("confirm").executes { context -> if (requireDevMode(context)) clear(context) else 0 }),
				)
				.then(
					ClientCommandManager.literal("precompute").executes { context ->
						if (!requireDevMode(context)) 0 else {
							val message = HideonleafEscapeWorker.precompute(Minecraft.getInstance())
							context.source.sendFeedback(Component.literal("§b[Hideonleaf Escapes] §f$message"))
							1
						}
					},
				),
		)

	private fun entryCount(): Int = spots.values.sumOf { it.escapes.size }

	private fun status(context: CommandContext<FabricClientCommandSource>): Int {
		val all = spots.values.flatMap { it.escapes }
		val lines = listOf(
			"spots=${spots.size}/$MAX_SPOTS entries=${all.size} learned=${all.count { it.source == "learned" }} " +
				"unverified=${all.count { it.successes == 0 }} successes=${all.sumOf { it.successes }} failures=${all.sumOf { it.failures }}",
			"session: hits=$hits misses=$misses learned=$learned failed=$failed evicted=$evicted seeded=$seeded",
			"file=${if (loaded) "loaded" else "loading"} dirty=$dirty lastSave=$lastSaveResult path=config/Xclipsen/${PATH.fileName}",
			"worker: ${HideonleafEscapeWorker.statusText()}",
		)
		lines.forEach { HideonleafDebug.write("ESCAPE cache status: $it") }
		context.source.sendFeedback(Component.literal("§b[Hideonleaf Escapes] §fcache status (also in latest.log):"))
		for (line in lines) context.source.sendFeedback(Component.literal("§7$line"))
		return 1
	}

	private fun warnClear(context: CommandContext<FabricClientCommandSource>): Int {
		context.source.sendFeedback(
			Component.literal(
				"§c[Hideonleaf Escapes] This permanently deletes ${entryCount()} remembered escapes for ${spots.size} spots " +
					"(config/Xclipsen/${PATH.fileName}). §fRun §e/xclipsen dev hideonleaf escapes clear confirm §fto continue.",
			),
		)
		return 1
	}

	private fun clear(context: CommandContext<FabricClientCommandSource>): Int {
		val text = "${entryCount()} entries for ${spots.size} spots"
		spots.clear()
		if (!loaded) discardLoad = true
		loaded = true
		save()
		HideonleafDebug.log { "ESCAPE cache cleared by command ($text)" }
		LOGGER.info("Hideonleaf escape cache cleared ({})", text)
		context.source.sendFeedback(Component.literal("§b[Hideonleaf Escapes] §fcleared $text."))
		return 1
	}

	/** 2: written since a stand at the shulker's own level pays its level cost ([decode] migrates version 1). */
	/**
	 * Version 4 (2026-12-08): escapes teleport to any safe landing at least 1.5 out and walk to a good stand at Click
	 * Distance (default 3, a minimum), with no height preference; every remembered escape of versions 1–3 (version 3:
	 * landings at the former Click Distance 2, diagonal neighbours at 1.41 included) is discarded and the spots are
	 * learned again.
	 */
	private const val FILE_VERSION = 4
	private const val FILE_NAME = "hideonleaf-escapes.json"
	/** Files of this version were learned under the old height scoring; [decode] drops their level stands. */
	/** Oldest known version; versions from it up to [FILE_VERSION] − 1 are discarded on load. */
	private const val LEVEL_SCORING_VERSION = 1
	private const val MAX_SPOTS = 256
	private const val MAX_PER_SPOT = 4
	private const val MAX_COUNT = 100_000
	private const val MAX_WALK_CELLS = 16
	private const val MAX_WALK_REACH = 12.0
	/** Plausibility of a stored landing relative to its spot (the widest band reaches 10 out and 12 down). */
	private const val MAX_LANDING_DISTANCE = 12.0
	private const val MAX_LANDING_HEIGHT = 16.0
	private const val MAX_COORDINATE = 30_000_000
	private const val MIN_Y = -2048
	private const val MAX_Y = 2048
	private const val MAX_FILE_BYTES = 4L * 1024 * 1024
	private const val EVICT_STREAK = 2
	private const val EVICT_MARGIN = 3
	/** Ranking of re-checked entries: band order first, then the live score, then the track record. */
	private const val BAND_RANK_COST = 3.0
	private const val FAILURE_RANK_COST = 0.5
	private const val SUCCESS_RANK_BONUS = 0.25
	private const val MAX_SUCCESS_BONUS = 4
	/** Client-thread time for re-checking one spot's entries. */
	private const val VALIDATE_BUDGET_NANOS = 1_500_000L
	private const val SAVE_INTERVAL_MS = 10_000L
	private const val SHUTDOWN_WAIT_MS = 2_000L
	private const val IO_QUEUE = 4
}
