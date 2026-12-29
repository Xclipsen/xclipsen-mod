package de.xclipsen.ircbridge.automation.travel.cross

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.automation.travel.EtherwarpWay
import de.xclipsen.ircbridge.automation.travel.StandCache
import de.xclipsen.ircbridge.automation.travel.TravelPlanner
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale
import java.util.SplittableRandom
import java.util.WeakHashMap
import java.util.concurrent.Executor

/** Clock, luck and client of the walks in one [CrossLoader]: the mod's own calls for them end up here. */
internal object CrossClock {
	private const val START = 1_000_000_000_000L

	/**
	 * The planner gets through about 100 cells ([WalkSearch.work]) in a millisecond, as a real client does: a plan over 58,000 cells and as
	 * many leaps took it 5 s. Beside it stands what a plan really took on this machine, with `-Dcross.plans=<file>`.
	 */
	private const val NANOS_PER_CELL = 10_000L
	private val PLANS = System.getProperty("cross.plans")?.let(::File)
	private val threads = ManagementFactory.getThreadMXBean()
	/** Places of the search's guide looked at in the time of one cell. */
	private const val PLACES_PER_CELL = 12
	/** Threads that look up chunks for that guide, as on a processor with eight. */
	private const val LOOKERS = 2
	/** Rays of a look for etherwarps in the time of one cell: 0.6 to 0.8 µs each against 11 for a cell. */
	private const val RAYS_PER_CELL = 10
	private var nanos = START
	private var seed = 1L
	/** One for each class that draws: another class with luck of its own does not change what the others get. */
	private val random = HashMap<String, SplittableRandom>()
	var minecraft: Minecraft? = null

	/** Cells the searches looked at so far, and when each job of the planner would be done on a thread of its own; a job nobody waits for is not kept for it, with all its search knew. */
	private var cells = 0L
	private val due = WeakHashMap<TravelPlanner.Job<*>, Long>()
	/** Until then the planner has work: one job after the other. */
	private var busy = START
	/** The planner's last job, and when it began: once it is cancelled the next one does not wait for it. */
	private var last: TravelPlanner.Job<*>? = null
	private var began = START
	/** Until then the threads beside it have chunks to look up; what they looked up so far, in cells. */
	private var looking = START
	private var looked = 0L
	/** The clock in the job that is worked on. */
	private var inJob: (() -> Long)? = null

	fun forward(nanos: Long) {
		this.nanos += nanos
	}

	/** The next walk begins at the same time as every other one, and all its random draws follow from [seed]. */
	fun restart(seed: Long) {
		nanos = START
		busy = START
		last = null
		looking = START
		due.clear()
		this.seed = seed
		random.clear()
	}

	@JvmStatic
	fun nanoTime(): Long = nanos

	@JvmStatic
	fun millis(): Long = nanos / 1_000_000L

	/** Seed of the next `java.util.Random()` the class [owner] makes. */
	@JvmStatic
	fun seed(owner: String): Long = random.getOrPut(owner) { SplittableRandom(seed * 31 + owner.hashCode()) }.nextLong()

	@JvmStatic
	fun client(): Minecraft = minecraft!!

	/** The planner's work is done at once, so that every run is the same, and shown when it would be done ([isDone]). */
	@JvmStatic
	fun execute(@Suppress("UNUSED_PARAMETER") planner: Executor, work: Runnable) {
		if (work !is TravelPlanner.Job<*>) {
			work.run()
			looking = maxOf(nanos, looking) + (looks() - looked) * NANOS_PER_CELL / LOOKERS
			looked = looks()
			return
		}
		val before = cells + looks()
		val begin = maxOf(nanos, if (last?.isCancelled == true) began else busy)
		last = work
		began = begin
		inJob = { begin + (cells + looks() - before) * NANOS_PER_CELL }
		val cpu = threads.currentThreadCpuTime
		work.run()
		PLANS?.appendText("%d cells by the clock, %.1f ms\n".format(Locale.ROOT, cells + looks() - before, (threads.currentThreadCpuTime - cpu) / 1.0E6))
		busy = checkNotNull(inJob)()
		inJob = null
		looked = looks()
		due[work] = busy
	}

	/** The chunks are looked up at once too, and there when the threads would be through. */
	@JvmStatic
	fun isLooking(@Suppress("UNUSED_PARAMETER") chunks: StandCache): Boolean = (inJob?.invoke() ?: nanos) < looking

	@JvmStatic
	fun isDone(job: TravelPlanner.Job<*>): Boolean = job.isDone && nanos >= (due[job] ?: 0L)

	@JvmStatic
	fun search(search: WalkSearch, budget: Int): WalkSearch.Status {
		val before = work(search)
		return search.run(budget).also { cells += work(search) - before }
	}

	private fun work(search: WalkSearch): Int = search.work + search.guided / PLACES_PER_CELL

	/** Chunks looked up for the searches, and rays of the looks for etherwarps, in cells. */
	private fun looks(): Long = StandCache.reads.toLong() * StandCache.READ_CELLS + StandCache.finds.toLong() * StandCache.FIND_CELLS + EtherwarpWay.looked / RAYS_PER_CELL

	private val noKey: InputConstants.Key by lazy { blank() }

	/** No keyboard: every key mapping is unbound, so clicks go through the mod's own queue ([de.xclipsen.ircbridge.automation.AutomationInput]) only. */
	@JvmStatic
	fun boundKey(@Suppress("UNUSED_PARAMETER") mapping: KeyMapping): InputConstants.Key = noKey

	@JvmStatic
	fun unbound(): InputConstants.Key = noKey
}
