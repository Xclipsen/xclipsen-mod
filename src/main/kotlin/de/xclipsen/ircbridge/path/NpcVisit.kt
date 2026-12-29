package de.xclipsen.ircbridge.path

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.ApproachBody
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.NpcApproach
import de.xclipsen.ircbridge.automation.travel.WarpChoice
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import net.minecraft.core.BlockPos
import kotlin.math.sqrt

/** What an [NpcVisit] sees and does in the game. */
internal interface NpcBody : ApproachBody {
	/** From now on [place] is where the NPC is looked for. Begins the trip to that part of its island ([travel]), which is over at once for somebody there. */
	fun travelTo(place: BlockPos)
	val travel: IslandTrip.State

	/** Of the places [left] the nearest one. */
	fun nearest(left: List<BlockPos>): BlockPos

	/** Next to the NPC, though maybe with something in between. */
	val isClose: Boolean

	/** Keys up, and the head turns to the NPC; true once it is looked at. */
	fun face(): Boolean

	/** Why the last way came to nothing. */
	val problem: String
}

/**
 * The walk to one NPC: to the nearest [places] it is known to stand at, next to it, and a look at it. When nobody is there,
 * to the next place. The rules only: [NpcBody] is the game.
 */
internal class NpcVisit(private val body: NpcBody, places: List<BlockPos>) {
	enum class State { START, TRAVEL, GO, FACE, DONE }

	enum class Outcome {
		ARRIVED,

		/** It is at none of the places somebody could look at. */
		NOT_HERE,

		/** To none of its places. */
		NO_WAY,
	}

	var state = State.START
		private set
	var outcome: Outcome? = null
		private set

	/** The first reason why no way led to one of the places. */
	var problem = ""
		private set
	private val approach = NpcApproach(body)
	private val left = ArrayList(places)
	private var place = places.first()
	private var hasPicked = false
	private var hasLooked = false
	private var faceTick = 0L

	fun tick() {
		when (state) {
			State.START -> travelTo(body.nearest(left))
			State.TRAVEL -> when (body.travel) {
				IslandTrip.State.ARRIVED -> go()
				IslandTrip.State.FAILED -> noWay()
				else -> Unit
			}
			State.GO -> when (approach.tick()) {
				NpcApproach.Result.RUNNING -> Unit
				NpcApproach.Result.THERE, NpcApproach.Result.NO_STAND -> face()
				NpcApproach.Result.NO_WAY -> if (body.isClose) face() else noWay()
				NpcApproach.Result.NOBODY -> {
					hasLooked = true
					next()
				}
			}
			State.FACE -> if (body.face() || body.tick - faceTick > FACE_TICKS) end(Outcome.ARRIVED)
			State.DONE -> Unit
		}
	}

	private fun travelTo(place: BlockPos) {
		this.place = place
		body.travelTo(place)
		state = State.TRAVEL
	}

	private fun go() {
		// The warp to the island may have landed nearer to another one.
		val nearest = body.nearest(left)
		if (nearest != place && !hasPicked) {
			hasPicked = true
			return travelTo(nearest)
		}
		approach.start()
		state = State.GO
	}

	private fun face() {
		faceTick = body.tick
		state = State.FACE
	}

	private fun noWay() {
		if (problem.isEmpty()) problem = body.problem.trim().trimEnd('.')
		next()
	}

	private fun next() {
		left -= place
		if (left.isEmpty()) return end(if (hasLooked) Outcome.NOT_HERE else Outcome.NO_WAY)
		hasPicked = false
		travelTo(body.nearest(left))
	}

	private fun end(outcome: Outcome) {
		this.outcome = outcome
		state = State.DONE
	}

	companion object {
		/** Then it is there without having looked at it long enough. */
		private const val FACE_TICKS = 40L

		/** The one of [places] with the shortest guessed way [from] a place on [island]; those in another closed part of it last. */
		fun nearest(island: IslandType, from: WarpPlace, places: List<BlockPos>): BlockPos =
			places.minBy { WarpChoice.guess(island, from, WarpPlace(it.x + 0.5, it.y.toDouble(), it.z + 0.5), ticksPerBlock = 1.0) }

		/** Whom of the bodies at [seen] a visit at [place] goes to: the one nearest to it, else the one nearest to any other of [places], at most [radius] blocks away. */
		fun pick(seen: List<BlockPos>, place: BlockPos, places: List<BlockPos>, radius: Double): Int? {
			val indices = seen.indices
			fun apart(index: Int, at: BlockPos) = sqrt(seen[index].distSqr(at))
			return indices.filter { apart(it, place) <= radius }.minByOrNull { apart(it, place) }
				?: indices.filter { index -> places.any { apart(index, it) <= radius } }.minByOrNull { index -> places.minOf { apart(index, it) } }
		}
	}
}
