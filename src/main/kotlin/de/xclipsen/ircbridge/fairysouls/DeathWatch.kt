package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.safety.BotChat

/**
 * Tells a death from a teleport nobody asked for. On SkyBlock both are a jump of the player's; the chat names a death, before the
 * jump or a moment after it. So a jump waits [WAIT_TICKS] for that line before it counts as foreign. A long fall and a bath in lava
 * end in one only later: those ticks do not count, up to [MOST_TICKS] in all. Pure.
 */
internal class DeathWatch {
	enum class Verdict { NOTHING, WAITING, DEATH, FOREIGN }

	private var heardTick = NEVER
	private var jumpTick = NEVER

	/** The last tick that does not count yet: a jump, a fall that goes on, lava. */
	private var restTick = NEVER

	/** What the jump was, for the stop. */
	var reason = ""
		private set

	fun clear() {
		heardTick = NEVER
		jumpTick = NEVER
		restTick = NEVER
		reason = ""
	}

	/** A server chat line; true when it says that the player died. */
	fun onMessage(line: String, tick: Long): Boolean {
		if (!isDeath(line)) return false
		heardTick = tick
		return true
	}

	/** The player is somewhere else and nothing explains it, or falls or burns for good. The first [reason] stays. */
	fun onJump(reason: String, tick: Long) {
		restTick = tick
		if (jumpTick != NEVER) return
		jumpTick = tick
		this.reason = reason
	}

	/** Once a tick; [isDying]: still in the air or in lava. A [Verdict.DEATH] or [Verdict.FOREIGN] comes once. */
	fun check(tick: Long, isDying: Boolean = false): Verdict {
		if (heardTick != NEVER) return Verdict.DEATH.also { clear() }
		if (jumpTick == NEVER) return Verdict.NOTHING
		if (isDying) restTick = tick
		if (tick - restTick < WAIT_TICKS && tick - jumpTick < MOST_TICKS) return Verdict.WAITING
		return Verdict.FOREIGN.also { jumpTick = NEVER }
	}

	companion object {
		private const val NEVER = Long.MIN_VALUE
		const val WAIT_TICKS = 20L

		/** The deepest fall into the void takes about five seconds. */
		const val MOST_TICKS = 300L

		/** "☠ You were killed by Zombie." and the like; other players' lines name them instead. */
		internal fun isDeath(line: String): Boolean = BotChat.plain(line).startsWith("☠ You ")
	}
}
