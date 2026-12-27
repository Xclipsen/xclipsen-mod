package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.autominer.vein.VeinFeet
import de.xclipsen.ircbridge.autominer.vein.VeinLinePlanner
import de.xclipsen.ircbridge.autominer.vein.VeinMap
import de.xclipsen.ircbridge.autominer.vein.VeinSurvey
import de.xclipsen.ircbridge.autominer.walk.MinerWalk
import de.xclipsen.ircbridge.autominer.walk.OreSpots
import de.xclipsen.ircbridge.autominer.walk.OreTrips
import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * The stationary Auto Miner on the shared mining engine ([AutoMinerBot]): it works one vein where the player stands
 * ([AutoMinerPlan.resolve]), Mineshaft hunting in the Glacite Tunnels when that is on, and the Mithril Gourmand. It
 * never travels or claims; a Mineshaft portal ends a hunting run with the portal alarm.
 *
 * The vein (la 2026-12-20) is the ore under the crosshair at the start, else the most common ore in reach
 * ([AutoMinerTargets.veinOf]), and stays until the next start. With no ore in reach at the start it is chosen once some
 * is, while the player walks there.
 *
 * With none of the vein in reach the shared Walk to Ore ([MinerWalk]) walks to the best spot for it within
 * [WALK_RADIUS] blocks of where the run started (on foot, never further, no warps); with none there either it waits
 * with the mouse free until the vein grows back. While blocks of the vein mined there are due back ([VeinRegrowth]),
 * that wait does not count towards the idle stop; once none is, the idle stop ends the run as before.
 *
 * Of a Mithril vein it plans the standing line ([survey]) from its first block on, a slice per tick while it mines. Then the
 * feet work along it ([feet]): sneaking, in short bursts, back and forth over the whole vein. The player's own movement keys
 * or hands rest them; from beside the line the walk goes back to it ([lineCells]).
 */
internal object AutoMinerDriver : MinerDriver {
	override val settings: MinerSettings get() = AutoMinerOptions.engine
	override val toggleKey: KeyMapping get() = AutoMinerBot.toggleKey
	override val launcher: LauncherMacro get() = MacroLauncher.autoMiner
	override val followsGourmand: Boolean get() = true

	/** The vein of this run, null until chosen. */
	private var vein: Set<String>? = null
	/** How the vein was chosen ("crosshair" or "most common"), for the status. */
	private var veinSource = "none"
	private var nextVeinTryMs = 0L

	/** Where the run started (the feet): the walk keeps its spots within [WALK_RADIUS] of it. */
	private var startX = 0.0
	private var startY = 0.0
	private var startZ = 0.0
	private val walk = MinerWalk(HypixelOres::family, ::walkAllowed, ::walkSettings)
	/** The vein's blocks mined around the start, until they are due back. */
	private val regrowth = VeinRegrowth()
	/** The Mithril vein of this run and its standing line; empty while it mines no Mithril. */
	val survey = VeinSurvey()
	private var nextSurveyMs = 0L
	private val feet = VeinFeet()
	/** Where the walk may lead while there is a line: onto it. */
	private var lineCells: LongOpenHashSet? = null
	/** The blocks of the run's throws, and of the one going now. */
	private val throws = PickobulusPolicy.State()
	private var throwOre = 0

	override fun startBlocker(): String? = when {
		AutoMinerBot.miningIsland() == null -> "only works on the mining islands"
		AutoMinerBot.atBaseCamp() -> "the Dwarven Base Camp has no ore: go into the Glacite Tunnels first"
		else -> null
	}

	override fun plan(island: IslandType?, gourmand: Boolean): AutoMinerPlan.Plan {
		val glacite = island == IslandType.DWARVEN_MINES && AutoMinerBot.inGlaciteTunnels()
		return AutoMinerPlan.resolve(AutoMinerOptions.planSettings(), island, glacite, gourmand, vein.orEmpty())
	}

	override fun modeLabel(plan: AutoMinerPlan.Plan): String = when (plan.kind) {
		AutoMinerPlan.Kind.VEIN -> {
			val mode = if (plan.mode == AutoMinerTargeting.Mode.FASTEST) "Fastest" else "Best"
			"${vein?.let { "${AutoMinerTargets.veinLabel(it)} vein" } ?: "no vein yet"} ($mode)"
		}
		else -> super.modeLabel(plan)
	}

	override fun onStart(player: LocalPlayer, nowMs: Long): Boolean {
		vein = null
		veinSource = "none"
		nextVeinTryMs = 0L
		startX = player.x
		startY = player.y
		startZ = player.z
		walk.reset()
		regrowth.clear()
		clearSurvey()
		nextSurveyMs = 0L
		throws.reset()
		chooseVein(Minecraft.getInstance(), nowMs)
		return false
	}

	override fun onStop() {
		walk.stop()
		regrowth.clear()
		clearSurvey()
		vein = null
		veinSource = "none"
	}

	override fun beforeMining(client: Minecraft, player: LocalPlayer): Boolean {
		if (vein == null && System.currentTimeMillis() >= nextVeinTryMs) {
			chooseVein(client, System.currentTimeMillis())?.let { AutoMinerBot.announce("mining the ${AutoMinerTargets.veinLabel(it)} vein.") }
		}
		tickSurvey(client, player, System.currentTimeMillis())
		tickFeet(client, player)
		return true
	}

	private fun clearSurvey() {
		feet.stop()
		survey.clear()
		lineCells = null
	}

	/** The feet work along the line while the run mines (or waits for ore) with its tool and the player's hands rest; for an ability throw they stand still. */
	private fun tickFeet(client: Minecraft, player: LocalPlayer) {
		val state = AutoMinerBot.state
		val settle = state == AutoMinerBot.State.ABILITY || state == AutoMinerBot.State.SWITCH_TOOL
		val mining = state == AutoMinerBot.State.MINING || state == AutoMinerBot.State.WAITING
		val plan = AutoMinerBot.plan
		// Hunting Mineshafts takes every ore of the tunnels, on a Mithril vein along its line as well.
		val mithril = plan != null && plan.families.isNotEmpty() &&
			(plan.families.all { it in AutoMinerTargets.MITHRIL_VEIN } || plan.huntsMineshafts && vein == AutoMinerTargets.MITHRIL_VEIN)
		if (!mithril || walk.holdsMovementKeys() || !(settle || mining && MinerWalk.toolInHand(client)) || MinerWalk.playerActive(System.currentTimeMillis()) || player.abilities.flying) {
			feet.letGo()
			return
		}
		feet.tick(client, player, survey, AutoMinerBot.targetBlock, settle, goOn = AutoMinerBot.lacksThrow)
	}

	/** Plans the line of the Mithril vein the run mines; a player who left that vein gets a new one. */
	private fun tickSurvey(client: Minecraft, player: LocalPlayer, nowMs: Long) {
		if (survey.tick()) {
			AutoMinerDebug.log { "LINE ${survey.traceLine()}" }
			lineCells = survey.line?.cells()
		}
		survey.map?.let { map -> if (player.distanceToSqr(Vec3.atCenterOf(BlockPos.of(map.start))) > VeinMap.RADIUS * VeinMap.RADIUS) clearSurvey() }
		if (survey.line != null || survey.status == VeinLinePlanner.Status.RUNNING || nowMs < nextSurveyMs) return
		val ore = AutoMinerBot.targetBlock ?: return
		val level = client.level ?: return
		if (VeinMap.kindOf(level.getBlockState(ore)) == VeinMap.NONE) return
		nextSurveyMs = nowMs + SURVEY_RETRY_MS
		survey.begin(client, ore, steps = true)
	}

	override fun idleNote(nowMs: Long): String = when {
		vein == null -> " (no ore in reach to choose a vein)"
		walk.walker.phase == OreTrips.Phase.NO_SPOT -> " (none within ${WALK_RADIUS.toInt()} blocks of the start)"
		else -> ""
	}

	override fun regrowthDue(nowMs: Long): Int = regrowth.due(nowMs)

	/**
	 * Blocks of the plan's ore in the vein or within [REGROWTH_RADIUS] of the start: mined ones (by the run, its Pickobulus, spread or
	 * others) are due back after the island's regrowth time, and leave the count when they are ore again.
	 */
	override fun onBlockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		survey.onBlockChanged(pos, newState)
		val dx = pos.x + 0.5 - startX
		val dy = pos.y + 0.5 - startY
		val dz = pos.z + 0.5 - startZ
		val inVein = (survey.map?.indexOf(pos.asLong()) ?: -1) >= 0
		if (!inVein && dx * dx + dy * dy + dz * dz > REGROWTH_RADIUS * REGROWTH_RADIUS) return
		if (!MiningSpreadFeature.isMined(oldState, newState)) {
			if (HypixelOres.family(newState) != null) regrowth.grew(pos.asLong())
			return
		}
		val family = HypixelOres.family(oldState)?.takeIf { AutoMinerBot.plan?.families?.contains(it) == true } ?: return
		val island = AutoMinerBot.miningIsland()
		val regrowthMs = VeinRegrowth.regrowthMs(island, island == IslandType.DWARVEN_MINES && AutoMinerBot.inGlaciteTunnels(), family) ?: return
		regrowth.mined(pos.asLong(), System.currentTimeMillis(), regrowthMs)
	}

	override fun statusLine(): String =
		"vein=${vein?.let(AutoMinerTargets::veinLabel) ?: "none"} veinBy=$veinSource regrowthDue=${regrowth.due(System.currentTimeMillis())} " +
			"walk(${if (walkAllowed()) "on" else "off"} start=${AutomationDebug.xyz(startX, startY, startZ)} radius=$WALK_RADIUS " +
			"${walk.statusText()} walker(${walk.walker.statusLine()})) line(${survey.statusLine()}) feet(${feet.statusLine()})"

	// ── Walk to Ore ──────────────────────────────────────────────────

	/** The walk may run with ore to mine in this tick's plan (the vein, the Gourmand's Mithril, the tunnel ores). */
	private fun walkAllowed(): Boolean {
		val current = AutoMinerBot.plan ?: return false
		return current.families.isNotEmpty() && AutoMinerBot.miningIsland() != null && !AutoMinerBot.atBaseCamp()
	}

	/** The plan's ore; spots only on the line, without one within [WALK_RADIUS] of the start, the ores they count anywhere in reach of them. */
	private fun walkSettings(): OreTrips.Settings? {
		val families = AutoMinerBot.plan?.families?.takeIf { it.isNotEmpty() } ?: return null
		return OreTrips.Settings(
			families, MinerWalk.ticksPerOre(families), playerRadius = MinerWalk.SPOT_PLAYER_RADIUS,
			searchBlocks = WALK_SEARCH_BLOCKS, wideSearchNodes = WALK_WIDE_SEARCH_NODES, wideSearchBlocks = WALK_WIDE_SEARCH_BLOCKS,
			spotAllowed = { cell -> lineCells?.contains(cell) ?: MinerWalk.withinRadius(cell, startX, startY, startZ, WALK_RADIUS) },
		)
	}

	/** On the line the feet find the next ore themselves; the walk only brings the player back to it. */
	override fun tickWaiting(client: Minecraft, nowMs: Long): Boolean = (!feet.isActive || feet.needsWalk) && walk.tickWaiting(client, nowMs)

	override fun tickBetweenOres(client: Minecraft, player: LocalPlayer): Boolean = feet.leadOn(player)

	override fun plannedOrder(): AutoMinerTargeting.PlannedOrder? = feet.order

	override fun pausesPicks(): Boolean = feet.isLost

	override fun tickWalking(client: Minecraft, player: LocalPlayer) = walk.tickWalking(client, player)

	override fun movesBody(): Boolean = walk.movesBody() || feet.isActive

	override fun holdsMovementKeys(): Boolean = walk.holdsMovementKeys() || feet.isActive

	override fun onOreInReach() = walk.onOreInReach()

	override fun onHandOver(why: String) = walk.onHandOver(why)

	override fun holdsAbility(): Boolean = walk.holdsAbility()

	/** On the line a ready throw waits for a denser spot the feet come by soon ([PickobulusPolicy], a throw's worth in blocks). */
	override fun throwHoldMs(aim: AutoMinerTargeting.PickobulusAim, plan: AutoMinerPlan.Plan, nowMs: Long, readySeenMs: Long, cooldownMs: Long): Long {
		throwOre = aim.targetBlocks
		if (!feet.isActive) return 0L
		val readyTicks = if (readySeenMs == 0L) 0 else ((nowMs - readySeenMs) / MS_PER_TICK).toInt()
		val cooldown = cooldownMs / MS_PER_TICK
		val usual = throws.average.takeUnless { it.isNaN() } ?: USUAL_THROW
		val began = System.nanoTime()
		val ahead = if (readyTicks < THROW_OPTIONS.maxHoldTicks) feet.throwAhead(aim.targetBlocks, usual / cooldown) else null
		val lookedMs = (System.nanoTime() - began) / 1.0E6
		val decision = PickobulusPolicy.decide(
			aim.targetBlocks.toDouble(), readyTicks, cooldown, throws, THROW_OPTIONS,
			aheadValue = ahead?.let { aim.targetBlocks + it.gain.toDouble() } ?: Double.NaN, aheadTicks = ahead?.ticks ?: Double.NaN,
		)
		AutoMinerDebug.log {
			"PICKOBULUS policy $decision blocks=${aim.targetBlocks} ahead=${ahead?.ore} (${ahead?.gain} more) in ${ahead?.ticks?.toInt()}t ready=${readyTicks}t average=${AutomationDebug.d2(throws.average)} looked=${AutomationDebug.d2(lookedMs)}ms"
		}
		return if (decision == PickobulusPolicy.Decision.THROW) 0L else THROW_RECHECK_MS
	}

	override fun onThrowUsed() = throws.observeThrow(throwOre.toDouble())

	/** The step out from under a block for a Pickobulus throw keeps to the walk's area too. */
	override fun allowsStandingAt(x: Double, y: Double, z: Double): Boolean = MinerWalk.withinRadius(x, y, z, startX, startY, startZ, WALK_RADIUS)

	override fun onPortal() {
		if (AutoMinerBot.plan?.huntsMineshafts != true) return
		AutoMinerBot.stop("found a Glacite Mineshaft portal", BotStopCause.END)
		AutoMinerBot.alarm(AutoMinerOptions.portalSound, AutoMinerBot.PORTAL_ALERT_REPEATS, AutoMinerBot.PORTAL_ALERT_INTERVAL_TICKS)
	}

	/** Chooses the vein from the crosshair or the ore in reach; null (and a later try) while neither has ore. */
	private fun chooseVein(client: Minecraft, nowMs: Long): Set<String>? {
		nextVeinTryMs = nowMs + VEIN_RETRY_MS
		val island = AutoMinerBot.miningIsland() ?: return null
		val glacite = island == IslandType.DWARVEN_MINES && AutoMinerBot.inGlaciteTunnels()
		val families = AutoMinerTargets.usable(AutoMinerTargets.VEIN_FAMILIES, island, glacite)
		val crosshair = (client.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }
			?.let { hit -> client.level?.getBlockState(hit.blockPos) }
			?.let(HypixelOres::family)?.takeIf { it in families }
		val counts = if (crosshair == null) AutoMinerTargeting.familyCountsInReach(client, families, AutoMinerBot.plannedTool()) else emptyMap()
		val chosen = AutoMinerTargets.veinOf(crosshair, counts) ?: return null
		vein = chosen
		veinSource = if (crosshair != null) "crosshair" else "most common"
		AutoMinerDebug.log { "VEIN ${AutoMinerTargets.veinLabel(chosen)} by $veinSource (in reach: ${counts.entries.sortedByDescending { it.value }.joinToString { "${it.key}=${it.value}" }})" }
		return chosen
	}

	/** While no vein is chosen, how often the ore in reach is looked at again. */
	private const val VEIN_RETRY_MS = 500L
	/** After a plan without a line (or none begun), when the next target gets one. */
	private const val SURVEY_RETRY_MS = 5_000L
	/** A throw in blocks: 60 % of the usual one goes at once when nothing better is ahead, a weaker one waits up to three seconds. */
	private val THROW_OPTIONS = PickobulusPolicy.Options(minTicks = 30.0, maxHoldTicks = 60, floorTicks = 1.0)
	/** What a throw is taken to be worth before the first one. */
	private const val USUAL_THROW = 50.0
	private const val THROW_RECHECK_MS = 500L
	private const val MS_PER_TICK = 50.0
	/** How far from the start (blocks, feet to spot) the walk may take the player (la 2026-12-20: about 6). */
	const val WALK_RADIUS = 6.0
	/** Mined blocks count for the regrowth wait this far from the start: what the walk area's spots reach. */
	private const val REGROWTH_RADIUS = WALK_RADIUS + OreSpots.DEFAULT_REACH
	/** The walk's searches: spots this close need no long way (blocks of way, cells). */
	private const val WALK_SEARCH_BLOCKS = 40.0
	private const val WALK_WIDE_SEARCH_NODES = 12_000
	private const val WALK_WIDE_SEARCH_BLOCKS = 90.0
}
