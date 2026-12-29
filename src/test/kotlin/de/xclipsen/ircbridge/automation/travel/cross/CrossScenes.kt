package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.fairysouls.SOUL_TRIPS
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.io.File
import java.util.function.Function
import kotlin.math.sqrt

/**
 * What no trip of the lists brings about, played by the real traveler inside a [CrossLoader] ([CrossWalkTest] makes the islands).
 * The job is `scene` and `folder` parted by a tab, the answer how it ended (`ARRIVED` or the failure), the reason, the feet's distance to the goal, the events and the height of the feet.
 */
class CrossScenes : Function<String, String> {
	init {
		BlockWorld.boot()
		CrossMemory.forget()
	}

	override fun apply(job: String): String {
		val (scene, folder) = job.split('\t')
		val terrain = CrossTerrain(File(folder), "test")
		return when (scene) {
			"turn" -> play(terrain, "p1w", BlockPos(8, FLOOR, 10), BlockPos(120, FLOOR, 10), BlockPos(90, FLOOR, 55)) { _, traveler, goal ->
				if (traveler.lastWarpClickTick >= 0) survey(traveler, goal) else false
			}
			"border" -> play(terrain, "p1", BlockPos(66, FLOOR, 3), BlockPos(66, FLOOR, 23), BlockPos(66, FLOOR, 23), view = 4, known = true) { walk, traveler, _ ->
				(traveler.phase == Traveler.Phase.WALKING && walk.player.x < 60.0).also { if (it) jumpHigher(walk) }
			}
			"leg" -> play(terrain, "p1", BlockPos(8, FLOOR, 3), BlockPos(168, FLOOR, 3), BlockPos(168, FLOOR, 3), view = 4) { walk, _, _ ->
				(walk.player.x > 57.7).also { if (it) jumpHigher(walk) }
			}
			// How far from the start it gives up.
			"closed" -> play(terrain, "p1", BlockPos(60, FLOOR, 3), BlockPos(82, FLOOR, 22), BlockPos(60, FLOOR, 3), view = 4) { _, _, _ -> true }
			"shut off" -> play(terrain, "p1", BlockPos(60, FLOOR, 3), BlockPos(82, FLOOR, 38), BlockPos(60, FLOOR, 3), view = 4) { _, _, _ -> true }
			"leaps" -> play(terrain, "p1", BlockPos(8, FLOOR, 10), BlockPos(100, FLOOR + 3, 10), BlockPos(100, FLOOR + 3, 10)) { _, _, _ -> true }
			"leap down" -> play(terrain, "p1", BlockPos(8, FLOOR + 6, 10), BlockPos(100, FLOOR + 4, 10), BlockPos(100, FLOOR + 4, 10)) { _, _, _ -> true }
			// While the feet are on the ladder: other jumps, then a new goal.
			"climb" -> play(terrain, "p1", BlockPos(8, FLOOR, 10), BlockPos(100, FLOOR + 9, 10), BlockPos(60, FLOOR + 9, 40)) { walk, traveler, goal ->
				if (traveler.phase != Traveler.Phase.MOVING || walk.player.y < FLOOR + 1.5) return@play false
				jumpHigher(walk)
				survey(traveler, goal)
			}
			// Up a ladder by transmission; the mana is gone once the first one landed, or every answer late. From straight in front of it
			// it is a matter of a few ticks on the way whether a second one is worth it.
			"ladder", "ladder without mana", "ladder late" -> play(terrain, "p1w", BlockPos(8, FLOOR, 22), BlockPos(100, FLOOR, 10), BlockPos(100, FLOOR, 10)) { walk, traveler, _ ->
				if (scene == "ladder late") walk.late = 3
				if (scene == "ladder without mana" && traveler.phase == Traveler.Phase.MOVING && walk.player.y > FLOOR + 4.0) walk.mana = 0
				false
			}
			"shaft" -> play(terrain, "p1w", BlockPos(60, FLOOR + 16, 10), BlockPos(8, FLOOR, 10), BlockPos(8, FLOOR, 10)) { _, _, _ -> true }
			"lava", "lava again" -> {
				var next = 40.0
				play(terrain, "p1", BlockPos(8, FLOOR, 30), BlockPos(100, FLOOR, 30), BlockPos(100, FLOOR, 30)) { walk, _, _ ->
					if (walk.player.x > next) {
						walk.push(0.0, 0.36, 0.6)
						next = if (scene == "lava") Double.MAX_VALUE else next + 20.0
					}
					false
				}
			}
			"lava without wand" -> play(terrain, "p1", BlockPos(8, FLOOR, 30), BlockPos(100, FLOOR, 30), BlockPos(100, FLOOR, 30)) { walk, _, _ ->
				(walk.player.x > 40.0).also {
					if (it) {
						for (slot in 0 until 9) walk.player.inventory.setItem(slot, ItemStack.EMPTY)
						walk.push(0.0, 0.36, 0.6)
					}
				}
			}
			// Falling beside or right under a path too far above for the AOTV, which has no etherwarp.
			"lava ravine", "under the path" -> play(terrain, "p1", BlockPos(8, FLOOR + 16, 30), BlockPos(100, FLOOR + 16, 30), BlockPos(100, FLOOR + 16, 30)) { walk, _, _ ->
				(walk.player.x > 40.0).also {
					if (it) {
						for (slot in 0 until 9) walk.player.inventory.getItem(slot).let { item -> CustomData.update(DataComponents.CUSTOM_DATA, item) { data -> data.remove("ethermerge") } }
						if (scene == "lava ravine") walk.place(walk.player.x, FLOOR + 8.0, 40.5) else walk.place(walk.player.x, FLOOR + 5.0, 30.5)
					}
				}
			}
			// Down a wall onto a lane along its foot, lava right beside it.
			"lava below" -> play(terrain, "p1", BlockPos(8, FLOOR + 14, 10), BlockPos(41, FLOOR, 58), BlockPos(41, FLOOR, 58)) { _, _, _ -> true }
			// The middle of the body falls beside the rim, over the water, without the boots that make it harmless.
			"rim" -> play(terrain, "p1", BlockPos(20, FLOOR, 6), BlockPos(20, FLOOR, 58), BlockPos(20, FLOOR, 58)) { walk, traveler, _ ->
				(walk.player.z > 20.0).also { if (it) {
					walk.player.base(Attributes.SAFE_FALL_DISTANCE, 3.0)
					walk.place(21.2, FLOOR + 17.0, walk.player.z)
					traveler.hold()
				} }
			}
			// At the closed end under the pier, with the trip on hold for a moment or before it began.
			"lid" -> play(terrain, "p1", BlockPos(4, FLOOR, 32), BlockPos(100, FLOOR, 32), BlockPos(100, FLOOR, 32)) { walk, traveler, goal ->
				(walk.player.x > 6.0).also { if (it) {
					walk.place(26.5, FLOOR - 3.0, 32.5)
					traveler.hold()
					traveler.goTo(CrossTraveler.near(goal), "the goal")
				} }
			}
			"diver" -> play(terrain, "p1", BlockPos(4, FLOOR, 32), BlockPos(100, FLOOR, 32), BlockPos(100, FLOOR, 32)) { walk, traveler, goal ->
				(walk.player.x > 6.0).also { if (it) {
					walk.place(26.5, FLOOR - 3.0, 32.5)
					traveler.hold()
					survey(traveler, goal)
				} }
			}
			// Something holds the feet up on the way: until the `/warp` out of it, or there every time.
			"held", "held again" -> play(terrain, "p1s", BlockPos(-10, 70, -80), BlockPos(70, 70, -80), BlockPos(70, 70, -80), island = IslandType.HUB) { walk, traveler, _ ->
				if (walk.player.x > 40.0) walk.place(40.0, 70.0, walk.player.z)
				scene == "held" && (traveler.trip?.scrolls ?: 0) > 0
			}
			// In the middle of a lake of lava without a wand, too far to swim: once, or again after the `/warp` out of it.
			"lake", "lake again" -> {
				var falls = 0
				play(terrain, "p1s", BlockPos(0, 70, -45), BlockPos(40, 70, -45), BlockPos(40, 70, -45), island = IslandType.HUB) { walk, traveler, _ ->
					if (falls == traveler.trip?.scrolls && traveler.phase == Traveler.Phase.WALKING && walk.player.x > 20.0) {
						falls++
						for (slot in 0 until 9) walk.player.inventory.setItem(slot, ItemStack.EMPTY)
						walk.place(76.0, 69.0, -76.0)
					}
					scene == "lake" && falls == 1
				}
			}
			// Eight blocks down in the middle of a lake for a minute, then out again on the far side; with warps too.
			"seabed", "seabed with warps" -> play(
				terrain, if (scene == "seabed") "p1" else "p1w", BlockPos(4, SHORE, 32), BlockPos(26, SHORE - 8, 32), BlockPos(100, SHORE, 32), stay = 1200,
			) { _, _, _ -> true }
			// Pushed four blocks away down there.
			"seabed pushed" -> play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(26, SHORE - 8, 32), BlockPos(26, SHORE - 8, 32), stay = 400) { walk, traveler, _ ->
				(traveler.status == Traveler.Status.ARRIVED).also { if (it) walk.place(30.5, SHORE - 8.0, 32.5) }
			}
			// Pushed under a ledge beside the cell on its way down, with open water behind it as near as the cell.
			"seabed ledge" -> play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(26, SHORE - 8, 32), BlockPos(26, SHORE - 8, 32), stay = 100) { walk, traveler, _ ->
				(traveler.phase == Traveler.Phase.DIVING && walk.player.y < SHORE - 3.0).also { if (it) walk.place(27.5, SHORE - 3.0, 32.5) }
			}
			// Arrived on the shore it is carried off to the bottom, where nobody presses a key.
			"seabed drifted" -> play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(9, SHORE, 32), BlockPos(9, SHORE, 32), stay = 600) { walk, traveler, _ ->
				(traveler.status == Traveler.Status.ARRIVED).also { if (it) walk.place(26.5, SHORE - 8.0, 32.5) }
			}
			// Four blocks down under a lake's ice, beside the only hole in it.
			"ice", "ice ahead", "ice aside" -> play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(100, SHORE, 32), BlockPos(100, SHORE, 32)) { walk, _, _ ->
				(walk.player.x > 22.0).also { if (it) walk.place(if (scene == "ice") 23.7 else 25.3, SHORE - 4.0, if (scene == "ice aside") 33.2 else 32.5) }
			}
			// Thrown to the bottom of a closed well, from which no way leads to the goal, with all of its air and with too little to come up.
			"well", "well without air" -> play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(100, SHORE, 32), BlockPos(100, SHORE, 32)) { walk, traveler, _ ->
				(walk.player.x > 6.0).also { if (it) {
					walk.place(26.5, SHORE - 9.0, 32.5, air = if (scene == "well") 300 else 100)
					traveler.hold()
					traveler.goTo(CrossTraveler.near(BlockPos(100, SHORE, 32)), "the goal")
				} }
			}
			// A module ends its run down there by itself; later the player presses a key of their own.
			"module ends" -> {
				var ends = Long.MAX_VALUE
				play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(100, SHORE, 32), BlockPos(100, SHORE, 32)) { walk, traveler, _ ->
					val client = Minecraft.getInstance()
					val ticks = HotbarSwapGuard.currentTick() - ends
					if (ends == Long.MAX_VALUE && walk.player.x > 6.0) {
						walk.place(26.5, SHORE - 7.0, 32.5)
						ends = HotbarSwapGuard.currentTick() + 1
					} else if (ticks == 0L) {
						traveler.stop()
						AutomationInput.deactivate()
						StayAfloat.begin()
					}
					(client.options.keyUp as CrossKey).held = ticks == 1100L
					StayAfloat.onTick(client)
					if (ticks == 1099L || ticks == 1100L) traveler.listener?.invoke(Traveler.Event("KEYS", null, "${WalkKeys.active} at ${walk.player.y}"))
					false
				}
			}
			// Through a pool that hangs in the air and off its open side.
			"pool" -> play(terrain, "p1", BlockPos(8, FLOOR + 10, 30), BlockPos(100, FLOOR, 8), BlockPos(100, FLOOR, 8)) { _, _, _ -> true }
			"channel" -> play(terrain, "p1", BlockPos(4, SHORE, 32), BlockPos(168, SHORE, 32), BlockPos(168, SHORE, 32)) { _, _, _ -> true }
			// Up a ledge in the Rift: with the mana for it, with some to keep, or with the mana gone before the feet are there.
			"leech", "leech with a reserve", "leech without mana" -> play(terrain, "riftw", BlockPos(30, FLOOR, 10), BlockPos(60, FLOOR + 3, 10), BlockPos(60, FLOOR + 3, 10), island = IslandType.THE_RIFT) { walk, traveler, _ ->
				if (scene == "leech with a reserve") traveler.options = TravelOptions(manaReserve = 50)
				if (scene == "leech without mana" && walk.player.x > 32.0) walk.mana = 0
				false
			}
			// Where no way on foot leads to: up a tower (with the mana gone as well), over a pillar in a gap too wide for one warp, and out of a
			// room to a goal that is not loaded yet.
			"tower", "tower without mana", "tower with a soul" -> play(terrain, "p1w", BlockPos(8, FLOOR, 32), BlockPos(100, FLOOR + 12, 32), BlockPos(100, FLOOR + 12, 32)) { walk, traveler, _ ->
				traveler.options = if (scene == "tower with a soul") SOUL_TRIPS else TravelOptions(warpWays = true)
				if (scene == "tower without mana") walk.mana = 0
				true
			}
			"gap" -> play(terrain, "p1w", BlockPos(8, FLOOR, 32), BlockPos(168, FLOOR, 32), BlockPos(168, FLOOR, 32)) { _, traveler, _ ->
				traveler.options = TravelOptions(warpWays = true)
				true
			}
			"room" -> play(terrain, "p1w", BlockPos(12, FLOOR, 32), BlockPos(168, FLOOR, 32), BlockPos(168, FLOOR, 32), view = 4) { _, traveler, _ ->
				traveler.options = TravelOptions(warpWays = true)
				true
			}
			// The window shows only from the other end of the room: a next leg is due before the feet are there.
			"long room" -> play(terrain, "p1w", BlockPos(107, FLOOR, 32), BlockPos(168, FLOOR, 32), BlockPos(168, FLOOR, 32), view = 2) { _, traveler, _ ->
				traveler.options = TravelOptions(warpWays = true)
				true
			}
			// The feet get nowhere until the traveler warps them out, which it does standing.
			"stuck" -> play(terrain, "p1w", BlockPos(8, FLOOR, 10), BlockPos(16, FLOOR, 10), BlockPos(16, FLOOR, 10)) { walk, traveler, _ ->
				(traveler.phase == Traveler.Phase.WARPING).also { if (!it) walk.place(8.5, FLOOR.toDouble(), 10.5) }
			}
			else -> error("no scene $scene")
		}
	}

	/**
	 * On the way from [start] to [first] (with [known] a survey finds it, as for a module) [act] does its part once it is true; the trip
	 * should end at [last], which is a goal of its own after so many ticks to [stay] at the first one.
	 */
	private fun play(
		terrain: CrossTerrain, profile: String, start: BlockPos, first: BlockPos, last: BlockPos, view: Int = CrossWalk.VIEW, known: Boolean = false, stay: Int = 0, island: IslandType = IslandType.NONE,
		act: (CrossWalk, Traveler, BlockPos) -> Boolean,
	): String {
		val walk = CrossWalk(terrain, "overworld", island, CrossProfile.of(profile), emptyList(), 1L, view)
		val events = ArrayList<String>()
		var asked = !known
		var acted = false
		var isShutOff = false
		var isShutIn = false
		walk.onTick = {
			val traveler = (walk.walker as CrossTraveler).traveler
			traveler.listener = { events += "${it.kind} ${if (it.detail == "end") it.trip?.outcome else it.detail}" }
			// Gone once it is stopped.
			if (traveler.status == Traveler.Status.FAILED) {
				isShutOff = traveler.isShutOff
				isShutIn = traveler.isShutIn
			}
			if (!asked) asked = survey(traveler, first) else if (!acted) acted = act(walk, traveler, last)
		}
		walk.run(start, if (stay > 0) listOf(first, last) else listOf(first), stay) { 1200 }
		walk.track.events.filter { it.kind == "DROWNS" }.forEach { events += "${it.kind} ${it.detail}" }
		val traveler = (walk.walker as CrossTraveler).traveler
		val feet = if (stay > 0 && first == last) walk.track.ticks.last() else walk.track.ticks[walk.track.legs.last().to - 1]
		val off = sqrt((feet.x - last.x - 0.5).let { it * it } + (feet.z - last.z - 0.5).let { it * it })
		return listOf(walk.track.legs.last().outcome.uppercase().substringBefore(':'), traveler.failureText, off, events, feet.y, isShutOff, isShutIn).joinToString("\t")
	}

	private fun survey(traveler: Traveler, goal: BlockPos): Boolean {
		traveler.survey(600.0) { traveler.goTo(TravelGoal.AnyOf(goal.asLong()), "the goal", checkNotNull(it)) }
		return true
	}

	/** A little more jump: the attributes allow other moves, so the way is planned again. */
	private fun jumpHigher(walk: CrossWalk) = walk.player.base(Attributes.JUMP_STRENGTH, 0.5)

	private companion object {
		const val FLOOR = 64
		const val SHORE = 70
	}
}
