package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.mixin.HandledScreenAccessor
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.DyeItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Base64
import java.util.EnumMap
import java.util.EnumSet
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Auto experiments modelled on Taunahi's Experiments script: the add-on solvers, the Superpairs memory,
 * the click style (left click, randomized timer, lag pause) and the table macro flow follow Taunahi 4.1.10.
 * Taunahi's encrypted menu texts and its native XP-bottle purchase are not ported.
 */
object ExperimentationTableFeature {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_experimentation")

	private const val TABLE_TITLE = "Experimentation Table"
	private const val STAKES_SUFFIX = "➜ Stakes"
	private const val TABLE_TEXTURE_HASH = "e529abc8830953f4d91edfff24695a9f62758fa4c51b29ac246c3749eaae89b3"
	private const val TABLE_REACH = 3.5
	private const val TABLE_SEARCH_RADIUS = 6.0
	private const val BOARD_SLOTS_START = 10
	private const val BOARD_SLOTS_END = 43
	private const val REMAINING_CLICKS_SLOT = 4
	private const val CHRONOMATRON_MAX_XP_ROUNDS = 15
	private const val ULTRASEQUENCER_MAX_XP_ROUNDS = 20
	// Fallback when no stakes lore was read: the Metaphysical "Chain of 9" / "Series of 6" thresholds.
	private const val CHRONOMATRON_BASE_ROUNDS = 9
	private const val ULTRASEQUENCER_BASE_ROUNDS = 6
	private const val LOWER_BUTTON_CHANCE = 0.5
	private const val HESITATION_CHANCE = 0.05
	private const val MIN_CLICK_GAP_MS = 50L
	private const val SERVER_LAG_MS = 500L
	private const val RESPONSE_TIMEOUT_MS = 3_000L
	private const val PETS_REQUEST_GAP_MS = 3_000L
	private const val OPEN_RETRY_MS = 1_500L
	private const val POST_CLOSE_GRACE_MS = 1_000L
	private const val SOLVER_GRACE_MS = 1_000L
	private const val CLAIM_TIMEOUT_MS = 12_000L
	private const val CARD_RESPONSE_TIMEOUT_MS = 1_500L
	private const val MAX_ATTEMPTS = 3
	private const val MAX_OPEN_ATTEMPTS = 4
	private const val RE_AIM_TICKS = 10
	private const val FINISH_CLICKS = 3
	private const val BEGINNER_SUPERPAIRS_LEVELS = 25
	private const val AIM_TOLERANCE_DEGREES = 1.5f
	private const val MAX_ROTATION_STEP_DEGREES = 35f

	private val GAME_TITLE_PATTERN = Regex("""^(Chronomatron|Ultrasequencer|Superpairs) \(\w+\)$""")
	private val ROUNDS_NEEDED_PATTERN = Regex("""(?:Chain|Series) of (\d+):""")
	private val REMAINING_CLICKS_PATTERN = Regex("""Remaining Clicks: (\d+)""")
	private val CLAIMED_PATTERN = Regex("""^You claimed the (Superpairs|Chronomatron|Ultrasequencer) rewards!$""")
	private val CHARGES_PATTERN = Regex("""Charges: (\d+)/\d+""")
	private val NEXT_CHARGE_PATTERN = Regex("""Next charge in: (.+)""")
	private val RENEWED_PATTERN = Regex("""You've renewed (\d+)/(\d+) charges today""")
	private val LEVEL_COST_PATTERN = Regex("""(\d[\d,]*) XP Levels""")
	private val BITS_COST_PATTERN = Regex("""(\d[\d,]*) Bits""")
	private val STARTING_COST_PATTERN = Regex("""Starting cost: (\d[\d,]*) XP Levels""")
	private val ROUND_PATTERN = Regex("""^Round: (\d+)$""")
	private val BONUS_CHARGE_PATTERN = Regex("""You bought a bonus charge for the Experimentation Table! \((\d)/3\)""")
	private val TIER_PATTERN = Regex("""\b(Beginner|High|Grand|Supreme|Transcendent|Metaphysical)\b""")
	private val SEQUENCE_NAME_PATTERN = Regex("""\d+""")
	private val TIER_ORDER = listOf("Beginner", "High", "Grand", "Supreme", "Transcendent", "Metaphysical")
	private val TIER_BLOCKERS = listOf("Enchanting level too low", "Not enough experience", "Practice mode")
	private const val PLAY_MARKER = "Click to play"
	private val HIDDEN_CARD_PREFIXES = listOf("Click any button", "Click a second button", "Next button is instantly rewarded")

	private enum class Game(val displayName: String) {
		// Declaration order is the macro's play order: add-ons first so Superpairs gets their bonus clicks.
		ULTRASEQUENCER("Ultrasequencer"),
		CHRONOMATRON("Chronomatron"),
		SUPERPAIRS("Superpairs"),
		;

		companion object {
			fun byName(name: String): Game? = entries.firstOrNull { it.displayName == name }
		}
	}

	private sealed interface TableScreen {
		data object Menu : TableScreen
		data class Stakes(val game: Game) : TableScreen
		data class Playing(val game: Game) : TableScreen
		data object Over : TableScreen
		data object Pets : TableScreen
		data object Other : TableScreen
	}

	private enum class PairState { PICK_FIRST, PICK_SECOND, PICK_INSTANT, WAIT, FINISHED, UNKNOWN }

	private val targetRounds = EnumMap<Game, Int>(Game::class.java)
	private var superpairsMinLevels = BEGINNER_SUPERPAIRS_LEVELS
	private var addonSolver: AddonSolver? = null
	private val superpairs = SuperpairsSolver()
	private var solverContainerId = -1
	private var solverLeftAt = 0L
	private var superpairsScreen: ContainerScreen? = null
	private var lastClickAt = 0L
	private var lastServerTickCount = -1L
	private var lastServerTickChangeAt = 0L
	private var closeRequestedFor = -1
	private var macro: MacroSession? = null

	fun init() {
		ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
			if (screen !is ContainerScreen) {
				return@register
			}

			ScreenMouseEvents.allowMouseClick(screen).register { currentScreen, click ->
				// Only clicks on menu slots are blocked, so buttons such as Scan GUI stay usable while solving.
				currentScreen !is ContainerScreen || !blocksUserClicks(currentScreen) ||
					findSlotAt(currentScreen, click.x().toInt(), click.y().toInt())?.let { it.container is Inventory } ?: true
			}

			ScreenMouseEvents.beforeMouseClick(screen).register { currentScreen, click ->
				if (currentScreen is ContainerScreen && isActive()) {
					val slot = findSlotAt(currentScreen, click.x().toInt(), click.y().toInt()) ?: return@register
					onUserSlotClick(currentScreen, slot)
				}
			}

			ScreenKeyboardEvents.allowKeyPress(screen).register { _, key ->
				if (macro != null && (key.key() == InputConstants.KEY_ESCAPE || Minecraft.getInstance().options.keyInventory.matches(key))) {
					stopMacro("Manual GUI close")
				}
				true
			}
		}
	}

	fun onTick(client: Minecraft) {
		val now = System.currentTimeMillis()
		trackServerTicks(now)

		if (!isActive()) {
			macro?.let { stopMacro(inactiveReason()) }
			resetSolvers()
			return
		}

		val screen = client.screen as? ContainerScreen
		val kind = screen?.let { classify(cleanText(it.title.string)) }
		tickSolvers(client, screen, kind, now)
		macro?.let { tickMacro(client, it, screen, kind, now) }
	}

	fun onWorldChange() {
		macro?.let { stopMacro("World changed") }
		resetSolvers()
		targetRounds.clear()
	}

	fun onChatMessage(message: Component) {
		val text = cleanText(message.string).trim()
		val session = macro ?: return
		CLAIMED_PATTERN.matchEntire(text)?.let { match ->
			Game.byName(match.groupValues[1])?.let { session.markDone(it) }
			session.awaitingClaim = null
			session.actionReadyAt = System.currentTimeMillis() + nextClickDelayMs()
			return
		}
		if (text.startsWith("You cannot afford to reset your experiments") && session.renewClickedAt > 0L) {
			session.renewClickedAt = 0L
			session.renewalsExhausted = true
			return
		}
		BONUS_CHARGE_PATTERN.find(text)?.let { match ->
			session.renewalsBought++
			session.renewalsExhausted = (match.groupValues[1].toIntOrNull() ?: 0) >= 3
			session.renewClickedAt = 0L
			session.renewAttempts = 0
			session.doneGames.clear()
			session.renewedAt = System.currentTimeMillis()
			return
		}
		if (text.startsWith("You summoned your ") && text.contains("Guardian")) {
			session.guardianPending = false
			session.guardianClickedAt = 0L
		}
	}

	fun startMacro(): String? {
		inactiveReason().takeIf { !isActive() }?.let { return it }
		if (macro != null) return "Auto Experiments is already running."
		macro = MacroSession().also { it.guardianPending = config()?.autoExperimentsUseGuardianPet == true }
		chat("started. Stand next to your Experimentation Table; Escape stops the macro.")
		return null
	}

	fun stopMacro(reason: String): Boolean {
		macro ?: return false
		macro = null
		GuiRecorder.note("experiments") { "macro stopped: $reason" }
		chat("stopped ($reason).")
		LOGGER.info("Auto Experiments stopped: {}", reason)
		return true
	}

	fun isMacroRunning(): Boolean = macro != null

	fun statusLine(): String {
		val config = config()
		val screen = Minecraft.getInstance().screen as? ContainerScreen
		val session = macro
		val solverLine = addonSolver?.debugLine() ?: superpairs.debugLine()
		return "enabled=${config?.experimentationTableModuleEnabled == true}, active=${isActive()}, island=${LocationTracker.currentIsland}, " +
			"screen=${screen?.let { classify(cleanText(it.title.string)) } ?: "none"}, solver=[$solverLine], targets=$targetRounds, " +
			"macro=${session?.debugLine() ?: "off"}, lagPause=${!serverResponsive(System.currentTimeMillis())}"
	}

	fun onSlotUpdate(screenHandler: AbstractContainerMenu) {
		val screen = superpairsScreen?.takeIf { it.menu === screenHandler } ?: return
		for (slot in containerSlots(screen.menu)) {
			superpairs.observe(slot.index, slot.item)
		}
	}

	fun onSlotStackChanged(screenHandler: AbstractContainerMenu, slotIndex: Int, stack: ItemStack) {
		if (superpairsScreen?.menu !== screenHandler) return
		superpairs.observe(slotIndex, stack)
	}

	@JvmStatic
	fun replaceSuperpairsItem(screen: AbstractContainerScreen<*>, slot: Slot, original: ItemStack): ItemStack {
		if (screen !== superpairsScreen || slot.container is Inventory || !superpairs.hasMemory(slot.index)) {
			return original
		}
		if (config()?.autoExperimentsAutoPairs != true || !isHiddenCard(original)) {
			return original
		}
		return superpairs.rememberedAt(slot.index) ?: original
	}

	private fun tickSolvers(client: Minecraft, screen: ContainerScreen?, kind: TableScreen?, now: Long) {
		val game = (kind as? TableScreen.Playing)?.game
		if (screen == null || game == null) {
			// Keep the game state briefly so a menu Hypixel reopens mid-game does not wipe the solver memory.
			superpairsScreen = null
			if (solverContainerId != -1 && solverLeftAt == 0L) solverLeftAt = now
			if (solverLeftAt != 0L && now - solverLeftAt > SOLVER_GRACE_MS) resetSolvers()
			return
		}
		val sameGame = solverContainerId != -1 && (addonSolver?.game ?: Game.SUPERPAIRS) == game &&
			(solverLeftAt == 0L || now - solverLeftAt <= SOLVER_GRACE_MS)
		if (!sameGame) {
			resetSolvers()
			addonSolver = when (game) {
				Game.CHRONOMATRON -> ChronomatronSolver()
				Game.ULTRASEQUENCER -> UltrasequencerSolver()
				Game.SUPERPAIRS -> null
			}
		}
		solverContainerId = screen.menu.containerId
		solverLeftAt = 0L

		val slots = containerSlots(screen.menu).filter { it.hasItem() }
		val addon = addonSolver
		if (addon != null) {
			tickAddon(client, screen, addon, slots, now)
		} else {
			superpairsScreen = screen
			val autoClick = config()?.autoExperimentsAutoSuperpairs == true || macro != null
			superpairs.tick(slots, now, autoClick)?.let { pick ->
				if (clickSlot(client, screen.menu, pick.slot)) {
					superpairs.onClicked(pick.slot, now)
					GuiRecorder.note("experiments") {
						"superpairs ${superpairs.state} slot=${pick.slot} (${pick.reason}), clicksLeft=${superpairs.remainingClicks}"
					}
				}
			}
		}
	}

	private fun tickAddon(client: Minecraft, screen: ContainerScreen, solver: AddonSolver, slots: List<Slot>, now: Long) {
		if (solver.finished || solver.currentRound(slots) > roundLimit(solver.game)) {
			solver.finished = true
			if ((macro != null || config()?.autoExperimentsAutoClose == true) && closeRequestedFor != screen.menu.containerId) {
				closeRequestedFor = screen.menu.containerId
				LOGGER.debug("{} reached round {}, closing", solver.game, solver.currentRound(slots))
				GuiRecorder.note("experiments") { "${solver.game} reached round ${solver.currentRound(slots)} > ${roundLimit(solver.game)}, closing" }
				client.player?.closeContainer()
				macro?.let {
					it.markDone(solver.game)
					it.awaitClaim(solver.game, now)
				}
			}
			return
		}

		val clock = slots.any { it.item.`is`(Items.CLOCK) }
		if (!solver.lastClockShown && clock) {
			solver.timer.reset(now)
		}
		val previousClock = solver.lastClockShown
		solver.lastClockShown = clock
		val target = solver.nextClick(clock, previousClock, slots, now) ?: return
		if (clickSlot(client, screen.menu, target)) {
			solver.clicks++
			GuiRecorder.note("experiments") {
				"${solver.game} click #${solver.clicks} slot=$target, round=${solver.currentRound(slots)}/${roundLimit(solver.game)}"
			}
		}
	}

	private fun roundLimit(game: Game): Int {
		val config = config()
		if (config?.autoExperimentsGetMaxXp == true) {
			return if (game == Game.CHRONOMATRON) CHRONOMATRON_MAX_XP_ROUNDS else ULTRASEQUENCER_MAX_XP_ROUNDS
		}
		val target = targetRounds[game] ?: ((if (game == Game.CHRONOMATRON) CHRONOMATRON_BASE_ROUNDS else ULTRASEQUENCER_BASE_ROUNDS) -
			(config?.autoExperimentsSerumCount ?: 0))
		// Matches SkyHanni's "maximum extra Superpairs clicks" point: Ultrasequencer needs one series less than its lore.
		return if (game == Game.ULTRASEQUENCER) target - 1 else target
	}

	private fun tickMacro(client: Minecraft, session: MacroSession, screen: ContainerScreen?, kind: TableScreen?, now: Long) {
		if (client.screen != null && screen == null) {
			return
		}
		if (now < session.actionReadyAt) {
			return
		}
		if (screen == null || kind == null) {
			// Hypixel ends and claims a closed experiment on its own; reopening the table first would resume it.
			if (session.awaitingClaim != null) {
				if (now - session.awaitingClaimSince < CLAIM_TIMEOUT_MS) return
				GuiRecorder.note("experiments") { "no claim message for ${session.awaitingClaim}, continuing" }
				session.awaitingClaim = null
			}
			if (session.guardianPending) {
				requestPetsMenu(client, session, now)
			} else {
				tickOpenTable(client, session, now)
			}
			return
		}

		session.resetOpening()
		if (!session.settle(screen.menu.containerId, now)) {
			return
		}
		when (kind) {
			TableScreen.Menu -> handleTableMenu(client, session, screen, now)
			is TableScreen.Stakes -> handleStakes(client, session, screen, kind.game, now)
			is TableScreen.Playing -> handlePlaying(client, session, screen, kind.game, now)
			TableScreen.Over -> {
				session.currentGame?.let(session::markDone)
				session.currentGame = null
				closeScreen(client, session, now)
			}
			TableScreen.Pets -> handlePets(client, session, screen, now)
			TableScreen.Other -> stopMacro("Unexpected menu \"${cleanText(screen.title.string).take(32)}\"")
		}
	}

	private fun handleTableMenu(client: Minecraft, session: MacroSession, screen: ContainerScreen, now: Long) {
		session.pendingTier = null
		if (session.renewClickedAt > 0L) {
			if (now - session.renewClickedAt < RESPONSE_TIMEOUT_MS) return
			session.renewClickedAt = 0L
			if (++session.renewAttempts >= MAX_ATTEMPTS) {
				stopMacro("Could not buy a bonus charge")
				return
			}
		}
		session.pendingGame?.let { game ->
			if (now - session.pendingGameAt < RESPONSE_TIMEOUT_MS) return
			LOGGER.info("{} did not open its stakes menu, skipping it", game)
			session.doneGames += game
			session.pendingGame = null
		}

		if (!menuLoaded(screen.menu)) return
		val slots = containerSlots(screen.menu).filter { it.hasItem() }
		if (session.renewedAt > 0L) {
			// The menu may still show the old cooldown lore; never act on it, or a second charge could be bought.
			val superpairsReady = slots.firstOrNull { cleanName(it.item) == Game.SUPERPAIRS.displayName }?.let { gameAvailable(loreLines(it.item)) } == true
			if (!superpairsReady) {
				if (now - session.renewedAt >= RESPONSE_TIMEOUT_MS) {
					session.renewedAt = 0L
					closeScreen(client, session, now)
				}
				return
			}
			session.renewedAt = 0L
		}
		for (game in Game.entries) {
			if (game in session.doneGames) continue
			val slot = slots.firstOrNull { cleanName(it.item) == game.displayName } ?: continue
			if (!gameAvailable(loreLines(slot.item))) {
				session.doneGames += game
				continue
			}
			if (clickSlot(client, screen.menu, slot.index)) {
				session.pendingGame = game
				session.pendingGameAt = now
				session.scheduleNextAction(now)
			}
			return
		}

		val config = config()
		val renewal = slots.firstOrNull { it.item.`is`(Items.BLAZE_POWDER) }
		if (config?.autoExperimentsBuyRenewals == true && renewal != null && !session.renewalsExhausted) {
			val lore = loreLines(renewal.item)
			val renewed = lore.firstNotNullOfOrNull { RENEWED_PATTERN.find(it) }?.groupValues
			val renewedToday = renewed?.get(1)?.toIntOrNull() ?: session.renewalsBought
			val dailyCap = renewed?.get(2)?.toIntOrNull() ?: 3
			// The setting is a daily limit: every renewal costs more, so manual purchases count as well.
			if (renewedToday < minOf(config.autoExperimentsRenewalCount, dailyCap)) {
				val levelCost = lore.firstNotNullOfOrNull { LEVEL_COST_PATTERN.find(it)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() } ?: 0
				val bitsCost = lore.firstNotNullOfOrNull { BITS_COST_PATTERN.find(it)?.groupValues?.get(1) }
				val cost = listOfNotNull(levelCost.takeIf { it > 0 }?.let { "$it XP Levels" }, bitsCost?.let { "$it Bits" })
					.joinToString(" + ").ifEmpty { "unknown cost" }
				if (lore.any { it.contains("Cannot afford", ignoreCase = true) }) {
					finishMacro(client, "cannot afford the next bonus charge ($cost)")
					return
				}
				val levelsLeft = (client.player?.experienceLevel ?: 0) - levelCost
				if (levelsLeft < superpairsMinLevels) {
					finishMacro(client, "the next bonus charge costs $cost and would leave $levelsLeft XP levels, Superpairs needs $superpairsMinLevels")
					return
				}
				if (clickSlot(client, screen.menu, renewal.index)) {
					chat("buys bonus charge ${renewedToday + 1}/$dailyCap for $cost.")
					session.renewClickedAt = now
					session.scheduleNextAction(now)
				}
				return
			}
		}

		val nextCharge = slots.firstOrNull { cleanName(it.item) == Game.SUPERPAIRS.displayName }
			?.let { loreLines(it.item).firstNotNullOfOrNull { line -> NEXT_CHARGE_PATTERN.find(line)?.groupValues?.get(1) } }
		finishMacro(client, if (nextCharge != null) "no charges left, next charge in $nextCharge" else "all experiments done")
	}

	private fun finishMacro(client: Minecraft, reason: String) {
		client.player?.closeContainer()
		stopMacro("Finished: $reason")
	}

	private fun gameAvailable(lore: List<String>): Boolean {
		if (lore.any { it.contains("cooldown", ignoreCase = true) }) return false
		val charges = lore.firstNotNullOfOrNull { CHARGES_PATTERN.find(it)?.groupValues?.get(1)?.toIntOrNull() }
		return charges == null || charges > 0
	}

	private fun handleStakes(client: Minecraft, session: MacroSession, screen: ContainerScreen, game: Game, now: Long) {
		session.pendingGame = null
		session.pendingTier?.let { tier ->
			if (now - session.pendingTierAt < RESPONSE_TIMEOUT_MS) return
			session.blockedTiers += tier
			session.pendingTier = null
		}

		if (!menuLoaded(screen.menu)) return
		val tiers = containerSlots(screen.menu).mapNotNull { slot ->
			val tier = TIER_PATTERN.find(cleanName(slot.item))?.groupValues?.get(1) ?: return@mapNotNull null
			Triple(slot, tier, loreLines(slot.item))
		}.sortedByDescending { TIER_ORDER.indexOf(it.second) }
		val choice = tiers.firstOrNull { (_, tier, lore) -> "${game.name}:$tier" !in session.blockedTiers && tierPlayable(lore) }
		if (tiers.isEmpty()) {
			stopMacro("Could not read the $game stakes menu")
			return
		}
		if (choice == null) {
			val blocker = tiers.flatMap { it.third }.firstOrNull { line -> TIER_BLOCKERS.any { line.contains(it, ignoreCase = true) } }
			chat("skips ${game.displayName}: no playable tier${blocker?.let { " ($it)" }.orEmpty()}.")
			session.doneGames += game
			goBackOrClose(client, session, screen, now)
			return
		}

		if (game == Game.SUPERPAIRS) {
			tiers.filter { (_, _, lore) -> lore.none { it.contains("Enchanting level too low", ignoreCase = true) } }
				.mapNotNull { (_, _, lore) -> lore.firstNotNullOfOrNull { STARTING_COST_PATTERN.find(it)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() } }
				.minOrNull()?.let { superpairsMinLevels = it }
		}
		val (slot, tier, lore) = choice
		parseRoundsNeeded(lore)?.let { targetRounds[game] = it }
		GuiRecorder.note("experiments") { "$game stakes: picking $tier, target=${targetRounds[game]}" }
		if (clickSlot(client, screen.menu, slot.index)) {
			session.pendingTier = "${game.name}:$tier"
			session.pendingTierAt = now
			session.scheduleNextAction(now)
		}
	}

	private fun tierPlayable(lore: List<String>): Boolean = when {
		lore.any { it.contains(PLAY_MARKER) } -> true
		lore.any { line -> TIER_BLOCKERS.any { line.contains(it, ignoreCase = true) } } -> false
		else -> true
	}

	private fun goBackOrClose(client: Minecraft, session: MacroSession, screen: ContainerScreen, now: Long) {
		val back = containerSlots(screen.menu).firstOrNull { it.item.`is`(Items.ARROW) && cleanName(it.item) == "Go Back" }
		if (back != null && clickSlot(client, screen.menu, back.index)) {
			session.scheduleNextAction(now)
		} else {
			closeScreen(client, session, now)
		}
	}

	private fun handlePlaying(client: Minecraft, session: MacroSession, screen: ContainerScreen, game: Game, now: Long) {
		session.pendingTier = null
		session.currentGame = game
		if (game != Game.SUPERPAIRS || !superpairs.finished) return
		if (superpairs.finishClicks < FINISH_CLICKS) {
			if (superpairs.finishTimer.hasPassed(now)) {
				val revealed = containerSlots(screen.menu).filter { it.index in BOARD_SLOTS_START..BOARD_SLOTS_END && it.hasItem() }
				revealed.randomOrNull()?.let { if (clickSlot(client, screen.menu, it.index)) superpairs.finishClicks++ }
			}
			return
		}
		session.markDone(Game.SUPERPAIRS)
		closeScreen(client, session, now)
		session.awaitClaim(Game.SUPERPAIRS, now)
	}

	private fun handlePets(client: Minecraft, session: MacroSession, screen: ContainerScreen, now: Long) {
		session.petsRequestedAt = 0L
		if (!session.guardianPending) {
			closeScreen(client, session, now)
			return
		}
		if (!menuLoaded(screen.menu)) return
		val slots = containerSlots(screen.menu)
		if (session.guardianClickedAt > 0L) {
			if (now - session.guardianClickedAt < RESPONSE_TIMEOUT_MS) return
			session.guardianClickedAt = 0L
			if (++session.guardianAttempts >= MAX_ATTEMPTS) {
				chat("could not summon your Guardian pet, continuing without it.")
				session.guardianPending = false
				return
			}
		}

		val guardian = slots.firstOrNull { it.hasItem() && cleanName(it.item).contains("Guardian") }
		if (guardian != null) {
			if (loreLines(guardian.item).any { it.contains("Click to despawn") }) {
				session.guardianPending = false
				closeScreen(client, session, now)
			} else if (clickSlot(client, screen.menu, guardian.index)) {
				session.guardianClickedAt = now
				session.scheduleNextAction(now)
			}
			return
		}

		val nextPage = slots.firstOrNull { it.hasItem() && cleanName(it.item).startsWith("Next Page") }
		if (nextPage != null) {
			if (clickSlot(client, screen.menu, nextPage.index)) session.scheduleNextAction(now)
			return
		}
		chat("no Guardian pet found, continuing without it.")
		session.guardianPending = false
		closeScreen(client, session, now)
	}

	private fun requestPetsMenu(client: Minecraft, session: MacroSession, now: Long) {
		if (session.petsRequestedAt > 0L && now - session.petsRequestedAt < PETS_REQUEST_GAP_MS) return
		if (++session.petsRequests > MAX_ATTEMPTS) {
			chat("could not open the pets menu, continuing without the Guardian pet.")
			session.guardianPending = false
			return
		}
		client.player?.connection?.sendCommand("pets")
		session.petsRequestedAt = now
	}

	private fun tickOpenTable(client: Minecraft, session: MacroSession, now: Long) {
		val player = client.player ?: return
		val stand = session.tableStand?.takeIf { it.isAlive && it.distanceTo(player) <= TABLE_SEARCH_RADIUS } ?: findTableStand(client)
		if (stand == null) {
			stopMacro("No Experimentation Table nearby")
			return
		}
		session.tableStand = stand
		val target = session.openTarget ?: stand.position().add(
			Random.nextDouble(-0.2, 0.2),
			Random.nextDouble(0.5, 1.2),
			Random.nextDouble(-0.2, 0.2),
		).also { session.openTarget = it }
		if (player.eyePosition.distanceTo(target) > TABLE_REACH) {
			stopMacro("Too far from the Experimentation Table")
			return
		}
		if (!rotateTowards(client, player, target)) {
			session.openAimedTicks = 0
			return
		}

		session.openAimedTicks++
		if (now - session.lastOpenClickAt < OPEN_RETRY_MS) return
		if (session.openAttempts >= MAX_OPEN_ATTEMPTS) {
			stopMacro("Could not open the Experimentation Table")
			return
		}
		if (!isAimingAtTable(client, player, stand)) {
			// Never right-click blind: a held item could fire its ability instead. Re-aim at another point.
			if (session.openAimedTicks >= RE_AIM_TICKS) {
				session.openAttempts++
				session.openTarget = null
				session.openAimedTicks = 0
			}
			return
		}
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyUse))
		session.openAttempts++
		session.lastOpenClickAt = now
		session.openTarget = null
	}

	private fun isAimingAtTable(client: Minecraft, player: LocalPlayer, stand: ArmorStand): Boolean = when (val hit = client.hitResult) {
		is EntityHitResult -> hit.entity is ArmorStand && hit.entity.distanceTo(stand) < 1.5f
		is BlockHitResult -> hit.type == HitResult.Type.BLOCK && player.mainHandItem.isEmpty &&
			hit.blockPos.center.distanceTo(stand.position()) < 1.5
		else -> false
	}

	private fun findTableStand(client: Minecraft): ArmorStand? {
		val player = client.player ?: return null
		val level = client.level ?: return null
		return level.getEntitiesOfClass(ArmorStand::class.java, player.boundingBox.inflate(TABLE_SEARCH_RADIUS)) { isTableStand(it) }
			.minByOrNull { it.distanceToSqr(player) }
	}

	private fun isTableStand(stand: ArmorStand): Boolean = runCatching {
		val profile = stand.getItemBySlot(EquipmentSlot.HEAD).get(DataComponents.PROFILE) ?: return false
		val value = profile.partialProfile().properties().get("textures").firstOrNull()?.value() ?: return false
		if (value.length > 8192) return false
		String(Base64.getDecoder().decode(value), Charsets.UTF_8).contains(TABLE_TEXTURE_HASH)
	}.getOrDefault(false)

	private fun rotateTowards(client: Minecraft, player: LocalPlayer, target: Vec3): Boolean {
		val delta = target.subtract(player.eyePosition)
		val yaw = (Mth.atan2(delta.z, delta.x) * Mth.RAD_TO_DEG).toFloat() - 90f
		val pitch = (-(Mth.atan2(delta.y, sqrt(delta.x * delta.x + delta.z * delta.z)) * Mth.RAD_TO_DEG)).toFloat()
		val yawDelta = Mth.wrapDegrees(yaw - player.yRot)
		val pitchDelta = pitch - player.xRot
		if (abs(yawDelta) <= AIM_TOLERANCE_DEGREES && abs(pitchDelta) <= AIM_TOLERANCE_DEGREES) {
			return true
		}

		// Ease toward the target and snap each step to the mouse sensitivity grid, like real mouse input.
		val sensitivity = client.options.sensitivity().get() * 0.6 + 0.2
		val grid = (sensitivity * sensitivity * sensitivity * 8.0 * 0.15).toFloat()
		val factor = Random.nextDouble(0.35, 0.6).toFloat()
		player.yRot += snapToGrid(rotationStep(yawDelta, factor), grid)
		player.xRot = (player.xRot + snapToGrid(rotationStep(pitchDelta, factor), grid)).coerceIn(-90f, 90f)
		return false
	}

	private fun rotationStep(delta: Float, factor: Float): Float {
		val eased = delta * factor
		val step = if (abs(eased) < AIM_TOLERANCE_DEGREES) delta else eased
		return step.coerceIn(-MAX_ROTATION_STEP_DEGREES, MAX_ROTATION_STEP_DEGREES)
	}

	private fun snapToGrid(step: Float, grid: Float): Float {
		if (grid <= 0f) return step
		val snapped = (step / grid).roundToInt() * grid
		return if (snapped == 0f && step != 0f) Math.copySign(grid, step) else snapped
	}

	private fun closeScreen(client: Minecraft, session: MacroSession, now: Long) {
		client.player?.closeContainer()
		session.scheduleAfterClose(now)
	}

	private fun menuLoaded(menu: AbstractContainerMenu): Boolean = containerSlots(menu).lastOrNull()?.hasItem() == true

	private fun clickSlot(client: Minecraft, menu: AbstractContainerMenu, slotId: Int): Boolean {
		val player = client.player ?: return false
		val gameMode = client.gameMode ?: return false
		val now = System.currentTimeMillis()
		if (player.containerMenu !== menu || slotId !in menu.slots.indices) return false
		if (now - lastClickAt < MIN_CLICK_GAP_MS || !serverResponsive(now)) return false
		// Taunahi clicks experiment slots with a plain left click (PICKUP, button 0).
		GuiRecorder.noteAutomatedClick()
		gameMode.handleContainerInput(menu.containerId, slotId, 0, ContainerInput.PICKUP, player)
		lastClickAt = now
		return true
	}

	private fun trackServerTicks(now: Long) {
		val count = ServerTickTracker.currentTickCount()
		if (count != lastServerTickCount) {
			lastServerTickCount = count
			lastServerTickChangeAt = now
		}
	}

	private fun serverResponsive(now: Long): Boolean = lastServerTickChangeAt == 0L || now - lastServerTickChangeAt <= SERVER_LAG_MS

	private fun onUserSlotClick(screen: ContainerScreen, slot: Slot) {
		val kind = classify(cleanText(screen.title.string)) as? TableScreen.Stakes ?: return
		if (TIER_PATTERN.containsMatchIn(cleanName(slot.item))) {
			parseRoundsNeeded(loreLines(slot.item))?.let { targetRounds[kind.game] = it }
		}
	}

	private fun blocksUserClicks(screen: ContainerScreen): Boolean {
		if (!isActive()) return false
		return when (classify(cleanText(screen.title.string))) {
			TableScreen.Playing(Game.CHRONOMATRON), TableScreen.Playing(Game.ULTRASEQUENCER) -> true
			TableScreen.Playing(Game.SUPERPAIRS) -> config()?.autoExperimentsAutoSuperpairs == true || macro != null
			else -> false
		}
	}

	private fun resetSolvers() {
		addonSolver = null
		superpairsScreen = null
		superpairs.reset()
		solverContainerId = -1
		solverLeftAt = 0L
		closeRequestedFor = -1
	}

	private fun isActive(): Boolean =
		config()?.experimentationTableModuleEnabled == true && LocationTracker.isOnHypixelSkyBlock && LocationTracker.currentIsland == IslandType.PRIVATE_ISLAND

	private fun inactiveReason(): String = when {
		config()?.experimentationTableModuleEnabled != true -> "Experimentation module is disabled"
		!LocationTracker.isOnHypixelSkyBlock || LocationTracker.currentIsland != IslandType.PRIVATE_ISLAND -> "Not on your Private Island"
		else -> "Unavailable"
	}

	private fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	private fun nextClickDelayMs(): Long {
		val config = config()
		val base = config?.autoExperimentsClickDelayMs ?: 200
		val variety = config?.autoExperimentsDelayVarietyMs ?: 50
		return (base + Random.nextInt(variety + 1)).toLong()
	}

	private fun chat(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("Auto Experiments $message").withStyle(ChatFormatting.GRAY))
	}

	private fun classify(title: String): TableScreen = when {
		title == TABLE_TITLE -> TableScreen.Menu
		title.endsWith(STAKES_SUFFIX) -> Game.byName(title.removeSuffix(STAKES_SUFFIX).trim())?.let { TableScreen.Stakes(it) } ?: TableScreen.Other
		GAME_TITLE_PATTERN.matches(title) -> Game.byName(title.substringBefore(" ("))?.let { TableScreen.Playing(it) } ?: TableScreen.Other
		title.equals("Experiment Over", ignoreCase = true) || title == "Superpairs Rewards" -> TableScreen.Over
		title == "Pets" || title.startsWith("Pets (") -> TableScreen.Pets
		else -> TableScreen.Other
	}

	private fun parseRoundsNeeded(lore: List<String>): Int? =
		lore.asReversed().firstNotNullOfOrNull { ROUNDS_NEEDED_PATTERN.find(it)?.groupValues?.get(1)?.toIntOrNull() }

	private fun containerSlots(menu: AbstractContainerMenu): List<Slot> = menu.slots.filter { it.container !is Inventory }

	private fun cleanText(text: String): String = ChatFormatting.stripFormatting(text) ?: text

	private fun cleanName(stack: ItemStack): String = cleanText(stack.hoverName.string).trim()

	private fun loreLines(stack: ItemStack): List<String> = stack.get(DataComponents.LORE)?.lines()?.map { cleanText(it.string) }.orEmpty()

	private fun isHiddenCard(stack: ItemStack): Boolean {
		if (stack.isEmpty) return false
		val name = cleanName(stack)
		return name == "?" || HIDDEN_CARD_PREFIXES.any(name::startsWith)
	}

	private fun findSlotAt(screen: ContainerScreen, mouseX: Int, mouseY: Int): Slot? {
		val handledScreen = screen as? HandledScreenAccessor ?: return null
		val originX = handledScreen.`xclipsen$getX`()
		val originY = handledScreen.`xclipsen$getY`()
		return screen.menu.slots.firstOrNull { slot ->
			val left = originX + slot.x
			val top = originY + slot.y
			mouseX in left until (left + 16) && mouseY in top until (top + 16)
		}
	}

	private class HumanTimer {
		private var startedAt = 0L
		private var delayMs = 0L

		fun reset(now: Long) {
			startedAt = now
			delayMs = nextClickDelayMs()
		}

		fun hasPassed(now: Long): Boolean {
			if (now - startedAt < delayMs) return false
			reset(now)
			// Taunahi's humanized timer occasionally hesitates with a multiplied delay.
			if (Random.nextDouble() < HESITATION_CHANCE) delayMs *= 2
			return true
		}

		fun clear() {
			startedAt = 0L
			delayMs = 0L
		}
	}

	private abstract class AddonSolver(val game: Game) {
		val timer = HumanTimer()
		var recorded = false
		var clicks = 0
		var lastClockShown = false
		var finished = false

		abstract fun currentRound(slots: List<Slot>): Int

		abstract fun nextClick(clock: Boolean, previousClock: Boolean, slots: List<Slot>, now: Long): Int?

		abstract fun debugLine(): String
	}

	private class ChronomatronSolver : AddonSolver(Game.CHRONOMATRON) {
		private val order = ArrayList<Int>()

		override fun currentRound(slots: List<Slot>): Int =
			slots.firstNotNullOfOrNull { ROUND_PATTERN.find(cleanName(it.item))?.groupValues?.get(1)?.toIntOrNull() }
				?: slots.firstOrNull { it.item.`is`(Items.BOOKSHELF) }?.item?.count
				?: order.size

		override fun nextClick(clock: Boolean, previousClock: Boolean, slots: List<Slot>, now: Long): Int? {
			if (!clock) {
				val lastSlot = order.lastOrNull() ?: 0
				val shown = slots.firstOrNull { it.index == lastSlot }
				if (shown != null && !shown.item.hasFoil()) {
					recorded = false
				}
			}
			if (!recorded && clock) {
				slots.firstOrNull { it.index in BOARD_SLOTS_START..BOARD_SLOTS_END && it.item.hasFoil() }?.let {
					order += it.index
					recorded = true
					clicks = 0
				}
			}

			var target: Int? = null
			if (recorded && clock && order.size > clicks && timer.hasPassed(now)) {
				target = buttonSlot(order[clicks], slots)
			}
			if (clock && !previousClock && clicks != 0 && !recorded) {
				clicks = 0
			}
			return target
		}

		// Buttons are two slots tall; like Taunahi, sometimes press the lower half of the same button.
		private fun buttonSlot(slotIndex: Int, slots: List<Slot>): Int {
			if (Random.nextDouble() > LOWER_BUTTON_CHANCE) return slotIndex
			val upper = slots.firstOrNull { it.index == slotIndex } ?: return slotIndex
			val lower = slots.firstOrNull { it.index == slotIndex + 9 } ?: return slotIndex
			return if (upper.item.item == lower.item.item) lower.index else slotIndex
		}

		override fun debugLine(): String = "game=$game, notes=${order.size}, clicks=$clicks, recorded=$recorded, finished=$finished"
	}

	private class UltrasequencerSolver : AddonSolver(Game.ULTRASEQUENCER) {
		private val order = HashMap<Int, Int>()

		// The longest series shown so far; Hypixel grants the series reward one round early (see roundLimit).
		override fun currentRound(slots: List<Slot>): Int = order.size

		override fun nextClick(clock: Boolean, previousClock: Boolean, slots: List<Slot>, now: Long): Int? {
			if (clock) {
				recorded = false
			} else {
				if (!recorded) {
					order.clear()
					recorded = true
					clicks = 0
				}
				// Keep collecting while the pattern is shown so a late slot update cannot drop a step.
				for (slot in slots) {
					if (slot.index in 9..44 && isSequenceItem(slot.item)) {
						order[slot.item.count - 1] = slot.index
					}
				}
			}
			return if (clock && order.containsKey(clicks) && timer.hasPassed(now)) order[clicks] else null
		}

		private fun isSequenceItem(stack: ItemStack): Boolean =
			stack.item is DyeItem || stack.`is`(Items.BONE_MEAL) || stack.`is`(Items.LAPIS_LAZULI) || SEQUENCE_NAME_PATTERN.matches(cleanName(stack))

		override fun debugLine(): String = "game=$game, steps=${order.size}, clicks=$clicks, recorded=$recorded, finished=$finished"
	}

	private data class RewardKey(val item: Item, val name: String, val detail: String)

	private data class Pick(val slot: Int, val reason: String)

	private class SuperpairsSolver {
		val timer = HumanTimer()
		val finishTimer = HumanTimer()
		private val remembered = HashMap<Int, ItemStack>()
		private val boardSlots = HashSet<Int>()
		private val hiddenSlots = HashSet<Int>()
		private var lastRevealedSlot = -1
		private var turnFirstSlot = -1
		private var pendingSlot = -1
		private var pendingSince = 0L
		var state = PairState.UNKNOWN
			private set
		var finished = false
			private set
		var finishClicks = 0
		var remainingClicks: Int? = null
			private set

		fun reset() {
			remembered.clear()
			boardSlots.clear()
			hiddenSlots.clear()
			lastRevealedSlot = -1
			turnFirstSlot = -1
			pendingSlot = -1
			pendingSince = 0L
			state = PairState.UNKNOWN
			finished = false
			finishClicks = 0
			remainingClicks = null
			timer.clear()
			finishTimer.clear()
		}

		fun hasMemory(slotIndex: Int): Boolean = remembered.containsKey(slotIndex)

		fun rememberedAt(slotIndex: Int): ItemStack? = remembered[slotIndex]

		fun observe(slotIndex: Int, stack: ItemStack) {
			if (slotIndex !in BOARD_SLOTS_START..BOARD_SLOTS_END) return
			if (isHiddenCard(stack)) {
				boardSlots += slotIndex
				hiddenSlots += slotIndex
				// The first card of the turn flipped back: the turn ended without a match.
				if (slotIndex == turnFirstSlot && slotIndex != pendingSlot) turnFirstSlot = -1
				return
			}
			if (stack.isEmpty || slotIndex !in boardSlots) return
			if (slotIndex == pendingSlot) pendingSlot = -1
			// Like SkyHanni, keep the latest face-up item of every card, not only the first one seen after a flip.
			val previous = remembered[slotIndex]
			if (previous == null || !ItemStack.matches(previous, stack)) remembered[slotIndex] = stack.copy()
			if (hiddenSlots.remove(slotIndex)) {
				lastRevealedSlot = slotIndex
				if (slotIndex == turnFirstSlot && isPowerup(stack)) turnFirstSlot = -1
			}
		}

		fun onClicked(slotIndex: Int, now: Long) {
			pendingSlot = slotIndex
			pendingSince = now
			// Track the turn ourselves so a stale "Click any button!" name cannot hide an open first card.
			turnFirstSlot = if (turnFirstSlot == -1 && state != PairState.PICK_INSTANT) slotIndex else -1
		}

		fun tick(slots: List<Slot>, now: Long, autoClick: Boolean): Pick? {
			slots.forEach { observe(it.index, it.item) }
			val namedState = detectState(slots)
			val newState = if (namedState == PairState.PICK_FIRST && turnFirstSlot != -1) PairState.PICK_SECOND else namedState
			if (newState == PairState.FINISHED && state != PairState.FINISHED) {
				finished = true
				finishTimer.reset(now)
			}
			state = newState
			// Wait for the server to flip the last clicked card so a slow response cannot cause a double pick.
			if (pendingSlot != -1 && now - pendingSince < CARD_RESPONSE_TIMEOUT_MS) return null
			pendingSlot = -1
			if (!autoClick || finished || !timer.hasPassed(now)) return null

			val hidden = slots.filter { it.index in BOARD_SLOTS_START..BOARD_SLOTS_END && isHiddenCard(it.item) }.map { it.index }
			val unknown = hidden.filterNot(remembered::containsKey)
			val known = hidden.filter(remembered::containsKey)
			val pairs = known.groupBy { rewardKey(remembered.getValue(it)) }
				.filter { (_, group) -> group.size >= 2 && !isPowerup(remembered.getValue(group.first())) }
			val avoidXp = XclipsenIrcBridgeClient.instance?.config()?.autoExperimentsAvoidXpPairs == true
			val xpPairs = if (avoidXp) pairs.count { (key, _) -> isXpReward(key) } else 0
			// Avoid XP Pairs only defers XP pairs: once no unknown card is left, or the remaining clicks are just
			// enough to collect the known XP pairs, they are taken so no remembered pair is left behind.
			val takeXp = !avoidXp || unknown.isEmpty() || remainingClicks?.let { it <= xpPairs * 2 + 1 } == true
			val fallback = unknown.randomOrNull()?.let { Pick(it, "explore unknown card") }
				?: hidden.randomOrNull()?.let { Pick(it, "random hidden card") }
			return when (state) {
				PairState.PICK_FIRST -> pickFirst(pairs, takeXp) ?: fallback
				PairState.PICK_SECOND -> pickMatch(known, takeXp) ?: fallback
				PairState.PICK_INSTANT -> pickInstant(known, takeXp) ?: fallback
				PairState.WAIT, PairState.FINISHED, PairState.UNKNOWN -> null
			}
		}

		private fun pickFirst(pairs: Map<RewardKey, List<Int>>, takeXp: Boolean): Pick? {
			pairs.filterKeys { !isXpReward(it) }.values.flatten().randomOrNull()?.let { return Pick(it, "known pair") }
			if (!takeXp) return null
			return pairs.values.flatten().randomOrNull()?.let { Pick(it, "known XP pair") }
		}

		private fun pickMatch(known: List<Int>, takeXp: Boolean): Pick? {
			val firstSlot = turnFirstSlot.takeIf { it != -1 } ?: lastRevealedSlot
			val first = remembered[firstSlot] ?: return null
			val key = rewardKey(first)
			if (isXpReward(key) && !takeXp) return null
			return known.firstOrNull { it != firstSlot && rewardKey(remembered.getValue(it)) == key }
				?.let { Pick(it, "match of slot $firstSlot (${key.name})") }
		}

		private fun pickInstant(known: List<Int>, takeXp: Boolean): Pick? {
			val rewards = known.filterNot { isPowerup(remembered.getValue(it)) }
			rewards.filterNot { isXpReward(rewardKey(remembered.getValue(it))) }.randomOrNull()?.let { return Pick(it, "instant reward") }
			return rewards.takeIf { takeXp }?.randomOrNull()?.let { Pick(it, "instant XP reward") }
		}

		private fun detectState(slots: List<Slot>): PairState {
			remainingClicks = slots.firstOrNull { it.index == REMAINING_CLICKS_SLOT }?.let { slot ->
				(listOf(cleanName(slot.item)) + loreLines(slot.item)).firstNotNullOfOrNull { REMAINING_CLICKS_PATTERN.find(it)?.groupValues?.get(1)?.toIntOrNull() }
			}
			if (remainingClicks == 0) return PairState.FINISHED
			val names = slots.map { cleanName(it.item) }
			return when {
				names.any { it.startsWith("Click any button") } -> PairState.PICK_FIRST
				names.any { it.startsWith("Click a second button") } -> PairState.PICK_SECOND
				names.any { it.startsWith("Next button is instantly rewarded") } -> PairState.PICK_INSTANT
				names.any { it == "?" } -> PairState.WAIT
				else -> PairState.UNKNOWN
			}
		}

		private fun rewardKey(stack: ItemStack): RewardKey {
			val detail = if (stack.`is`(Items.ENCHANTED_BOOK)) loreLines(stack).getOrNull(2)?.trim().orEmpty() else ""
			return RewardKey(stack.item, cleanName(stack), detail)
		}

		private fun isXpReward(key: RewardKey): Boolean = key.name.contains("Enchanting Exp", ignoreCase = true)

		private fun isPowerup(stack: ItemStack): Boolean = loreLines(stack).any { it.contains("powerup", ignoreCase = true) }

		fun debugLine(): String =
			"game=SUPERPAIRS, state=$state, remembered=${remembered.size}, hidden=${hiddenSlots.size}, turnFirst=$turnFirstSlot, " +
				"clicksLeft=$remainingClicks, finished=$finished"
	}

	private class MacroSession {
		val doneGames: EnumSet<Game> = EnumSet.noneOf(Game::class.java)
		val blockedTiers = HashSet<String>()
		var actionReadyAt = 0L
		var currentGame: Game? = null
		var pendingGame: Game? = null
		var pendingGameAt = 0L
		var pendingTier: String? = null
		var pendingTierAt = 0L
		var renewalsBought = 0
		var renewalsExhausted = false
		var renewClickedAt = 0L
		var renewAttempts = 0
		var renewedAt = 0L
		var awaitingClaim: Game? = null
		var awaitingClaimSince = 0L
		var guardianPending = false
		var guardianClickedAt = 0L
		var guardianAttempts = 0
		var petsRequestedAt = 0L
		var petsRequests = 0
		var tableStand: ArmorStand? = null
		var openTarget: Vec3? = null
		var openAimedTicks = 0
		var openAttempts = 0
		var lastOpenClickAt = 0L
		private var settledContainerId = -1

		fun markDone(game: Game) {
			if (game == Game.SUPERPAIRS) {
				// Superpairs spends the charge; the add-ons unlock again with the next bonus charge.
				doneGames += Game.entries
			} else {
				doneGames += game
			}
		}

		fun scheduleNextAction(now: Long) {
			actionReadyAt = now + nextClickDelayMs()
		}

		fun awaitClaim(game: Game, now: Long) {
			awaitingClaim = game
			awaitingClaimSince = now
			scheduleAfterClose(now)
		}

		fun scheduleAfterClose(now: Long) {
			actionReadyAt = now + POST_CLOSE_GRACE_MS + nextClickDelayMs()
		}

		/** Gives every newly opened menu one reaction delay before the macro acts on it. */
		fun settle(containerId: Int, now: Long): Boolean {
			if (containerId == settledContainerId) return true
			settledContainerId = containerId
			scheduleNextAction(now)
			return false
		}

		fun resetOpening() {
			openTarget = null
			openAimedTicks = 0
			openAttempts = 0
			lastOpenClickAt = 0L
		}

		fun debugLine(): String =
			"done=$doneGames, current=$currentGame, pending=${pendingGame ?: pendingTier ?: "none"}, awaitingClaim=$awaitingClaim, renewals=$renewalsBought, " +
				"guardianPending=$guardianPending, openAttempts=$openAttempts"
	}
}
