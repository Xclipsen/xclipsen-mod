package de.xclipsen.ircbridge.automation.travel.cross

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.automation.travel.TravelPlanner
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import java.util.IdentityHashMap
import java.util.SplittableRandom
import java.util.concurrent.Executor

/** Clock, luck and client of the walks in one [CrossLoader]: the mod's own calls for them end up here. */
internal object CrossClock {
	private const val START = 1_000_000_000_000L

	/** The planner looks at about 100 cells per millisecond (as in the simulation's client). */
	var NANOS_PER_CELL = 10_000L
	/** Cells and real milliseconds of every job since [restart]. */
	val jobs = ArrayList<String>()
	private var nanos = START
	private var seed = 1L
	/** One for each class that draws: another class with luck of its own does not change what the others get. */
	private val random = HashMap<String, SplittableRandom>()
	var minecraft: Minecraft? = null

	/** Cells the searches looked at so far, and when each job of the planner would be done on a thread of its own. */
	private var cells = 0L
	private val due = IdentityHashMap<TravelPlanner.Job<*>, Long>()

	fun forward(nanos: Long) {
		this.nanos += nanos
	}

	/** The next walk begins at the same time as every other one, and all its random draws follow from [seed]. */
	fun restart(seed: Long) {
		nanos = START
		due.clear()
		jobs.clear()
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
		val before = cells
		val began = System.nanoTime()
		work.run()
		jobs += "${(nanos - START) / 50_000_000L}\t${cells - before}\t${(System.nanoTime() - began) / 1000}"
		if (work is TravelPlanner.Job<*>) due[work] = nanos + (cells - before) * NANOS_PER_CELL
	}

	@JvmStatic
	fun isDone(job: TravelPlanner.Job<*>): Boolean = job.isDone && nanos >= (due[job] ?: 0L)

	@JvmStatic
	fun search(search: WalkSearch, budget: Int): WalkSearch.Status {
		val before = search.settled
		return search.run(budget).also { cells += search.settled - before }
	}

	private val noKey: InputConstants.Key by lazy { blank() }

	/** No keyboard: every key mapping is unbound, so clicks go through the mod's own queue ([de.xclipsen.ircbridge.automation.AutomationInput]) only. */
	@JvmStatic
	fun boundKey(@Suppress("UNUSED_PARAMETER") mapping: KeyMapping): InputConstants.Key = noKey

	@JvmStatic
	fun unbound(): InputConstants.Key = noKey
}
