package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.autominer.walk.CommissionWalker
import de.xclipsen.ircbridge.autominer.walk.MinerWalk
import de.xclipsen.ircbridge.autominer.walk.OreSpots
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult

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
		chooseVein(Minecraft.getInstance(), nowMs)
		return false
	}

	override fun onStop() {
		walk.stop()
		regrowth.clear()
		vein = null
		veinSource = "none"
	}

	override fun beforeMining(client: Minecraft, player: LocalPlayer): Boolean {
		if (vein == null && System.currentTimeMillis() >= nextVeinTryMs) {
			chooseVein(client, System.currentTimeMillis())?.let { AutoMinerBot.announce("mining the ${AutoMinerTargets.veinLabel(it)} vein.") }
		}
		return true
	}

	override fun idleNote(nowMs: Long): String = when {
		vein == null -> " (no ore in reach to choose a vein)"
		walk.walker.phase == CommissionWalker.Phase.NO_SPOT -> " (none within ${WALK_RADIUS.toInt()} blocks of the start)"
		else -> ""
	}

	override fun regrowthDue(nowMs: Long): Int = regrowth.due(nowMs)

	/**
	 * Blocks of the plan's ore within [REGROWTH_RADIUS] of the start: mined ones (by the run, its Pickobulus, spread or
	 * others) are due back after the island's regrowth time, and leave the count when they are ore again.
	 */
	override fun onBlockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		val dx = pos.x + 0.5 - startX
		val dy = pos.y + 0.5 - startY
		val dz = pos.z + 0.5 - startZ
		if (dx * dx + dy * dy + dz * dz > REGROWTH_RADIUS * REGROWTH_RADIUS) return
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
			"${walk.statusText()} walker(${walk.walker.statusLine()}))"

	// ── Walk to Ore ──────────────────────────────────────────────────

	/** The walk may run with ore to mine in this tick's plan (the vein, the Gourmand's Mithril, the tunnel ores). */
	private fun walkAllowed(): Boolean {
		val current = AutoMinerBot.plan ?: return false
		return current.families.isNotEmpty() && AutoMinerBot.miningIsland() != null && !AutoMinerBot.atBaseCamp()
	}

	/** The plan's ore; spots only within [WALK_RADIUS] of the start, the ores they count anywhere in reach of them. */
	private fun walkSettings(): CommissionWalker.Settings? {
		val families = AutoMinerBot.plan?.families?.takeIf { it.isNotEmpty() } ?: return null
		return CommissionWalker.Settings(
			families, MinerWalk.ticksPerOre(families), playerRadius = MinerWalk.spotPlayerRadius(settings.playerRadius),
			searchCost = WALK_SEARCH_COST, wideSearchNodes = WALK_WIDE_SEARCH_NODES, wideSearchCost = WALK_WIDE_SEARCH_COST,
			spotAllowed = { cell -> MinerWalk.withinRadius(cell, startX, startY, startZ, WALK_RADIUS) },
		)
	}

	override fun tickWaiting(client: Minecraft, nowMs: Long): Boolean = walk.tickWaiting(client, nowMs)

	override fun tickWalking(client: Minecraft, player: LocalPlayer) = walk.tickWalking(client, player)

	override fun movesBody(): Boolean = walk.movesBody()

	override fun holdsMovementKeys(): Boolean = walk.holdsMovementKeys()

	override fun onOreInReach() = walk.onOreInReach()

	override fun onHandOver(why: String) = walk.onHandOver(why)

	override fun holdsAbility(): Boolean = walk.holdsAbility()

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
	/** How far from the start (blocks, feet to spot) the walk may take the player (la 2026-12-20: about 6). */
	const val WALK_RADIUS = 6.0
	/** Mined blocks count for the regrowth wait this far from the start: what the walk area's spots reach. */
	private const val REGROWTH_RADIUS = WALK_RADIUS + OreSpots.DEFAULT_REACH
	/** The walk's searches: spots this close need no long way (path cost in blocks, cells). */
	private const val WALK_SEARCH_COST = 40.0
	private const val WALK_WIDE_SEARCH_NODES = 12_000
	private const val WALK_WIDE_SEARCH_COST = 90.0
}
