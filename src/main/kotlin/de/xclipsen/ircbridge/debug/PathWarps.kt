package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.travel.ClientWarpWorld
import de.xclipsen.ircbridge.automation.travel.Warp
import de.xclipsen.ircbridge.automation.travel.WarpLimits
import de.xclipsen.ircbridge.automation.travel.WarpMemory
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import de.xclipsen.ircbridge.automation.travel.Warps
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * `/xclipsen dev path warps`: every `/warp` destination with its landing, view, time, lobby and locked state, the island
 * the player is on last, then what holds a warp back right now and the last trip's choice with its numbers. Sends nothing.
 */
internal object PathWarps {
	fun show(source: FabricClientCommandSource): Int {
		val now = System.currentTimeMillis()
		val here = LocationTracker.currentIsland
		val memory = WarpWatch.memory
		for ((island, warps) in Warps.all.groupBy { it.island }.entries.sortedBy { it.key == here }) {
			val usable = memory.usable(island, now)
			source.sendFeedback(Component.literal(WaypointFeature.islandDisplayName(island)).withStyle(ChatFormatting.AQUA))
			for (warp in warps) {
				source.sendFeedback(Component.literal("  ${line(warp, memory, now)}").withStyle(if (warp in usable) ChatFormatting.WHITE else ChatFormatting.GRAY))
			}
		}
		val limits = WarpWatch.limits
		val blocker = limits.blocker(now, WarpLimits.Kind.TRIP, situation = ClientWarpWorld::situation)
		source.sendFeedback(
			Component.literal(
				"A warp now: ${blocker?.let { "no, $it" } ?: "yes"} (sent in 5 min: ${limits.sentWithin(now, WarpLimits.FEW_MS)}/${WarpLimits.PER_FEW}, " +
					"in an hour: ${limits.sentWithin(now, WarpLimits.HOUR_MS)}/${WarpLimits.PER_HOUR})",
			).withStyle(ChatFormatting.WHITE),
		)
		source.sendFeedback(Component.literal("Last choice: ${WarpWatch.lastDecision.ifEmpty { "none yet" }}").withStyle(ChatFormatting.WHITE))
		return 1
	}

	/** One destination: "forge (0.50,149.00,-67.50) list, 50t assumed, lobby unknown, needs scroll". */
	internal fun line(warp: Warp, memory: WarpMemory, now: Long): String {
		val learned = memory.learnedOf(warp)
		val trusted = learned != null && learned.arrivals >= WarpMemory.TRUSTED_ARRIVALS
		val parts = ArrayList<String>()
		parts += memory.landing(warp)?.let { "${AutomationDebug.xyz(it.x, it.y, it.z)} ${if (trusted) "seen ${learned!!.arrivals}x" else "list"}" } ?: "no fixed landing"
		if (learned != null) {
			if (!trusted) parts += "seen once at ${AutomationDebug.xyz(learned.x, learned.y, learned.z)}"
			parts += String.format(Locale.ROOT, "view %.0f/%.0f", learned.yaw, learned.pitch)
		}
		val times = learned?.ticks.orEmpty()
		parts += "${memory.warpTicks(warp).toInt()}t" + if (times.isEmpty()) " assumed" else " (measured ${times.joinToString("/")})"
		parts += "lobby ${learned?.lobby.orEmpty().ifEmpty { "unknown" }}"
		parts += when {
			!warp.usable -> "never taken"
			memory.isLocked(warp, now) -> "locked"
			memory.isOff(warp) -> "off until the next connection"
			else -> "needs ${warp.needs}"
		}
		return "${warp.id} ${parts.joinToString(", ")}"
	}
}
