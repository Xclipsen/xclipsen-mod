package de.xclipsen.ircbridge.automation.travel.bench

import java.io.Writer
import java.util.Locale
import kotlin.math.sqrt

/** One measured trip of one planner configuration in one pass. */
internal class BenchRow(val pass: Int, val config: String, val trip: TripResult)

/** Summary tables and CSV output of a benchmark run. */
internal object BenchReport {
	fun percentile(values: List<Double>, fraction: Double): Double {
		if (values.isEmpty()) return Double.NaN
		val sorted = values.sorted()
		val position = (sorted.size - 1) * fraction
		val low = position.toInt()
		val high = minOf(low + 1, sorted.size - 1)
		return sorted[low] + (sorted[high] - sorted[low]) * (position - low)
	}

	fun mean(values: List<Double>): Double = if (values.isEmpty()) Double.NaN else values.sum() / values.size

	fun sd(values: List<Double>): Double {
		if (values.size < 2) return 0.0
		val mean = mean(values)
		return sqrt(values.sumOf { (it - mean) * (it - mean) } / (values.size - 1))
	}

	fun f(value: Double, decimals: Int = 1): String = if (value.isNaN()) "n/a" else String.format(Locale.ROOT, "%.${decimals}f", value)

	/** Per-configuration summary; paired comparisons are against [baseline] on the trips both completed. */
	fun summary(rows: List<BenchRow>, configs: List<String>, baseline: String, out: Appendable) {
		val passes = rows.map { it.pass }.distinct().sorted()
		for (config in configs) {
			val mine = rows.filter { it.config == config }
			if (mine.isEmpty()) continue
			val trips = mine.map { it.trip }
			val done = trips.filter { it.success }
			val plans = trips.flatMap { it.plans }
			out.appendLine("== $config (${trips.size} trips over ${passes.size} passes)")
			val failures = trips.filter { !it.success }.groupingBy { it.failure }.eachCount()
			out.appendLine(
				"   success ${f(100.0 * done.size / trips.size)} %  failures ${failures.entries.joinToString(" ") { "${it.key}=${it.value}" }.ifEmpty { "none" }}" +
					"  unsafe landings ${trips.sumOf { it.unsafe }}",
			)
			val ticks = done.map { it.ticks }
			val perPass = passes.map { pass -> mean(mine.filter { it.pass == pass && it.trip.success }.map { it.trip.ticks }) }
			out.appendLine(
				"   trip ticks mean ${f(mean(ticks))} (sd over passes ${f(sd(perPass))})  p50 ${f(percentile(ticks, 0.5))}  p95 ${f(percentile(ticks, 0.95))}" +
					"  planning ${f(mean(done.map { it.planningTicks }))} t/trip  mana wait ${f(mean(done.map { it.manaWaitTicks }))} t/trip",
			)
			out.appendLine(
				"   per trip: teleports ${f(mean(done.map { it.teleports.toDouble() }), 2)} (ether ${f(mean(done.map { it.ethers.toDouble() }), 2)}, " +
					"aotv ${f(mean(done.map { it.transmissions.toDouble() }), 2)}, direct ${f(mean(done.map { it.directs.toDouble() }), 2)})  " +
					"walks ${f(mean(done.map { it.walks.toDouble() }), 2)} (${f(mean(done.map { it.walkBlocks }), 1)} blocks)  " +
					"plans ${f(mean(trips.map { it.plans.size.toDouble() }), 2)}  partial plans ${trips.sumOf { it.partialPlans }}",
			)
			out.appendLine(
				"   failures per 100 trips: aim ${f(100.0 * trips.sumOf { it.aimFailures } / trips.size)}  off-plan landing ${f(100.0 * trips.sumOf { it.offPlanLandings } / trips.size)}",
			)
			val other = done.map { it.ticks - it.aimTicks - it.clickTicks - it.flightTicks - it.walkTicks - it.planningTicks - it.manaWaitTicks }
			out.appendLine(
				"   ticks per trip: aim ${f(mean(done.map { it.aimTicks }))}  click ${f(mean(done.map { it.clickTicks }))}  " +
					"flight ${f(mean(done.map { it.flightTicks }))}  walk ${f(mean(done.map { it.walkTicks }))}  planning ${f(mean(done.map { it.planningTicks }))}  " +
					"mana ${f(mean(done.map { it.manaWaitTicks }))}  other ${f(mean(other))}",
			)
			val preTurned = trips.sumOf { it.preTurnHops }
			out.appendLine(
				"   pre-turned hops ${f(preTurned.toDouble() / trips.size, 2)}/trip, kept the pre-turned aim (no second settle) " +
					"${f(100.0 * trips.sumOf { it.preTurnKept } / preTurned.coerceAtLeast(1))} %, re-aimed to the same rotation " +
					"${f(100.0 * trips.sumOf { it.preTurnSame } / preTurned.coerceAtLeast(1))} %",
			)
			// Where the walk runs really went (BenchWalkReplay), under each version of the walk rules; all trips.
			val replay = Array(BenchWalkReplay.Rules.entries.size) { BenchWalkReplay.Totals() }
			for (trip in trips) for (rules in BenchWalkReplay.Rules.entries) replay[rules.ordinal].add(trip.walkReplay[rules.ordinal])
			val timedWalks = trips.sumOf { it.walks }
			for (rules in BenchWalkReplay.Rules.entries) {
				val t = replay[rules.ordinal]
				if (t.runs == 0) continue
				out.appendLine(
					"   coast replay ${rules.name.lowercase()}: ${t.runs} walks (${t.cells} cells, ${t.turns} turns)  " +
						"unchecked columns ${f(100.0 * t.unchecked / t.cells, 2)}/100 cells in ${t.uncheckedRuns} walks  " +
						"no ground ${t.unsupportedTicks} ticks in ${t.unsupportedRuns} walks  " +
						"turn drift mean ${f(t.driftSum / t.turnRuns.coerceAtLeast(1), 2)} max ${f(t.maxDrift, 2)}  " +
						"end coast mean ${f(t.endCoastSum / t.runs, 2)} max ${f(t.maxEndCoast, 2)}  " +
						"${f(t.ticks.toDouble() / t.runs)} t/walk + ${f(t.restTicks.toDouble() / t.runs)} to rest (timed ${f(trips.sumOf { it.walkTicks } / timedWalks.coerceAtLeast(1))})  " +
						"stalls ${t.stalls}  unforeseen sprints ${t.unforeseenSprints} ticks in ${t.unforeseenSprintRuns} walks  " +
						"end sneak released ${t.sneakFlips} times in ${t.sneakFlipRuns} walks, up at the end in ${t.sneakDropped}",
				)
			}
			val wall = plans.map { it.wallNs / 1.0E6 }
			val cpu = plans.map { it.cpuNs / 1.0E6 }
			val alloc = plans.map { it.allocatedBytes / 1024.0 }
			val expanded = plans.map { it.plan.expanded.toDouble() }
			val reads = plans.map { it.cellReads / 1000.0 }
			out.appendLine(
				"   planner (${plans.size} calls, complete ${f(100.0 * plans.count { it.plan.complete } / plans.size.coerceAtLeast(1))} %): " +
					"wall ms p50 ${f(percentile(wall, 0.5))} p95 ${f(percentile(wall, 0.95))} max ${f(wall.maxOrNull() ?: Double.NaN)}  " +
					"cpu ms p50 ${f(percentile(cpu, 0.5))} p95 ${f(percentile(cpu, 0.95))}",
			)
			out.appendLine(
				"   planner alloc KiB p50 ${f(percentile(alloc, 0.5), 0)} p95 ${f(percentile(alloc, 0.95), 0)} max ${f(alloc.maxOrNull() ?: Double.NaN, 0)}  " +
					"expanded p50 ${f(percentile(expanded, 0.5), 0)} p95 ${f(percentile(expanded, 0.95), 0)}  " +
					"cell reads k p50 ${f(percentile(reads, 0.5), 0)} p95 ${f(percentile(reads, 0.95), 0)}",
			)
			targetScore(done, out)
			// Planned cost against the replay for trips that needed one plan: how well the planner's cost model predicts.
			val single = done.filter { it.plans.size == 1 && it.directs == 0 && it.firstPlanTicks > 0.0 }
			out.appendLine(
				"   cost model: planned/replayed ticks median ${f(percentile(single.map { it.firstPlanTicks / it.ticks }, 0.5), 2)} " +
					"(p10 ${f(percentile(single.map { it.firstPlanTicks / it.ticks }, 0.1), 2)}, p90 ${f(percentile(single.map { it.firstPlanTicks / it.ticks }, 0.9), 2)}, n=${single.size})",
			)
			if (config != baseline) {
				val base = rows.filter { it.config == baseline }.associateBy { it.pass to it.trip.case.index }
				val paired = mine.mapNotNull { row -> base[row.pass to row.trip.case.index]?.let { row.trip to it.trip } }
				val both = paired.filter { it.first.success && it.second.success }
				val ratio = both.map { it.first.ticks / it.second.ticks }
				val diff = both.map { it.first.ticks - it.second.ticks }
				out.appendLine(
					"   vs $baseline on ${both.size} trips both finished: ticks ratio mean ${f(mean(ratio), 3)} median ${f(percentile(ratio, 0.5), 3)}  " +
						"diff mean ${f(mean(diff))} t  faster ${both.count { it.first.ticks < it.second.ticks - 0.5 }} slower ${both.count { it.first.ticks > it.second.ticks + 0.5 }}  " +
						"only $config ${paired.count { it.first.success && !it.second.success }} only $baseline ${paired.count { !it.first.success && it.second.success }}",
				)
			}
		}
	}

	/**
	 * The bot's target score ([de.xclipsen.ircbridge.hideonleaf.HideonleafTargetScore]) against the replayed travel of
	 * the trips onto a shulker's block (trip ticks without mana waits, which the score adds on its own): a mean error
	 * near 0 means a planned candidate, a direct one and an estimated one compare fairly. The estimate is set against
	 * the travel plus the first plan's own latency (it includes the planning; pre-planned trips hide it).
	 */
	private fun targetScore(done: List<TripResult>, out: Appendable) {
		val trips = done.filter { !it.targetEstimate.isNaN() }
		if (trips.isEmpty()) return
		fun travel(trip: TripResult) = trip.ticks - trip.manaWaitTicks
		fun errors(selected: List<TripResult>, score: (TripResult) -> Double, real: (TripResult) -> Double): String {
			val ratios = selected.map { score(it) / real(it) }
			return "error mean ${f(mean(selected.map { score(it) - real(it) }), 2)} t, ratio median ${f(percentile(ratios, 0.5), 2)} " +
				"(p10 ${f(percentile(ratios, 0.1), 2)}, p90 ${f(percentile(ratios, 0.9), 2)}, n=${selected.size})"
		}
		val direct = trips.filter { !it.targetDirect.isNaN() && it.teleports == 1 && it.walks == 0 }
		val estimated = trips.filter { it.targetDirect.isNaN() }
		val planned = trips.filter { !it.firstPlanTravel.isNaN() && it.plans.size == 1 }
		val hopError = estimated.map { (it.estimatedHops - it.teleports).toDouble() }
		out.appendLine(
			"   target score against the replayed travel: direct ${errors(direct, { it.targetDirect }, ::travel)}  " +
				"estimate ${errors(estimated, { it.targetEstimate }, { travel(it) + it.firstPlanLatency })}, " +
				"hops estimated-real mean ${f(mean(hopError), 2)}  plan ${errors(planned, { it.firstPlanTravel }, ::travel)}",
		)
	}

	fun tripsCsv(rows: List<BenchRow>, out: Writer) {
		out.appendLine(
			"pass,case,kind,distance,config,success,failure,ticks,plans,partials,teleports,ethers,aotvs,directs,walks,walk_blocks," +
				"aim_failures,off_plan,unsafe,mana_wait,planning,first_plan_ticks,plan_wall_ms,plan_cpu_ms,plan_alloc_kib,expanded,cell_reads," +
					"target_estimate,estimated_hops,target_direct,first_plan_travel,first_plan_latency,target_distance,first_plan_surcharge,start_cell",
		)
		for (row in rows) {
			val t = row.trip
			out.appendLine(
				listOf(
					row.pass, t.case.index, t.case.kind, f(t.case.distance), row.config, t.success, t.failure, f(t.ticks, 2), t.plans.size, t.partialPlans,
					t.teleports, t.ethers, t.transmissions, t.directs, t.walks, f(t.walkBlocks, 2), t.aimFailures, t.offPlanLandings, t.unsafe,
					f(t.manaWaitTicks, 2), f(t.planningTicks, 2), f(t.firstPlanTicks, 2), f(t.plans.sumOf { it.wallNs } / 1.0E6, 3),
					f(t.plans.sumOf { it.cpuNs } / 1.0E6, 3), f(t.plans.sumOf { it.allocatedBytes } / 1024.0, 1), t.plans.sumOf { it.plan.expanded },
					t.plans.sumOf { it.cellReads }, f(t.targetEstimate, 2), t.estimatedHops, f(t.targetDirect, 2), f(t.firstPlanTravel, 2),
					f(t.firstPlanLatency, 2), f(t.targetDistance, 2), f(t.firstPlanSurcharge, 2), t.case.startCell,
				).joinToString(","),
			)
		}
	}

	fun plansCsv(rows: List<BenchRow>, out: Writer) {
		out.appendLine("pass,case,config,call,wall_ms,cpu_ms,alloc_kib,expanded,cell_reads,complete,steps,ticks,vantages,vantage_ms,note")
		for (row in rows) {
			row.trip.plans.forEachIndexed { call, sample ->
				out.appendLine(
					listOf(
						row.pass, row.trip.case.index, row.config, call, f(sample.wallNs / 1.0E6, 3), f(sample.cpuNs / 1.0E6, 3),
						f(sample.allocatedBytes / 1024.0, 1), sample.plan.expanded, sample.cellReads, sample.plan.complete, sample.plan.steps.size,
						f(sample.plan.ticks, 2), sample.plan.vantages, sample.plan.vantageMs, sample.plan.note.replace(',', ';'),
					).joinToString(","),
				)
			}
		}
	}
}
