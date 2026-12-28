package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.autominer.AutoMinerDebug

/**
 * Whether a ready Pickobulus goes now or is held for a better spot ([PickobulusPolicy]), for a driver that walks from ore to
 * ore: a throw is worth the mining ticks it saves on the plan's ore. Asked by [de.xclipsen.ircbridge.autominer.MinerDriver.throwHoldMs].
 */
internal class OreThrows {
	private val policy = PickobulusPolicy.State()
	/** The value of the throw let go, for the policy's average once it is used. */
	private var value = Double.NaN
	val average: Double get() = policy.average

	fun reset() {
		policy.reset()
		forgetThrow()
	}

	/** The next throw is not judged here: it does not count for the average. */
	fun forgetThrow() {
		value = Double.NaN
	}

	/** 0 to throw now at [targetBlocks] ores of [families], else how long to hold it back. */
	fun holdMs(targetBlocks: Int, families: Set<String>, nowMs: Long, readySeenMs: Long, cooldownMs: Long): Long {
		forgetThrow()
		val worth = targetBlocks * (families.map(MinerWalk::oreTicks).average().takeUnless { it.isNaN() } ?: 0.0)
		val readyTicks = if (readySeenMs == 0L) 0 else ((nowMs - readySeenMs) / MS_PER_TICK).toInt()
		val decision = PickobulusPolicy.decide(worth, readyTicks, cooldownMs / MS_PER_TICK, policy)
		AutoMinerDebug.sink.writeThrottled(
			"pickobulus-policy", LOG_TICKS,
			"PICKOBULUS policy $decision value=${AutomationDebug.d2(worth)}t blocks=$targetBlocks ready=${readyTicks}t " +
				"average=${AutomationDebug.d2(policy.average)} cooldown=${cooldownMs / 1000}s",
		)
		if (decision != PickobulusPolicy.Decision.THROW) return RECHECK_MS
		value = worth
		return 0L
	}

	fun onUsed() {
		if (!value.isNaN()) policy.observeThrow(value)
	}

	private companion object {
		const val MS_PER_TICK = 50.0
		/** A throw held back is looked at again after this long. */
		const val RECHECK_MS = 1_000L
		const val LOG_TICKS = 20
	}
}
