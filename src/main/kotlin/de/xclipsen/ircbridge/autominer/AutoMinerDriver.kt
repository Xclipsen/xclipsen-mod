package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.minecraft.client.KeyMapping

/**
 * The stationary Auto Miner on the shared mining engine ([AutoMinerBot]): it mines the ore in reach under its Preset
 * (Custom or Mineshaft hunting, [AutoMinerPlan.resolve]) and the Mithril Gourmand, where the player stands. It never
 * travels or claims; a Mineshaft portal ends a hunting run with the portal alarm.
 */
internal object AutoMinerDriver : MinerDriver {
	override val settings: MinerSettings get() = AutoMinerOptions.engine
	override val toggleKey: KeyMapping get() = AutoMinerBot.toggleKey
	override val launcher: LauncherMacro get() = MacroLauncher.autoMiner
	override val followsGourmand: Boolean get() = true

	override fun startBlocker(): String? = when {
		AutoMinerBot.miningIsland() == null -> "only works on the mining islands"
		AutoMinerBot.atBaseCamp() -> when (AutoMinerOptions.preset) {
			AutoMinerOptions.PRESET_MINESHAFT -> "the Mineshaft preset only works inside the Glacite Tunnels: walk from the Dwarven Base Camp into the tunnels first"
			else -> "the Dwarven Base Camp has no ore: go into the Glacite Tunnels first"
		}
		AutoMinerOptions.preset == AutoMinerOptions.PRESET_MINESHAFT &&
			(AutoMinerBot.miningIsland() != IslandType.DWARVEN_MINES || !AutoMinerBot.inGlaciteTunnels()) ->
			"the Mineshaft preset only works in the Glacite Tunnels"
		AutoMinerOptions.preset == AutoMinerOptions.PRESET_CUSTOM &&
			AutoMinerOptions.families.isEmpty() && AutoMinerOptions.blockIds.isEmpty() && !AutoMinerOptions.mineshaftHunting ->
			"choose at least one target in its settings"
		else -> null
	}

	override fun plan(island: IslandType?, gourmand: Boolean): AutoMinerPlan.Plan {
		val glacite = island == IslandType.DWARVEN_MINES && AutoMinerBot.inGlaciteTunnels()
		return AutoMinerPlan.resolve(AutoMinerOptions.planSettings(), island, glacite, gourmand)
	}

	override fun onPortal() {
		if (!AutoMinerOptions.huntsMineshafts) return
		AutoMinerBot.stop("found a Glacite Mineshaft portal", BotStopCause.END)
		AutoMinerBot.alarm(AutoMinerOptions.portalSound, AutoMinerBot.PORTAL_ALERT_REPEATS, AutoMinerBot.PORTAL_ALERT_INTERVAL_TICKS)
	}
}
