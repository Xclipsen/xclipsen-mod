package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState

/**
 * A module that runs the shared mining engine ([AutoMinerBot]): the stationary Auto Miner ([AutoMinerDriver]), the
 * Commission Macro ([CommissionMacro]) or the Route Miner ([RouteMiner]). The engine mines (targets, digging, the camera, body moves, the pickaxe ability,
 * failsafes, input) with the driver's [settings]; the driver says what to mine ([plan]) and does what happens around the
 * mining: choosing the work, travelling there, claiming. Every hook runs on the client thread from the engine; the
 * defaults are the stationary miner's (nothing around the mining).
 */
internal interface MinerDriver {
	/** The module's engine settings; [MinerSettings.label] names the module in chat, the HUD and the logs. */
	val settings: MinerSettings

	/** The module's Start/Stop key. */
	val toggleKey: KeyMapping

	/** Its Macro Launcher row: the key starts through it, so the module's profile and loadout apply first. */
	val launcher: LauncherMacro

	/** The Mithril Gourmand turns the plan to Mithril while it runs (and its alerts play). */
	val followsGourmand: Boolean get() = false

	/** Why this module cannot start here, after the engine's shared checks, or null. Field reads only. */
	fun startBlocker(): String?

	/** What to mine this tick, on [island] with the Mithril Gourmand running ([gourmand]). */
	fun plan(island: IslandType?, gourmand: Boolean): AutoMinerPlan.Plan

	/** The mode text of [plan] for the HUD, the start line and the status. */
	fun modeLabel(plan: AutoMinerPlan.Plan): String = when (plan.kind) {
		AutoMinerPlan.Kind.GOURMAND -> "Gourmand (${if (AutoMinerOptions.gourmandFastest) "Fastest" else "Best"})"
		AutoMinerPlan.Kind.MINESHAFT -> "Mineshaft hunting${plan.wishedShaft?.let { " (${AutoMinerOptions.shaftLabel(it)})" } ?: ""}"
		AutoMinerPlan.Kind.COMMISSIONS -> "Commissions"
		AutoMinerPlan.Kind.ROUTE -> "Route"
		AutoMinerPlan.Kind.VEIN -> if (plan.mode == AutoMinerTargeting.Mode.FASTEST) "Fastest" else "Best"
	}

	/** The run starts (state and counters reset); true when it travels first ([AutoMinerBot.State.TRAVEL]). */
	fun onStart(player: LocalPlayer, nowMs: Long): Boolean = false

	/** The run stopped: let go of everything the driver drives. */
	fun onStop() = Unit

	/** Per tick before the mining; false when the run stopped or the driver keeps the tick. */
	fun beforeMining(client: Minecraft, player: LocalPlayer): Boolean = true

	/**
	 * In a travel: the player has the game to themselves, e.g. in the Mineshaft the run brought them to. Their screens, slots,
	 * health and moves are then no reason to stop; the chat checks go on.
	 */
	val isPlayerAway: Boolean get() = false

	/** [AutoMinerBot.State.TRAVEL]: the whole tick, before the engine's own checks (the player may be between worlds). */
	fun tickTravel(client: Minecraft) = Unit

	/** [AutoMinerBot.State.WALKING]. */
	fun tickWalking(client: Minecraft, player: LocalPlayer) = Unit

	/** [AutoMinerBot.State.CLAIM]. */
	fun tickClaim(client: Minecraft, player: LocalPlayer) = Unit

	/** The player took over during a claim. */
	fun abortClaim(client: Minecraft) = Unit

	/** A screen the driver opened itself (its claim menu): no stop. */
	fun ownsScreen(screen: Screen): Boolean = false

	/** Between two blocks or while waiting: starts a claim when one is due; true when it took the tick. */
	fun tryClaim(player: LocalPlayer): Boolean = false

	/**
	 * No ore in reach, the player's hands rest: true when the driver leads on to the next ore by itself (the feet go on, the
	 * eyes look ahead) and the engine keeps mining.
	 */
	fun tickBetweenOres(client: Minecraft, player: LocalPlayer): Boolean = false

	/** The order of the vein the driver works along, for the next pick. */
	fun plannedOrder(): AutoMinerTargeting.PlannedOrder? = null

	/** Waiting without ore in reach: true when the driver took the tick (it set out for ore). */
	fun tickWaiting(client: Minecraft, nowMs: Long): Boolean = false

	/** Added to the idle stop's reason. */
	fun idleNote(nowMs: Long): String = ""

	/** Mined blocks of the run's ore still due to grow back nearby: while there are any, waiting holds the idle stop. */
	fun regrowthDue(nowMs: Long): Int = 0

	/** A client-side block change at [pos] while the run is on (cheap: it comes for every block update). */
	fun onBlockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) = Unit

	/** The driver moves the body (walking or searching a way): no body moves of the engine meanwhile. */
	fun movesBody(): Boolean = false

	/** The driver holds the movement keys ([de.xclipsen.ircbridge.automation.travel.WalkKeys]) itself: a body step leaves them on. */
	fun holdsMovementKeys(): Boolean = false

	/**
	 * The engine looked for its next target and found [pick], or none; false when the driver will not have it (its spot is
	 * done): then nothing is mined. [after]: it looked ahead while digging that block, and may do so again.
	 */
	fun takes(pick: AutoMinerTargeting.TargetPick?, after: BlockPos?): Boolean = true

	/** The engine took ore in reach as its next target. */
	fun onOreInReach() = Unit

	/** The engine's dig broke a block at [tick]. */
	fun onBlockMined(tick: Long) = Unit

	/** No picks now (on the way through a place without ore). */
	fun pausesPicks(): Boolean = false

	/** The player took over ([why]). */
	fun onHandOver(why: String) = Unit

	/** Every chat and action bar line while the run is on. */
	fun onMessage(text: String, overlay: Boolean) = Unit

	/** A Glacite Mineshaft portal appeared during the run. */
	fun onPortal() = Unit

	/**
	 * The world changed during [AutoMinerBot.State.TRAVEL] (the driver's own server warp), or one [expectedWorldChange]
	 * announced (the engine switched to TRAVEL first).
	 */
	fun onTravelWorldChange() = Unit

	/** Why a world change now is expected (a server restart's evacuation, a portal), or null: the driver travels on instead of a stop. */
	fun expectedWorldChange(): String? = null

	/** A teleport at [tick] is the driver's own (its etherwarp). */
	fun expectsTeleport(tick: Long): Boolean = false

	/** For the failsafe's record: the driver's last own teleport, or null. */
	fun describeTeleports(tick: Long): String? = null

	/** A body move of the engine may end with the feet at [x], [y], [z] (the Auto Miner: within its walk area). */
	fun allowsStandingAt(x: Double, y: Double, z: Double): Boolean = true

	/** The ability waits (the player still slides after a walk). */
	fun holdsAbility(): Boolean = false

	/**
	 * Pickobulus aimed at [aim] is ready ([readySeenMs], 0 = not seen; [cooldownMs] measured): 0 to throw now, else how
	 * long to hold it back.
	 */
	fun throwHoldMs(aim: AutoMinerTargeting.PickobulusAim, plan: AutoMinerPlan.Plan, nowMs: Long, readySeenMs: Long, cooldownMs: Long): Long = 0L

	/** The throw [throwHoldMs] let go was used. */
	fun onThrowUsed() = Unit

	/** The HUD's state text instead of the engine state's label, or null. */
	fun stateLabel(state: AutoMinerBot.State): String? = null

	/** Extra HUD lines after the mode. */
	fun hudLines(lines: MutableList<String>) = Unit

	/** The driver's part of `/xclipsen dev ... status`. */
	fun statusLine(): String = ""
}
