package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.automation.AutomationDebug
import org.slf4j.LoggerFactory

/**
 * The farm bot's trace for the shared automation: the trip's `TRIP` lines, the planner's `PLAN#<id>` lines (the
 * simulation report reads them), the executor's WALK / AIM / TP / EDGE events, the failsafe's `FAILSAFE` lines and the
 * island trip's `ISLAND` / `HOP` / `TRAVEL` lines go to the log as `[SpotFarm] …` lines, next to the bot's own
 * STATE / TARGET / KILL / STOP lines. It keeps no throttle state, so the lines written only on a change or at most every
 * few ticks (swim-out, autostep, mana wait, a blocked click, a warp waiting for the transfer cooldown) are left out.
 */
internal object SpotFarmTrace : AutomationDebug.Sink {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotfarm")

	override val enabled: Boolean
		get() = true

	override fun write(message: String) {
		LOGGER.info("[SpotFarm] {}", message)
	}

	override fun writeThrottled(key: String, interval: Int, text: String) = Unit

	override fun isDue(key: String, interval: Int): Boolean = false

	override fun isChanged(key: String, value: String): Boolean = false
}
