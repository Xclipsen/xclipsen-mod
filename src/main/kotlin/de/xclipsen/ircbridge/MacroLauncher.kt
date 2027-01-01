package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.AutoMinerDriver
import de.xclipsen.ircbridge.autominer.CommissionMacro
import de.xclipsen.ircbridge.autominer.RouteMiner
import de.xclipsen.ircbridge.automation.SentCommands
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.divan.DivanTreasureMacro
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafJumpBoostOff
import de.xclipsen.ircbridge.hideonleaf.HideonleafProfitTracker
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsBot
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.loot.LootScope
import de.xclipsen.ircbridge.loot.LootTracker
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import de.xclipsen.ircbridge.path.PathBot
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import org.slf4j.LoggerFactory
import java.util.Locale

/** Where a macro works, as the Macros window names it; [fits] tells it from the island the player is on. */
internal class MacroPlace(
	val name: String,
	/** The `/warp` that leads there ("Warp there"); null when the place is one of several. */
	val warp: String? = null,
	val fits: (IslandType) -> Boolean,
) {
	companion object {
		val PRIVATE_ISLAND = MacroPlace("Private Island", "home") { it == IslandType.PRIVATE_ISLAND }
		val GALATEA = MacroPlace("Galatea", "galatea") { it == IslandType.GALATEA }
		val GLACITE_TUNNELS = MacroPlace("Glacite Tunnels", "camp") { it == IslandType.DWARVEN_MINES }
		val CRYSTAL_HOLLOWS = MacroPlace("Crystal Hollows", "nucleus") { it == IslandType.CRYSTAL_HOLLOWS }
	}
}

/**
 * One macro of the Macro Launcher. [isRunning] and [blocker] are cheap reads: the open launcher asks them every tick.
 * [blocker] says why the macro cannot start right now (its module is off, the wrong island), or null. [start] runs only
 * through [MacroLauncher.start], after it applied [setup] (from the launcher once the launcher has closed), and reports
 * its own problems in chat; [stop] is the player's stop.
 */
internal class LauncherMacro(
	val id: String,
	val label: String,
	/** The module the macro belongs to: its switch, settings and island gates. */
	val section: ConfigSection,
	/** The row's 16px icon. */
	val icon: Item,
	val isRunning: () -> Boolean,
	val blocker: () -> String?,
	/** The module's "Profile on Start" and "Loadout on Start". */
	val setup: MacroStart,
	val start: (Minecraft) -> Unit,
	val stop: () -> Unit,
	val place: MacroPlace,
	/** Why it stopped the last time, as its chat line says. */
	val stopReason: () -> String,
	/** What its counters show now, for the run's numbers ([MacroRuns]); null when it counts nothing. */
	val progress: () -> MacroProgress? = { null },
	/** Why [start] will refuse whatever loadout is worn (e.g. a potion effect), checked once before the swap; null if none. */
	val preflight: (Minecraft) -> String? = { null },
	/**
	 * A step on Hypixel SkyBlock before the loadout swap (e.g. switching Jump Boost off): true when it started, and then
	 * calls back once on the client tick (null: done, else the reason); false when there is nothing to do.
	 */
	val prepare: (Minecraft, (String?) -> Unit) -> Boolean = { _, _ -> false },
	/** Drops a running [prepare] without its callback. */
	val cancelPrepare: () -> Unit = {},
)

/** What a launcher row shows and what a click on it does; [of] is pure, so it is testable without a client. */
internal sealed interface MacroRowState {
	/** The macro runs: a click stops it. */
	data object Running : MacroRowState

	/** A click starts the macro. */
	data object Ready : MacroRowState

	/** The macro gets ready (its start step, its loadout) before it starts: a click cancels the start. */
	data object Starting : MacroRowState

	/** The macro cannot start now, for [reason] (a sentence without the final full stop). */
	data class Blocked(val reason: String) : MacroRowState

	companion object {
		/** The row state from plain values; [otherRunning] / [otherStarting] is the label of another macro that runs / starts. */
		fun of(running: Boolean, starting: Boolean, otherRunning: String?, otherStarting: String?, blocker: String?): MacroRowState = when {
			running -> Running
			starting -> Starting
			otherRunning != null -> Blocked("Stop $otherRunning first")
			otherStarting != null -> Blocked("Wait until $otherStarting has started")
			blocker != null -> Blocked(sentence(blocker))
			else -> Ready
		}

		/** A macro's message as a sentence: capitalised, without the final full stop. */
		fun sentence(text: String): String =
			text.trim().removeSuffix(".").replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
	}
}

/**
 * The Macro Launcher (Controls): its key (B by default, rebindable in the Minecraft controls) or `/xclipsen macros`
 * opens [MacroLauncherScreen] on Hypixel SkyBlock, which lists every macro of [macros] with its state. One click starts a
 * macro or stops the running one. Every start, from the launcher or the macro's own key or command, goes through [start]:
 * no macro starts while another one runs (they share the player's inputs), and the module's "Profile on Start" and
 * "Loadout on Start" are applied first. A new macro is one more [LauncherMacro] in [macros] whose key and commands call
 * [start] or [startOrCancel]; its own module keeps its settings, gates and commands.
 */
object MacroLauncher {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/macros")
	private val MINING_ISLANDS = setOf(IslandType.GOLD_MINES, IslandType.DEEP_CAVERNS, IslandType.DWARVEN_MINES, IslandType.CRYSTAL_HOLLOWS)

	private val openKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.macro_launcher", InputConstants.Type.KEYBOARD, InputConstants.KEY_B, XclipsenKeys.CATEGORY),
	)

	internal val experiments = LauncherMacro(
		id = "experiments",
		label = "Auto Experiments",
		section = ConfigSection.EXPERIMENTS,
		icon = Items.ENCHANTING_TABLE,
		isRunning = ExperimentationTableFeature::isMacroRunning,
		blocker = ExperimentationTableFeature::macroStartBlocker,
		setup = MacroStart.EXPERIMENTS,
		start = { _ -> ExperimentationTableFeature.startMacro()?.let { chat("Auto Experiments can't start: ${MacroRowState.sentence(it)}.") } },
		stop = { ExperimentationTableFeature.stopMacro("Stopped from the Macro Launcher") },
		place = MacroPlace.PRIVATE_ISLAND,
		stopReason = { "" },
	)

	internal val hideonleaf = LauncherMacro(
		id = "hideonleaf",
		label = "Hideonleaf Macro",
		section = ConfigSection.HIDEONLEAF_MACRO,
		icon = Items.SHULKER_SHELL,
		isRunning = { HideonleafBot.isRunning },
		blocker = HideonleafBot::startBlocker,
		setup = MacroStart.HIDEONLEAF,
		// The bot announces why it did not start itself.
		start = { client -> HideonleafBot.start(client) },
		stop = { HideonleafBot.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace.GALATEA,
		stopReason = { HideonleafBot.lastStopReason },
		progress = HideonleafProfitTracker::runProgress,
		preflight = HideonleafBot::loadoutProofStartProblem,
		prepare = HideonleafJumpBoostOff::startIfNeeded,
		cancelPrepare = HideonleafJumpBoostOff::cancel,
	)

	internal val autoMiner = LauncherMacro(
		id = "autominer",
		label = "Auto Miner",
		section = ConfigSection.AUTO_MINER,
		icon = Items.DIAMOND_PICKAXE,
		isRunning = { AutoMinerBot.isRunning(AutoMinerDriver) },
		blocker = { AutoMinerBot.startBlocker(AutoMinerDriver) },
		setup = MacroStart.AUTO_MINER,
		// The bot announces why it did not start itself.
		start = { client -> AutoMinerBot.start(client, AutoMinerDriver) },
		stop = { if (AutoMinerBot.isRunning(AutoMinerDriver)) AutoMinerBot.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace("Mining islands") { it in MINING_ISLANDS },
		stopReason = { AutoMinerBot.lastStopReason },
		progress = { MacroProgress(AutoMinerBot.blocksMined.toLong(), "block") },
	)

	internal val commissionMacro = LauncherMacro(
		id = "commissionmacro",
		label = "Commission Macro",
		section = ConfigSection.COMMISSION_MACRO,
		icon = Items.PACKED_ICE,
		isRunning = { AutoMinerBot.isRunning(CommissionMacro) },
		blocker = { AutoMinerBot.startBlocker(CommissionMacro) },
		setup = MacroStart.COMMISSIONS,
		// The engine announces why it did not start itself.
		start = { client -> AutoMinerBot.start(client, CommissionMacro) },
		stop = { if (AutoMinerBot.isRunning(CommissionMacro)) AutoMinerBot.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace.GLACITE_TUNNELS,
		stopReason = { AutoMinerBot.lastStopReason },
		progress = { MacroProgress(CommissionMacro.claimed.toLong(), "commission") },
	)

	internal val routeMiner = LauncherMacro(
		id = "routeminer",
		label = "Route Miner",
		section = ConfigSection.ROUTE_MINER,
		icon = Items.COMPASS,
		isRunning = { AutoMinerBot.isRunning(RouteMiner) },
		blocker = { AutoMinerBot.startBlocker(RouteMiner) },
		setup = MacroStart.ROUTE_MINER,
		// The engine announces why it did not start itself.
		start = { client -> AutoMinerBot.start(client, RouteMiner) },
		stop = { if (AutoMinerBot.isRunning(RouteMiner)) AutoMinerBot.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace.GLACITE_TUNNELS,
		stopReason = { AutoMinerBot.lastStopReason },
		progress = { MacroProgress(AutoMinerBot.blocksMined.toLong(), "block") },
	)

	internal val divan = LauncherMacro(
		id = "divan",
		label = "Divan Treasure Macro",
		section = ConfigSection.DIVAN_TREASURE_MACRO,
		icon = Items.CHEST,
		isRunning = { DivanTreasureMacro.isRunning },
		blocker = DivanTreasureMacro::startBlocker,
		setup = MacroStart.DIVAN,
		// The macro announces why it did not start itself.
		start = { client -> DivanTreasureMacro.start(client) },
		stop = { DivanTreasureMacro.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace.CRYSTAL_HOLLOWS,
		stopReason = { DivanTreasureMacro.lastStopReason },
		progress = { MacroProgress(DivanTreasureMacro.finds.toLong(), "treasure") },
	)

	internal val mobKilling = LauncherMacro(
		id = "mobkilling",
		label = MobKillingBot.LABEL,
		section = ConfigSection.MOB_KILLING,
		icon = Items.IRON_SWORD,
		isRunning = { MobKillingBot.isRunning },
		blocker = MobKillingBot::startBlocker,
		setup = MacroStart.MOB_KILLING,
		// The bot announces why it did not start itself.
		start = { client -> MobKillingBot.start(client) },
		stop = { MobKillingBot.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace("Most islands", fits = MobKillingBot::isOpenIsland),
		stopReason = { MobKillingBot.lastStop },
		progress = { LootTracker.snapshot(LootScope.Run, sellOffer = false, maxDrops = 0).let { MacroProgress(it.kills, "kill", it.profit) } },
	)

	internal val fairySouls = LauncherMacro(
		id = "fairysouls",
		label = AutoFairySoulsBot.LABEL,
		section = ConfigSection.AUTO_FAIRY_SOULS,
		icon = Items.GHAST_TEAR,
		isRunning = { AutoFairySoulsBot.isRunning },
		blocker = AutoFairySoulsBot::startBlocker,
		setup = MacroStart.FAIRY_SOULS,
		// The bot announces why it did not start itself.
		start = { client -> AutoFairySoulsBot.start(client) },
		stop = { AutoFairySoulsBot.stop("stopped from the Macro Launcher", BotStopCause.USER) },
		place = MacroPlace("Islands with Fairy Souls") { it in FairySouls.islands },
		stopReason = { AutoFairySoulsBot.lastStop },
		progress = { AutoFairySoulsBot.foundNow?.let { MacroProgress(it.toLong(), "soul") } },
		// Which souls are found hangs on the SkyBlock profile.
		prepare = { _, onDone -> AutoFairySoulsBot.askProfile(onDone) },
		cancelPrepare = AutoFairySoulsBot::cancelAsking,
	)

	internal val macros: List<LauncherMacro> = listOf(experiments, hideonleaf, autoMiner, commissionMacro, routeMiner, divan, mobKilling, fairySouls)

	/** The macro a launcher click asked to start; it starts on the next tick, once the launcher has closed. */
	private var pendingStart: LauncherMacro? = null
	/** The `/warp` a launcher click asked for; it goes out once the launcher has closed. */
	private var pendingWarp: String? = null
	/** `/xclipsen macros` ran: open the launcher on the next tick, after the chat screen closed. */
	private var pendingOpen = false
	/** The macro whose start waits for its [LauncherMacro.prepare] step or its loadout swap. */
	private var preparing: LauncherMacro? = null
	/** [preparing] is in its [LauncherMacro.prepare] step, not yet in the loadout swap. */
	private var inPrepareStep = false
	/** The macro that activated its "Profile on Start"; the island auto-swap leaves the profile alone while it runs. */
	private var profileHolder: LauncherMacro? = null

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() = Unit

	fun onTick(client: Minecraft) {
		pendingStart?.let { macro ->
			pendingStart = null
			startNow(client, macro)
		}
		pendingWarp?.let { warpNow(client, it) }
		var pressed = false
		while (openKey.consumeClick()) pressed = true
		if (pendingOpen) {
			pendingOpen = false
			pressed = true
		}
		if (pressed) openFromKey(client)
		MacroRuns.onTick(client, pendingStart ?: preparing)
	}

	/**
	 * A pending start of [preparing] ends through its step's or loadout swap's callback: their world-change hooks
	 * (HideonleafJumpBoostOff, Profiles) end them with a failure.
	 */
	fun onWorldChange() {
		pendingStart = null
		pendingWarp = null
		pendingOpen = false
	}

	/**
	 * Starts [macro] as every start does: if it can start, its [LauncherMacro.prepare] step runs, its "Loadout on Start"
	 * is equipped through /loadouts, then the macro starts and, once it runs, its "Profile on Start" becomes active; a
	 * failed step or swap starts nothing and chat names the reason, and a start that fails keeps the profile as it was.
	 * Every refusal is announced in chat. Returns true when the macro runs or waits for its step or loadout.
	 */
	internal fun start(client: Minecraft, macro: LauncherMacro): Boolean {
		when (val state = state(macro)) {
			MacroRowState.Running -> {
				chat("${macro.label} is already running.")
				return false
			}
			MacroRowState.Starting -> {
				chat("${macro.label} is already getting ready.")
				return false
			}
			is MacroRowState.Blocked -> {
				chat("${macro.label} can't start: ${state.reason}.")
				return false
			}
			MacroRowState.Ready -> Unit
		}
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null) {
			chat("${macro.label} can't start: the config is unavailable.")
			return false
		}
		// They share the player's inputs, and the menus of the prepare step and the loadout swap would be a failsafe for it.
		PathBot.stop("${macro.label} starts", BotStopCause.USER)
		// Off Hypixel (the Hideonleaf dev world) there are no menus to prepare or swap with.
		if (!LocationTracker.isOnHypixelSkyBlock) return launch(client, macro)
		preparing = macro
		inPrepareStep = true
		if (macro.prepare(client) { error -> finishPrepareStep(macro, error) }) return preparing === macro
		preparing = null
		inPrepareStep = false
		return equipAndLaunch(client, macro, config)
	}

	/** After the prepare step: equips the macro's "Loadout on Start", then [launch]es it. */
	private fun equipAndLaunch(client: Minecraft, macro: LauncherMacro, config: BridgeConfig): Boolean {
		val setup = macro.setup.of(config)
		if (setup.loadoutSlot == 0) return launch(client, macro)
		// No swap when the macro will refuse anyway.
		macro.preflight(client)?.let { problem ->
			chat("${macro.label} can't start: ${MacroRowState.sentence(problem)}.")
			return false
		}
		LOGGER.info("Macro Launcher: equipping loadout {} before starting {}", setup.loadoutSlot, macro.id)
		preparing = macro
		ProfilesFeature.equipLoadoutForMacro(setup.loadoutSlot) { error -> finishPreparing(macro, error) }
		// An impossible slot fails at once, through the callback.
		return preparing === macro
	}

	/** A macro's toggle while it is not running: cancels a start that waits for its loadout, else [start]s it; false when refused. */
	internal fun startOrCancel(client: Minecraft, macro: LauncherMacro): Boolean =
		if (preparing === macro) cancel(macro) else start(client, macro)

	/** Cancels the start of [macro] while its step runs or its loadout is being equipped; false when it was not waiting. */
	internal fun cancel(macro: LauncherMacro): Boolean {
		if (preparing !== macro) return false
		preparing = null
		if (inPrepareStep) {
			inPrepareStep = false
			macro.cancelPrepare()
			chat("${macro.label}: start cancelled.")
			return true
		}
		val clicked = ProfilesFeature.cancelMacroLoadout()
		chat(if (clicked) "${macro.label}: start cancelled; the loadout was already being equipped." else "${macro.label}: start cancelled.")
		return true
	}

	/** Starts [macro] itself; once it runs, its "Profile on Start" becomes active and is held while it runs. */
	private fun launch(client: Minecraft, macro: LauncherMacro): Boolean {
		LOGGER.info("Macro Launcher: starting {}", macro.id)
		macro.start(client)
		if (!macro.isRunning()) return false
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return true
		val activated = ProfilesFeature.activateProfileForMacro(config, macro.setup.profileId(config))
		profileHolder = if (activated != null) macro else null
		return true
	}

	/** True while a macro that activated its "Profile on Start" runs; read by the island auto-swap. */
	fun holdsProfile(): Boolean {
		val holder = profileHolder ?: return false
		if (holder.isRunning()) return true
		profileHolder = null
		return false
	}

	private fun finishPrepareStep(macro: LauncherMacro, error: String?) {
		if (preparing !== macro || !inPrepareStep) return
		preparing = null
		inPrepareStep = false
		if (error != null) {
			LOGGER.info("Macro Launcher: {} did not start, its start step failed: {}", macro.id, error)
			chat("${macro.label} didn't start: ${MacroRowState.sentence(error)}.")
			return
		}
		// The step took a moment: check again, as a launcher click does.
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return chat("${macro.label} can't start: the config is unavailable.")
		when (val state = state(macro)) {
			MacroRowState.Ready -> equipAndLaunch(Minecraft.getInstance(), macro, config)
			is MacroRowState.Blocked -> chat("${macro.label} can't start: ${state.reason}.")
			MacroRowState.Running, MacroRowState.Starting -> Unit
		}
	}

	private fun finishPreparing(macro: LauncherMacro, error: String?) {
		if (preparing !== macro) return
		preparing = null
		if (error != null) {
			LOGGER.info("Macro Launcher: {} did not start, loadout swap failed: {}", macro.id, error)
			chat("${macro.label} didn't start: ${MacroRowState.sentence(error)}.")
			return
		}
		// The swap took a moment: check again, as a launcher click does.
		when (val state = state(macro)) {
			MacroRowState.Ready -> launch(Minecraft.getInstance(), macro)
			is MacroRowState.Blocked -> chat("${macro.label} can't start: ${state.reason}.")
			MacroRowState.Running, MacroRowState.Starting -> Unit
		}
	}

	/** `/xclipsen macros`: null when the launcher opens on the next tick, else why it does not. */
	fun requestOpenFromCommand(): String? {
		openProblem()?.let { return it }
		pendingOpen = true
		return null
	}

	/** The macro that runs or gets ready to ([preparing]), or null. */
	internal fun busyMacro(): LauncherMacro? = preparing ?: macros.firstOrNull { it.isRunning() }

	/** The row state of [macro]: running, starting, ready, or why it cannot start (another macro runs, its own blocker). */
	internal fun state(macro: LauncherMacro): MacroRowState {
		val otherRunning = macros.firstOrNull { it !== macro && it.isRunning() }?.label
		val otherStarting = preparing?.takeIf { it !== macro }?.label
		val running = macro.isRunning()
		val starting = preparing === macro
		// The macro's own blocker is read only when nothing before it decides the state.
		val blocker = if (!running && !starting && otherRunning == null && otherStarting == null) macro.blocker() else null
		return MacroRowState.of(running = running, starting = starting, otherRunning = otherRunning, otherStarting = otherStarting, blocker = blocker)
	}

	/** A launcher click on a ready macro: it starts once the launcher has closed (see [onTick]). */
	internal fun requestStart(macro: LauncherMacro) {
		pendingStart = macro
	}

	/** "Warp there": one `/warp` to where [macro] works, nothing more; the player starts it there. */
	internal fun requestWarp(macro: LauncherMacro) {
		pendingWarp = macro.place.warp
	}

	/** The key's current binding for the launcher's header, e.g. "B". */
	fun keyName(): String = if (openKey.isUnbound) "unbound" else openKey.translatedKeyMessage.string

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val states = macros.joinToString(" ") { macro ->
			when (val state = state(macro)) {
				MacroRowState.Running -> "${macro.id}=running"
				MacroRowState.Ready -> "${macro.id}=ready"
				MacroRowState.Starting -> "${macro.id}=starting"
				is MacroRowState.Blocked -> "${macro.id}=blocked(${state.reason})"
			}
		}
		return "enabled=${config?.macroLauncherModuleEnabled == true}, skyblock=${LocationTracker.isOnHypixelSkyBlock}, key=${keyName()}, " +
			"pending=${pendingStart?.id ?: "none"}, startStep=${preparing?.takeIf { inPrepareStep }?.id ?: "none"}, profileHold=${profileHolder?.takeIf { it.isRunning() }?.id ?: "none"}, macros=[$states]"
	}

	private fun openProblem(): String? = when {
		XclipsenIrcBridgeClient.instance?.config()?.macroLauncherModuleEnabled != true -> "Enable the Macro Launcher module first"
		!LocationTracker.isOnHypixelSkyBlock -> "The Macro Launcher works on Hypixel SkyBlock only"
		else -> null
	}

	private fun openFromKey(client: Minecraft) {
		val mod = XclipsenIrcBridgeClient.instance ?: return
		if (client.player == null || client.gui.screen() != null) return
		// A switched-off module ignores its key; elsewhere than SkyBlock the key explains itself on the action bar.
		if (!mod.config().macroLauncherModuleEnabled) return
		openProblem()?.let { problem ->
			client.gui.hud.setOverlayMessage(Component.literal("$problem.").withStyle(ChatFormatting.GRAY), false)
			return
		}
		open(client, parent = null)
	}

	/** Opens the launcher over [parent] (null: Close and Escape return to the game). */
	internal fun open(client: Minecraft, parent: Screen?) {
		val mod = XclipsenIrcBridgeClient.instance ?: return
		client.gui.setScreen(MacroLauncherScreen(parent, mod))
	}

	private fun startNow(client: Minecraft, macro: LauncherMacro) {
		// Another screen opened in between (or the player left): the click no longer applies.
		if (client.player == null || client.gui.screen() != null) {
			LOGGER.info("Macro Launcher: dropped the start of {} (screen or player changed)", macro.id)
			return
		}
		// Started (or starting) meanwhile by its own key: the click is done, nothing to say.
		val state = state(macro)
		if (state == MacroRowState.Running || state == MacroRowState.Starting) return
		start(client, macro)
	}

	/** Sends the one `/warp` of a click, with the usual distance to the command before it. */
	private fun warpNow(client: Minecraft, destination: String) {
		val player = client.player
		if (player == null || client.gui.screen() != null || !LocationTracker.isOnHypixelSkyBlock) {
			pendingWarp = null
			return
		}
		val busy = macros.firstOrNull { it === preparing || it.isRunning() }
		if (busy != null) {
			pendingWarp = null
			return chat("no warp while ${busy.label} ${if (busy === preparing) "gets ready" else "runs"}.")
		}
		if (!SentCommands.maySend(System.currentTimeMillis())) return
		pendingWarp = null
		PathBot.stop("you warp", BotStopCause.USER)
		player.connection.sendCommand("warp $destination")
	}

	private fun chat(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("Macros: $message").withStyle(ChatFormatting.GRAY))
	}
}
