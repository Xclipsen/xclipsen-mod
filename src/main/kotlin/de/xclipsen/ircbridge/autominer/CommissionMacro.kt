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
import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import de.xclipsen.ircbridge.autominer.walk.WalkPhysics
import de.xclipsen.ircbridge.hideonleaf.HideonleafItems
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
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
 * - Travel: with none of that ore in reach the [CommissionWalker] walks to the next good spot for it, etherwarps along
 *   long ways and uses the AOTV's plain transmission along straight stretches (the AOTV Travel option and the mana for
 *   each, [warpGear]); vanilla movement keys only, the player's own keys win at once and it walks on [WALK_YIELD_MS]
 *   after they let go. A walk that gives up
 *   [WALK_MAX_GIVE_UPS] times in a row, stands still for [WALK_STILL_TICKS] or falls further than a planned drop
 *   allows ([de.xclipsen.ircbridge.autominer.walk.WalkPhysics.maxFall], from the live fall attributes),
 *   or a warp that lands somewhere else, stops the run as a failsafe.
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

	private val walker = CommissionWalker(::walkFamily, stepsRotation = false) { line -> AutoMinerDebug.log { "WALKER $line" } }
		.also {
			it.listener = ::onWalkEvent
			it.warpGear = ::warpGear
		}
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
	private var walkGiveUps = 0
	/** Commission ores the walker found no spot for, until when they are not walked to again (another commission is). */
	private val walkNoSpot = HashMap<String, Long>()
	/** Last tick the walk moved the player (or did not drive the keys). */
	private var walkMoveTick = 0L
	private var walkTrips = 0
	private var walkArrivals = 0
	/** When the last walk arrived; a Pickobulus throw waits for the player to stand ([walkSettling]). */
	private var walkEndTick = Long.MIN_VALUE / 2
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
		walker.stop()
		AutoMinerClaimTrip.cancel(Minecraft.getInstance())
		commission = null
		commissionSource = null
	}

	private fun reset() {
		commission = null
		commissionSource = null
		commissionCheckTick = Long.MIN_VALUE / 2
		commissionCheckPos = null
		walker.stop()
		walkGiveUps = 0
		walkNoSpot.clear()
		walkMoveTick = 0L
		walkTrips = 0
		walkArrivals = 0
		walkEndTick = Long.MIN_VALUE / 2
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
	 * Fastest commission first (la 2026-12-20): the estimated ticks to finish [commission] here: the blocks it still needs
	 * (its amount left; drops per block are not known, so one each) times their mining ticks, plus the way to its ore:
	 * none in reach, else the best listed spot's distance ([GlaciteSpots]) at the walk's pace. Null when the amount is
	 * unknown (the most advanced then).
	 */
	private fun ticksLeft(commission: CommissionTracker.Commission, inReach: Set<String>, player: LocalPlayer): Double? {
		val family = commission.family ?: return null
		val left = commission.left ?: return null
		val travel = if (family in inReach) {
			0.0
		} else {
			GlaciteSpots.best(listOf(family), player.x, player.y, player.z, walker.ticksPerBlock(), oreTicks(family), 0.0) { false }
				?.let { spot -> spot.distanceTo(player.x, player.y, player.z) * GlaciteSpots.DETOUR * walker.ticksPerBlock() }
				?: return null
		}
		return left * oreTicks(family) + travel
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

	/**
	 * The player held one of their own movement keys, or acted themselves (a turn of the free mouse, an own press while
	 * waiting, an own hotbar change), within the last [WALK_YIELD_MS]: their input wins, no walk starts or goes on.
	 */
	private fun playerActive(now: Long): Boolean =
		now - AutoMinerBot.playerInputMs < WALK_YIELD_MS ||
			(HotbarSwapGuard.currentTick() - AutoMinerBot.lastPlayerInputTick) * MS_PER_TICK < WALK_YIELD_MS

	/** The run's tool is in hand (not another item the player took, such as the AOTV): only then the walker walks. */
	private fun toolInHand(client: Minecraft): Boolean = client.player?.inventory?.selectedSlot == AutoMinerBot.toolSlot

	/** Ore families as the Glacite Tunnels know them (the walker indexes them itself). */
	private fun walkFamily(state: BlockState): String? = HypixelOres.family(state.block, IslandType.DWARVEN_MINES, true)

	private fun walkSettings(): CommissionWalker.Settings? {
		val families = AutoMinerBot.plan?.families?.takeIf { it.isNotEmpty() } ?: return null
		val ticksPerOre = families.map(::oreTicks).average() + WALK_TURN_TICKS
		// Spots far enough from other players that walking there does not trip the nearby-player failsafe.
		val radius = settings.playerRadius.takeIf { it > 0.0 }?.plus(WALK_PLAYER_MARGIN) ?: (WALK_PLAYER_MARGIN * 2)
		return CommissionWalker.Settings(
			families, ticksPerOre, playerRadius = radius, allowed = { cell -> BlockPos.getZ(cell) >= GLACITE_TUNNELS_MIN_Z }, farSpots = true,
		)
	}

	/** Mining ticks of one block of [family] at the known Mining Speed (an assumed one before it is known). */
	private fun oreTicks(family: String): Double {
		val strength = HypixelOres.strength(if (family == GLACITE) Blocks.PACKED_ICE else Blocks.AIR, family)
		return HypixelOres.miningTicks(strength, MiningSpreadFeature.miningSpeed(family) ?: ASSUMED_MINING_SPEED).toDouble()
	}

	/**
	 * While waiting: after [WALK_DELAY_TICKS] without ore in reach and [WALK_YIELD_MS] without the player's own input
	 * ([playerActive]), with the tool in hand ([toolInHand]; never during a claim trip, which runs before this), the
	 * walker searches the next spot of the commission's ore; once it walks, so does the run: the state leaves WAITING,
	 * so the mouse is locked again while the walker turns the camera. True when the walk took this tick.
	 */
	override fun tickWaiting(client: Minecraft, nowMs: Long): Boolean {
		if (!walkAllowed()) {
			if (walker.phase != CommissionWalker.Phase.IDLE) walker.stop()
			return false
		}
		if (playerActive(nowMs)) {
			walker.pause("your own input")
			return false
		}
		if (!toolInHand(client)) {
			walker.pause("another item in hand")
			return false
		}
		val settings = walkSettings() ?: return false
		val phase = walker.phase
		val starting = phase == CommissionWalker.Phase.IDLE || phase == CommissionWalker.Phase.ARRIVED || phase == CommissionWalker.Phase.PAUSED
		if (starting && AutoMinerBot.stateTicks < WALK_DELAY_TICKS) return false
		when {
			phase == CommissionWalker.Phase.IDLE -> walker.start(settings)
			walker.settings?.families != settings.families -> walker.retarget(settings)
			phase == CommissionWalker.Phase.ARRIVED -> walker.requestSpot()
			phase == CommissionWalker.Phase.PAUSED -> walker.resume()
		}
		walker.tick(client)
		if (walker.phase == CommissionWalker.Phase.NO_SPOT) onNoSpot(nowMs)
		if (!walker.isWalking) return false
		walkMoveTick = HotbarSwapGuard.currentTick()
		AutoMinerBot.setState(AutoMinerBot.State.WALKING, "walking to ${settings.families.sorted().joinToString("/")}")
		return true
	}

	override fun idleNote(nowMs: Long): String = if (walkNoSpot.values.any { it > nowMs }) " (none found within walking distance)" else ""

	/**
	 * Walking to the next spot: the attack key stays up, the player's movement keys take over at once, and the walk's
	 * own failsafes (falls, a walk stuck again and again or standing still, a warp landing elsewhere) stop the run.
	 * Arrived, the engine mines.
	 */
	override fun tickWalking(client: Minecraft, player: LocalPlayer) {
		AutomationInput.releaseAttack()
		val now = System.currentTimeMillis()
		if (!walkAllowed()) {
			walker.stop()
			AutoMinerBot.setState(AutoMinerBot.State.MINING, "walk not allowed here")
			return
		}
		// The walker's own warp holds the AOTV, and the tool goes back in hand right after it ([toolBack]).
		val ownItem = walker.phase == CommissionWalker.Phase.WARPING || toolBack
		if (playerActive(now) || (!toolInHand(client) && !ownItem)) {
			walker.pause("your own input")
			AutoMinerBot.setState(AutoMinerBot.State.MINING, "your own input")
			return
		}
		val settings = walkSettings()
		if (settings != null && walker.settings?.families != settings.families) walker.retarget(settings)
		walker.tick(client)
		walker.failure?.let { reason ->
			AutoMinerBot.failsafe.record("teleport", reason, "stop")
			AutoMinerBot.stop("unexpected teleport after the walk's etherwarp ($reason)", BotStopCause.FAILSAFE)
			return
		}
		if (toolBack && walker.phase != CommissionWalker.Phase.WARPING && AutomationInput.selectHotbar(player, AutoMinerBot.toolSlot)) toolBack = false
		val tick = HotbarSwapGuard.currentTick()
		if (player.fallDistance > walker.physics.maxFall) {
			val fell = String.format(Locale.ROOT, "%.1f", player.fallDistance)
			AutoMinerBot.failsafe.record("walk", "fell $fell blocks", "stop")
			AutoMinerBot.stop("fell $fell blocks while walking", BotStopCause.FAILSAFE)
			return
		}
		if (walkGiveUps >= WALK_MAX_GIVE_UPS) {
			AutoMinerBot.failsafe.record("walk", "gave up $walkGiveUps walks in a row", "stop")
			AutoMinerBot.stop("the walk got stuck $walkGiveUps times in a row", BotStopCause.FAILSAFE)
			return
		}
		// Only ticks the walker drives the keys count as standing still (not its searches).
		if (!walker.isWalking || AutoMinerBot.lastMoveTick == tick) {
			walkMoveTick = tick
		} else if (tick - walkMoveTick > WALK_STILL_TICKS) {
			AutoMinerBot.failsafe.record("walk", "no movement for ${(tick - walkMoveTick) / TICKS_PER_SECOND} s", "stop")
			AutoMinerBot.stop("the walk did not move for ${(tick - walkMoveTick) / TICKS_PER_SECOND} s", BotStopCause.FAILSAFE)
			return
		}
		if (walker.phase == CommissionWalker.Phase.NO_SPOT) onNoSpot(now)
		when (walker.phase) {
			CommissionWalker.Phase.ARRIVED -> AutoMinerBot.setState(AutoMinerBot.State.MINING, "arrived")
			CommissionWalker.Phase.NO_SPOT, CommissionWalker.Phase.IDLE, CommissionWalker.Phase.PAUSED ->
				AutoMinerBot.setState(AutoMinerBot.State.MINING, "walk ${walker.phase}")
			else -> Unit
		}
	}

	/**
	 * The walker found no spot for the commission's ore within walking distance: that ore is skipped for
	 * [WALK_NO_SPOT_MS] and the commission is chosen again at once (another one whose ore the walker can reach).
	 */
	private fun onNoSpot(now: Long) {
		val families = walker.settings?.families.orEmpty()
		if (families.all { (walkNoSpot[it] ?: 0L) > now }) return
		families.forEach { walkNoSpot[it] = now + WALK_NO_SPOT_MS }
		commissionSource = null
		AutoMinerDebug.log { "WALK no spot for ${families.sorted()}: another commission for ${WALK_NO_SPOT_MS / 1000} s" }
	}

	override fun movesBody(): Boolean = walker.isWalking || walker.phase == CommissionWalker.Phase.SEARCHING

	override fun holdsMovementKeys(): Boolean = walker.isWalking

	/** Ore came into reach while the walker searched: its search started elsewhere; it searches again after this ore. */
	override fun onOreInReach() {
		if (walker.phase == CommissionWalker.Phase.SEARCHING || walker.phase == CommissionWalker.Phase.NO_SPOT) walker.pause("ore in reach")
	}

	override fun ignoresNearbyPlayers(): Boolean = leavingCamp

	override fun onBlockMined(tick: Long) {
		leavingCamp = false
		if (campStartTick < 0 || campToOreTicks >= 0) return
		campToOreTicks = tick - campStartTick
		AutoMinerDebug.log { "CAMP first ore ${campToOreTicks}t after the start at the Base Camp (warps=$walkWarps refused=$walkWarpFails)" }
	}

	/** The walk stops with the keys up; it goes on from here once the player rests with the tool ([tickWaiting]). */
	override fun onHandOver(why: String) = walker.pause(why)

	/**
	 * Just arrived from a walk and still moving (sliding on the ice, the camera still turning): the server's throw ray
	 * would start from a spot the aim was not made from, so the throw waits until the player stands, at most
	 * [WALK_THROW_SETTLE_TICKS].
	 */
	override fun holdsAbility(): Boolean {
		val tick = HotbarSwapGuard.currentTick()
		return tick - walkEndTick < WALK_THROW_SETTLE_TICKS && AutoMinerBot.isMoving(tick)
	}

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
		val value = aim.targetBlocks * (plan.families.map(::oreTicks).average().takeUnless { it.isNaN() } ?: 0.0)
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

	private fun onWalkEvent(event: CommissionWalker.Event) {
		val trip = event.trip
		if (event.kind == "TRIP" && event.detail == "end" && trip != null) {
			AutoMinerDebug.log {
				"WALK TRIP #${trip.id} ${trip.outcome} ${CommissionWalker.short(trip.from)}->${CommissionWalker.short(trip.spot)} " +
					"ticks=${trip.endTick - trip.startTick} walked=${AutomationDebug.d2(trip.walked)} planned=${AutomationDebug.d2(trip.plannedLength)} " +
					"ores=${trip.choice?.ores ?: 0} stalls=${trip.stalls} replans=${trip.replans} falls=${trip.falls} offPaths=${trip.offPaths}"
			}
		}
		if (leavingCamp && ((event.kind == "TRIP" && event.detail == "end") || event.kind == "NO_SPOT")) {
			leavingCamp = false
			AutoMinerDebug.log { "CAMP left (${event.kind.lowercase(Locale.ROOT)}): the player-nearby failsafe is on again" }
		}
		when (event.kind) {
			"TRIP" -> when (event.detail) {
				"start" -> walkTrips++
				"here" -> walkGiveUps = 0
				"end" -> if (event.trip?.outcome == "arrived") {
					walkEndTick = HotbarSwapGuard.currentTick()
					walkArrivals++
					walkGiveUps = 0
				}
			}
			"EXCLUDE" -> walkGiveUps++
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
			"walk=${if (walkAllowed()) "on" else "off"} trips=$walkTrips arrived=$walkArrivals giveUps=$walkGiveUps warps=$walkWarps (transmissions=$walkTransmissions) " +
			"warpFails=$walkWarpFails camp=${if (atBaseCamp()) "here" else "no"} campToOre=${campToOreTicks}t " +
			"campWarp(${campWarp.statusLine()}) gear='${gearNote.ifEmpty { "ok" }}' " +
			"cold=${LocationTracker.currentCold} (return at $COLD_RETURN_AT, ${if (coldArmed) "armed" else "after a return"}) " +
			"returns(cold=$coldReturns restart=$restartReturns${if (returnWhy.isEmpty()) "" else ", now: $returnWhy"}) " +
			"restart=${if (expectsWorldChange()) "announced (${LocationTracker.serverClosingSeconds}s)" else "none"} " +
			"pickobulusAverage=${AutomationDebug.d2(pickobulusPolicy.average)}t walker(${walker.statusLine()}) " +
			"claims=$claimed in $claimTrips trips (${AutoMinerClaimTrip.statusLine()})"
	}

	/** Chooses the commission again at least this often, and after a step onto another block this often at most. */
	private const val COMMISSION_RECHECK_TICKS = 20L
	private const val MOVING_RECHECK_TICKS = 4L
	/** Waiting this long without ore in reach starts a walk (two picks found nothing). */
	private const val WALK_DELAY_TICKS = 12
	/** The walker yields to the player's own movement keys and walks on this long after they let go. */
	private const val WALK_YIELD_MS = 2_000L
	/** Walk failsafes: walks given up in a row, ticks without movement while walking, and a fall deeper than the walker plans. */
	private const val WALK_MAX_GIVE_UPS = 3
	private const val WALK_STILL_TICKS = 300L
	/** An ore the walker found no spot for is not walked to again for this long. */
	private const val WALK_NO_SPOT_MS = 60_000L
	/** After an arrival the Pickobulus throw waits this long at most for the player to stand still (ticks). */
	private const val WALK_THROW_SETTLE_TICKS = 40L
	/** The turn and the dig start between two ores, added to their mining ticks for the walker's spot rating. */
	private const val WALK_TURN_TICKS = 6.0
	/** Spots keep this much more distance from other players than the nearby-player failsafe's radius. */
	private const val WALK_PLAYER_MARGIN = 4.0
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
	private const val GLACITE = "glacite"
	/** Mining Speed assumed before one is known (MiningScene's). */
	private const val ASSUMED_MINING_SPEED = 3000.0
	private const val TICKS_PER_SECOND = 20L
	private const val MS_PER_TICK = 50.0
	/** A throw past the commission's end is looked at again after this long; one the policy holds after this. */
	private const val PICKOBULUS_WASTE_RECHECK_MS = 5_000L
	private const val PICKOBULUS_HOLD_RECHECK_MS = 1_000L
	private const val POLICY_LOG_TICKS = 20
}
