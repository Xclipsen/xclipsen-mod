package de.xclipsen.ircbridge.divan

import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.PickobulusHelperFeature
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotMaxRuntime
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.ReachStands
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The Divan Treasure Macro (Crystal Hollows only): goes into the Mines of Divan, narrows the Metal Detector's treasure
 * down from the `TREASURE` readings ([DivanTreasureFeature]), standing still for each reading and moving to a spot that
 * tells the candidates apart while more than one is left, goes onto the solved spot, right-clicks the chest that shows
 * up there with the Metal Detector, and repeats. With all four Scavenged tools the end mode ([DivanEndMode]) hands them
 * in at the Keepers, stores them in a backpack (`/bp N`) or stops.
 *
 * Every way is the shared [Traveler]'s (docs/travel.md), on foot and with the AOTV; the macro only names the goal, a spot's
 * stand cell exactly ([standOn]) or a place next to a Keeper ([ReachStands]), and holds the feet for a reading.
 *
 * Only real inputs: hotbar keys and the use key through [AutomationInput], the traveler's movement keys, the camera
 * through [HumanRotation]; the backpack's shift-clicks are vanilla container clicks with human pauses. Failsafes
 * ([BotFailsafe]): a teleport the macro did not make, a server turn, a held-slot or hotbar change, damage or death, the
 * island or server left, staff or name in chat, a full inventory, a server screen, the max runtime, and the traveler's own
 * ([Traveler.Failure.isFailsafe]: its warp ended elsewhere, a bad fall, lava); other players never stop it. A failsafe plays the alarm
 * ([BotFailsafeAlert]), shows a title and puts the reason in chat. Client thread; reset on world change, disconnect and
 * client stop.
 */
internal object DivanTreasureMacro {
	private val logger = LoggerFactory.getLogger("xclipsen/DivanTreasureMacro")
	private const val LABEL = "Divan Treasure Macro"

	private enum class State { GO_IN, SAMPLE, MOVE, GO_TREASURE, CHEST, AFTER_FIND, KEEPER, STASH_OPEN, STASH_MOVE }

	private val trace = object : AutomationDebug.Sink {
		override val enabled: Boolean get() = logger.isDebugEnabled

		override fun write(message: String) = logger.debug(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = logger.debug(text)
	}

	private val traveler = Traveler(stepsRotation = false, log = { logger.debug(it) }).also { it.listener = ::onTravelEvent }
	private val failsafe = BotFailsafe("Divan", logger, trace)
	private val alert = BotFailsafeAlert {
		val config = XclipsenIrcBridgeClient.instance?.config()
		config?.let { BotFailsafeAlert.Sound(it.divanMacroAlarmSoundId, it.divanMacroAlarmSoundVolume, it.divanMacroAlarmSoundPitch) }
	}
	private val random = Random.Default

	var isRunning = false
		private set
	private var state = State.GO_IN
	private var stateTicks = 0
	private var runTicks = 0L
	private var startMs = 0L
	private var detectorSlot = -1
	private var aotvSlot = -1
	private var travelFails = 0
	private var lastStopReason = "-"
	private var finds = 0

	// SAMPLE / MOVE.
	private var samplesAtSample = 0
	private var moveSpot = -1
	/** Spots whose stand cell a trip could not reach in this run (left out of the separation picks). */
	private val badStands = HashSet<Int>()

	// GO_TREASURE / CHEST.
	private var treasureIndex = -1
	private var chestPos: BlockPos? = null
	private var chestClicks = 0
	private var clickedAtTick = -1L
	private var foundAtClick = 0

	// KEEPER.
	private var handIn: MutableList<ScavengedTool> = mutableListOf()
	private val missed = ArrayList<ScavengedTool>()
	private var keeperTool: ScavengedTool? = null
	private var keeperEntityId = -1
	private var keeperClicks = 0
	private var keeperCountBefore = 0
	private var keeperTravelling = false
	private var keeperTrips = 0
	private var keeperStartTick = 0L
	/** [stateTicks] when the search for the current Keeper (re)started, and whether it already went to the middle. */
	private var keeperSearchFrom = 0
	private var keeperToMiddle = false

	// STASH.
	private var backpack = -1
	private var commandTick = -1L
	private var nextClickTick = 0L
	private var movedSlot = -1
	/** A copy of the stack the last shift-click moved (the click's prediction changes the original). */
	private var movedCopy: ItemStack = ItemStack.EMPTY
	private var stashClicks = 0

	// Start blocker cache (the open launcher asks every tick).
	private var cacheCountdown = 0
	private var cachedDetectorSlot = -1
	private var cachedAotvSlot = -1

	/** Forces class initialisation. */
	fun init() = Unit

	// ── Start / stop ───────────────────────────────────────────────────

	/** Why the macro cannot start now (a sentence without the final full stop), or null. */
	fun startBlocker(): String? {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "config unavailable"
		return when {
			!config.divanMacroModuleEnabled -> "enable the Divan Treasure Macro module first"
			EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
			HideonleafBot.isRunning -> "stop the Hideonleaf Macro first"
			PickobulusHelperFeature.resolveMiningIsland() != IslandType.CRYSTAL_HOLLOWS -> "only works in the Crystal Hollows"
			!config.chScannerModuleEnabled -> "Turn on CH Scanner (it finds the Mines of Divan)"
			DivanTreasureFeature.markerPos == null -> "Mines of Divan not found yet, get closer"
			else -> hotbarProblem(cachedDetectorSlot, cachedAotvSlot)
		}
	}

	private fun hotbarProblem(detector: Int, aotv: Int): String? = when {
		detector < 0 && aotv < 0 -> "put the Metal Detector and an Etherwarp AOTV in the hotbar"
		detector < 0 -> "put the Metal Detector in the hotbar"
		aotv < 0 -> "put an Etherwarp AOTV in the hotbar"
		else -> null
	}

	/** Starts the run (only through [de.xclipsen.ircbridge.MacroLauncher.start]); announces why it did not start. */
	fun start(client: Minecraft) {
		if (isRunning) return
		val player = client.player ?: return
		refreshHotbarCache(player)
		startBlocker()?.let {
			announce("can't start: ${de.xclipsen.ircbridge.MacroRowState.sentence(it)}.")
			return
		}
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		detectorSlot = cachedDetectorSlot
		aotvSlot = cachedAotvSlot
		failsafe.start(player, failsafeOptions())
		AutomationInput.activate()
		if (AutomationDebug.sink == null) AutomationDebug.sink = trace
		isRunning = true
		runTicks = 0
		startMs = System.currentTimeMillis()
		travelFails = 0
		finds = 0
		backpack = -1
		missed.clear()
		badStands.clear()
		logger.info("Divan Treasure Macro started (detector slot {}, AOTV slot {}, end mode {})", detectorSlot + 1, aotvSlot + 1, config.divanMacroEndMode)
		announce("started (${DivanEndMode.from(config.divanMacroEndMode).displayName} when all tools are found).")
		// Already holding all four: the end mode right away.
		if (!applyStep(DivanTools.afterFind(endMode(), toolCounts(player), backpackRange()), player)) return
		if (DivanTreasureFeature.inMines && DivanTreasureFeature.base != null) enter(State.SAMPLE) else goIn(player)
	}

	/** Stops the run for [reason]; [title] shows a title (failsafes always do). */
	fun stop(reason: String, cause: BotStopCause, title: String? = null, disconnect: Boolean = false) {
		if (!isRunning) return
		isRunning = false
		lastStopReason = reason
		traveler.stop()
		AutomationInput.deactivate()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		HumanRotation.clear()
		if (AutomationDebug.sink === trace) AutomationDebug.sink = null
		logger.info("Divan Treasure Macro stopped ({}): {}", cause.name.lowercase(Locale.ROOT), reason)
		announce(cause.announcement(reason))
		val heading = title ?: if (cause == BotStopCause.FAILSAFE) "Divan Macro Failsafe" else null
		if (heading != null && !disconnect) showTitle(heading, reason)
		if (cause.alerts) alert.request(disconnect)
	}

	/**
	 * A world change or (with [disconnect]) a disconnect: a running macro stops, a disconnect as a failsafe unless the
	 * player left from the pause menu ([BotScreenPolicy.disconnectCause]); the solver starts over.
	 */
	fun onWorldChange(disconnect: Boolean) {
		if (isRunning) {
			if (disconnect) {
				stop("disconnected", BotScreenPolicy.disconnectCause(Minecraft.getInstance().gui.screen() is PauseScreen), disconnect = true)
			} else {
				stop(failsafe.onWorldChange() ?: "the world changed", BotStopCause.FAILSAFE)
			}
		}
		DivanTreasureFeature.onWorldChange()
	}

	fun shutdown() {
		if (isRunning) stop("client closing", BotStopCause.USER)
	}

	// ── Hooks ─────────────────────────────────────────────────────────

	/** Per frame, before mouse turning: the eased camera. */
	fun onFrame() {
		if (!isRunning) return
		val player = Minecraft.getInstance().player ?: return
		HumanRotation.onFrame(player)
	}

	/** Mouse turning is ignored while the macro steers the camera. */
	fun locksMouse(): Boolean = isRunning

	/** Game (system) chat: warp refusals and the failsafe's chat checks; find lines are read by [DivanTreasureFeature]. */
	fun onChat(text: String) {
		if (!isRunning) return
		traveler.onMessage(text)
		checkChat(text)
	}

	/** Other players' chat: only the failsafe's staff and name checks, so a player typing a refusal line cannot fake one. */
	fun onPlayerChat(text: String) {
		if (isRunning) checkChat(text)
	}

	private fun checkChat(text: String) {
		val result = failsafe.onChat(text) ?: return
		if (result.stops) stop(result.message, BotStopCause.FAILSAFE) else announce(result.message)
	}

	/** Action bar: warp refusals (mana) come there too. */
	fun onActionBar(text: String) {
		if (isRunning) traveler.onMessage(text)
	}

	fun onTick(client: Minecraft) {
		alert.tick(client)
		val player = client.player
		if (!isRunning) {
			if (player != null && --cacheCountdown <= 0) {
				cacheCountdown = HOTBAR_CACHE_TICKS
				refreshHotbarCache(player)
			}
			return
		}
		val level = client.level
		if (player == null || level == null) return stop("no player", BotStopCause.FAILSAFE)
		runTicks++
		stateTicks++
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.divanMacroModuleEnabled) return stop("module disabled", BotStopCause.USER)
		if (!config.chScannerModuleEnabled) return stop("CH Scanner was turned off", BotStopCause.USER)
		if (EtherwarpWaypointAssist.isActive) return stop("the etherwarp waypoint assist took over", BotStopCause.USER)
		screenStop(client)?.let { (reason, cause) -> return stop(reason, cause) }
		failsafe.check(player, moveGuards = true, nearbyPlayers = false)?.let { return stop(it, BotStopCause.FAILSAFE) }
		if (maxRuntimeStop(player, config.divanMacroMaxRuntimeMinutes)) return
		// Below 20 fps several ticks pass per frame: catch the camera up so this tick's aim checks see it current.
		HumanRotation.onTick(player)
		if (DivanTreasureFeature.markerPos == null) return stop("the Mines of Divan are not known any more", BotStopCause.FAILSAFE)
		val way = traveler.tick(client)
		if (traveler.failure?.isFailsafe == true) return travelStop()
		// Its keys, hotbar slot and camera until the body is out and safe, whatever the macro was about.
		if (traveler.phase == Traveler.Phase.LAVA) return
		when (state) {
			State.GO_IN -> tickGoIn(player, way)
			State.SAMPLE -> tickSample(player)
			State.MOVE -> tickMove(player, way)
			State.GO_TREASURE -> tickGoTreasure(player, way)
			State.CHEST -> tickChest(client, player)
			State.AFTER_FIND -> tickAfterFind(player)
			State.KEEPER -> tickKeeper(client, player, way)
			State.STASH_OPEN -> tickStashOpen(client, player)
			State.STASH_MOVE -> tickStashMove(client, player)
		}
	}

	// ── States ────────────────────────────────────────────────────────

	private fun goIn(player: LocalPlayer) {
		val spots = DivanTreasureFeature.travelSpots() ?: return stop("the Mines of Divan are not known", BotStopCause.FAILSAFE)
		val nearest = nearestIndex(spots, player)
		standOn(spots[nearest], "the Mines of Divan")
		enter(State.GO_IN)
	}

	private fun tickGoIn(player: LocalPlayer, way: Traveler.Status) {
		if (DivanTreasureFeature.inMines && DivanTreasureFeature.base != null && player.onGround() && !isCarried) return enter(State.SAMPLE)
		when (way) {
			Traveler.Status.ARRIVED -> {
				travelFails = 0
				if (DivanTreasureFeature.base != null) return enter(State.SAMPLE)
				// Arrived before the treasure spots were found: wait here for the chunks, at most BASE_WAIT_TICKS.
				enter(State.GO_IN)
				traveler.hold()
			}
			Traveler.Status.FAILED -> travelFailed(player) { goIn(it) }
			else -> if (traveler.phase == Traveler.Phase.HOLDING && stateTicks > BASE_WAIT_TICKS) {
				stop("the treasure spots of the Mines of Divan were not found", BotStopCause.FAILSAFE)
			}
		}
	}

	/** Stand still with the Metal Detector until a reading from here was applied, then solve, separate or move on. */
	private fun tickSample(player: LocalPlayer) {
		if (!AutomationInput.selectHotbar(player, detectorSlot)) return
		val solved = DivanTreasureFeature.solvedIndex
		if (solved >= 0) return goTreasure(solved)
		if (DivanTreasureFeature.samples > samplesAtSample && stateTicks > MIN_SAMPLE_TICKS) {
			val candidates = DivanTreasureFeature.candidateIndices()
			if (candidates.size > 1) return moveToSeparate(player, candidates)
		}
		if (stateTicks > SAMPLE_TIMEOUT_TICKS) {
			// No usable reading here (none came, or nothing matched): try from another spot.
			logger.debug("Divan sample timed out ({} candidates)", DivanTreasureFeature.candidateIndices().size)
			val spots = DivanTreasureFeature.spotsOrNull() ?: return
			moveTo(random.nextInt(spots.size))
		}
	}

	private fun moveToSeparate(player: LocalPlayer, candidates: IntArray) {
		val spots = DivanTreasureFeature.spotsOrNull() ?: return
		val here = DivanTreasureFeature.nearestSpot(player.x, player.y, player.z)
		val options = LongArray(spots.size) { if (it in badStands) Long.MIN_VALUE else DivanTreasure.standCell(spots[it]) }
		// Standing where the feet are already gives nothing new.
		if (here >= 0 && DivanTreasure.readingAt(spots[here], player.x, player.y, player.z) < 2.0) options[here] = Long.MIN_VALUE
		val usable = options.filter { it != Long.MIN_VALUE }.toLongArray()
		val choice = DivanTreasure.separatingOption(spots, candidates, usable, player.x, player.y, player.z)
		if (choice < 0) return moveToAnyOther(player)
		val spot = (0 until spots.size).first { DivanTreasure.standCell(spots[it]) == usable[choice] }
		moveTo(spot)
	}

	/** A random stand that has not failed this run and is not where the player already stands; gives up when none is left. */
	private fun moveToAnyOther(player: LocalPlayer) {
		val spots = DivanTreasureFeature.spotsOrNull() ?: return
		val here = DivanTreasureFeature.nearestSpot(player.x, player.y, player.z)
		val usable = spots.indices.filter { it !in badStands && it != here }
		if (usable.isEmpty()) return stop("no reachable place left to take a reading from", BotStopCause.FAILSAFE)
		moveTo(usable[random.nextInt(usable.size)])
	}

	private fun moveTo(spot: Int) {
		val spots = DivanTreasureFeature.spotsOrNull() ?: return
		moveSpot = spot
		standOn(spots[spot], "the next reading")
		enter(State.MOVE)
	}

	private fun tickMove(player: LocalPlayer, way: Traveler.Status) {
		when (way) {
			Traveler.Status.ARRIVED -> {
				travelFails = 0
				enter(State.SAMPLE)
			}
			Traveler.Status.FAILED -> travelFailed(player) {
				badStands += moveSpot
				enter(State.SAMPLE)
			}
			else -> Unit
		}
	}

	private fun goTreasure(index: Int) {
		treasureIndex = index
		standOn(DivanTreasureFeature.spot(index), "the treasure")
		enter(State.GO_TREASURE)
	}

	private fun tickGoTreasure(player: LocalPlayer, way: Traveler.Status) {
		// The solve changed under way (a new reading moved it): head for the new spot.
		val solved = DivanTreasureFeature.solvedIndex
		if (solved >= 0 && solved != treasureIndex) return goTreasure(solved)
		when (way) {
			Traveler.Status.ARRIVED -> {
				travelFails = 0
				chestPos = null
				chestClicks = 0
				clickedAtTick = -1L
				enter(State.CHEST)
			}
			Traveler.Status.FAILED -> travelFailed(player) {
				DivanTreasureFeature.skip(treasureIndex, SKIP_SPOT_TICKS)
				enter(State.SAMPLE)
			}
			else -> Unit
		}
	}

	/** Find the chest within [CHEST_RADIUS] blocks of the spot, turn onto it and right-click it with the Metal Detector. */
	private fun tickChest(client: Minecraft, player: LocalPlayer) {
		if (!AutomationInput.selectHotbar(player, detectorSlot)) return
		if (chestClicks > 0 && DivanTreasureFeature.foundSerial != foundAtClick) return onFound()
		if (clickedAtTick >= 0) {
			if (HotbarSwapGuard.currentTick() - clickedAtTick < CHEST_ANSWER_TICKS) return
			// No find line after the click: once more, then give the spot up.
			clickedAtTick = -1L
			if (chestClicks >= MAX_CHEST_CLICKS) return giveUpSpot("the chest gave nothing after $chestClicks clicks")
		}
		// Also when a chest shows but never comes under the crosshair: give the spot up instead of aiming forever.
		if (stateTicks > CHEST_GIVE_UP_TICKS) return giveUpSpot(if (chestClicks == 0) "could not click the chest" else "the chest gave nothing")
		val chest = chestPos?.takeIf { player.level().getBlockState(it).block is ChestBlock } ?: findChest(player)
		if (chest == null) {
			chestPos = null
			if (stateTicks > CHEST_TIMEOUT_TICKS) giveUpSpot("no chest showed up")
			return
		}
		if (chest != chestPos) {
			chestPos = chest
			aimAt(player, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5)
			return
		}
		if (!HumanRotation.isSettledPrecise(player) || client.gui.screen() != null || !AutomationInput.canClickThisTick()) return
		val hit = client.hitResult
		if (hit !is BlockHitResult || hit.type != HitResult.Type.BLOCK || hit.blockPos != chest) {
			aimAt(player, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5)
			return
		}
		val clicked = AutomationInput.clickUse(client) { fresh -> if (fresh is BlockHitResult && fresh.type == HitResult.Type.BLOCK && fresh.blockPos == chest) null else "not on the chest" }
		if (!clicked) return
		chestClicks++
		clickedAtTick = HotbarSwapGuard.currentTick()
		foundAtClick = DivanTreasureFeature.foundSerial
		logger.debug("Divan chest click {} at {}", chestClicks, chest.toShortString())
	}

	private fun findChest(player: LocalPlayer): BlockPos? {
		val level = player.level()
		// Around the spot, not the feet: a run comes to rest a block beside it now and then.
		val spot = BlockPos.of(DivanTreasure.standCell(DivanTreasureFeature.spot(treasureIndex)))
		val mutable = BlockPos.MutableBlockPos()
		var best: BlockPos? = null
		var bestDistance = Double.MAX_VALUE
		for (dx in -CHEST_RADIUS..CHEST_RADIUS) for (dy in -1..2) for (dz in -CHEST_RADIUS..CHEST_RADIUS) {
			mutable.set(spot.x + dx, spot.y + dy, spot.z + dz)
			if (level.getBlockState(mutable).block !is ChestBlock) continue
			val distance = player.distanceToSqr(mutable.x + 0.5, mutable.y + 0.5, mutable.z + 0.5)
			if (distance < bestDistance) {
				bestDistance = distance
				best = mutable.immutable()
			}
		}
		return best
	}

	private fun giveUpSpot(reason: String) {
		logger.info("Divan treasure spot {} skipped: {}", treasureIndex, reason)
		HumanRotation.clear()
		DivanTreasureFeature.skip(treasureIndex, SKIP_SPOT_TICKS)
		enter(State.SAMPLE)
	}

	private fun onFound() {
		finds++
		HumanRotation.clear()
		enter(State.AFTER_FIND)
	}

	/** A few ticks for the loot to land in the inventory, then the end mode decides. */
	private fun tickAfterFind(player: LocalPlayer) {
		if (stateTicks < AFTER_FIND_TICKS) return
		if (applyStep(DivanTools.afterFind(endMode(), toolCounts(player), backpackRange()), player)) enter(State.SAMPLE)
	}

	/** Runs a [DivanTools.Step]; true for [DivanTools.Step.Collect] (the caller collects on). */
	private fun applyStep(step: DivanTools.Step, player: LocalPlayer): Boolean {
		when (step) {
			DivanTools.Step.Collect -> return true
			is DivanTools.Step.HandIn -> {
				handIn = step.tools.toMutableList()
				missed.clear()
				nextKeeper(player)
			}
			is DivanTools.Step.Stash -> openBackpack(if (backpack in backpackRange()) backpack else step.number)
			is DivanTools.Step.Stop -> {
				val title = if (step.reason == DivanTools.ALL_TOOLS) DivanTools.ALL_TOOLS else if (step.alarm) "Divan Macro Failsafe" else "Divan Macro Done"
				stop(step.reason, if (step.alarm) BotStopCause.FAILSAFE else BotStopCause.END, title)
			}
		}
		return false
	}

	// ── Keepers ───────────────────────────────────────────────────────

	private fun nextKeeper(player: LocalPlayer) {
		val tool = handIn.removeFirstOrNull()
		if (tool == null) {
			applyStep(DivanTools.afterHandIn(missed.toList()), player)
			return
		}
		keeperTool = tool
		keeperEntityId = -1
		keeperClicks = 0
		keeperTravelling = false
		keeperTrips = 0
		keeperSearchFrom = 0
		keeperToMiddle = false
		keeperStartTick = runTicks
		keeperCountBefore = toolCounts(player)[tool.ordinal]
		enter(State.KEEPER)
	}

	private fun tickKeeper(client: Minecraft, player: LocalPlayer, way: Traveler.Status) {
		val tool = keeperTool ?: return nextKeeper(player)
		if (keeperTravelling) {
			when (way) {
				Traveler.Status.ARRIVED -> {
					keeperTravelling = false
					keeperSearchFrom = stateTicks
				}
				Traveler.Status.FAILED -> return keeperMissed(player, tool, "no way to the Keeper (${traveler.failureText})")
				else -> return
			}
		}
		if (clickedAtTick >= 0) {
			if (toolCounts(player)[tool.ordinal] < keeperCountBefore) {
				logger.info("Divan: {} handed in", tool.keeperName)
				clickedAtTick = -1L
				return nextKeeper(player)
			}
			if (HotbarSwapGuard.currentTick() - clickedAtTick < KEEPER_ANSWER_TICKS) return
			clickedAtTick = -1L
			if (keeperClicks >= MAX_KEEPER_CLICKS) return keeperMissed(player, tool, "the Keeper took nothing")
		}
		if (runTicks - keeperStartTick > KEEPER_TIMEOUT_TICKS) return keeperMissed(player, tool, "timed out")
		val keeper = findKeeper(player, tool) ?: run {
			if (stateTicks - keeperSearchFrom <= KEEPER_SEARCH_TICKS) return
			// The Keepers stand about 33 blocks from the middle of the Mines: from there all four are loaded.
			val middle = if (keeperToMiddle) null else middleSpot()
			if (middle == null) return keeperMissed(player, tool, "not in sight")
			keeperToMiddle = true
			standOn(middle, "the middle of the Mines")
			keeperTravelling = true
			return
		}
		val eyeY = player.eyeY
		val center = keeper.boundingBox.center
		val dx = center.x - player.x
		val dz = center.z - player.z
		val dy = center.y - eyeY
		if (sqrt(dx * dx + dy * dy + dz * dz) > KEEPER_REACH) {
			if (++keeperTrips > MAX_KEEPER_TRIPS) return keeperMissed(player, tool, "out of reach")
			val stands = ReachStands.find(EtherwarpRays.levelCells(client.level ?: return), center.x, center.y, center.z, KEEPER_REACH, apart = KEEPER_APART)
			if (stands.isEmpty()) return keeperMissed(player, tool, "no place to stand next to the Keeper")
			traveler.goTo(TravelGoal.AnyOf(stands), tool.keeperName)
			keeperTravelling = true
			return
		}
		if (!AutomationInput.selectHotbar(player, detectorSlot)) return
		if (keeper.id != keeperEntityId) {
			keeperEntityId = keeper.id
			aimAt(player, center.x, center.y, center.z)
			return
		}
		if (!HumanRotation.isSettledPrecise(player) || client.gui.screen() != null || !AutomationInput.canClickThisTick()) return
		val hit = client.hitResult
		if (hit !is EntityHitResult || hit.entity.id != keeper.id) {
			aimAt(player, center.x, center.y, center.z)
			return
		}
		val id = keeper.id
		if (!AutomationInput.clickUse(client) { fresh -> if (fresh is EntityHitResult && fresh.entity.id == id) null else "not on the Keeper" }) return
		keeperClicks++
		clickedAtTick = HotbarSwapGuard.currentTick()
	}

	/** The treasure spot nearest the middle of the Mines of Divan (its base point), or null. */
	private fun middleSpot(): Long? {
		val spots = DivanTreasureFeature.travelSpots() ?: return null
		val base = DivanTreasureFeature.base ?: return null
		return spots.minByOrNull {
			val dx = BlockPos.getX(it) - base.x
			val dz = BlockPos.getZ(it) - base.z
			dx * dx + dz * dz
		}
	}

	private fun keeperMissed(player: LocalPlayer, tool: ScavengedTool, reason: String) {
		logger.info("Divan: {} not handed in: {}", tool.keeperName, reason)
		missed += tool
		nextKeeper(player)
	}

	/**
	 * The Keeper NPC for [tool]: the entity under its "Keeper of …" name stand (Hypixel's NPC body), or the stand itself
	 * when no body stands within [KEEPER_BODY_RADIUS] of it.
	 */
	private fun findKeeper(player: LocalPlayer, tool: ScavengedTool): Entity? {
		if (stateTicks % KEEPER_SCAN_TICKS != 1 && keeperEntityId >= 0) {
			player.level().getEntity(keeperEntityId)?.takeIf { it.isAlive }?.let { return it }
		}
		val level = Minecraft.getInstance().level ?: return null
		var stand: ArmorStand? = null
		for (entity in level.entitiesForRendering()) {
			if (entity !is ArmorStand) continue
			val name = entity.customName?.string ?: continue
			if (ScavengedTool.ofKeeperName(name) == tool) {
				stand = entity
				break
			}
		}
		val found = stand ?: return null
		var body: Entity? = null
		var bodyDistance = Double.MAX_VALUE
		for (entity in level.entitiesForRendering()) {
			if (entity is ArmorStand || entity === player || entity !is LivingEntity) continue
			val dx = entity.x - found.x
			val dz = entity.z - found.z
			val horizontal = dx * dx + dz * dz
			if (horizontal > KEEPER_BODY_RADIUS * KEEPER_BODY_RADIUS || entity.y > found.y + 0.5 || entity.y < found.y - 3.5) continue
			if (horizontal < bodyDistance) {
				bodyDistance = horizontal
				body = entity
			}
		}
		return body ?: found
	}

	// ── Backpack ──────────────────────────────────────────────────────

	private fun openBackpack(number: Int) {
		backpack = number
		traveler.stop()
		HumanRotation.clear()
		commandTick = HotbarSwapGuard.currentTick()
		Minecraft.getInstance().player?.connection?.sendCommand("bp $number")
		logger.debug("Divan: opening backpack {}", number)
		enter(State.STASH_OPEN)
	}

	private fun tickStashOpen(client: Minecraft, player: LocalPlayer) {
		val screen = client.gui.screen()
		if (screen is AbstractContainerScreen<*> && isBackpackTitle(screen.title.string)) {
			nextClickTick = HotbarSwapGuard.currentTick() + humanPause()
			movedSlot = -1
			stashClicks = 0
			return enter(State.STASH_MOVE)
		}
		if (stateTicks > BACKPACK_OPEN_TICKS) stashDone(player, DivanTools.StashResult.UNAVAILABLE)
	}

	/** Shift-clicks every Scavenged tool of the player's inventory into the open backpack, one per human pause. */
	private fun tickStashMove(client: Minecraft, player: LocalPlayer) {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return stashDone(player, DivanTools.StashResult.UNAVAILABLE)
		if (HotbarSwapGuard.currentTick() < nextClickTick) return
		val menu = screen.menu
		// The last click left its tool where it was (also after the server resent the slot): the backpack has no room.
		if (movedSlot >= 0) {
			val stack = menu.slots.getOrNull(movedSlot)?.item
			if (stack != null && !stack.isEmpty && ItemStack.matches(stack, movedCopy)) return closeBackpack(player, DivanTools.StashResult.FULL)
			movedSlot = -1
		}
		val slot = menu.slots.firstOrNull { it.container is Inventory && !it.item.isEmpty && ScavengedTool.ofItemId(SkyBlockItemIds.of(it.item)) != null }
			?: return closeBackpack(player, DivanTools.StashResult.STORED)
		if (++stashClicks > MAX_STASH_CLICKS) return closeBackpack(player, DivanTools.StashResult.FULL)
		val gameMode = client.gameMode ?: return
		movedSlot = slot.index
		movedCopy = slot.item.copy()
		gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, player)
		nextClickTick = HotbarSwapGuard.currentTick() + humanPause()
	}

	private fun closeBackpack(player: LocalPlayer, result: DivanTools.StashResult) {
		player.closeContainer()
		stashDone(player, result)
	}

	private fun stashDone(player: LocalPlayer, result: DivanTools.StashResult) {
		logger.info("Divan: backpack {} {}", backpack, result.name.lowercase(Locale.ROOT))
		val step = DivanTools.afterStash(result, backpack, backpackRange())
		if (step is DivanTools.Step.Stash) backpack = step.number
		if (applyStep(step, player)) enter(State.SAMPLE)
	}

	private fun isBackpackTitle(title: String): Boolean = title.contains("Backpack", ignoreCase = true)

	private fun humanPause(): Long = random.nextLong(STASH_PAUSE_MIN, STASH_PAUSE_MAX + 1)

	// ── Safety ────────────────────────────────────────────────────────

	private fun failsafeOptions(): BotFailsafe.Options = BotFailsafe.Options(
		requireAotv = true,
		watchedSlots = intArrayOf(detectorSlot, aotvSlot),
		heldSlot = true,
		damage = BotFailsafe.ExpectedDamage.NONE,
		expectedMove = object : BotFailsafe.ExpectedMove {
			override fun isExpected(tick: Long): Boolean = traveler.ownTeleport(tick)

			override fun describe(tick: Long): String {
				val click = traveler.lastWarpClickTick
				return if (click >= 0) "last macro warp click ${tick - click}t ago" else ""
			}
		},
		forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
		stopOnDeath = true,
		stayOnIsland = true,
		stayOnServer = true,
		stopOnWorldChange = true,
		chatStaff = true,
		chatNameMention = true,
		chatTriggers = listOf(BotFailsafe.ChatTrigger.inventoryFull(stops = true, message = "inventory full")),
	)

	/** An open screen: the backpack the macro asked for keeps it running, the player's own screens stop it quietly. */
	private fun screenStop(client: Minecraft): Pair<String, BotStopCause>? {
		val screen = client.gui.screen() ?: return null
		val kind = BotScreenPolicy.kindOf(screen)
		val expected = (state == State.STASH_OPEN || state == State.STASH_MOVE) && screen is AbstractContainerScreen<*> &&
			isBackpackTitle(screen.title.string) && (state == State.STASH_MOVE || HotbarSwapGuard.currentTick() - commandTick <= BACKPACK_OPEN_TICKS)
		val own = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
		val cause = BotScreenPolicy.stopCause(kind, travelling = false, hopping = false, expectedMenu = expected, ownMenu = own) ?: return null
		return BotScreenPolicy.stopReason(screen, cause) to cause
	}

	/** Max Runtime: winds down to the next safe moment (standing, no warp, no sneak), at the latest after the grace time. */
	private fun maxRuntimeStop(player: LocalPlayer, limit: Int): Boolean {
		if (limit <= 0) return false
		val motion = player.deltaMovement
		val still = player.onGround() && motion.x * motion.x + motion.z * motion.z < STILL_SPEED_SQ
		val busy = isCarried || state == State.STASH_MOVE || state == State.STASH_OPEN || clickedAtTick >= 0
		val decision = BotMaxRuntime.decide(System.currentTimeMillis() - startMs, limit, BotMaxRuntime.safeToStop(busy, still, AutomationInput.sneak))
		if (decision != BotMaxRuntime.Decision.STOP && decision != BotMaxRuntime.Decision.FORCE_STOP) return false
		stop(BotMaxRuntime.reason(limit), BotStopCause.END, "Divan Macro Done")
		return true
	}

	// ── Travel ────────────────────────────────────────────────────────

	/** Sets out for the stand cell on top of the treasure [spot], exactly that one: the chest shows up around it, and the readings are told apart for it. */
	private fun standOn(spot: Long, label: String) = traveler.goTo(TravelGoal.AnyOf(DivanTreasure.standCell(spot)), label)

	/** A warp, a climb, a jump or the way out of lava has the body: no moment to stand still in. */
	private val isCarried: Boolean
		get() = traveler.phase == Traveler.Phase.WARPING || traveler.phase == Traveler.Phase.MOVING || traveler.phase == Traveler.Phase.LAVA

	/** The traveler gave the goal up; [retry] picks what comes next, until it happened [MAX_TRAVEL_FAILS] times in a row. */
	private fun travelFailed(player: LocalPlayer, retry: (LocalPlayer) -> Unit) {
		if (++travelFails > MAX_TRAVEL_FAILS) return stop("could not get there: ${traveler.failureText}", BotStopCause.FAILSAFE)
		logger.info("Divan travel failed ({}/{}): {}", travelFails, MAX_TRAVEL_FAILS, traveler.failureText)
		// So the same goal again is a new try.
		traveler.hold()
		retry(player)
	}

	/** The trip ended in something a macro has to stop for ([Traveler.Failure.isFailsafe]). */
	private fun travelStop() {
		val reason = traveler.failureText
		failsafe.record(if (traveler.failure == Traveler.Failure.FOREIGN_TELEPORT) "teleport" else "walk", reason, "stop")
		stop(reason, BotStopCause.FAILSAFE)
	}

	private fun onTravelEvent(event: Traveler.Event) {
		val trip = event.trip
		if (event.kind == "TRIP" && event.detail == "end" && trip != null) {
			logger.info(
				"Divan trip #{} {}: {} -> {} in {} ticks, {} blocks on foot, {} warps, {} stalls",
				trip.id, trip.outcome, Traveler.short(trip.from), Traveler.short(trip.spot), trip.endTick - trip.startTick, AutomationDebug.d2(trip.walked), trip.warps, trip.stalls,
			)
		} else if (event.kind in REPORTED) {
			logger.info("Divan trip {}: {}", event.kind, event.detail)
		}
	}

	// ── Helpers ───────────────────────────────────────────────────────

	private fun enter(next: State) {
		if (next != state) logger.debug("Divan state {} -> {}", state, next)
		state = next
		stateTicks = 0
		if (next == State.SAMPLE || next == State.CHEST || next == State.AFTER_FIND) clickedAtTick = -1L
		if (next == State.SAMPLE) samplesAtSample = DivanTreasureFeature.samples
		// The run slides out, held at an edge, and stands; from there on a goal named again is a new trip.
		if (next == State.SAMPLE || next == State.CHEST || next == State.KEEPER) traveler.hold()
	}

	private fun aimAt(player: LocalPlayer, x: Double, y: Double, z: Double) {
		val rotation = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, x, y, z)
		HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = AIM_MS)
	}

	private fun nearestIndex(spots: LongArray, player: LocalPlayer): Int {
		var best = 0
		var bestDistance = Double.MAX_VALUE
		for (index in spots.indices) {
			val distance = DivanTreasure.readingAt(spots[index], player.x, player.y, player.z)
			if (distance < bestDistance) {
				bestDistance = distance
				best = index
			}
		}
		return best
	}

	private fun toolCounts(player: LocalPlayer): IntArray {
		val ids = ArrayList<String>()
		val inventory = player.inventory
		for (slot in 0 until Inventory.INVENTORY_SIZE) {
			val stack = inventory.getItem(slot)
			if (!stack.isEmpty) ids += SkyBlockItemIds.of(stack)
		}
		return DivanTools.counts(ids)
	}

	private fun refreshHotbarCache(player: LocalPlayer) {
		cachedAotvSlot = AotvItems.findEtherwarpSlot(player)
		cachedDetectorSlot = (0 until 9).firstOrNull { slot ->
			val stack = player.inventory.getItem(slot)
			!stack.isEmpty && DivanTools.isMetalDetector(SkyBlockItemIds.of(stack), stack.hoverName.string)
		} ?: -1
	}

	private fun endMode(): DivanEndMode = DivanEndMode.from(XclipsenIrcBridgeClient.instance?.config()?.divanMacroEndMode)

	private fun backpackRange(): IntRange {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return DivanTools.MIN_BACKPACK..DivanTools.MAX_BACKPACK
		return DivanTools.backpackRange(config.divanMacroBackpackFrom, config.divanMacroBackpackTo)
	}

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("[$LABEL] ").withStyle(ChatFormatting.GOLD).append(Component.literal(message).withStyle(ChatFormatting.WHITE)),
		)
	}

	private fun showTitle(title: String, subtitle: String) {
		val hud = Minecraft.getInstance().gui.hud
		hud.setTimes(5, TITLE_STAY_TICKS, 10)
		hud.setSubtitle(Component.literal(subtitle).withStyle(ChatFormatting.WHITE))
		hud.setTitle(Component.literal(title).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val solver = DivanTreasureFeature.statusLine()
		val guards = failsafe.statusLine(isRunning, hopping = false, botGuards = listOf("server screen", "max runtime=${config.divanMacroMaxRuntimeMinutes} min"))
		return "running=$isRunning, state=$state (${stateTicks}t), endMode=${endMode().serializedName}, finds=$finds, detectorSlot=${detectorSlot + 1}, " +
			"aotvSlot=${aotvSlot + 1}, warps=${traveler.gearNote.ifEmpty { "-" }}, travelFails=$travelFails, backpack=$backpack, missed=${missed.joinToString { it.keeper }.ifEmpty { "-" }}, " +
			"blocker=${startBlocker() ?: "-"}, lastStop=$lastStopReason | travel: ${traveler.statusLine()} | solver: $solver | failsafe: $guards"
	}

	private const val HOTBAR_CACHE_TICKS = 10
	private const val MAX_KEEPER_TRIPS = 2
	/** Longest wait in the Mines for the treasure spots (B) once the way in ended. */
	private const val BASE_WAIT_TICKS = 200
	/** A spot the macro could not reach, or whose chest never showed up, is left out of the solve this long. */
	private const val SKIP_SPOT_TICKS = 1_200L
	/** Shift-clicks per backpack visit at most (36 inventory slots); more means the clicks change nothing. */
	private const val MAX_STASH_CLICKS = 40
	private const val MIN_SAMPLE_TICKS = 10
	private const val SAMPLE_TIMEOUT_TICKS = 120
	private const val CHEST_RADIUS = 2
	private const val CHEST_TIMEOUT_TICKS = 60
	private const val CHEST_ANSWER_TICKS = 30L
	private const val MAX_CHEST_CLICKS = 3
	/** Covers the search, the aim and every click's answer time. */
	private const val CHEST_GIVE_UP_TICKS = CHEST_TIMEOUT_TICKS + MAX_CHEST_CLICKS * CHEST_ANSWER_TICKS.toInt() + 60
	private const val AFTER_FIND_TICKS = 10
	private const val KEEPER_ANSWER_TICKS = 30L
	private const val MAX_KEEPER_CLICKS = 3
	private const val KEEPER_TIMEOUT_TICKS = 600
	private const val KEEPER_SEARCH_TICKS = 40
	private const val KEEPER_SCAN_TICKS = 20
	private const val KEEPER_BODY_RADIUS = 1.0
	/** Vanilla's entity interaction range is 3 blocks; a little less from the eye to the body's middle. */
	private const val KEEPER_REACH = 2.8
	/** Not into the Keeper's body, and far enough off that the view on it does not go steeply down. */
	private const val KEEPER_APART = 1.2
	private const val BACKPACK_OPEN_TICKS = 60L
	private const val STASH_PAUSE_MIN = 5L
	private const val STASH_PAUSE_MAX = 10L
	private const val MAX_TRAVEL_FAILS = 5
	/** Incidents of a trip ([Traveler.Event]) the log has without the debug level. */
	private val REPORTED = setOf("FALL", "STALL", "PLAYER", "LAVA_IN", "LAVA_OUT")
	private const val TITLE_STAY_TICKS = 60
	private const val STILL_SPEED_SQ = 0.02 * 0.02
	private val AIM_MS = 140..260
}
