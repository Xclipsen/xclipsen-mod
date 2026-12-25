package de.xclipsen.ircbridge.autominer

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.CommissionTracker
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.autominer.walk.CampWarp
import de.xclipsen.ircbridge.autominer.walk.CommissionWalker
import de.xclipsen.ircbridge.autominer.walk.GlaciteSpots
import de.xclipsen.ircbridge.autominer.walk.MinerWalk
import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import de.xclipsen.ircbridge.autominer.walk.WalkPhysics
import de.xclipsen.ircbridge.hideonleaf.HideonleafItems
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import java.util.Locale

/**
 * The Commission Macro (la 2026-12-20): does the Glacite Tunnels mining commissions by itself on the shared mining engine
 * ([AutoMinerBot] mines, this driver decides and travels).
 *
 * - Start anywhere on SkyBlock: away from the Dwarven Base Camp and the tunnels it sends `/warp camp` first ([CampWarp],
 *   [AutoMinerBot.State.TRAVEL]).
 * - Work: the most advanced open mining commission whose ore it can mine here or walk to ([AutoMinerCommissions]);
 *   commissions without an ore (slayers, Mineshaft, corpses) stay open. Only that ore is mined ([AutoMinerPlan.commission]).
 * - Travel: with none of that ore in reach the shared Walk to Ore ([MinerWalk], [CommissionWalker]) walks to the next
 *   good spot for it in the Glacite Tunnels, or to a listed one further away (far spots), etherwarps along long ways and
 *   uses the AOTV's plain transmission along straight stretches (the AOTV Travel option and the mana for each,
 *   [warpGear]); vanilla movement keys only, the player's own keys win at once and it walks on
 *   [MinerWalk.WALK_YIELD_MS] after they let go. A walk that gives up [MinerWalk.WALK_MAX_GIVE_UPS] times in a row,
 *   stands still for [MinerWalk.WALK_STILL_TICKS] or falls further than a planned drop allows
 *   ([de.xclipsen.ircbridge.autominer.walk.WalkPhysics.maxFall], from the live fall attributes), or a warp that lands
 *   somewhere else, stops the run as a failsafe.
 * - Claim: the Royal Pigeon trip ([AutoMinerClaimTrip]) when commissions are done; without it the run stops once every
 *   mining commission is done.
 * - Pickobulus: never past what the commission still needs ([AutoMinerCommissions.pickobulusWaste]), and on a walk only
 *   when the throw is worth holding the ability no longer ([PickobulusPolicy]).
 * - A Mineshaft portal: stops the run (Stop at Mineshaft) or only says so in chat; its sound plays either way.
 * - The way back (la 2026-12-20, [beginReturn]): at [COLD_RETURN_AT] Cold it warps to the Base Camp to warm up and walks
 *   back in ([checkCold]); a freeze to death (Hypixel's teleport to the camp) goes on the same way; after a restart
 *   Hypixel announced, the evacuation's world change is expected ([expectsWorldChange]) and the run warps back from
 *   wherever it lands once SkyBlock is back. Any other world change or far teleport still stops it.
 *
 * Client thread only. Started through the Macro Launcher (its row, the toggle key, `/xclipsen commissionmacro start`).
 */
internal object CommissionMacro : MinerDriver {
	/** Start/stop key, also in the module settings (Start/Stop Key); unbound by default. */
	override val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.commission_macro", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	override val settings: MinerSettings get() = CommissionMacroOptions.engine
	override val launcher: LauncherMacro get() = MacroLauncher.commissionMacro

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() = Unit

	/** The commission worked on, null while none is chosen. */
	private var commission: CommissionTracker.Commission? = null
	/** The tracker's list the choice was made from (a new list object means it changed). */
	private var commissionSource: List<CommissionTracker.Commission>? = null
	private var commissionCheckTick = Long.MIN_VALUE / 2
	private var commissionCheckPos: BlockPos? = null

	private val walk = MinerWalk(::walkFamily, ::walkAllowed, ::walkSettings, ::onNoSpot, ownItem = { toolBack }, afterTick = ::takeToolBack)
		.also {
			it.listener = ::onWalkEvent
			it.walker.warpGear = ::warpGear
		}
	private val walker: CommissionWalker get() = walk.walker
	/** A start away from the Glacite Tunnels warps to the Dwarven Base Camp first ([needsCampWarp]). */
	private val campWarp = CampWarp(::atCampOrTunnels, ::atBaseCamp) { line -> AutoMinerDebug.log { line } }
	/** The walk's etherwarp held the AOTV: the tool goes back in hand once the warp is over. */
	private var toolBack = false
	private var walkWarps = 0
	private var walkWarpFails = 0
	/** Of [walkWarps], the instant transmissions. */
	private var walkTransmissions = 0
	/** The run set out from the Base Camp at this tick; the first block mined after it gives [campToOreTicks]. */
	private var campStartTick = -1L
	private var campToOreTicks = -1L
	private var gearNote = ""
	/** Commission ores the walker found no spot for, until when they are not walked to again (another commission is). */
	private val walkNoSpot = HashMap<String, Long>()
	/** Ticks per item of each commission ore, kept across runs of this session. */
	private val pace = CommissionPace()
	private val pickobulusPolicy = PickobulusPolicy.State()
	/** The value of the throw [throwHoldMs] let go, for the policy's average once it is used. */
	private var abilityValue = Double.NaN
	private var claimTrips = 0
	private var claimed = 0

	/**
	 * The run's way out of the Dwarven Base Camp (la 2026-12-20): `/warp camp` (at the start or to warm up from the cold)
	 * and the first walk or etherwarp from the camp into the tunnels, until that trip ends or a block is mined. Other
	 * players crowd the camp, so they do not stop the run then ([ignoresNearbyPlayers]); every later trip, the way back
	 * after a server restart included, keeps the guard.
	 */
	private var leavingCamp = false

	// The way back into the tunnels: from the cold, from a server restart ([beginReturn]).
	/** When Hypixel last announced a restart of this server (chat); the sidebar countdown counts as well. */
	private var restartSeenMs = 0L
	/** When the chat last said the player froze to death, and when the sidebar last showed the Cold near 100. */
	private var frozeMs = 0L
	private var nearFrozenMs = 0L
	/** Off after a cold return until the Cold dropped again: a camp that did not warm up never loops the warp. */
	private var coldArmed = true
	/** A camp warp runs (the start's or a return's), and the last world change in it (the location settles first). */
	private var campWarpActive = false
	private var travelWorldMs = 0L
	/** Since when the travel waits for SkyBlock (limbo or a lobby after a restart), or 0. */
	private var offSkyBlockSinceMs = 0L
	private var returnWhy = ""
	private var coldReturns = 0
	private var restartReturns = 0

	// ── Start / stop ─────────────────────────────────────────────────

	override fun startBlocker(): String? = when {
		needsCampWarp() -> null
		AutoMinerBot.miningIsland() != IslandType.DWARVEN_MINES -> "only works in the Glacite Tunnels"
		!CommissionTracker.widgetSeen -> "the tab list shows no commissions: add the Commissions widget in /tab"
		// All done: the Royal Pigeon trip claims them after the start (without a pigeon the run stops on it).
		else -> AutoMinerCommissions.stopReason(CommissionTracker.commissions, CommissionTracker.currentZone(), ::familyUsable)
			?.takeUnless { it == AutoMinerCommissions.ALL_DONE && CommissionMacroOptions.pigeonClaim }
	}

	override fun plan(island: IslandType?, gourmand: Boolean): AutoMinerPlan.Plan =
		AutoMinerPlan.commission(commission?.family, island, island == IslandType.DWARVEN_MINES && glaciteHere(), CommissionMacroOptions.useAbility)

	override fun onStart(player: LocalPlayer, nowMs: Long): Boolean {
		reset()
		if (needsCampWarp()) {
			leavingCamp = true
			campWarpActive = true
			campWarp.begin(nowMs)
			return true
		}
		if (atBaseCamp()) {
			leavingCamp = true
			campStartTick = HotbarSwapGuard.currentTick()
		}
		return false
	}

	override fun onStop() {
		walk.stop()
		AutoMinerClaimTrip.cancel(Minecraft.getInstance())
		commission = null
		commissionSource = null
	}

	private fun reset() {
		commission = null
		commissionSource = null
		commissionCheckTick = Long.MIN_VALUE / 2
		commissionCheckPos = null
		walk.reset()
		walkNoSpot.clear()
		toolBack = false
		walkWarps = 0
		walkWarpFails = 0
		walkTransmissions = 0
		campStartTick = -1L
		leavingCamp = false
		campToOreTicks = -1L
		restartSeenMs = 0L
		frozeMs = 0L
		nearFrozenMs = 0L
		coldArmed = true
		campWarpActive = false
		travelWorldMs = 0L
		offSkyBlockSinceMs = 0L
		returnWhy = ""
		coldReturns = 0
		restartReturns = 0
		gearNote = ""
		pickobulusPolicy.reset()
		abilityValue = Double.NaN
		claimTrips = 0
		claimed = 0
		AutoMinerClaimTrip.resetRun()
	}

	// ── Commission choice ────────────────────────────────────────────

	/** Gemstone commissions count only where gemstones are ores ([AutoMinerTargets.usable]). */
	private fun familyUsable(family: String): Boolean {
		val island = AutoMinerBot.miningIsland()
		return AutoMinerTargets.usable(setOf(family), island, island == IslandType.DWARVEN_MINES && glaciteHere()).isNotEmpty()
	}

	/**
	 * (Re)chooses the commission to work on ([AutoMinerCommissions]) when the tracker's list changed, the player stepped
	 * onto another block, or every [COMMISSION_RECHECK_TICKS]. False when the run stopped because no mining commission is
	 * left here.
	 */
	override fun beforeMining(client: Minecraft, player: LocalPlayer): Boolean {
		if (checkCold()) return false
		val tick = HotbarSwapGuard.currentTick()
		val list = CommissionTracker.commissions
		val working = commission?.let { current -> list.firstOrNull { it.name.equals(current.name, ignoreCase = true) } }
		pace.tick(working?.name, working?.family, working?.left, AutoMinerBot.state == AutoMinerBot.State.MINING)
		val pos = player.blockPosition()
		val due = list !== commissionSource || tick - commissionCheckTick >= COMMISSION_RECHECK_TICKS ||
			(pos != commissionCheckPos && tick - commissionCheckTick >= MOVING_RECHECK_TICKS)
		if (!due) return true
		// The walker heads for a spot of the commission's ore and keeps that goal until the commission is done or gone; on
		// arrival the choice runs again (ore in reach first). Choosing on the way flipped between two commissions whenever
		// the other one's ore came into reach, walking off towards each in turn.
		if (AutoMinerBot.state == AutoMinerBot.State.WALKING && walkGoalOpen(list)) return true
		commissionSource = list
		commissionCheckTick = tick
		commissionCheckPos = pos
		// No widget for a moment (a tab list refresh): keep the choice, never stop on an empty list.
		if (!CommissionTracker.widgetSeen) return true
		val zone = CommissionTracker.currentZone()
		val open = AutoMinerCommissions.workable(list, zone, ::familyUsable)
		// The Base Camp's ice is no ore: on the way into the tunnels nothing there is "in reach".
		val inReach = if (atBaseCamp()) emptySet() else AutoMinerTargeting.familiesInReach(client, open.mapNotNullTo(HashSet()) { it.family }, AutoMinerBot.plannedTool())
		val previous = commission
		val now = System.currentTimeMillis()
		val walkable: ((String) -> Boolean)? = if (walkZone()) { family -> (walkNoSpot[family] ?: 0L) <= now } else null
		when (val choice = AutoMinerCommissions.choose(list, zone, ::familyUsable, inReach, previous?.name, walkable) { ticksLeft(it, inReach, player) }) {
			is AutoMinerCommissions.Choice.Work -> {
				commission = choice.commission
				if (previous == null || !previous.name.equals(choice.commission.name, ignoreCase = true)) {
					AutoMinerDebug.log { "COMMISSION ${choice.commission.name} ${progress(choice.commission)} family=${choice.family} inReach=${inReach.sorted()}" }
					AutoMinerBot.announce("commission: ${choice.commission.name} (${progress(choice.commission)}).")
					if (previous?.family != choice.family) AutoMinerBot.dropTargets("commission ${choice.commission.name}")
				}
			}
			is AutoMinerCommissions.Choice.Wait -> if (previous != null) {
				AutoMinerDebug.log { "COMMISSION none in reach (open: ${choice.open.joinToString { it.name }})" }
				commission = null
				AutoMinerBot.dropTargets("no commission ore in reach")
			}
			is AutoMinerCommissions.Choice.Stop -> {
				// Everything done and the Royal Pigeon can claim it: wait for the trip instead of stopping.
				if (choice.reason == AutoMinerCommissions.ALL_DONE && AutoMinerClaimTrip.canClaim(player, tick)) {
					if (previous != null) {
						AutoMinerDebug.log { "COMMISSION all done: waiting for the Royal Pigeon claim" }
						commission = null
						AutoMinerBot.dropTargets("all commissions done")
					}
					return true
				}
				AutoMinerBot.stop(choice.reason, BotStopCause.END)
				return false
			}
		}
		return true
	}

	/**
	 * Fastest commission first (la 2026-12-20): the estimated ticks to finish [commission] here: the items it still needs
	 * at the ore's [pace], plus the way to its ore:
	 * none in reach, else the best listed spot's distance ([GlaciteSpots]) at the walk's pace. Null when the amount is
	 * unknown (the most advanced then).
	 */
	private fun ticksLeft(commission: CommissionTracker.Commission, inReach: Set<String>, player: LocalPlayer): Double? {
		val family = commission.family ?: return null
		val left = commission.left ?: return null
		val travel = if (family in inReach) {
			0.0
		} else {
			GlaciteSpots.best(listOf(family), player.x, player.y, player.z, walker.ticksPerBlock(), MinerWalk.oreTicks(family), 0.0) { false }
				?.let { spot -> spot.distanceTo(player.x, player.y, player.z) * GlaciteSpots.DETOUR * walker.ticksPerBlock() }
				?: return null
		}
		return left * pace.ticksPerItem(family, MiningSpreadFeature.miningSpeed(family)) + travel
	}

	/** The commission the walk is for is still open in [list]. */
	private fun walkGoalOpen(list: List<CommissionTracker.Commission>): Boolean {
		val current = commission ?: return false
		val now = list.firstOrNull { it.name.equals(current.name, ignoreCase = true) } ?: return false
		return !AutoMinerCommissions.isDone(now)
	}

	private fun progress(commission: CommissionTracker.Commission): String =
		if (AutoMinerCommissions.isDone(commission)) "done" else String.format(Locale.ROOT, "%.1f %%", commission.percent)

	// ── Royal Pigeon claim ───────────────────────────────────────────

	/** Starts the Royal Pigeon trip ([AutoMinerClaimTrip]) when a commission is done: between two blocks or while waiting. */
	override fun tryClaim(player: LocalPlayer): Boolean {
		val tick = HotbarSwapGuard.currentTick()
		val slot = AutoMinerClaimTrip.pigeonSlotIfDue(player, tick) ?: return false
		AutoMinerBot.releaseForTrip("claiming commissions")
		AutoMinerClaimTrip.begin(slot, tick)
		claimTrips++
		AutoMinerDebug.log { "CLAIM start: Royal Pigeon in slot ${slot + 1}, done=${AutoMinerClaimTrip.doneNames(CommissionTracker.commissions).sorted()}" }
		AutoMinerBot.setState(AutoMinerBot.State.CLAIM, "commission done")
		return true
	}

	override fun tickClaim(client: Minecraft, player: LocalPlayer) {
		when (val result = AutoMinerClaimTrip.tick(client, player, AutoMinerBot::attackGuard)) {
			AutoMinerClaimTrip.Result.Running -> Unit
			is AutoMinerClaimTrip.Result.Done -> {
				claimed += result.claimed
				AutoMinerDebug.log { "CLAIM done: ${result.claimed} claimed" }
				if (result.claimed > 0) AutoMinerBot.announce("claimed ${result.claimed} commission${if (result.claimed == 1) "" else "s"} with the Royal Pigeon.")
				// The menu has shown the new commissions: choose again right away.
				commissionSource = null
				resumeTool("claim done")
			}
			is AutoMinerClaimTrip.Result.Failed -> {
				AutoMinerDebug.log { "CLAIM failed: ${result.reason}" }
				AutoMinerBot.announce("Royal Pigeon claim off for this run: ${result.reason}.")
				resumeTool("claim failed")
			}
		}
	}

	override fun abortClaim(client: Minecraft) = AutoMinerClaimTrip.abort(client)

	override fun ownsScreen(screen: Screen): Boolean = AutoMinerClaimTrip.ownsScreen(screen)

	private fun resumeTool(why: String) {
		toolBack = false
		AutoMinerBot.resumeTool(why)
	}

	// ── Walk to Ore ──────────────────────────────────────────────────

	/** The walker may run here: the Glacite Tunnels or the Base Camp on the way into them, not inside a Mineshaft. */
	private fun walkZone(): Boolean = AutoMinerBot.miningIsland() == IslandType.DWARVEN_MINES && glaciteHere() && !LocationTracker.isInMineshaft

	/** [walkZone] with a commission's ore to walk to in this tick's plan. */
	private fun walkAllowed(): Boolean {
		val current = AutoMinerBot.plan ?: return false
		return current.kind == AutoMinerPlan.Kind.COMMISSIONS && current.families.isNotEmpty() && walkZone()
	}

	/** Ore families as the Glacite Tunnels know them (the walker indexes them itself). */
	private fun walkFamily(state: BlockState): String? = HypixelOres.family(state.block, IslandType.DWARVEN_MINES, true)

	/** The commission's ore, spots and ores in the Glacite Tunnels only, and listed spots further away. */
	private fun walkSettings(): CommissionWalker.Settings? {
		val families = AutoMinerBot.plan?.families?.takeIf { it.isNotEmpty() } ?: return null
		val inTunnels: (Long) -> Boolean = { cell -> BlockPos.getZ(cell) >= GLACITE_TUNNELS_MIN_Z }
		return CommissionWalker.Settings(
			families, MinerWalk.ticksPerOre(families), playerRadius = MinerWalk.spotPlayerRadius(settings.playerRadius),
			spotAllowed = inTunnels, oreAllowed = inTunnels, farSpots = true,
		)
	}

	/** After the walker's own warp the tool goes back in hand ([toolBack]). */
	private fun takeToolBack(player: LocalPlayer) {
		if (toolBack && walker.phase != CommissionWalker.Phase.WARPING && AutomationInput.selectHotbar(player, AutoMinerBot.toolSlot)) toolBack = false
	}

	/**
	 * While waiting, the shared Walk to Ore ([MinerWalk.tickWaiting]; never during a claim trip, which runs before this)
	 * searches the next spot of the commission's ore.
	 */
	override fun tickWaiting(client: Minecraft, nowMs: Long): Boolean = walk.tickWaiting(client, nowMs)

	override fun idleNote(nowMs: Long): String = if (walkNoSpot.values.any { it > nowMs }) " (none found within walking distance)" else ""

	/** Walking to the next spot ([MinerWalk.tickWalking]); arrived, the engine mines. */
	override fun tickWalking(client: Minecraft, player: LocalPlayer) = walk.tickWalking(client, player)

	/**
	 * The walker found no spot for the commission's ore within walking distance: that ore is skipped for
	 * [WALK_NO_SPOT_MS] and the commission is chosen again at once (another one whose ore the walker can reach).
	 */
	private fun onNoSpot(families: Set<String>, now: Long) {
		if (families.all { (walkNoSpot[it] ?: 0L) > now }) return
		families.forEach { walkNoSpot[it] = now + WALK_NO_SPOT_MS }
		commissionSource = null
		AutoMinerDebug.log { "WALK no spot for ${families.sorted()}: another commission for ${WALK_NO_SPOT_MS / 1000} s" }
	}

	override fun movesBody(): Boolean = walk.movesBody()

	override fun holdsMovementKeys(): Boolean = walk.holdsMovementKeys()

	override fun onOreInReach() = walk.onOreInReach()

	override fun ignoresNearbyPlayers(): Boolean = leavingCamp

	override fun onBlockMined(tick: Long) {
		leavingCamp = false
		if (campStartTick < 0 || campToOreTicks >= 0) return
		campToOreTicks = tick - campStartTick
		AutoMinerDebug.log { "CAMP first ore ${campToOreTicks}t after the start at the Base Camp (warps=$walkWarps refused=$walkWarpFails)" }
	}

	override fun onHandOver(why: String) = walk.onHandOver(why)

	override fun holdsAbility(): Boolean = walk.holdsAbility()

	/**
	 * No throw past the commission's end ([AutoMinerCommissions.pickobulusWaste]): it waits for the next commission. With
	 * the walker on, [PickobulusPolicy] decides whether this throw goes now or the ready ability is held for a better spot
	 * (the next one the walker finds); a throw is worth the mining ticks it saves on the commission's ore.
	 */
	override fun throwHoldMs(aim: AutoMinerTargeting.PickobulusAim, plan: AutoMinerPlan.Plan, nowMs: Long, readySeenMs: Long, cooldownMs: Long): Long {
		abilityValue = Double.NaN
		val waste = commission?.let { AutoMinerCommissions.pickobulusWaste(it, aim.targetBlocks) }
		if (waste != null) {
			AutoMinerDebug.sink.writeThrottled("pickoWaste", 100, "ABILITY Pickobulus held back: $waste")
			return PICKOBULUS_WASTE_RECHECK_MS
		}
		if (!walkAllowed()) return 0L
		val value = aim.targetBlocks * (plan.families.map(MinerWalk::oreTicks).average().takeUnless { it.isNaN() } ?: 0.0)
		val readyTicks = if (readySeenMs == 0L) 0 else ((nowMs - readySeenMs) / MS_PER_TICK).toInt()
		val decision = PickobulusPolicy.decide(value, readyTicks, cooldownMs / MS_PER_TICK, pickobulusPolicy)
		AutoMinerDebug.sink.writeThrottled(
			"pickobulus-policy", POLICY_LOG_TICKS,
			"PICKOBULUS policy $decision value=${AutomationDebug.d2(value)}t blocks=${aim.targetBlocks} ready=${readyTicks}t " +
				"average=${AutomationDebug.d2(pickobulusPolicy.average)} cooldown=${cooldownMs / 1000}s",
		)
		if (decision != PickobulusPolicy.Decision.THROW) return PICKOBULUS_HOLD_RECHECK_MS
		abilityValue = value
		return 0L
	}

	override fun onThrowUsed() {
		if (!abilityValue.isNaN()) pickobulusPolicy.observeThrow(abilityValue)
	}

	/** The walk's events after its own counts ([MinerWalk]): the way out of the camp and the warps. */
	private fun onWalkEvent(event: CommissionWalker.Event) {
		val trip = event.trip
		if (leavingCamp && ((event.kind == "TRIP" && event.detail == "end") || event.kind == "NO_SPOT")) {
			leavingCamp = false
			AutoMinerDebug.log { "CAMP left (${event.kind.lowercase(Locale.ROOT)}): the player-nearby failsafe is on again" }
		}
		when (event.kind) {
			// WARP: an etherwarp; AOTV: an instant transmission (the plain right click).
			"WARP", "AOTV" -> {
				AutoMinerDebug.log { "WALK ${event.kind} #${trip?.id ?: 0} ${event.detail}" }
				when {
					event.detail.startsWith("landed") -> {
						walkWarps++
						if (event.kind == "AOTV") walkTransmissions++
						toolBack = true
					}
					event.detail.startsWith("elsewhere") -> {
						walkWarps++
						if (event.kind == "AOTV") walkTransmissions++
						toolBack = true
					}
					event.detail.startsWith("refused") || event.detail.startsWith("failed") -> {
						walkWarpFails++
						toolBack = true
					}
				}
			}
		}
	}

	/**
	 * The walk's own warps, and Hypixel taking a frozen player to the Base Camp: its chat line, or the Cold close to 100
	 * just before (the line may come after the teleport), and the feet now near the camp's warp point.
	 */
	override fun expectsTeleport(tick: Long): Boolean {
		if (walker.ownTeleport(tick)) return true
		val now = System.currentTimeMillis()
		if (now - frozeMs >= FROZEN_TELEPORT_WINDOW_MS && now - nearFrozenMs >= FROZEN_TELEPORT_WINDOW_MS) return false
		val player = Minecraft.getInstance().player ?: return false
		val dx = player.x - CAMP_X
		val dz = player.z - CAMP_Z
		return dx * dx + dz * dz <= CAMP_RADIUS * CAMP_RADIUS && kotlin.math.abs(player.y - CAMP_Y) <= CAMP_RADIUS
	}

	override fun describeTeleports(tick: Long): String? =
		walker.lastWarpClickTick.takeIf { it >= 0 }?.let { "the walk's last AOTV click ${tick - it}t ago" }

	// ── Travel into the Glacite Tunnels ──────────────────────────────

	/** At the Dwarven Base Camp (the sidebar zone): the gate to the Glacite Tunnels, without ore of its own. */
	private fun atBaseCamp(): Boolean = AutoMinerBot.atBaseCamp()

	/** The camp warp's destination ([CampWarp]): the Base Camp, or already the tunnels. */
	private fun atCampOrTunnels(): Boolean =
		!LocationTracker.isInMineshaft && AutoMinerBot.miningIsland() == IslandType.DWARVEN_MINES && (atBaseCamp() || AutoMinerBot.inGlaciteTunnels())

	/** The Glacite Tunnels' ores count here: in the tunnels, or at the Base Camp on the way into them. */
	private fun glaciteHere(): Boolean = AutoMinerBot.inGlaciteTunnels() || atBaseCamp()

	/** Nothing is mined at the Base Camp: the walker heads for the tunnels' ore. */
	override fun pausesPicks(): Boolean = atBaseCamp()

	/**
	 * A start that warps to the Base Camp first ([CampWarp], la 2026-12-20): anywhere on SkyBlock away from the camp and
	 * the tunnels, never from inside a Glacite Mineshaft.
	 */
	private fun needsCampWarp(): Boolean =
		LocationTracker.isOnHypixelSkyBlock && !LocationTracker.isInMineshaft && !atCampOrTunnels()

	/**
	 * TRAVEL: `/warp camp` ([CampWarp]) until the player stands at the Base Camp (or in the tunnels); then the run goes on
	 * as a start there. The engine keeps the failsafes off the warp's move and server change meanwhile.
	 */
	override fun tickTravel(client: Minecraft) {
		val player = client.player
		val now = System.currentTimeMillis()
		// After a server change (a restart's evacuation into limbo, a lobby or the hub) nothing is sent before SkyBlock is
		// back and its location had a moment to settle.
		if (!LocationTracker.isOnHypixelSkyBlock) {
			if (offSkyBlockSinceMs == 0L) offSkyBlockSinceMs = now
			if (now - offSkyBlockSinceMs > OFF_SKYBLOCK_TIMEOUT_MS) {
				AutoMinerBot.stop("not back on SkyBlock ${OFF_SKYBLOCK_TIMEOUT_MS / 1000} s after ${returnWhy.ifEmpty { "the warp" }}", BotStopCause.END)
			}
			return
		}
		offSkyBlockSinceMs = 0L
		if (now - travelWorldMs < WORLD_SETTLE_MS) return
		when (val result = campWarp.tick(client, now)) {
			CampWarp.Result.Running -> Unit
			CampWarp.Result.Arrived -> {
				val here = player ?: return
				AutoMinerBot.adoptPlace(here)
				commissionSource = null
				AutoMinerDebug.log { "CAMP WARP arrived at ${AutomationDebug.xyz(here.x, here.y, here.z)} zone='${LocationTracker.currentZone}' after ${campWarp.sends} send(s)" }
				AutoMinerBot.announce(
					when {
						!atBaseCamp() -> "in the Glacite Tunnels."
						returnWhy.isNotEmpty() -> "back at the Dwarven Base Camp: off into the Glacite Tunnels again."
						else -> "at the Dwarven Base Camp: off into the Glacite Tunnels."
					},
				)
				if (atBaseCamp()) campStartTick = HotbarSwapGuard.currentTick() else leavingCamp = false
				returnWhy = ""
				campWarpActive = false
				resumeTool("arrived at the Dwarven Base Camp")
			}
			is CampWarp.Result.Failed -> {
				campWarpActive = false
				AutoMinerBot.stop("couldn't warp to the Dwarven Base Camp: ${result.reason}", BotStopCause.END)
			}
		}
	}

	/**
	 * A world change in a travel, or the restart's evacuation the engine switched to TRAVEL for ([expectsWorldChange]):
	 * the way back starts there once SkyBlock is back, the player-nearby guard on (la 2026-12-20).
	 */
	override fun onTravelWorldChange() {
		walker.stop()
		val now = System.currentTimeMillis()
		travelWorldMs = now
		if (!campWarpActive) beginReturn("the server restarted", guardOff = false, switchState = false)
	}

	/** Hypixel announced a restart of this server (chat or the sidebar countdown) a short while ago. */
	override fun expectsWorldChange(): Boolean =
		LocationTracker.serverClosingSeconds >= 0 || (restartSeenMs > 0L && System.currentTimeMillis() - restartSeenMs < RESTART_WINDOW_MS)

	override fun onMessage(text: String, overlay: Boolean) {
		// Hypixel's refusal of a warp may come in the chat or the action bar (mana).
		walker.onMessage(text)
		val now = System.currentTimeMillis()
		if (AutoMinerBot.state == AutoMinerBot.State.TRAVEL && !overlay) campWarp.onMessage(text, now)
		if (overlay) return
		val plain = net.minecraft.ChatFormatting.stripFormatting(text).orEmpty().trim()
		when {
			plain.startsWith(RESTART_ANNOUNCEMENT) -> {
				if (restartSeenMs == 0L || now - restartSeenMs > RESTART_WINDOW_MS) AutoMinerDebug.log { "RESTART announced: '$plain'" }
				restartSeenMs = now
			}
			plain.contains(FROZE_TO_DEATH) -> {
				frozeMs = now
				// Hypixel already took the player to the Base Camp (or is about to): the way out starts from there.
				val state = AutoMinerBot.state
				if (state != AutoMinerBot.State.TRAVEL && state != AutoMinerBot.State.CLAIM) beginReturn("froze to death", guardOff = true)
			}
		}
	}

	/**
	 * The Cold at [COLD_RETURN_AT] or more in the tunnels (la 2026-12-20: travel back after the cold): before it reaches
	 * 100 and Hypixel takes the player away, the run warps to the Base Camp, whose campfire warms them up, and walks back
	 * in. Not while a Pickobulus throw is in flight; once per cold spell ([coldArmed]). True when the return began.
	 */
	private fun checkCold(): Boolean {
		val cold = LocationTracker.currentCold
		val now = System.currentTimeMillis()
		if (cold >= COLD_NEAR_FROZEN) nearFrozenMs = now
		if (cold <= COLD_REARM) coldArmed = true
		if (!coldArmed || cold < COLD_RETURN_AT || atBaseCamp() || AutoMinerBot.state == AutoMinerBot.State.ABILITY) return false
		coldArmed = false
		beginReturn("the Cold reached $cold", guardOff = true)
		return true
	}

	/**
	 * Warps back to the Base Camp ([CampWarp]) and walks into the tunnels again from there ([why] for the chat and the
	 * logs). [guardOff]: the player-nearby failsafe rests until the way out of the camp ends ([leavingCamp]).
	 * [switchState]: the engine still has to stop mining and switch to TRAVEL (it did itself for a restart).
	 */
	private fun beginReturn(why: String, guardOff: Boolean, switchState: Boolean = true) {
		val now = System.currentTimeMillis()
		walker.stop()
		commission = null
		commissionSource = null
		leavingCamp = guardOff
		campStartTick = -1L
		campToOreTicks = -1L
		campWarpActive = true
		offSkyBlockSinceMs = 0L
		returnWhy = why
		if (why.startsWith("the server")) restartReturns++ else coldReturns++
		// To warm up the Base Camp itself counts, not the tunnels the player stands in.
		campWarp.begin(now, campOnly = true)
		if (switchState) AutoMinerBot.travel(why)
		AutoMinerDebug.log { "RETURN $why: warping to the Base Camp (player-nearby guard ${if (guardOff) "off" else "on"} on the way out)" }
		AutoMinerBot.announce("$why: warping to the Dwarven Base Camp, then back into the Glacite Tunnels.")
	}

	/** Stop at Mineshaft: the run ends at the portal; off, the chat says so and the macro goes on. The sound plays either way. */
	override fun onPortal() {
		if (CommissionMacroOptions.stopAtMineshaft) {
			AutoMinerBot.stop("found a Glacite Mineshaft portal", BotStopCause.END)
		} else {
			AutoMinerBot.announce("a Glacite Mineshaft portal appeared: going on (Stop at Mineshaft is off).")
		}
		AutoMinerBot.alarm(CommissionMacroOptions.mineshaftSound, AutoMinerBot.PORTAL_ALERT_REPEATS, AutoMinerBot.PORTAL_ALERT_INTERVAL_TICKS)
	}

	/**
	 * What the walker may teleport with ([CommissionWalker.WarpGear]): with the AOTV Travel option on, the hotbar's
	 * Aspect of the Void or End ([HideonleafItems.findAotv], one with Etherwarp first) for an etherwarp when it has
	 * Etherwarp and the mana for one, and for an instant transmission when it has the mana for that, read from the
	 * action bar ([HideonleafItems.currentMana]; unknown mana tries, a refusal then pauses the warps). Neither: the walk
	 * goes on foot (la 2026-12-20).
	 */
	private fun warpGear(): CommissionWalker.WarpGear? {
		if (!CommissionMacroOptions.etherwarp) {
			noteGear("AOTV Travel is off: walking")
			return null
		}
		val player = Minecraft.getInstance().player ?: return null
		val aotv = HideonleafItems.findAotv(player)
		if (aotv == null) {
			noteGear("no Aspect of the Void or End in the hotbar: walking")
			return null
		}
		val mana = HideonleafItems.currentMana()
		val etherwarp = aotv.etherwarp && mana !in 0 until aotv.etherwarpManaCost
		val transmission = mana !in 0 until aotv.transmissionManaCost
		noteGear(
			when {
				!transmission -> "$mana mana is not enough for a transmission (${aotv.transmissionManaCost}): walking"
				etherwarp -> "etherwarps and transmissions"
				aotv.etherwarp -> "$mana mana: transmissions only until an etherwarp's ${aotv.etherwarpManaCost}"
				else -> "no Etherwarp on the Aspect: transmissions only"
			},
		)
		if (!etherwarp && !transmission) return null
		return CommissionWalker.WarpGear(
			if (etherwarp) aotv.slot else -1, aotv.etherwarpRange, if (transmission) aotv.slot else -1, aotv.transmissionRange,
		)
	}

	/** Logs what the walk may teleport with (or why it goes on foot) once per change. */
	private fun noteGear(note: String) {
		if (note == gearNote) return
		gearNote = note
		AutoMinerDebug.log { "WARP GEAR $note" }
	}

	// ── HUD and status ───────────────────────────────────────────────

	override fun stateLabel(state: AutoMinerBot.State): String? = when {
		state == AutoMinerBot.State.TRAVEL -> "Warping to the Dwarven Base Camp"
		state == AutoMinerBot.State.WALKING && walker.phase == CommissionWalker.Phase.WARPING -> "Etherwarping to ore"
		else -> null
	}

	override fun hudLines(lines: MutableList<String>) {
		lines += commission?.let { "Commission: ${it.name} ${progress(it)}" } ?: "Commission: none in reach"
	}

	/** `/xclipsen dev commissionmacro status` (after the engine's part), with the player's live movement attributes. */
	override fun statusLine(): String {
		val worked = commission
		val attributes = Minecraft.getInstance().player?.let { WalkPhysics.read(it).statusText() } ?: "no player"
		return "commission=${worked?.let { "'${it.name}' ${progress(it)}" } ?: "none"} attributes($attributes) " +
			"nearbyGuard=${if (leavingCamp) "off (way out of the camp)" else "on"} " +
			"walk=${if (walkAllowed()) "on" else "off"} ${walk.statusText()} warps=$walkWarps (transmissions=$walkTransmissions) " +
			"warpFails=$walkWarpFails camp=${if (atBaseCamp()) "here" else "no"} campToOre=${campToOreTicks}t " +
			"campWarp(${campWarp.statusLine()}) gear='${gearNote.ifEmpty { "ok" }}' " +
			"cold=${LocationTracker.currentCold} (return at $COLD_RETURN_AT, ${if (coldArmed) "armed" else "after a return"}) " +
			"returns(cold=$coldReturns restart=$restartReturns${if (returnWhy.isEmpty()) "" else ", now: $returnWhy"}) " +
			"restart=${if (expectsWorldChange()) "announced (${LocationTracker.serverClosingSeconds}s)" else "none"} " +
			"pace=${pace.statusText()} pickobulusAverage=${AutomationDebug.d2(pickobulusPolicy.average)}t walker(${walker.statusLine()}) " +
			"claims=$claimed in $claimTrips trips (${AutoMinerClaimTrip.statusLine()})"
	}

	/** Chooses the commission again at least this often, and after a step onto another block this often at most. */
	private const val COMMISSION_RECHECK_TICKS = 20L
	private const val MOVING_RECHECK_TICKS = 4L
	/** An ore the walker found no spot for is not walked to again for this long. */
	private const val WALK_NO_SPOT_MS = 60_000L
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
	private const val FROZE_TO_DEATH = "You froze to death"
	/** Hypixel's restart announcement; the evacuation's world change within [RESTART_WINDOW_MS] is expected. */
	private const val RESTART_ANNOUNCEMENT = "[Important] This server will restart soon"
	private const val RESTART_WINDOW_MS = 5 * 60_000L
	/** After a world change in a travel, the sidebar and the location settle this long before a warp. */
	private const val WORLD_SETTLE_MS = 3_000L
	/** Limbo or a lobby this long after a restart: the run stops (with a chat line) instead of waiting on. */
	private const val OFF_SKYBLOCK_TIMEOUT_MS = 90_000L
	/** Where the Glacite Tunnels begin (block z; the Mithril rows end around 207, Bobby cache of 2026-12-19). */
	private const val GLACITE_TUNNELS_MIN_Z = 208
	private const val MS_PER_TICK = 50.0
	/** A throw past the commission's end is looked at again after this long; one the policy holds after this. */
	private const val PICKOBULUS_WASTE_RECHECK_MS = 5_000L
	private const val PICKOBULUS_HOLD_RECHECK_MS = 1_000L
	private const val POLICY_LOG_TICKS = 20
}
