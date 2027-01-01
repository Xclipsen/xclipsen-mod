package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.PlayerCells
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.block.state.BlockState

/**
 * The trips of a mining module from one spot of its goal ore to the next (client thread): it chooses the spot, a
 * [Traveler] goes there. [MinerWalk] and the sim harness use it: [start] with [Settings], [tick] every client tick, mine
 * once [phase] is [Phase.ARRIVED] and call [requestSpot] when nothing of the goal is left in reach; [pause] lets go while
 * the player moves themselves or ore came into reach ([resume] searches again), [retarget] takes a new goal, [stop]
 * releases everything.
 *
 * - SEARCHING: the [OreIndex] fills around the player, then the traveler surveys the cells within [Settings.searchBlocks] and
 *   [OreSpots] picks the best spot by goal rate (walk cost, not straight distance), both on the planner's thread. Nothing
 *   there: once more with the wide survey; then, with [Settings.farSpots], a trip to the best listed spot of the goal
 *   ([GlaciteSpots]); else [Phase.NO_SPOT] (retried after [NO_SPOT_RETRY_TICKS]). Spots near another player and excluded
 *   spots are skipped, and a spot must see its ore past other players ([PlayerCells]).
 * - TRAVELLING: on a far trip a survey on the way looks every [FAR_SURVEY_TICKS] for ore of the goal that came into the loaded
 *   area; the feet then turn to it and the far trip ends.
 * - A goal the traveler gives up is excluded ([EXCLUDE_TICKS]) and the next one searched. A bad fall or a foreign teleport
 *   sets [failure] (the caller stops).
 *
 * With a [place] the trip goes there instead, whatever ore lies on the way: a run's way back to where it mined.
 *
 * The traveler's events go to [listener], with NO_SPOT and EXCLUDE from here.
 */
internal class OreTrips(
	familyOf: (BlockState) -> String?,
	/** Whether [tick] steps the camera itself; false when the caller (the mining engine) already does every tick. */
	stepsRotation: Boolean = true,
	/** What the answers of [familyOf] depend on besides the block ([OreIndex.place]). */
	private val placeOf: () -> Any? = { null },
	private val log: (String) -> Unit = {},
) {
	enum class Phase { IDLE, SEARCHING, TRAVELLING, ARRIVED, NO_SPOT, PAUSED }

	class Settings(
		/** Goal ore families ([de.xclipsen.ircbridge.HypixelOres.family] names). */
		val families: Set<String>,
		/** Mining ticks per goal ore, including the turn to the next one. */
		val ticksPerOre: Double,
		val reach: Double = OreSpots.DEFAULT_REACH,
		/** Spots this close (blocks) to another player are skipped. */
		val playerRadius: Double = 8.0,
		val searchNodes: Int = 12_000,
		val searchBlocks: Double = 90.0,
		val wideSearchNodes: Int = 60_000,
		val wideSearchBlocks: Double = 400.0,
		/**
		 * Spots (standing cells, also the listed far ones) that may be chosen; null allows all. The Commission Macro
		 * keeps to the Glacite Tunnels, the Auto Miner to its area around the start. Also asked on the planner's thread.
		 */
		val spotAllowed: ((Long) -> Boolean)? = null,
		/**
		 * Ores a spot may count; null counts every goal ore in reach of it. The Commission Macro counts only the Glacite
		 * Tunnels' (ore in front of them never draws a spot to their edge).
		 */
		val oreAllowed: ((Long) -> Boolean)? = null,
		/** No spot in the loaded area: travel to the best listed Glacite Tunnels spot of the goal ([GlaciteSpots]). */
		val farSpots: Boolean = false,
	)

	val traveler = Traveler(stepsRotation, log = log).also { it.listener = { event -> listener?.invoke(event) } }
	var listener: ((Traveler.Event) -> Unit)? = null

	var phase = Phase.IDLE
		private set
	var settings: Settings? = null
		private set
	val index = OreIndex(familyOf)

	/** The chosen spot of the trip; null on a far trip, whose spot is a listed one. */
	var choice: OreSpots.Choice? = null
		private set

	/** The spot travelled to, from the moment it is chosen: the traveler has no trip to it before the feet stand on a walkable cell. */
	private var spot: Long? = null

	/**
	 * Somewhere to go whatever ore there is: the feet cell [cell], from far off as well, or with a [reach] (blocks) the cell
	 * nearest to it, at most so far from it, that a way from here leads to. Is that part of the world loaded, it is searched
	 * without a step, else on the way there.
	 */
	data class Place(val cell: Long, val reach: Double = 0.0)

	/** Where the next trip goes instead of to a spot, until it arrived; the owner sets it before [start] or [resume] and may take it back. */
	var place: Place? = null
		set(value) {
			field = value
			placeFails = 0
		}
	private var placeFails = 0

	/** Why the run must stop: a bad fall, lava, or a teleport after the traveler's own warp that went somewhere else. */
	val failure: Traveler.Failure? get() = traveler.failure?.takeIf { it.isFailsafe }

	private var tick = 0L
	private var wanted: Set<Int> = emptySet()
	private var wide = false
	private var indexWait = 0
	private var surveying = false
	private var nextFarSurvey = 0L
	private var noSpotSince = 0L
	/** Spots left alone, until when. */
	private val excluded = Long2LongOpenHashMap()
	/** Listed spots a far trip reached, until when ([FAR_REVISIT_TICKS]), with the ones [FAR_REST] around them: two mined-out ones never send it to and fro. */
	private val farVisited = Long2LongOpenHashMap()
	private var others: List<DoubleArray> = emptyList()
	private val playerCells = PlayerCells()

	// ── Control ─────────────────────────────────────────────────────────

	fun start(settings: Settings) {
		stop()
		excluded.clear()
		farVisited.clear()
		aim(settings)
		beginSearch("start")
	}

	fun stop() {
		traveler.stop()
		spot = null
		phase = Phase.IDLE
	}

	/**
	 * The player took over (their own movement keys) or the caller mines something else for now: the trip ends; exclusions
	 * stay. [resume] searches again from wherever the player is then.
	 */
	fun pause(reason: String) {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		traveler.pause(reason)
		phase = Phase.PAUSED
	}

	fun resume() {
		if (phase == Phase.PAUSED) beginSearch("resumed")
	}

	/** A new goal (another commission's ore): searches again with [settings], keeping the exclusions. */
	fun retarget(settings: Settings) {
		if (phase == Phase.IDLE) return start(settings)
		traveler.pause("new goal", "new goal")
		aim(settings)
		beginSearch("new goal ${settings.families.sorted()}")
	}

	private fun aim(settings: Settings) {
		this.settings = settings
		wanted = settings.families.map(index::familyId).toSet()
	}

	/** The miner found nothing more of the goal in reach here: this spot is done for a while; find the next. */
	fun requestSpot() {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		spot?.let { exclude(it, DONE_SPOT_TICKS) }
		beginSearch("spot done")
	}

	// ── Tick ────────────────────────────────────────────────────────────

	fun tick(client: Minecraft) {
		if (phase == Phase.IDLE || phase == Phase.PAUSED) return
		val player = client.player ?: return
		val level = client.level ?: return
		tick++
		val searching = phase == Phase.SEARCHING
		index.place = placeOf()
		index.tick(level, Mth.floor(player.x), Mth.floor(player.y), Mth.floor(player.z), tick, if (searching) SEARCH_SCAN_BUDGET else SCAN_BUDGET)
		if (searching && !surveying && indexed(player, level)) survey(client)
		val status = traveler.tick(client)
		when (phase) {
			Phase.SEARCHING -> if (status == Traveler.Status.FAILED) searchFailed()
			Phase.TRAVELLING -> when (status) {
				Traveler.Status.ARRIVED -> {
					phase = Phase.ARRIVED
					if (place != null) place = null else if (choice == null) spot?.let { farVisited.put(it, tick + FAR_REVISIT_TICKS) }
				}
				Traveler.Status.FAILED -> tripFailed()
				else -> if (choice == null && place == null && !surveying && tick >= nextFarSurvey && traveler.phase == Traveler.Phase.WALKING) {
					nextFarSurvey = tick + FAR_SURVEY_TICKS
					survey(client)
				}
			}
			Phase.NO_SPOT -> if (tick - noSpotSince >= NO_SPOT_RETRY_TICKS) beginSearch("retry")
			else -> Unit
		}
	}

	private fun tripFailed() {
		if (failure != null) {
			phase = Phase.PAUSED
			return
		}
		val spot = spot ?: return beginSearch("gave up")
		if (place == null) exclude(spot, EXCLUDE_TICKS) else if (++placeFails >= PLACE_TRIES) return noSpot(traveler.failureText)
		val trip = traveler.trip?.takeIf { it.spot == spot }
		listener?.invoke(Traveler.Event("EXCLUDE", trip, "${short(spot)} ${traveler.failureText}"))
		beginSearch(trip?.outcome ?: "gave up")
	}

	private fun searchFailed() {
		if (failure != null) phase = Phase.PAUSED else noSpot(traveler.failureText)
	}

	// ── Search ──────────────────────────────────────────────────────────

	private fun beginSearch(reason: String) {
		place?.let {
			log("PLACE ${short(it.cell)} ($reason)")
			// The same goal again after it was given up: only a stopped traveler takes it.
			if (traveler.failure != null) traveler.stop()
			return if (it.reach > 0.0 && isLoaded(it.cell)) surveyAround(it) else travel(it.cell, near(it.cell, maxOf(it.reach, PLACE_ARRIVED)), null)
		}
		traveler.hold()
		phase = Phase.SEARCHING
		wide = false
		surveying = false
		indexWait = 0
		log("SEARCH ($reason)")
	}

	private fun isLoaded(cell: Long): Boolean =
		Minecraft.getInstance().level?.let { LoadedChunks.get(it, BlockPos.getX(cell) shr 4, BlockPos.getZ(cell) shr 4) } != null

	/** The index fills first (about a second); never wait longer than that. */
	private fun indexed(player: LocalPlayer, level: ClientLevel): Boolean =
		index.covered(level, Mth.floor(player.x), Mth.floor(player.y), Mth.floor(player.z)) || indexWait++ >= INDEX_WAIT_TICKS

	private fun survey(client: Minecraft) {
		val settings = settings ?: return
		val pick = picker(client.player ?: return, client.level ?: return, settings)
		surveying = true
		var picked: OreSpots.Choice? = null
		traveler.survey(
			if (wide) settings.wideSearchBlocks else settings.searchBlocks, if (wide) settings.wideSearchNodes else settings.searchNodes,
			look = { survey, cells -> picked = pick(survey, cells) },
		) { surveyed(client, it, picked) }
	}

	/** A trip to the walkable cell nearest to [place], if a way leads there: the traveler itself would go looking for one, however far. */
	private fun surveyAround(place: Place) {
		val settings = settings ?: return
		phase = Phase.SEARCHING
		surveying = true
		traveler.survey(settings.wideSearchBlocks, settings.wideSearchNodes) { survey ->
			surveying = false
			if (survey == null || phase != Phase.SEARCHING || this.place != place) return@survey
			val middle = near(place.cell, place.reach)
			var nearest: Long? = null
			var least = place.reach
			survey.forEachSettled { cell, _ ->
				val away = middle.distance(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5)
				if (away <= least) {
					least = away
					nearest = cell
				}
			}
			val cell = nearest ?: return@survey noSpot("no way to ${short(place.cell)} (${survey.settled} cells)")
			travel(cell, TravelGoal.AnyOf(cell), null, survey)
		}
	}

	private fun surveyed(client: Minecraft, survey: WalkSearch?, choice: OreSpots.Choice?) {
		surveying = false
		if (survey == null || place != null) return
		val settings = settings ?: return
		val player = client.player ?: return
		if (choice != null) {
			log(
				"SPOT ${short(choice.cell)} ores=${choice.ores} walk=${Traveler.fmt(choice.walkTicks)}t rate=${Traveler.fmt(choice.rate * 1200)}/min " +
					"evaluated=${choice.evaluated}/${choice.ranked} cells=${survey.settled}${if (wide) " wide" else ""}",
			)
			travel(choice.cell, TravelGoal.AnyOf(choice.cell), choice, survey)
			return
		}
		// Nothing on the way of a far trip yet.
		if (phase == Phase.TRAVELLING) return
		if (!wide) {
			wide = true
			log("SEARCH nothing within ${settings.searchBlocks} blocks (${survey.settled} cells), widening")
			return
		}
		if (settings.farSpots && startFarTrip(player, settings)) return
		noSpot("no ${settings.families.joinToString("/")} in reach of ${survey.settled} cells")
	}

	private fun travel(spot: Long, goal: TravelGoal, choice: OreSpots.Choice?, survey: WalkSearch? = null) {
		traveler.goTo(goal, settings?.families?.sorted()?.joinToString("/") ?: "ore", survey)
		this.spot = spot
		this.choice = choice
		phase = Phase.TRAVELLING
	}

	/**
	 * Nothing of the goal in the loaded area: a trip to the best listed spot of it ([GlaciteSpots.SpotList.best], further than the
	 * ore index reaches, not excluded, not by another player); true when it began.
	 */
	private fun startFarTrip(player: LocalPlayer, settings: Settings): Boolean {
		val pick = GlaciteSpots.list().best(
			settings.families, player.x, player.y, player.z, traveler.ticksPerBlock(), settings.ticksPerOre, FAR_MIN_DISTANCE,
		) { cell ->
			restsFar(cell) || isExcluded(excluded, cell, tick) || nearOther(others, cell, settings.playerRadius) || settings.spotAllowed?.invoke(cell) == false
		} ?: return false
		val spot = pick.spot
		log("FAR SPOT ${short(spot.cell)} ores=${spot.blocks} ${Traveler.fmt(pick.way)} blocks to walk: on the way in legs")
		nextFarSurvey = tick + FAR_SURVEY_TICKS
		travel(spot.cell, near(spot.cell, FAR_ARRIVED), null)
		return true
	}

	private fun restsFar(cell: Long): Boolean = farVisited.long2LongEntrySet().any { it.longValue > tick && BlockPos.of(it.longKey).closerThan(BlockPos.of(cell), FAR_REST) }

	private fun near(cell: Long, radius: Double) = TravelGoal.Near(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5, radius)

	/**
	 * What picks the best spot among the cells a survey settled. It takes what it needs from the game now and then runs on the
	 * planner's thread: tens of thousands of cells are too much for a tick.
	 */
	private fun picker(player: LocalPlayer, level: ClientLevel, settings: Settings): (WalkSearch, WarpCells) -> OreSpots.Choice? {
		lookForPlayers(player, level)
		val indexed = index.ores(level, wanted) { settings.oreAllowed?.invoke(it) != false }
		val players = playerCells.copy()
		val others = others
		val excluded = Long2LongOpenHashMap(excluded)
		val now = tick
		val ticksPerBlock = traveler.ticksPerBlock()
		return { survey, cells ->
			val ores = nearSettled(survey, indexed).filter { exposed(cells, it) }.toLongArray()
			OreSpots.choose(
				OreSpots.Request(
					players.over(cells), survey, ores, settings.ticksPerOre, ticksPerBlock, TRIP_OVERHEAD_TICKS, settings.reach,
					excluded = { cell ->
						isExcluded(excluded, cell, now) || nearOther(others, cell, settings.playerRadius) || settings.spotAllowed?.invoke(cell) == false
					},
				),
			)
		}
	}

	/** The [ores] within reach of the box around the cells [survey] settled. */
	private fun nearSettled(survey: WalkSearch, ores: LongArray): List<Long> {
		var minX = Int.MAX_VALUE
		var minY = Int.MAX_VALUE
		var minZ = Int.MAX_VALUE
		var maxX = Int.MIN_VALUE
		var maxY = Int.MIN_VALUE
		var maxZ = Int.MIN_VALUE
		survey.forEachSettled { cell, _ ->
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			if (x < minX) minX = x
			if (y < minY) minY = y
			if (z < minZ) minZ = z
			if (x > maxX) maxX = x
			if (y > maxY) maxY = y
			if (z > maxZ) maxZ = z
		}
		return ores.filter {
			BlockPos.getX(it) in minX - OreSpots.HORIZONTAL_BOX..maxX + OreSpots.HORIZONTAL_BOX &&
				BlockPos.getY(it) in minY - OreSpots.BELOW_BOX..maxY + OreSpots.ABOVE_BOX &&
				BlockPos.getZ(it) in minZ - OreSpots.HORIZONTAL_BOX..maxZ + OreSpots.HORIZONTAL_BOX
		}
	}

	private fun exposed(cells: WarpCells, pos: Long): Boolean {
		val x = BlockPos.getX(pos)
		val y = BlockPos.getY(pos)
		val z = BlockPos.getZ(pos)
		return WalkCells.passable(cells.flags(x + 1, y, z)) || WalkCells.passable(cells.flags(x - 1, y, z)) ||
			WalkCells.passable(cells.flags(x, y + 1, z)) || WalkCells.passable(cells.flags(x, y - 1, z)) ||
			WalkCells.passable(cells.flags(x, y, z + 1)) || WalkCells.passable(cells.flags(x, y, z - 1))
	}

	private fun lookForPlayers(player: LocalPlayer, level: ClientLevel) {
		val found = level.players().filter { it !== player && !it.isSpectator }
		others = found.map { doubleArrayOf(it.x, it.y, it.z) }
		playerCells.set(found.map { it.boundingBox }, player.boundingBox)
	}

	private fun nearOther(others: List<DoubleArray>, cell: Long, radius: Double): Boolean {
		val x = BlockPos.getX(cell) + 0.5
		val y = BlockPos.getY(cell).toDouble()
		val z = BlockPos.getZ(cell) + 0.5
		return others.any { (it[0] - x) * (it[0] - x) + (it[1] - y) * (it[1] - y) + (it[2] - z) * (it[2] - z) < radius * radius }
	}

	private fun noSpot(reason: String) {
		traveler.pause("no spot")
		phase = Phase.NO_SPOT
		noSpotSince = tick
		log("NO SPOT: $reason")
		listener?.invoke(Traveler.Event("NO_SPOT", traveler.trip, reason))
	}

	private fun exclude(cell: Long, ticks: Long) {
		excluded.put(cell, tick + ticks)
	}

	private fun isExcluded(excluded: Long2LongOpenHashMap, cell: Long, now: Long): Boolean {
		for (dx in -1..1) for (dz in -1..1) {
			if (excluded.get(BlockPos.offset(cell, dx, 0, dz)) > now) return true
		}
		return false
	}

	fun statusLine(): String = "phase=$phase excluded=${excluded.values.count { it > tick }} traveler(${traveler.statusLine()}) index(${index.statusText()})"

	private fun short(cell: Long): String = Traveler.short(cell)

	companion object {
		const val SCAN_BUDGET = 2
		const val SEARCH_SCAN_BUDGET = 12
		const val INDEX_WAIT_TICKS = 30
		const val NO_SPOT_RETRY_TICKS = 100L
		/** Listed spots nearer than this lie in the ore index's reach (4 chunks): the search already judged them. */
		const val FAR_MIN_DISTANCE = 48.0
		/** A far trip is there within this straight distance of its spot; the spot search takes over. */
		const val FAR_ARRIVED = 3.0
		/** A trip to a [place] ends this close to it. */
		const val PLACE_ARRIVED = 1.0
		/** After so many trips to a [place] that were given up there is no way ([Phase.NO_SPOT]). */
		const val PLACE_TRIES = 3
		const val FAR_REVISIT_TICKS = 6_000L
		const val FAR_REST = 10.0
		const val FAR_SURVEY_TICKS = 40L
		const val TRIP_OVERHEAD_TICKS = 20.0

		/** A spot the traveler got stuck on, and one the miner finished, are skipped this long. */
		const val EXCLUDE_TICKS = 2_400L
		const val DONE_SPOT_TICKS = 600L
	}
}
