package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.WalkCells
import net.minecraft.core.BlockPos
import java.util.Locale

/**
 * A walk in the lines the travel simulation logs its trips with (`TravelTrips` of the testmod), so that what reads the one
 * reads the other: scripts/show-trip.sh draws both. Every walk has ticks of its own in the log.
 */
internal class CrossLog(private val island: String, id: String, private val profile: CrossProfile, private val seed: Int) {
	val name = "$id#$seed"
	private val first = (if (profile.foot) 0 else WARPING) + seed * APART

	fun start() = "[Trips] START island=$island profile=${profile.name} seed=$seed repeats=1 trips=offline\n"

	fun line(tick: Int, text: String) = "[Trips t=${first + tick}] $text\n"

	fun text(track: CrossTrack, asked: List<BlockPos>, places: List<BlockPos>, findings: List<CrossFinding>): String = buildString {
		append(start())
		asked.zip(places).forEachIndexed { index, (wanted, taken) -> if (wanted != taken) append(line(0, "PLACE ${if (index == 0) "start" else "goal"} asked=${short(wanted)} taken=${short(taken)}")) }
		val from = track.legs.first().from
		val leg = track.legs.last()
		append(line(0, "TRIP $name begin ${short(places.first())} -> ${short(places.last())} foot=${if (profile.foot) 1 else 0}"))
		val falls = findings.filter { it.kind == "fall" }.associateBy { it.tick }
		var warps = 0
		var click: CrossTrack.Event? = null
		var health = HEALTH
		for (i in from until track.ticks.size) {
			val at = track.ticks[i]
			val now = i - from
			for (event in track.events) if (event.tick == i) {
				if (event.kind != "CLICK") append(line(now, "EVENT ${event.kind} ${event.detail}"))
				else if (event.detail in WARPS) click = event
				else append(line(now, "WARPED $name n=${++warps} kind=refused land=-1 answer=-1"))
			}
			val before = track.ticks[maxOf(from, i - 1)]
			if (at.landed) append(line(now, "WARPED $name n=${++warps} kind=${click?.detail} land=${first + now} answer=${click?.let { i - it.tick } ?: -1} from=${place(before)} to=${place(at)}"))
			falls[i]?.let { append(line(now, "FELL $name ${number(it.amount)} planned=0 cause=${it.cause.replace(' ', '_')}")) }
			if (i == leg.to) append(line(now, "TRIP $name end ${leg.outcome.substringBefore(':').replace(' ', '_')} ticks=${leg.to - from} reason=${leg.outcome}"))
			if (at.hurt) health = maxOf(1.0, health - 1.0)
			append(line(now, "TICK $name ${number(at.x)} ${number(at.y)} ${number(at.z)} ${number(at.yaw.toDouble())} ${number(at.pitch.toDouble())} ${at.pressed} " +
				"${if (i >= leg.to) "COAST" else at.phase} slot=${at.slot} ground=${if (at.ground) 1 else 0} hp=${number(health)}"))
		}
	}

	private fun short(pos: BlockPos) = "${pos.x},${pos.y},${pos.z}"
	private fun place(at: CrossTick) = "%.1f,%.1f,%.1f".format(Locale.ROOT, at.x, at.y, at.z)
	private fun number(value: Double) = "%.3f".format(Locale.ROOT, value)

	companion object {
		private const val APART = 100_000
		private const val WARPING = 50_000_000
		private const val HEALTH = 20.0
		private const val REACH = 12
		private val WARPS = setOf("etherwarp", "transmission")

		/** The nearest cell to [asked] a player can stand on, null when there is none within [REACH] blocks. */
		fun nearest(terrain: CrossTerrain, asked: BlockPos): BlockPos? =
			BlockPos.betweenClosed(asked.offset(-REACH, -REACH, -REACH), asked.offset(REACH, REACH, REACH)).asSequence().map { it.immutable() }
				.sortedBy { it.distSqr(asked) }.firstOrNull { WalkCells.standable(terrain.cells, it.x, it.y, it.z) }
	}
}
