package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.testmod.TravelIsland
import de.xclipsen.testmod.TripList
import net.minecraft.core.BlockPos
import java.io.File
import java.util.SplittableRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.system.exitProcess

/**
 * Whole crossings of the stored islands, walked by the mod's own walker without a client, many at once (docs/testing.md,
 * scripts/cross-walks.sh). Arguments `key=value`: `maps` (`data/islands`), `terrain` (where
 * their flat copies and the best ways are kept), `lists`, `pads`, `out`, `islands`, `trips`
 * (numbers as in the simulation, all), `profiles`, `random` (so many more ways between far places of `places/<island>.tsv`, for P1),
 * `seeds` (so many, or `a-b`), `threads`, `reach` (blocks from a goal that count as there, 0: only its own cell), `trace=1` (every tick, for single walks). With `places=x,y,z;x,y,z` one way from the
 * first place to the others instead of the lists, printed as the simulation logs its trips ([CrossLog], scripts/show-trip.sh), with
 * `replay=<client.log>` the walks of a client instead ([CrossReplay]).
 */
object CrossMain {
	private class Way(val island: String, val terrain: String, val list: TravelIsland, val id: String, val places: List<BlockPos>, val drawn: Boolean = false)

	/** The game turns System.out into a log. */
	private val screen = System.out

	@JvmStatic
	fun main(args: Array<String>) {
		val options = args.associate { it.substringBefore('=') to it.substringAfter('=') }
		val terrain = File(options.getValue("terrain"))
		val lists = File(options.getValue("lists"))
		val out = File(options.getValue("out")).also { it.mkdirs() }
		val profiles = (options["profiles"] ?: "p1,p1w").split(',')
		val seeds = (options["seeds"] ?: "1").let { it.substringBefore('-', "1").toInt()..it.substringAfter('-').toInt() }
		val trace = options["trace"] == "1"
		val islands = options["islands"]?.takeIf(String::isNotBlank)?.split(',') ?: lists.listFiles()!!.filter { it.extension == "txt" }.map { it.nameWithoutExtension }.sorted()
		val wanted = options["trips"]?.split(',')?.filter(String::isNotBlank) ?: emptyList()
		val threads = (options["threads"] ?: "4").toInt()
		// Glacite and the Dwarven Mines are one map.
		val maps = File(options.getValue("maps"))
		islands.map { terrainOf(maps, it) }.distinct().forEach { CrossMap.prepare(maps, terrain, it) }
		options["replay"]?.let { log ->
			BlockWorld.boot()
			exitProcess(if (CrossReplay.matches(CrossTerrain(terrain, terrainOf(maps, islands.single())), File(log).readLines(), screen::println)) 0 else 1)
		}
		options["places"]?.let { places -> return show(islands.single(), places, options, terrain, maps, lists, profiles, seeds, threads) }
		val ways = islands.flatMap { ways(lists, maps, it, wanted, (options["random"] ?: "0").toInt()) }
		screen.println("${ways.size} ways on ${islands.size} islands, profiles $profiles, seeds $seeds, $threads threads")

		// The drawn ways only for the usual player: the listed ones already cover the others.
		fun walked(way: Way): List<String> = if (way.drawn) profiles.filter { body(it) == "p1" } else profiles

		val references = References(File(options["references"] ?: File(terrain, "references.tsv").path))
		val pool = Pool(threads)
		val need = ways.flatMap { way -> way.places.zipWithNext().flatMap { (a, b) -> walked(way).map { body(it) }.distinct().map { References.Key(way.terrain, it, a, b) } } }.distinct().filter { it !in references }
		if (need.isNotEmpty()) {
			screen.println("${need.size} references to look up")
			pool.run(need.map { key -> "mode=reference\tfolder=$terrain\tterrain=${key.terrain}\tprofile=${key.body}\tplaces=${text(key.from)};${text(key.to)}" }) { index, answer -> references.add(need[index], answer.trim()) }
			references.save()
		}

		val jobs = ArrayList<String>()
		var skipped = 0
		for (way in ways) for (profile in walked(way)) {
			val best = way.places.zipWithNext().map { (a, b) -> references[References.Key(way.terrain, body(profile), a, b)] }
			if (CrossProfile.of(profile).foot && best.any { it.ticks < 0 }) {
				skipped++
				continue
			}
			val limits = way.places.zipWithNext().mapIndexed { i, (a, b) -> ((if (best[i].ticks > 0) best[i].ticks else hypot((a.x - b.x).toDouble(), (a.z - b.z).toDouble()) * 8) * LIMIT_FACTOR).toInt() + LIMIT_EXTRA }
			for (seed in seeds) jobs += "${on(way.list, way.island, terrain, way.terrain, options)}\tid=${way.id}\tprofile=$profile\tseed=$seed\t" +
				"places=${way.places.joinToString(";", transform = ::text)}\tlimits=${limits.joinToString(";")}${options["reach"]?.let { "\treach=$it" }.orEmpty()}${if (trace) "\ttrace=1" else ""}"
		}
		screen.println("${jobs.size} walks, $skipped left out (no way on foot)")
		val answers = arrayOfNulls<String>(jobs.size)
		pool.run(jobs) { index, answer -> answers[index] = answer }
		val lines = answers.asSequence().flatMap { (it ?: "").lineSequence() }.filter(String::isNotEmpty)
		if (trace) {
			lines.forEach { screen.println(it) }
			exitProcess(0)
		}
		File(out, "walks.tsv").printWriter().use { walks ->
			File(out, "incidents.tsv").printWriter().use { incidents -> File(out, "findings.tsv").printWriter().use { findings -> File(out, "warps.tsv").printWriter().use { warps ->
				for (line in lines) when (line[0]) {
					'I' -> incidents.println(line.substring(2))
					'W' -> {
						val f = line.split('\t')
						val best = references[References.Key(terrainOf(maps, f[1]), body(f[3]), pos(f[START_FIELD]), pos(f[START_FIELD + 1]))]
						val beside = line.lastIndexOf('\t')
						walks.println(line.substring(2, beside) + "\t${best.ticks}\t${best.blocks}" + line.substring(beside))
					}
					'F' -> findings.println(line.substring(2))
					'H' -> warps.println(line.substring(2))
				}
			} } }
		}
		pool.errors.take(20).forEach { screen.println("ERROR $it") }
		screen.println("${pool.errors.size} errors; results in $out")
		exitProcess(0)
	}

	/** What every walk on an island tells [CrossWorker] about it. */
	private fun on(list: TravelIsland, island: String, folder: File, terrain: String, options: Map<String, String>): String =
		"folder=$folder\tterrain=$terrain\tisland=$island\tdimension=${list.dimension}\ttype=${list.type}\tpads=${options.getValue("pads")}"

	/** Every seed and player on one way, as the log of a simulated trip. */
	@Suppress("LongParameterList")
	private fun show(island: String, places: String, options: Map<String, String>, terrain: File, maps: File, lists: File, profiles: List<String>, seeds: IntRange, threads: Int) {
		val list = TripList.parse(island, File(lists, "$island.txt").readLines())
		val way = places.split(';').map(::pos)
		val limits = way.zipWithNext().joinToString(";") { (a, b) -> (sqrt(a.distSqr(b)) * SHOWN_TICKS_PER_BLOCK).toInt().plus(SHOWN_TICKS).toString() }
		val jobs = profiles.flatMap { profile -> seeds.map { seed ->
			"mode=show\t${on(list, island, terrain, terrainOf(maps, island), options)}\tid=show\tprofile=$profile\tseed=$seed\tplaces=$places\tlimits=$limits\treach=${options["reach"] ?: SHOWN_REACH}"
		} }
		val answers = arrayOfNulls<String>(jobs.size)
		val pool = Pool(minOf(threads, jobs.size))
		var printed = 0
		pool.run(jobs) { index, answer ->
			// In their order, each as soon as it can be: whoever draws them need not wait for the last one.
			synchronized(answers) {
				answers[index] = answer
				while (printed < answers.size && answers[printed] != null) screen.print(answers[printed++])
				screen.flush()
			}
		}
		answers.drop(printed).forEach { screen.print(it ?: "") }
		pool.errors.forEach { screen.println("ERROR $it") }
		screen.flush()
		exitProcess(if (pool.errors.isEmpty()) 0 else 1)
	}

	/** Warps or not, the reference is the way on foot. */
	private fun body(profile: String): String = CrossProfile.body(profile)

	private fun terrainOf(maps: File, island: String): String = File(maps, island).canonicalFile.name

	private fun ways(lists: File, maps: File, island: String, wanted: List<String>, random: Int): List<Way> {
		val list = TripList.parse(island, File(lists, "$island.txt").readLines())
		val key = terrainOf(maps, island)
		val ways = ArrayList<Way>()
		val trips = TripList.select(list.trips, wanted)
		var i = 0
		while (i < trips.size) {
			// A tour: legs a, b, c, … of one number, each from where the last one ended.
			val legs = arrayListOf(trips[i])
			while (trips[i].name.startsWith(TOUR) && i + legs.size < trips.size && trips[i + legs.size].let { it.number == trips[i].number && it.start == legs.last().goal }) legs += trips[i + legs.size]
			ways += Way(island, key, list, if (legs[0].name.startsWith(TOUR)) trips[i].number else trips[i].id, listOf(legs[0].start) + legs.map { it.goal })
			i += legs.size
		}
		val file = File(lists, "places/$island.tsv")
		if (random > 0 && file.exists()) {
			// Name, place, part of the island: only ways inside one part.
			val places = file.readLines().filter(String::isNotBlank).map { it.split('\t') }.map { pos(it[1]) to it[2] }
			val draw = SplittableRandom(island.hashCode().toLong())
			val size = places.maxOf { a -> places.maxOf { b -> if (a.second == b.second) hypot((a.first.x - b.first.x).toDouble(), (a.first.z - b.first.z).toDouble()) else 0.0 } }
			var tries = 0
			var made = 0
			while (made < random && tries++ < random * 200) {
				val (a, part) = places[draw.nextInt(places.size)]
				val (b, other) = places[draw.nextInt(places.size)]
				val far = hypot((a.x - b.x).toDouble(), (a.z - b.z).toDouble())
				if (part != other || far < minOf(FAR, size * 0.4)) continue
				made++
				if (wanted.isEmpty() || "r$made" in wanted) ways += Way(island, key, list, "r$made", listOf(a, b), drawn = true)
			}
		}
		return ways
	}

	private fun pos(text: String): BlockPos = text.split(',').map(String::toInt).let { BlockPos(it[0], it[1], it[2]) }
	private fun text(pos: BlockPos): String = "${pos.x},${pos.y},${pos.z}"

	/** Best ways on foot, kept between runs: they only depend on the map. */
	private class References(private val file: File) {
		data class Key(val terrain: String, val body: String, val from: BlockPos, val to: BlockPos)
		class Best(val ticks: Double, val blocks: Double)

		private val known = ConcurrentHashMap<Key, String>()

		init {
			if (file.exists()) file.forEachLine { line ->
				val f = line.split('\t', limit = 5)
				known[Key(f[0], f[1], pos(f[2]), pos(f[3]))] = f[4]
			}
		}

		operator fun contains(key: Key): Boolean = known.containsKey(key)
		operator fun get(key: Key): Best = known[key]?.split('\t')?.let { Best(it[1].toDouble(), it[2].toDouble()) } ?: NONE
		fun add(key: Key, answer: String) {
			known[key] = answer
		}

		fun save() = file.printWriter().use { out -> known.forEach { (key, answer) -> out.println("${key.terrain}\t${key.body}\t${text(key.from)}\t${text(key.to)}\t$answer") } }

		companion object {
			val NONE = Best(-1.0, -1.0)
		}
	}

	private class Pool(private val threads: Int) {
		val errors = ConcurrentLinkedQueue<String>()
		/** Made one after the other: each one loads the game's block tags again. */
		private val workers = List(threads) { create() }

		fun run(jobs: List<String>, done: (Int, String) -> Unit) {
			val next = AtomicInteger()
			val began = System.nanoTime()
			val running = workers.map { worker ->
				Thread {
					while (true) {
						val index = next.getAndIncrement()
						if (index >= jobs.size) break
						try {
							done(index, worker.apply(jobs[index]))
						} catch (error: Throwable) {
							val cause = generateSequence(error) { it.cause }.last()
							errors += "${jobs[index].split('\t').filter { it.substringBefore('=') in SHOWN }.joinToString(" ")}: $cause at ${cause.stackTrace.take(6).joinToString(" < ")}"
							if (error is OutOfMemoryError) throw error
						}
						if (index % 500 == 499) screen.println("${index + 1} of ${jobs.size} after ${(System.nanoTime() - began) / 1_000_000_000}s")
					}
				}.also { it.start() }
			}
			running.forEach(Thread::join)
			screen.println("${jobs.size} done in ${(System.nanoTime() - began) / 1_000_000_000}s")
		}

		@Suppress("UNCHECKED_CAST")
		private fun create(): Function<String, String> =
			CrossLoader(CrossMain::class.java.classLoader).loadClass(CrossWorker::class.java.name).getConstructor().newInstance() as Function<String, String>
	}

	/** Where a walk's line names its start; the goal follows. */
	private const val START_FIELD = 21
	private val SHOWN = setOf("mode", "island", "terrain", "id", "profile", "seed", "places")
	private const val TOUR = "Tour"
	private const val FAR = 150.0
	private const val LIMIT_FACTOR = 5.0
	private const val LIMIT_EXTRA = 400
	private const val SHOWN_TICKS_PER_BLOCK = 20
	private const val SHOWN_TICKS = 1500
	/** Nearer than in the lists: three blocks off is one floor too low on a ladder. */
	private const val SHOWN_REACH = 1.0
}
