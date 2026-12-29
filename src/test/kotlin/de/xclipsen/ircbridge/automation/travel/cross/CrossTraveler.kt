package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkPath
import de.xclipsen.ircbridge.automation.travel.WarpWorld
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos

/** The shared [Traveler] for [profile], whose `/warp`s go to [scrolls] and which is there within [reach]; [event] gets what it reports, [log] its lines. */
internal fun newWalker(client: Minecraft, profile: CrossProfile, reach: Double, scrolls: WarpWorld, event: (String, String) -> Unit, log: (String) -> Unit): CrossWalker =
	CrossTraveler(profile, reach, scrolls, event, log)

internal class CrossTraveler(profile: CrossProfile, private val reach: Double, scrolls: WarpWorld, event: (String, String) -> Unit, log: (String) -> Unit) : CrossWalker {
	val traveler = Traveler(scrolls = scrolls, log = log).also {
		it.listener = { found -> event(found.kind, found.detail) }
		it.options = TravelOptions(warps = !profile.foot, scrolls = profile.scrolls, warpWays = WARP_WAYS)
	}

	override fun goTo(client: Minecraft, goal: BlockPos) = traveler.goTo(near(goal, reach), "the goal")

	override fun tick(client: Minecraft) {
		traveler.tick(client)
	}

	override fun onFrame(player: LocalPlayer) = traveler.onFrame(player)
	override fun onMessage(text: String) = traveler.onMessage(text)

	override fun stop() {
		traveler.stop()
		HumanRotation.clear()
	}

	override val outcome: String?
		get() = when (traveler.status) {
			Traveler.Status.ARRIVED -> "arrived"
			Traveler.Status.FAILED -> "${traveler.failure?.name?.lowercase()}: ${traveler.failureText}"
			else -> null
		}

	override val phase: String get() = traveler.phase.name
	override val path: WalkPath? get() = traveler.trip?.path
	override val clickTick: Long get() = traveler.lastWarpClickTick

	companion object {
		/** As in the simulation: a listed goal may lie a block or two off a cell the feet can stand on. */
		const val GOAL_REACHED = 3.0
		/** Etherwarps where no way on foot leads to the goal (`-Dcross.warpWays=1`). */
		private val WARP_WAYS = Integer.getInteger("cross.warpWays", 0) > 0

		fun near(goal: BlockPos, reach: Double = GOAL_REACHED): TravelGoal = TravelGoal.Near(goal.x + 0.5, goal.y.toDouble(), goal.z + 0.5, reach)
	}
}
