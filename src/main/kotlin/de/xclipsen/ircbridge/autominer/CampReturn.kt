package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.WarpCommand
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import kotlin.math.abs

/**
 * The warp of a mining run to the Dwarven Base Camp, the gate to the Glacite Tunnels (client thread; the Commission Macro and
 * the Auto Miner): at the start of a run ([start]) and as the way back (la 2026-12-20, [begin]).
 *
 * At [COLD_RETURN_AT] Cold the run warps to the camp to warm up ([checkCold]); a freeze to death (Hypixel's teleport to the
 * camp) goes on the same way; after a restart Hypixel announced, the evacuation's world change is expected
 * ([expectsWorldChange]) and the run warps back from wherever it lands once SkyBlock is back. The driver says what ends
 * when it sets out ([onBegin]) and what comes after the arrival ([onArrived], with the tool on its way back in hand).
 */
internal class CampReturn(private val onBegin: () -> Unit, private val onArrived: (LocalPlayer) -> Unit) {
	private val warp = WarpCommand(WarpCommand.Rules.MODULE) { line -> AutoMinerDebug.log { "CAMP $line" } }

	/** When Hypixel last announced a restart of this server (chat); the sidebar countdown counts as well. */
	private var restartSeenMs = 0L
	/** When the chat last said the player froze to death, and when the sidebar last showed the Cold near 100. */
	private var frozeMs = 0L
	private var nearFrozenMs = 0L
	/** Off after a cold return until the Cold dropped again: a camp that did not warm up never loops the warp. */
	private var coldArmed = true
	/** A camp warp runs (the start's or a return's), and the last world change in it (the location settles first). */
	private var active = false
	private var worldMs = 0L
	/** Since when the run warms up at the camp, or 0 ([isWarming]). */
	private var warmSinceMs = 0L
	/** Since when the travel waits for SkyBlock (limbo or a lobby after a restart), or 0. */
	private var offSkyBlockSinceMs = 0L
	private var why = ""
	private var coldReturns = 0
	private var restartReturns = 0

	fun reset() {
		restartSeenMs = 0L
		frozeMs = 0L
		nearFrozenMs = 0L
		coldArmed = true
		active = false
		worldMs = 0L
		warmSinceMs = 0L
		offSkyBlockSinceMs = 0L
		why = ""
		coldReturns = 0
		restartReturns = 0
	}

	/** The run begins with the warp, from anywhere on SkyBlock; there it is at the camp or already in the tunnels. */
	fun start(nowMs: Long) {
		active = true
		warp.begin(CAMP, CAMP_NAME, nowMs, ::atCampOrTunnels)
	}

	/** Hypixel announced a restart of this server (chat or the sidebar countdown) a short while ago. */
	fun expectsWorldChange(): Boolean =
		LocationTracker.serverClosingSeconds >= 0 || (restartSeenMs > 0L && System.currentTimeMillis() - restartSeenMs < RESTART_WINDOW_MS)

	/**
	 * Hypixel taking a frozen player to the Base Camp: its chat line, or the Cold close to 100 just before (the line may
	 * come after the teleport), and the feet now near the camp's warp point.
	 */
	fun expectsTeleport(): Boolean {
		val now = System.currentTimeMillis()
		if (now - frozeMs >= FROZEN_TELEPORT_WINDOW_MS && now - nearFrozenMs >= FROZEN_TELEPORT_WINDOW_MS) return false
		val player = Minecraft.getInstance().player ?: return false
		val dx = player.x - CAMP_X
		val dz = player.z - CAMP_Z
		return dx * dx + dz * dz <= CAMP_RADIUS * CAMP_RADIUS && abs(player.y - CAMP_Y) <= CAMP_RADIUS
	}

	fun onMessage(text: String, overlay: Boolean) {
		if (overlay) return
		val now = System.currentTimeMillis()
		if (AutoMinerBot.state == AutoMinerBot.State.TRAVEL) warp.onMessage(text, now)
		val plain = ChatFormatting.stripFormatting(text).orEmpty().trim()
		when {
			plain.startsWith(RESTART_ANNOUNCEMENT) -> {
				if (restartSeenMs == 0L || now - restartSeenMs > RESTART_WINDOW_MS) AutoMinerDebug.log { "RESTART announced: '$plain'" }
				restartSeenMs = now
			}
			plain.contains(FROZE_TO_DEATH) -> {
				frozeMs = now
				// Hypixel already took the player to the Base Camp (or is about to): the way out starts from there.
				val state = AutoMinerBot.state
				if (state != AutoMinerBot.State.TRAVEL && state != AutoMinerBot.State.CLAIM) begin("froze to death")
			}
		}
	}

	/**
	 * The Cold at [COLD_RETURN_AT] or more in the tunnels (la 2026-12-20: travel back after the cold): before it reaches
	 * 100 and Hypixel takes the player away, the run warps to the Base Camp, whose campfire warms them up. Not while a
	 * Pickobulus throw is in flight; once per cold spell ([coldArmed]). True when the return began.
	 */
	fun checkCold(): Boolean {
		val cold = LocationTracker.currentCold
		if (cold >= COLD_NEAR_FROZEN) nearFrozenMs = System.currentTimeMillis()
		if (cold <= COLD_REARM) coldArmed = true
		if (!coldArmed || cold < COLD_RETURN_AT || AutoMinerBot.atBaseCamp() || AutoMinerBot.state == AutoMinerBot.State.ABILITY) return false
		coldArmed = false
		begin("the Cold reached $cold")
		return true
	}

	/** At the camp and still cold: the run waits by its fire until the Cold fell to [WARM], for [MAX_WARM_MS] at most. */
	fun isWarming(nowMs: Long): Boolean {
		if (!AutoMinerBot.atBaseCamp() || LocationTracker.currentCold <= WARM) return false
		if (warmSinceMs == 0L) warmSinceMs = nowMs
		return nowMs - warmSinceMs < MAX_WARM_MS
	}

	/**
	 * Warps back to the Base Camp ([WarpCommand]), from where the run goes into the tunnels again ([why] for the chat and the
	 * logs). [switchState]: the engine still has to stop mining and switch to TRAVEL (it did itself for a restart).
	 */
	private fun begin(why: String, switchState: Boolean = true) {
		onBegin()
		active = true
		warmSinceMs = 0L
		offSkyBlockSinceMs = 0L
		this.why = why
		if (why.startsWith("the server")) restartReturns++ else coldReturns++
		// To warm up the Base Camp itself counts, not the tunnels the player stands in.
		warp.begin(CAMP, CAMP_NAME, System.currentTimeMillis(), AutoMinerBot::atBaseCamp)
		if (switchState) AutoMinerBot.travel(why)
		AutoMinerDebug.log { "RETURN $why: warping to the Base Camp" }
		AutoMinerBot.announce("$why: warping to the Dwarven Base Camp, then back into the Glacite Tunnels.")
	}

	/**
	 * A tick of [AutoMinerBot.State.TRAVEL]: `/warp camp` until the player stands at the Base Camp (or in the tunnels); then
	 * the run goes on as a start there. The engine keeps the failsafes off the warp's move and server change meanwhile.
	 */
	fun tickTravel(client: Minecraft) {
		val now = System.currentTimeMillis()
		// After a server change (a restart's evacuation into limbo, a lobby or the hub) nothing is sent before SkyBlock is
		// back and its location had a moment to settle.
		if (!LocationTracker.isOnHypixelSkyBlock) {
			if (offSkyBlockSinceMs == 0L) offSkyBlockSinceMs = now
			if (now - offSkyBlockSinceMs > OFF_SKYBLOCK_TIMEOUT_MS) {
				AutoMinerBot.stop("not back on SkyBlock ${OFF_SKYBLOCK_TIMEOUT_MS / 1000} s after ${why.ifEmpty { "the warp" }}", BotStopCause.END)
			}
			return
		}
		offSkyBlockSinceMs = 0L
		if (now - worldMs < WORLD_SETTLE_MS) return
		when (val result = warp.tick(now)) {
			WarpCommand.Result.Running -> Unit
			WarpCommand.Result.Arrived -> arrived(client.player ?: return)
			is WarpCommand.Result.Failed -> {
				active = false
				AutoMinerBot.stop("couldn't warp to the Dwarven Base Camp: ${result.reason}", BotStopCause.END)
			}
		}
	}

	private fun arrived(player: LocalPlayer) {
		AutoMinerBot.adoptPlace(player)
		AutoMinerDebug.log { "CAMP WARP arrived at ${AutomationDebug.xyz(player.x, player.y, player.z)} zone='${LocationTracker.currentZone}' after ${warp.sends} send(s)" }
		AutoMinerBot.announce(
			when {
				!AutoMinerBot.atBaseCamp() -> "in the Glacite Tunnels."
				why.isNotEmpty() -> "back at the Dwarven Base Camp: off into the Glacite Tunnels again."
				else -> "at the Dwarven Base Camp: off into the Glacite Tunnels."
			},
		)
		why = ""
		active = false
		onArrived(player)
	}

	/**
	 * A world change in a travel, or the restart's evacuation the engine switched to TRAVEL for ([expectsWorldChange]):
	 * the way back starts there once SkyBlock is back (la 2026-12-20).
	 */
	fun onWorldChange() {
		worldMs = System.currentTimeMillis()
		if (!active) begin("the server restarted", switchState = false)
	}

	fun statusText(): String =
		"campWarp(${warp.statusLine()}) cold=${LocationTracker.currentCold} (return at $COLD_RETURN_AT, ${if (coldArmed) "armed" else "after a return"}) " +
			"returns(cold=$coldReturns restart=$restartReturns${if (why.isEmpty()) "" else ", now: $why"}) " +
			"restart=${if (expectsWorldChange()) "announced (${LocationTracker.serverClosingSeconds}s)" else "none"}"

	companion object {
		/** The camp warp's destination ([WarpCommand]): the Base Camp, or already the tunnels. */
		fun atCampOrTunnels(): Boolean =
			!LocationTracker.isInMineshaft && AutoMinerBot.miningIsland() == IslandType.DWARVEN_MINES && (AutoMinerBot.atBaseCamp() || AutoMinerBot.inGlaciteTunnels())

		/** A start that warps to the camp first (la 2026-12-20): anywhere on SkyBlock away from it and the tunnels, never from inside a Glacite Mineshaft. */
		fun isNeeded(): Boolean = LocationTracker.isOnHypixelSkyBlock && !LocationTracker.isInMineshaft && !atCampOrTunnels()

		private const val WARM = 5
		private const val MAX_WARM_MS = 10_000L

		/** The Cold that sends the run back to the Base Camp to warm up (Hypixel takes the player away at 100). */
		private const val COLD_RETURN_AT = 85
		/** The next cold return waits until the Cold dropped to this (the camp's campfire resets it to 0). */
		private const val COLD_REARM = 50
		/** A teleport this soon after the Cold was this close to 100, or after "You froze to death", is Hypixel's. */
		private const val COLD_NEAR_FROZEN = 95
		private const val FROZEN_TELEPORT_WINDOW_MS = 10_000L
		/** The Dwarven Base Camp's warp point, and how far from it a freeze teleport may land. */
		private const val CAMP_X = 0.5
		private const val CAMP_Y = 128.0
		private const val CAMP_Z = 200.5
		private const val CAMP_RADIUS = 40.0
		/** The `/warp` destination of the Base Camp. */
		private const val CAMP = "camp"
		private const val CAMP_NAME = "Dwarven Base Camp"
		private const val FROZE_TO_DEATH = "You froze to death"
		/** Hypixel's restart announcement; the evacuation's world change within [RESTART_WINDOW_MS] is expected. */
		private const val RESTART_ANNOUNCEMENT = "[Important] This server will restart soon"
		private const val RESTART_WINDOW_MS = 5 * 60_000L
		/** After a world change in a travel, the sidebar and the location settle this long before a warp. */
		private const val WORLD_SETTLE_MS = 3_000L
		/** Limbo or a lobby this long after a restart: the run stops (with a chat line) instead of waiting on. */
		private const val OFF_SKYBLOCK_TIMEOUT_MS = 90_000L
	}
}
