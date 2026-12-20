package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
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
		chooseVein(Minecraft.getInstance(), nowMs)
		return false
	}

	override fun onStop() {
		vein = null
		veinSource = "none"
	}

	override fun beforeMining(client: Minecraft, player: LocalPlayer): Boolean {
		if (vein == null && System.currentTimeMillis() >= nextVeinTryMs) {
			chooseVein(client, System.currentTimeMillis())?.let { AutoMinerBot.announce("mining the ${AutoMinerTargets.veinLabel(it)} vein.") }
		}
		return true
	}

	override fun idleNote(nowMs: Long): String = if (vein == null) " (no ore in reach to choose a vein)" else ""

	override fun statusLine(): String = "vein=${vein?.let(AutoMinerTargets::veinLabel) ?: "none"} veinBy=$veinSource"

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
}
