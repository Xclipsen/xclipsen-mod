package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.safety.BotChat

/**
 * Tells a death from a teleport nobody asked for. On SkyBlock both are a jump of the player's; the chat names a death, before the
 * jump or a moment after it. So a jump waits [WAIT_TICKS] for that line before it counts as foreign. Pure.
 */
internal class DeathWatch {
	enum class Verdict { NOTHING, WAITING, DEATH, FOREIGN }

	private var heardTick = NEVER
	private var jumpTick = NEVER

	/** What the jump was, for the stop. */
	var reason = ""
		private set

	fun clear() {
		heardTick = NEVER
		jumpTick = NEVER
		reason = ""
	}

	/** A server chat line; true when it says that the player died. */
	fun onMessage(line: String, tick: Long): Boolean {
		if (!isDeath(line)) return false
		heardTick = tick
		return true
	}

	/** The player is somewhere else and nothing explains it. */
	fun onJump(reason: String, tick: Long) {
		if (jumpTick != NEVER) return
		jumpTick = tick
		this.reason = reason
	}

	/** Once a tick; a [Verdict.DEATH] or [Verdict.FOREIGN] comes once. */
	fun check(tick: Long): Verdict = when {
		heardTick != NEVER -> Verdict.DEATH.also { clear() }
		jumpTick == NEVER -> Verdict.NOTHING
		tick - jumpTick < WAIT_TICKS -> Verdict.WAITING
		else -> Verdict.FOREIGN.also { jumpTick = NEVER }
	}

	companion object {
		private const val NEVER = Long.MIN_VALUE
		const val WAIT_TICKS = 20L

		/** "☠ You were killed by Zombie." and the like; other players' lines name them instead. */
		internal fun isDeath(line: String): Boolean = BotChat.plain(line).startsWith("☠ You ")
	}
}
