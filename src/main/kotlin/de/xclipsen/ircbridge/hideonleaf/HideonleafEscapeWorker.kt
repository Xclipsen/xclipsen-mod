package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.ShulkerTracerRenderer
import de.xclipsen.ircbridge.automation.travel.WorldSnapshot
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.floor

/** One full escape search ([HideonleafEscape.find]) for the worker: everything it needs, copied on the client thread. */
internal class HideonleafEscapeRequest(
	val id: Long,
	/** Spawn spot (shulker cell) the escape is for. */
	val spot: Long,
	val feetX: Double,
	val feetY: Double,
	val feetZ: Double,
	val eyeHeight: Double,
	val shulkerX: Double,
	val shulkerY: Double,
	val shulkerZ: Double,
	val aotvRange: Double,
	val etherRange: Double,
	val blocked: LongOpenHashSet,
	val lookYaw: Float,
	val lookPitch: Float,
	val allowEther: Boolean,
	val budget: HideonleafEscapeBudget,
	val precompute: Boolean,
) {
	val cancelled = AtomicBoolean(false)
	val createdNanos: Long = System.nanoTime()
}

/** A finished search, delivered on the client thread: [waitMicros] from the request to the search start. */
internal class HideonleafEscapeOutcome(val request: HideonleafEscapeRequest, val result: HideonleafEscapeResult, val waitMicros: Long)

/**
 * Runs full escape searches off the client thread: one daemon worker, bot requests before precompute jobs, each search
 * against an immutable [WorldSnapshot] view (like the path planner). Results return on the client thread via
 * [Minecraft.execute]; the caller discards them when its spot or state changed. A world change bumps the generation, so
 * nothing from the previous world is delivered.
 *
 * Also drives `/xclipsen dev hideonleaf escapes precompute`: a full search from the closed shell top of every loaded
 * Hideonleaf, once the snapshot covers it (the snapshot is ticked here while the bot is not running), seeding
 * [HideonleafEscapeCache].
 */
internal object HideonleafEscapeWorker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")
	private val sequence = AtomicLong()
	private val executor = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		PriorityBlockingQueue<Runnable>(),
		{ runnable -> Thread(runnable, "xclipsen-hideonleaf-escape").apply { isDaemon = true } },
	)

	@Volatile
	private var generation = 0

	// Client thread.
	private var searches = 0
	private var lastMicros = 0L
	private var lastWaitMicros = 0L
	private var maxMicros = 0L

	private class Job(private val priority: Int, private val seq: Long, private val body: () -> Unit) : Runnable, Comparable<Job> {
		override fun run() = body()

		override fun compareTo(other: Job): Int = if (priority != other.priority) priority.compareTo(other.priority) else seq.compareTo(other.seq)
	}

	fun nextId(): Long = sequence.incrementAndGet()

	/**
	 * Queues [request] against [cells] (a snapshot view, used only by the worker); [callback] runs on the client thread
	 * unless the request was cancelled or the world changed. Returns false when the worker is shut down.
	 */
	fun submit(request: HideonleafEscapeRequest, cells: WarpCells, callback: (HideonleafEscapeOutcome) -> Unit): Boolean {
		val submitted = generation
		val job = Job(if (request.precompute) PRIORITY_PRECOMPUTE else PRIORITY_BOT, request.id) {
			if (request.cancelled.get() || generation != submitted) return@Job
			val wait = (System.nanoTime() - request.createdNanos) / 1000
			val result = try {
				HideonleafEscape.find(
					cells, request.feetX, request.feetY, request.feetZ, request.eyeHeight, request.shulkerX, request.shulkerY, request.shulkerZ,
					request.aotvRange, request.etherRange, request.blocked, request.lookYaw, request.lookPitch, request.allowEther, request.budget,
				)
			} catch (exception: Exception) {
				LOGGER.warn("Hideonleaf escape search failed", exception)
				HideonleafEscapeResult(null, "failed: ${exception.javaClass.simpleName}", false, 0L)
			}
			val outcome = HideonleafEscapeOutcome(request, result, wait)
			Minecraft.getInstance().execute {
				if (generation != submitted) return@execute
				searches++
				lastMicros = result.micros
				lastWaitMicros = wait
				if (result.micros > maxMicros) maxMicros = result.micros
				if (!request.cancelled.get()) callback(outcome)
			}
		}
		return try {
			executor.execute(job)
			true
		} catch (_: RejectedExecutionException) {
			false
		}
	}

	/** Client thread: world change or disconnect; drops queued work and everything not yet delivered. */
	fun onWorldChange() {
		generation++
		if (pending.isNotEmpty() || inFlight > 0) {
			HideonleafDebug.log { "ESCAPE precompute cancelled by the world change (${pending.size} waiting, $inFlight searching)" }
		}
		pending.clear()
		inFlight = 0
		run = null
		if (ownsSnapshot) {
			WorldSnapshot.clear()
			ownsSnapshot = false
		}
	}

	fun shutdown() {
		generation++
		executor.shutdownNow()
	}

	fun statusText(): String =
		"searches=$searches last=${lastMicros}us max=${maxMicros}us lastWait=${lastWaitMicros}us queue=${executor.queue.size} " +
			"precompute=${if (pending.isEmpty() && inFlight == 0) "idle" else "${pending.size} waiting/$inFlight searching"}"

	// ── Precompute ─────────────────────────────────────────────────────

	private class Pending(val request: HideonleafEscapeRequest, val x: Int, val z: Int) {
		var waited = 0
	}

	private class Run(val total: Int) {
		var found = 0
		var none = 0
		var dropped = 0
	}

	private val pending = ArrayList<Pending>()
	private var inFlight = 0
	private var run: Run? = null
	/** The snapshot is ticked here (bot not running) and cleared again once the precompute is done. */
	private var ownsSnapshot = false

	/** Client thread (command): queues a full search for every loaded Hideonleaf near the player; returns the feedback. */
	fun precompute(client: Minecraft): String {
		val player = client.player ?: return "no player"
		if (client.level == null) return "no world"
		if (pending.isNotEmpty() || inFlight > 0) return "already running (${pending.size} waiting, $inFlight searching)"
		val aotv = AotvItems.findAotv(player) ?: return "put an Aspect of the Void in your hotbar first (its tuning sets the ranges)"
		val shulkers = ShulkerTracerRenderer.shulkers().filter {
			it.isAlive && !it.isRemoved && it.distanceToSqr(player) <= PRECOMPUTE_RADIUS * PRECOMPUTE_RADIUS
		}.take(MAX_PRECOMPUTE)
		if (shulkers.isEmpty()) return "no loaded Hideonleaf within ${PRECOMPUTE_RADIUS.toInt()} blocks"
		val blocked = LongOpenHashSet()
		for (shulker in shulkers) blocked.add(shulker.blockPosition().asLong())
		for (shulker in shulkers) {
			val box = shulker.boundingBox
			val scale = shulker.scale.toDouble()
			// From the closed shell top, where the bot stands while it waits for the shell to open.
			val request = HideonleafEscapeRequest(
				nextId(), HideonleafEscapeCache.spotOf(shulker), box.center.x, box.minY + scale, box.center.z, EtherwarpRays.STAND_EYE_HEIGHT,
				box.center.x, box.minY + scale / 2.0, box.center.z, aotv.transmissionRange, aotv.etherwarpRange, LongOpenHashSet(blocked),
				Float.NaN, Float.NaN, aotv.etherwarp, HideonleafEscapeBudget.PRECOMPUTE, true,
			)
			pending += Pending(request, floor(box.center.x).toInt(), floor(box.center.z).toInt())
		}
		run = Run(pending.size)
		HideonleafDebug.log { "ESCAPE precompute queued ${pending.size} spots: ${pending.joinToString(" ") { HideonleafDebug.cell(it.request.spot) }}" }
		return "queued ${pending.size} spots; they are searched once the block snapshot covers them (details in latest.log, [HLDBG])."
	}

	/** Client thread, every tick (also while the bot is stopped): cache saves and the precompute queue. */
	fun tick(client: Minecraft, botRunning: Boolean) {
		HideonleafEscapeCache.tick()
		if (pending.isEmpty()) {
			if (ownsSnapshot && inFlight == 0 && !botRunning) {
				WorldSnapshot.clear()
				ownsSnapshot = false
			}
			return
		}
		val level = client.level
		val player = client.player
		if (level == null || player == null) {
			run?.let { it.dropped += pending.size }
			pending.clear()
			finishIfDone()
			return
		}
		if (botRunning) {
			// The running bot ticks (and on stop clears) the snapshot itself.
			ownsSnapshot = false
		} else {
			WorldSnapshot.tick(level, player.x, player.z)
			ownsSnapshot = true
		}
		val iterator = pending.iterator()
		while (iterator.hasNext()) {
			val job = iterator.next()
			if (WorldSnapshot.covers(job.x, job.z, COVER_RADIUS)) {
				iterator.remove()
				if (submit(job.request, WorldSnapshot.newView(), ::onPrecomputed)) inFlight++ else run?.let { it.dropped++ }
			} else if (++job.waited > MAX_WAIT_TICKS) {
				iterator.remove()
				run?.let { it.dropped++ }
				HideonleafDebug.log { "ESCAPE precompute ${HideonleafDebug.cell(job.request.spot)} dropped: snapshot did not cover it within ${MAX_WAIT_TICKS}t" }
			}
		}
		finishIfDone()
	}

	private fun onPrecomputed(outcome: HideonleafEscapeOutcome) {
		inFlight = (inFlight - 1).coerceAtLeast(0)
		val request = outcome.request
		val aim = outcome.result.aim
		val current = run
		if (aim != null) {
			current?.let { it.found++ }
			val seeded = HideonleafEscapeCache.seed(request.spot, aim)
			HideonleafDebug.log {
				"ESCAPE precompute ${HideonleafDebug.cell(request.spot)}: ${outcome.result.stats} -> ${aim.kind}[${aim.band.name}] " +
					"${HideonleafDebug.rot(aim.yaw, aim.pitch)} landing=${HideonleafDebug.xyz(aim.landingX, aim.landingY, aim.landingZ)}: $seeded"
			}
		} else {
			current?.let { it.none++ }
			HideonleafDebug.log { "ESCAPE precompute ${HideonleafDebug.cell(request.spot)}: ${outcome.result.stats} -> none" }
		}
		finishIfDone()
	}

	private fun finishIfDone() {
		val current = run ?: return
		if (pending.isNotEmpty() || inFlight > 0) return
		run = null
		val text = "precompute done: ${current.found}/${current.total} spots seeded or known, ${current.none} without an escape, ${current.dropped} dropped."
		LOGGER.info("Hideonleaf escape {}", text)
		HideonleafDebug.log { "ESCAPE $text" }
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[Hideonleaf Escapes] §f$text"))
	}

	private const val PRIORITY_BOT = 0
	private const val PRIORITY_PRECOMPUTE = 1
	private const val PRECOMPUTE_RADIUS = 96.0
	private const val MAX_PRECOMPUTE = 32
	/** Horizontal reach of an escape search around the shulker (the widest band plus the walk and the AOTV march). */
	private const val COVER_RADIUS = 16
	private const val MAX_WAIT_TICKS = 400
}
