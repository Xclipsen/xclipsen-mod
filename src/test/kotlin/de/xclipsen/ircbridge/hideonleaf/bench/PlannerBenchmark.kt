package de.xclipsen.ircbridge.hideonleaf.bench

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.hideonleaf.HideonleafPathPlanner
import de.xclipsen.ircbridge.hideonleaf.HideonleafRouteSearch
import de.xclipsen.ircbridge.hideonleaf.HideonleafStepKind
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import net.minecraft.core.BlockPos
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
 * `.configs` (comma-separated names from [configs], default `legacy,new`), `.label` (output folder name).
 */
@Tag("benchmark")
class PlannerBenchmark {
	/** A planner and how the bot's request is adapted for it. */
	internal class BenchConfig(val name: String, val planner: BenchPlanner, val adapt: (BenchExecutor) -> BenchRequestFactory = { it.botRequest })

	private val current = BenchPlanner { request, cells -> HideonleafPathPlanner.plan(request, cells) }
	private val legacy = BenchPlanner { request, cells -> LegacyPathPlanner.plan(request, cells) }

	private val configs: List<BenchConfig> = listOf(
		// The planner before the rewrite (weight 2, 400 ms) and the current one, at variation 0 and the default 0.5.
		BenchConfig("legacy", legacy) { it.botRequest(budgetMs = LEGACY_BUDGET_MS, heuristicWeight = LEGACY_WEIGHT) },
		BenchConfig("new", current),
		BenchConfig("legacy-v05", legacy) { it.botRequest(budgetMs = LEGACY_BUDGET_MS, heuristicWeight = LEGACY_WEIGHT, variation = 0.5) },
		BenchConfig("new-v05", current) { it.botRequest(variation = 0.5) },
		BenchConfig("new-v1", current) { it.botRequest(variation = 1.0) },
		// Experiments: nearly unbounded searches with an unweighted heuristic (what better search alone gains).
		BenchConfig("legacy-w1", legacy) { it.botRequest(budgetMs = 5_000L, heuristicWeight = 1.0) },
		BenchConfig("new-w1", current) { it.botRequest(budgetMs = 5_000L, heuristicWeight = 1.0) },
		BenchConfig("new-w15", current) { it.botRequest(heuristicWeight = 1.5) },
		BenchConfig("new-w3", current) { it.botRequest(heuristicWeight = 3.0) },
		BenchConfig("new-b150", current) { it.botRequest(budgetMs = 150L) },
		BenchConfig("new-b400", current) { it.botRequest(budgetMs = LEGACY_BUDGET_MS) },
	)

	@Test
	fun `replay the travel corpus with every planner`() {
		val path = Path.of(System.getProperty("hideonleaf.bench.terrain") ?: BenchTerrain.DEFAULT_PATH)
		assumeTrue(Files.exists(path), "no terrain dump at $path (scripts/sim-autotest.sh with XCLIPSEN_SIM_DUMP_TERRAIN)")
		val terrain = BenchTerrain.load(path)
		val caseCount = Integer.getInteger("hideonleaf.bench.cases", 120)
		val passes = Integer.getInteger("hideonleaf.bench.passes", 3)
		val wanted = System.getProperty("hideonleaf.bench.configs")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
		val selected = if (wanted.isNullOrEmpty()) configs.take(2) else wanted.map { name -> configs.first { it.name == name } }
		val label = System.getProperty("hideonleaf.bench.label") ?: "bench-${System.currentTimeMillis() / 1000}"
		val output = Path.of("build", "planner-benchmark", label)
		Files.createDirectories(output)

		val cases = BenchCorpus.build(terrain.view(), terrain.spawns, terrain.landing, caseCount)
		applyTuning()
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

	/**
	 * Debugging aid (`-PbenchDebugCase=<index>`): replays one case with each selected configuration and prints every
	 * plan step with its rotation, so two planners' choices can be compared hop by hop.
	 */
	@Test
	fun `trace one case`() {
		val wanted = Integer.getInteger("hideonleaf.bench.debugCase", -1)
		assumeTrue(wanted >= 0, "no hideonleaf.bench.debugCase")
		val path = Path.of(System.getProperty("hideonleaf.bench.terrain") ?: BenchTerrain.DEFAULT_PATH)
		assumeTrue(Files.exists(path), "no terrain dump at $path")
		val terrain = BenchTerrain.load(path)
		val cases = BenchCorpus.build(terrain.view(), terrain.spawns, terrain.landing, Integer.getInteger("hideonleaf.bench.cases", 120))
		val case = cases.first { it.index == wanted }
		val names = System.getProperty("hideonleaf.bench.configs")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty) ?: listOf("legacy", "new")
		val executor = BenchExecutor(terrain)
		println(
			"case ${case.index} ${case.kind} from ${BenchReport.f(case.startX, 2)},${BenchReport.f(case.startY, 2)},${BenchReport.f(case.startZ, 2)} " +
				"goal ${case.goal.kind}[${case.goal.x},${case.goal.y},${case.goal.z}] r=${case.goal.radius} d=${BenchReport.f(case.distance)} " +
				"camera ${case.cameraYaw}/${case.cameraPitch} mana ${case.mana}",
		)
		for (name in names) {
			val config = configs.first { it.name == name }
			val trip = executor.run(case, config.planner, config.adapt(executor), case.index.toLong(), preplanned(case))
			println("== $name: ticks ${BenchReport.f(trip.ticks)} success ${trip.success} ${trip.failure} teleports ${trip.teleports} walks ${trip.walks}")
			for ((call, sample) in trip.plans.withIndex()) {
				val plan = sample.plan
				println(
					"  plan $call: ${plan.steps.size} steps ${if (plan.complete) "complete" else "partial"} ticks ${BenchReport.f(plan.ticks, 2)} " +
						"ms ${BenchReport.f(sample.wallNs / 1.0E6)} expanded ${plan.expanded} vantages ${plan.vantages} note ${plan.note}",
				)
				for (step in plan.steps) {
					val to = "${BlockPos.getX(step.to)},${BlockPos.getY(step.to)},${BlockPos.getZ(step.to)}"
					println(
						"    ${step.kind} -> $to" + if (step.kind == HideonleafStepKind.WALK) "" else
							" rot ${BenchReport.f(step.yaw.toDouble())}/${BenchReport.f(step.pitch.toDouble())}" +
								if (step.target != EtherwarpRays.NONE) " target ${BlockPos.getX(step.target)},${BlockPos.getY(step.target)},${BlockPos.getZ(step.target)}" else "",
					)
				}
			}
		}
	}

	/** Experiments: `hideonleaf.bench.stageDelay` / `.startStageDelay` = "fan,aotv" override the search's stage delays. */
	private fun applyTuning() {
		for ((property, delays) in listOf("stageDelay" to HideonleafRouteSearch.STAGE_DELAY, "startStageDelay" to HideonleafRouteSearch.START_STAGE_DELAY)) {
			val values = System.getProperty("hideonleaf.bench.$property")?.split(',')?.map { it.trim().toDouble() } ?: continue
			values.forEachIndexed { index, value -> delays[index + 1] = value }
			println("tuning: $property = ${delays.joinToString(",")}")
		}
	}

	/** Hops between Hideonleafs start from the pre-plan the bot made during the last bullet. */
	private fun preplanned(case: BenchCase): Boolean = case.kind == "hop"

	private companion object {
		/** The legacy planner's own default heuristic weight and budget. */
		const val LEGACY_WEIGHT = 2.0
		const val LEGACY_BUDGET_MS = 400L
	}
}
