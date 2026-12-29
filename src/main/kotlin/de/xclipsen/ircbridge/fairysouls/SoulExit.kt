package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.ClientWarpWorld
import de.xclipsen.ircbridge.automation.travel.Warp
import de.xclipsen.ircbridge.automation.travel.WarpChoice
import de.xclipsen.ircbridge.automation.travel.WarpCommand
import de.xclipsen.ircbridge.automation.travel.WarpFlight
import de.xclipsen.ircbridge.automation.travel.WarpLimits
import de.xclipsen.ircbridge.automation.travel.WarpMemory
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import de.xclipsen.ircbridge.automation.travel.WarpReply
import de.xclipsen.ircbridge.automation.travel.WarpView
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import de.xclipsen.ircbridge.automation.travel.WarpWorld
import de.xclipsen.ircbridge.automation.travel.Warps
import java.util.Random

/**
 * The `/warp` of the island that gets the bot out of a place no way leads on from: the one with the shortest guessed way
 * from its landing to a soul, one not taken before if there is one, and never one that lands in the same place or the same
 * closed part of the island. [WarpCommand] sends it and reads the answers, [WarpFlight] sees the arrival. The shared
 * [WarpLimits] are waited for; a fight, or a mob next to the player, holds it back for [HELD_TICKS] at most. One per bot, ticked
 * while it runs. Client thread.
 */
internal class SoulExit(
	private val world: WarpWorld = ClientWarpWorld,
	private val memory: WarpMemory = WarpWatch.memory,
	private val limits: WarpLimits = WarpWatch.limits,
	private val random: Random = Random(),
	private val log: (String) -> Unit = {},
) {
	/** How the last one stands, also after its end. */
	var state = SoulBody.Exit.OUT
		private set

	/** Why it is [SoulBody.Exit.FAILED]. */
	var problem = ""
		private set
	val isActive: Boolean get() = state == SoulBody.Exit.RUNNING

	private var goals: List<WarpPlace> = emptyList()
	private var warp: Warp? = null
	private var flight: WarpFlight? = null

	/** Until then a teleport or a world change is this warp's. */
	private var moveUntilMs = WarpLimits.NEVER

	/** Ticks something else than the limits held the command back. */
	private var held = 0

	/** Ticks left of the drawn pause before the command. */
	private var pause = 0
	private val taken = HashSet<String>()
	private val command = WarpCommand(WarpCommand.Rules.MODULE, world, { now, _ -> gate(now) }, log)

	/** From the command to the arrival, also when it was given up and may still come: the failsafes keep off the move. */
	fun expectsMove(now: Long): Boolean = now < moveUntilMs

	/** A new run. */
	fun reset() {
		cancel()
		taken.clear()
		moveUntilMs = WarpLimits.NEVER
	}

	/** Sets out; [goals]: where the bot wants to go from there. */
	fun begin(goals: List<WarpPlace>, now: Long) {
		this.goals = goals
		held = 0
		problem = ""
		state = SoulBody.Exit.RUNNING
		choose(now)
	}

	/** Nothing more is sent. */
	fun cancel() {
		if (isActive) state = SoulBody.Exit.OUT
	}

	/** Once per client tick, also while no world is loaded. */
	fun tick(now: Long): SoulBody.Exit {
		if (!isActive) return state
		val view = world.view()
		if (flight?.tick(view) == WarpFlight.State.LOST) return fail("the /warp led to another island")
		val sends = command.sends
		val result = command.tick(now)
		if (command.sends > sends) {
			moveUntilMs = now + UNANSWERED_MS
			val warp = warp
			if (flight == null && warp != null && view != null) flight = WarpFlight(warp, memory.landing(warp), view)
		}
		return when (result) {
			WarpCommand.Result.Running -> if (command.isSent) state else waiting(now)
			WarpCommand.Result.Arrived -> arrived(now)
			is WarpCommand.Result.Failed -> turnedDown(result, now)
		}
	}

	/** A chat line, not the action bar. */
	fun onMessage(text: String, now: Long) {
		if (!isActive) return
		val sends = command.sends
		command.onMessage(text, now)
		when (WarpReply.of(text)) {
			WarpReply.Accepted -> if (expectsMove(now)) {
				flight?.accepted = true
				moveUntilMs = now + MOVE_MS
				limits.onTripWarp(now)
			}
			// Turned down: no teleport comes.
			is WarpReply.Cooldown -> if (sends > 0 && command.sends == 0) {
				moveUntilMs = now
				flight = null
			}
			WarpReply.Locked, WarpReply.Unknown -> if (sends > 0) moveUntilMs = now
			else -> Unit
		}
	}

	private fun choose(now: Long) {
		val best = world.view()?.let { best(it, now) }
		log("WAY OUT ${best?.let { "/warp ${it.id}" } ?: "none"}")
		if (best == null) {
			state = SoulBody.Exit.NO_WARP
			return
		}
		warp = best
		taken += best.id
		flight = null
		pause = PAUSE_TICKS.first + random.nextInt(PAUSE_TICKS.last - PAUSE_TICKS.first + 1)
		command.begin(best.id, best.id, now) { flight?.state == WarpFlight.State.READY }
	}

	private fun best(view: WarpView, now: Long): Warp? {
		val closed = Warps.pocket(view.island, view.x, view.y, view.z)
		return memory.usable(view.island, now).mapNotNull { warp ->
			val at = memory.landing(warp)?.takeIf { it.distance(view.x, view.y, view.z) > SAME_PLACE } ?: return@mapNotNull null
			if (closed != null && Warps.pocket(view.island, at.x, at.y, at.z) === closed) return@mapNotNull null
			val way = goals.minOfOrNull { WarpChoice.guess(view.island, at, it, ticksPerBlock = 1.0) } ?: return@mapNotNull null
			if (way.isFinite()) warp to way else null
		}.minWithOrNull(compareBy({ it.first.id in taken }, { it.second }))?.first
	}

	private fun gate(now: Long): String? {
		if (world.view()?.islandKnown != true) return "the island to show"
		return limits.blocker(now, WarpLimits.Kind.STUCK, situation = world::situation) ?: if (pause-- > 0) "a short pause" else null
	}

	/** Nothing is out: the limits may take their time, what the player is in only so much. */
	private fun waiting(now: Long): SoulBody.Exit {
		val left = limits.waitMs(now, WarpLimits.Kind.STUCK)
		return when {
			left > LONGEST_MS -> fail("too many /warps in the last hour")
			left == 0L && ++held > HELD_TICKS -> fail("no /warp for ${HELD_TICKS / 20} s because of ${command.waitingFor}")
			else -> state
		}
	}

	private fun arrived(now: Long): SoulBody.Exit {
		log("WAY OUT arrived by /warp ${warp?.id}")
		// Also without a "Warping..." line, which another mod may hide.
		limits.onTripWarp(now)
		limits.onStuckWarp(now)
		moveUntilMs = now
		state = SoulBody.Exit.OUT
		return state
	}

	private fun turnedDown(result: WarpCommand.Result.Failed, now: Long): SoulBody.Exit {
		val warp = warp ?: return fail(result.reason)
		when (result.cause) {
			WarpCommand.Cause.LOCKED -> memory.lock(warp, now)
			WarpCommand.Cause.UNKNOWN -> memory.switchOff(warp)
			else -> {
				limits.pause(now)
				return fail(result.reason)
			}
		}
		log("WAY OUT ${result.reason}")
		choose(now)
		return state
	}

	private fun fail(reason: String): SoulBody.Exit {
		log("WAY OUT failed: $reason")
		problem = reason
		state = SoulBody.Exit.FAILED
		return state
	}

	fun statusLine(): String = "state=${state.name.lowercase()}, taken=$taken, ${command.statusLine()}${if (problem.isEmpty()) "" else ", problem=$problem"}"

	companion object {
		/** Blocks around the feet: a warp that lands there leads nowhere. */
		private const val SAME_PLACE = 24.0

		/** The limits last longer than this only with the hour's warps used up. */
		private const val LONGEST_MS = WarpLimits.FEW_MS
		const val HELD_TICKS = 1_200
		private val PAUSE_TICKS = 6..18

		/** A teleport may follow a command Hypixel did not answer for this long. */
		private const val UNANSWERED_MS = 10_000L

		/** From "Warping..." to standing there. */
		private const val MOVE_MS = 20_000L
	}
}
