package de.xclipsen.ircbridge.hideonleaf.bench

import de.xclipsen.ircbridge.hideonleaf.HideonleafPathPlanner
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Offline planner benchmark (`./gradlew plannerBenchmark`, docs/hideonleaf-planner.md): replays the [BenchCorpus] trips
 * on the dumped Galatea terrain with every selected planner configuration, interleaved per trip so machine load hits
 * all of them alike, over several passes with different seeds. Writes `summary.txt`, `trips.csv` and `plans.csv` to
 * `build/planner-benchmark/<label>/`. Skipped when the terrain dump is missing.
 *
 * System properties: `hideonleaf.bench.terrain` (dump path), `.cases` (trips, default 120), `.passes` (default 3),
 * `.configs` (comma-separated names from [configs], default the first), `.label` (output folder name).
 */
@Tag("benchmark")
class PlannerBenchmark {
	/** A planner and how the bot's request is adapted for it. */
	internal class BenchConfig(val name: String, val planner: BenchPlanner, val adapt: (BenchExecutor) -> BenchRequestFactory = { it.botRequest })

	private val current = BenchPlanner { request, cells -> HideonleafPathPlanner.plan(request, cells) }

	private val configs: List<BenchConfig> = listOf(
		BenchConfig("current", current),
		// Experiments: the same planner nearly unbounded and with an unweighted heuristic (what better search alone gains).
		BenchConfig("current-w1", current) { it.botRequest(budgetMs = 5_000L, heuristicWeight = 1.0) },
		BenchConfig("current-w2-long", current) { it.botRequest(budgetMs = 5_000L) },
	)

	@Test
	fun `replay the travel corpus with every planner`() {
		val path = Path.of(System.getProperty("hideonleaf.bench.terrain") ?: BenchTerrain.DEFAULT_PATH)
		assumeTrue(Files.exists(path), "no terrain dump at $path (scripts/sim-autotest.sh with XCLIPSEN_SIM_DUMP_TERRAIN)")
		val terrain = BenchTerrain.load(path)
		val caseCount = Integer.getInteger("hideonleaf.bench.cases", 120)
		val passes = Integer.getInteger("hideonleaf.bench.passes", 3)
		val wanted = System.getProperty("hideonleaf.bench.configs")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
		val selected = if (wanted.isNullOrEmpty()) configs.take(1) else wanted.map { name -> configs.first { it.name == name } }
		val label = System.getProperty("hideonleaf.bench.label") ?: "bench-${System.currentTimeMillis() / 1000}"
		val output = Path.of("build", "planner-benchmark", label)
		Files.createDirectories(output)

		val cases = BenchCorpus.build(terrain.view(), terrain.spawns, terrain.landing, caseCount)
		val executor = BenchExecutor(terrain)
		val factories = selected.associate { it.name to it.adapt(executor) }
		val header = buildString {
			appendLine("Hideonleaf planner benchmark '$label': terrain $path (${terrain.sectionCount} sections, ${terrain.spawns.size} spawns)")
			appendLine(
				"cases ${cases.size} (${cases.groupingBy { it.kind }.eachCount().entries.joinToString(" ") { "${it.key}=${it.value}" }}), " +
					"distance mean ${BenchReport.f(BenchReport.mean(cases.map { it.distance }))} blocks, passes $passes, " +
					"configs ${selected.joinToString(" ") { it.name }}",
			)
			appendLine("turn table (ticks per degrees): ${BenchTiming.TURN_ANGLES.indices.joinToString(" ") { "${BenchTiming.TURN_ANGLES[it]}=${BenchTiming.turnTable[it]}" }}")
		}
		print(header)

		// Warm-up (JIT): a third of the corpus once per configuration, not recorded.
		for (case in cases.take(cases.size / 3)) {
			for (config in selected) executor.run(case, config.planner, factories.getValue(config.name), case.index.toLong(), preplanned(case))
		}

		val rows = ArrayList<BenchRow>()
		for (pass in 0 until passes) {
			for (case in cases) {
				val seed = pass * 1_000_003L + case.index
				// Rotate the order per trip, so no configuration always runs right after another's garbage.
				for (offset in selected.indices) {
					val config = selected[(case.index + pass + offset) % selected.size]
					rows += BenchRow(pass, config.name, executor.run(case, config.planner, factories.getValue(config.name), seed, preplanned(case)))
				}
			}
		}

		val summary = StringBuilder(header)
		BenchReport.summary(rows, selected.map { it.name }, selected.first().name, summary)
		print(summary.substring(header.length))
		Files.writeString(output.resolve("summary.txt"), summary)
		Files.newBufferedWriter(output.resolve("trips.csv")).use { BenchReport.tripsCsv(rows, it) }
		Files.newBufferedWriter(output.resolve("plans.csv")).use { BenchReport.plansCsv(rows, it) }
		println("written to ${output.toAbsolutePath()}")
		assertEquals(0, rows.sumOf { it.trip.unsafe }, "unsafe landings")
	}

	/** Hops between Hideonleafs start from the pre-plan the bot made during the last bullet. */
	private fun preplanned(case: BenchCase): Boolean = case.kind == "hop"
}
