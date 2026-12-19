package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.automation.AotvItems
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
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.Interaction
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.DyeItem
import net.minecraft.world.item.EnderpearlItem
import net.minecraft.world.item.FishingRodItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.ProjectileItem
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Base64
import java.util.EnumMap
import java.util.EnumSet
import kotlin.random.Random

/**
 * Auto experiments modelled on Taunahi's Experiments script: the add-on solvers, the Superpairs memory,
 * the click style (left click, randomized timer, lag pause) and the table macro flow follow Taunahi 4.1.10.
 * XP refills use the table's own bottle menu with live prices and a bounded purchase plan.
 */
object ExperimentationTableFeature {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_experimentation")

	private const val TABLE_TITLE = "Experimentation Table"
	private const val STAKES_SUFFIX = "➜ Stakes"
	private const val TABLE_TEXTURE_HASH = "e529abc8830953f4d91edfff24695a9f62758fa4c51b29ac246c3749eaae89b3"
	private const val TABLE_SEARCH_RADIUS = 6.0
	// The new table model is display entities with a title label above it and Interaction hitboxes around it.
	private const val TABLE_HORIZONTAL_REACH = 2.0
	private const val TABLE_VERTICAL_REACH = 5.0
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
	private const val AIM_HINT_INTERVAL_MS = 2_000L
	private const val POST_CLOSE_GRACE_MS = 1_000L
	private const val SOLVER_GRACE_MS = 1_000L
	private const val CLAIM_TIMEOUT_MS = 12_000L
	private const val CARD_RESPONSE_TIMEOUT_MS = 1_500L
	private const val MAX_ATTEMPTS = 3
	private const val MAX_OPEN_ATTEMPTS = 4
	private const val FINISH_CLICKS = 3
	private const val BEGINNER_SUPERPAIRS_LEVELS = 25
	private const val MAX_REFILL_BOTTLES = 10
	private const val REFILL_TIMEOUT_MS = 30_000L
	private const val BOTTLE_RESPONSE_GAP_MS = 500L
	// Hypixel shows "Grants 1,050,000 XP Orbs."; older menus said "experience orbs".
	private val BOTTLE_XP_PATTERN = Regex("""Grants ([\d,]+) (?:XP|experience) orbs\b""", RegexOption.IGNORE_CASE)
	private val BOTTLE_PRICE_PATTERN = Regex("""^([\d,]+(?:\.\d+)?) Coins$""")
	private val BOTTLE_APPLIED_PATTERN = Regex("""^Level When Applied: (\d+)$""")
	private val BOTTLE_LEVEL_PATTERN = Regex("""^Your Exp Level: (\d+)$""")
	private val BOTTLE_NAMES = setOf("Experience Bottle", "Grand Experience Bottle", "Titanic Experience Bottle", "Colossal Experience Bottle")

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
	private val XP_AMOUNT_PATTERN = Regex("""([\d.,]+)\s*([kKmM]?) Enchanting Exp""")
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
		data object Bottles : TableScreen
		data object Pets : TableScreen
		data object Other : TableScreen
	}

	private enum class PairState { PICK_FIRST, PICK_SECOND, PICK_INSTANT, WAIT, FINISHED, UNKNOWN }

	private val targetRounds = EnumMap<Game, Int>(Game::class.java)
	private var superpairsRequiredLevels = BEGINNER_SUPERPAIRS_LEVELS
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

		val screen = client.gui.screen() as? ContainerScreen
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

	/** Why [startMacro] would refuse now (module off, not on the Private Island), or null; the Macro Launcher shows it. */
	fun macroStartBlocker(): String? = if (isActive()) null else inactiveReason()

	fun startMacro(): String? {
		macroStartBlocker()?.let { return it }
		if (macro != null) return "Auto Experiments is already running."
		macro = MacroSession().also { it.guardianPending = config()?.autoExperimentsUseGuardianPet == true }
		chat("started. Look at your Experimentation Table; Escape stops the macro.")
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
		val screen = Minecraft.getInstance().gui.screen() as? ContainerScreen
		val session = macro
		val solverLine = addonSolver?.debugLine() ?: superpairs.debugLine()
		return "enabled=${config?.experimentationTableModuleEnabled == true}, active=${isActive()}, island=${LocationTracker.currentIsland}, " +
			"screen=${screen?.let { classify(cleanText(it.title.string)) } ?: "none"}, solver=[$solverLine], targets=$targetRounds, " +
			"macro=${session?.debugLine() ?: "off"}, lagPause=${!serverResponsive(System.currentTimeMillis())}"
	}

	fun onSlotUpdate(screenHandler: AbstractContainerMenu) {
		val screen = superpairsScreen?.takeIf { it.menu === screenHandler } ?: return
		for (slot in containerSlots(screen.menu)) {
			superpairs.observe(slot.index, slot.raw)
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
		if (config()?.autoExperimentsAutoPairs != true || !isHiddenCard(slot.raw)) {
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

		val slots = containerSlots(screen.menu).filter { it.hasRawItem() }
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

		val clock = slots.any { it.raw.`is`(Items.CLOCK) }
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
		if (client.gui.screen() != null && screen == null) {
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
			TableScreen.Bottles -> handleBottles(client, session, screen, now)
			TableScreen.Pets -> handlePets(client, session, screen, now)
			TableScreen.Other -> stopMacro("Unexpected menu \"${cleanText(screen.title.string).take(32)}\"")
		}
	}

	private fun handleTableMenu(client: Minecraft, session: MacroSession, screen: ContainerScreen, now: Long) {
		session.pendingTier = null
		if (session.refillTargetLevels > 0) {
			if (now - session.refillStartedAt >= REFILL_TIMEOUT_MS) {
				stopMacro("XP refill timed out")
				return
			}
			if (session.bottlesRequestedAt > 0L) {
				if (now - session.bottlesRequestedAt >= RESPONSE_TIMEOUT_MS) stopMacro("Could not open Experience Bottles")
				return
			}
			if (!menuLoaded(screen.menu)) return
			val bottles = containerSlots(screen.menu).firstOrNull { cleanName(it.raw) == "Experience Bottles" }
			if (bottles == null) {
				stopMacro("Experience Bottles button missing")
			} else if (clickSlot(client, screen.menu, bottles.index)) {
				session.bottlesRequestedAt = now
				session.scheduleNextAction(now)
			}
			return
		}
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
		val slots = containerSlots(screen.menu).filter { it.hasRawItem() }
		if (session.renewedAt > 0L) {
			// The menu may still show the old cooldown lore; never act on it, or a second charge could be bought.
			val superpairsReady = slots.firstOrNull { cleanName(it.raw) == Game.SUPERPAIRS.displayName }?.let { gameAvailable(loreLines(it.raw)) } == true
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
			val slot = slots.firstOrNull { cleanName(it.raw) == game.displayName } ?: continue
			val lore = loreLines(slot.raw)
			// Superpairs has several charges; replay it while the menu counts charges, otherwise play it once.
			if (!gameAvailable(lore) || (game == Game.SUPERPAIRS && session.superpairsPlayed && chargesLeft(lore) == null)) {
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
		val renewal = slots.firstOrNull { it.raw.`is`(Items.BLAZE_POWDER) }
		// Why no bonus charge is bought, so the finish message does not read as if nothing could be renewed.
		var renewalNote = when {
			renewal == null -> null
			config?.autoExperimentsBuyRenewals != true -> "buying bonus charges is off"
			session.renewalsExhausted -> "no bonus charge left to buy"
			else -> null
		}
		if (config?.autoExperimentsBuyRenewals == true && renewal != null && !session.renewalsExhausted) {
			val lore = loreLines(renewal.raw)
			val renewed = lore.firstNotNullOfOrNull { RENEWED_PATTERN.find(it) }?.groupValues
			val renewedToday = renewed?.get(1)?.toIntOrNull() ?: session.renewalsBought
			val dailyCap = renewed?.get(2)?.toIntOrNull() ?: 3
			// The setting is a daily limit: every renewal costs more, so manual purchases count as well.
			if (renewedToday < minOf(config.autoExperimentsRenewalCount, dailyCap)) {
				val levelCost = lore.firstNotNullOfOrNull { LEVEL_COST_PATTERN.find(it)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() } ?: 0
				val bitsCost = lore.firstNotNullOfOrNull { BITS_COST_PATTERN.find(it)?.groupValues?.get(1) }
				val cost = listOfNotNull(levelCost.takeIf { it > 0 }?.let { "$it XP Levels" }, bitsCost?.let { "$it Bits" })
					.joinToString(" + ").ifEmpty { "unknown cost" }
				val requiredLevels = levelCost + superpairsRequiredLevels
				if ((client.player?.experienceLevel ?: 0) < requiredLevels) {
					requestXpRefill(client, session, screen, requiredLevels, now)
					return
				}
				if (lore.any { it.contains("Cannot afford", ignoreCase = true) }) {
					finishMacro(client, "cannot afford the next bonus charge ($cost)")
					return
				}
				if (clickSlot(client, screen.menu, renewal.index)) {
					chat("buys bonus charge ${renewedToday + 1}/$dailyCap for $cost.")
					session.renewClickedAt = now
					session.scheduleNextAction(now)
				}
				return
			}
			renewalNote = if (renewedToday >= dailyCap) {
				"all $dailyCap bonus charges bought today"
			} else {
				"bonus charge limit reached ($renewedToday/${config.autoExperimentsRenewalCount} per day, setting \"Bonus Charges per Day\")"
			}
		}

		val nextCharge = slots.firstOrNull { cleanName(it.raw) == Game.SUPERPAIRS.displayName }
			?.let { loreLines(it.raw).firstNotNullOfOrNull { line -> NEXT_CHARGE_PATTERN.find(line)?.groupValues?.get(1) } }
		val done = if (nextCharge != null) "no charges left, next charge in $nextCharge" else "all experiments done"
		finishMacro(client, renewalNote?.let { "$done; $it" } ?: done)
	}

	private fun finishMacro(client: Minecraft, reason: String) {
		client.player?.closeContainer()
		stopMacro("Finished: $reason")
	}

	private fun gameAvailable(lore: List<String>): Boolean {
		if (lore.any { it.contains("cooldown", ignoreCase = true) }) return false
		val charges = chargesLeft(lore)
		return charges == null || charges > 0
	}

	private fun chargesLeft(lore: List<String>): Int? =
		lore.firstNotNullOfOrNull { CHARGES_PATTERN.find(it)?.groupValues?.get(1)?.toIntOrNull() }

	private fun handleStakes(client: Minecraft, session: MacroSession, screen: ContainerScreen, game: Game, now: Long) {
		session.pendingGame = null
		session.pendingTier?.let { tier ->
			if (now - session.pendingTierAt < RESPONSE_TIMEOUT_MS) return
			// Never fall back to a lower tier: the macro always plays the highest unlocked one.
			stopMacro("${tier.substringAfter(':')} ${game.displayName} did not start")
			return
		}

		if (!menuLoaded(screen.menu)) return
		val tiers = containerSlots(screen.menu).mapNotNull { slot ->
			val tier = TIER_PATTERN.find(cleanName(slot.raw))?.groupValues?.get(1) ?: return@mapNotNull null
			Triple(slot, tier, loreLines(slot.raw))
		}.sortedByDescending { TIER_ORDER.indexOf(it.second) }
		val desired = tiers.firstOrNull { (_, _, lore) ->
			lore.none { it.contains("Enchanting level too low", ignoreCase = true) || it.contains("Practice mode", ignoreCase = true) }
		}
		val requiredLevels = desired?.third?.firstNotNullOfOrNull {
			STARTING_COST_PATTERN.find(it)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
		}
		if (game == Game.SUPERPAIRS && requiredLevels != null) superpairsRequiredLevels = requiredLevels
		if (requiredLevels != null && (client.player?.experienceLevel ?: 0) < requiredLevels) {
			requestXpRefill(client, session, screen, requiredLevels, now)
			return
		}
		if (tiers.isEmpty()) {
			stopMacro("Could not read the $game stakes menu")
			return
		}
		if (desired == null) {
			val blocker = tiers.flatMap { it.third }.firstOrNull { line -> TIER_BLOCKERS.any { line.contains(it, ignoreCase = true) } }
			chat("skips ${game.displayName}: no playable tier${blocker?.let { " ($it)" }.orEmpty()}.")
			session.doneGames += game
			goBackOrClose(client, session, screen, now)
			return
		}

		val (slot, tier, lore) = desired
		if (!tierPlayable(lore)) {
			val blocker = lore.firstOrNull { line -> TIER_BLOCKERS.any { line.contains(it, ignoreCase = true) } }
			stopMacro("$tier ${game.displayName} is not playable${blocker?.let { " ($it)" }.orEmpty()}")
			return
		}
		parseRoundsNeeded(lore)?.let { targetRounds[game] = it }
		GuiRecorder.note("experiments") { "$game stakes: picking $tier, target=${targetRounds[game]}" }
		if (clickSlot(client, screen.menu, slot.index)) {
			session.pendingTier = "${game.name}:$tier"
			session.pendingTierAt = now
			session.scheduleNextAction(now)
		}
	}

	private fun requestXpRefill(client: Minecraft, session: MacroSession, screen: ContainerScreen, levels: Int, now: Long) {
		if (levels !in 1..1_000) {
			stopMacro("Invalid XP level requirement")
			return
		}
		session.refillTargetLevels = levels
		session.refillStartedAt = now
		session.refillPurchases = 0
		session.bottleClickedAt = 0L
		session.bottlesRequestedAt = 0L
		session.pendingGame = null
		goBackOrClose(client, session, screen, now)
	}

	private data class BottleOffer(val slot: Int, val name: String, val xp: Long, val price: Double, val appliedLevel: Int, val purchasable: Boolean)
	private data class BottlePlan(val counts: List<Int>, val price: Double, val xp: Long) {
		val clicks: Int get() = counts.sum()
	}

	private fun currentXpLevel(player: LocalPlayer): Double = player.experienceLevel + player.experienceProgress.toDouble()

	/** Estimate between server level previews: SkyBlock's XP curve differs from vanilla Minecraft.
	 * Recalculate after each confirmed bottle and stop as soon as the actual target is reached.
	 * Above the largest preview the last segment is extended; that underestimates, and the next round buys the rest.
	 */
	private fun estimateMissingXp(offers: List<BottleOffer>, currentLevel: Double, targetLevel: Int): Long? {
		val points = (listOf(currentLevel to 0L) + offers.filter { it.appliedLevel > currentLevel }
			.map { it.appliedLevel.toDouble() to it.xp }).sortedBy { it.first }
		var upper = points.indexOfFirst { it.first >= targetLevel }
		if (upper < 0 && points.size >= 2) upper = points.lastIndex
		if (upper <= 0) return null
		val (lowLevel, lowXp) = points[upper - 1]
		val (highLevel, highXp) = points[upper]
		if (highXp <= lowXp || highLevel <= lowLevel) return null
		return kotlin.math.ceil(lowXp + (highXp - lowXp) * (targetLevel - lowLevel) / (highLevel - lowLevel)).toLong()
	}

	/** At most four offers and ten bottles: enumerate all combinations, including Grand/Titanic mixes. */
	private fun cheapestBottlePlan(offers: List<BottleOffer>, missingXp: Long, limit: Int): BottlePlan? {
		var best: BottlePlan? = null
		val counts = IntArray(offers.size)
		fun search(index: Int, remaining: Int, xp: Long, price: Double) {
			if (xp >= missingXp) {
				val candidate = BottlePlan(counts.toList(), price, xp)
				val old = best
				if (old == null || candidate.price < old.price ||
					(candidate.price == old.price && (candidate.clicks < old.clicks ||
						(candidate.clicks == old.clicks && candidate.xp < old.xp)))) best = candidate
				return
			}
			if (index == offers.size || remaining == 0 || price > (best?.price ?: Double.MAX_VALUE)) return
			val offer = offers[index]
			for (count in 0..remaining) {
				counts[index] = count
				search(index + 1, remaining - count, xp + count * offer.xp, price + count * offer.price)
			}
			counts[index] = 0
		}
		search(0, limit, 0L, 0.0)
		return best
	}

	private fun handleBottles(client: Minecraft, session: MacroSession, screen: ContainerScreen, now: Long) {
		val player = client.player ?: return
		if (session.refillTargetLevels == 0) {
			goBackOrClose(client, session, screen, now)
			return
		}
		if (now - session.refillStartedAt >= REFILL_TIMEOUT_MS) {
			stopMacro("XP refill timed out")
			return
		}
		if (session.bottleClickedAt > 0L) {
			if (currentXpLevel(player) <= session.bottleLevelBefore) {
				// Never retry an unacknowledged purchase: a delayed response could spend coins twice.
				if (now - session.bottleClickedAt >= RESPONSE_TIMEOUT_MS) stopMacro("XP bottle purchase was not confirmed")
				return
			}
			if (now - session.bottleClickedAt < BOTTLE_RESPONSE_GAP_MS) return
			session.bottleClickedAt = 0L
		}
		if (player.experienceLevel >= session.refillTargetLevels) {
			session.refillTargetLevels = 0
			session.bottlesRequestedAt = 0L
			goBackOrClose(client, session, screen, now)
			return
		}
		if (!menuLoaded(screen.menu)) return
		val bottleSlots = containerSlots(screen.menu).filter { cleanName(it.raw) in BOTTLE_NAMES }
		// Wait for the server to refresh the prices/availability after consuming a bottle.
		if (bottleSlots.any { slot -> loreLines(slot.raw).firstNotNullOfOrNull {
			BOTTLE_LEVEL_PATTERN.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull()
		} != player.experienceLevel }) return
		val quotes = bottleSlots.mapNotNull { slot ->
			val lore = loreLines(slot.raw)
			val xp = lore.firstNotNullOfOrNull { BOTTLE_XP_PATTERN.find(it)?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull() }
			val priceIndex = lore.indexOf("Bazaar Price")
			val price = lore.getOrNull(priceIndex + 1)?.takeIf { priceIndex >= 0 }
				?.let { BOTTLE_PRICE_PATTERN.matchEntire(it)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() }
			if (xp == null || xp !in 1L..10_000_000L || price == null || !price.isFinite() || price <= 0.0) return@mapNotNull null
			val appliedLevel = lore.firstNotNullOfOrNull { BOTTLE_APPLIED_PATTERN.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
				?.takeIf { it in player.experienceLevel..10_000 } ?: return@mapNotNull null
			BottleOffer(slot.index, cleanName(slot.raw), xp, price, appliedLevel, "Click to buy now!" in lore)
		}
		if (quotes.size > BOTTLE_NAMES.size || quotes.map { it.name }.distinct().size != quotes.size) {
			stopMacro("Ambiguous XP bottle offers")
			return
		}
		val missing = estimateMissingXp(quotes, currentXpLevel(player), session.refillTargetLevels)
		if (missing == null) {
			val previews = quotes.joinToString { "${it.name.removeSuffix(" Experience Bottle").removeSuffix(" Bottle")} ${it.appliedLevel}" }
			LOGGER.info("XP estimate failed: level {} -> target {}, readable previews [{}]", "%.2f".format(currentXpLevel(player)), session.refillTargetLevels, previews)
			for (slot in bottleSlots) LOGGER.info("  bottle slot {} '{}': {}", slot.index, cleanName(slot.raw), loreLines(slot.raw).joinToString(" | "))
			GuiRecorder.note("experiments") { "XP estimate failed: level ${player.experienceLevel} -> ${session.refillTargetLevels}, previews [$previews]" }
			stopMacro("Could not estimate XP to level ${session.refillTargetLevels} (level ${player.experienceLevel}, previews: ${previews.ifEmpty { "none readable" }})")
			return
		}
		val offers = quotes.filter { it.purchasable }
		val plan = cheapestBottlePlan(offers, missing, MAX_REFILL_BOTTLES - session.refillPurchases)
		if (plan == null) {
			stopMacro("Cannot buy enough XP within the $MAX_REFILL_BOTTLES-bottle limit (coins or offers unavailable)")
			return
		}
		val offer = offers.indices.filter { plan.counts[it] > 0 }.maxByOrNull { offers[it].xp }?.let { offers[it] } ?: return
		if (clickSlot(client, screen.menu, offer.slot)) {
			if (session.refillPurchases == 0) chat("estimated refill to level ${session.refillTargetLevels}: ${offers.indices.filter { plan.counts[it] > 0 }.joinToString { "${plan.counts[it]}x ${offers[it].name}" }} (at most $MAX_REFILL_BOTTLES bottles).")
			session.refillPurchases++
			session.bottleLevelBefore = currentXpLevel(player)
			session.bottleClickedAt = now
			session.scheduleNextAction(now)
		}
	}

	private fun tierPlayable(lore: List<String>): Boolean = when {
		lore.any { it.contains(PLAY_MARKER) } -> true
		lore.any { line -> TIER_BLOCKERS.any { line.contains(it, ignoreCase = true) } } -> false
		else -> true
	}

	private fun goBackOrClose(client: Minecraft, session: MacroSession, screen: ContainerScreen, now: Long) {
		val back = containerSlots(screen.menu).firstOrNull { it.raw.`is`(Items.ARROW) && cleanName(it.raw) == "Go Back" }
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
				val revealed = containerSlots(screen.menu).filter { superpairs.isBoardCard(it.index) && it.hasRawItem() }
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

		val guardian = slots.firstOrNull { it.hasRawItem() && cleanName(it.raw).contains("Guardian") }
		if (guardian != null) {
			if (loreLines(guardian.raw).any { it.contains("Click to despawn") }) {
				session.guardianPending = false
				closeScreen(client, session, now)
			} else if (clickSlot(client, screen.menu, guardian.index)) {
				session.guardianClickedAt = now
				session.scheduleNextAction(now)
			}
			return
		}

		val nextPage = slots.firstOrNull { it.hasRawItem() && cleanName(it.raw).startsWith("Next Page") }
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
		val anchor = session.tableAnchor?.takeIf { it.isAlive && it.distanceTo(player) <= TABLE_SEARCH_RADIUS } ?: findTableAnchor(client)
		session.tableAnchor = anchor
		// The player aims at the table; the macro never turns the camera and only presses the use key on the table.
		val problem = aimProblem(client, player, anchor)
		if (problem != null) {
			if (now - session.lastAimHintAt >= AIM_HINT_INTERVAL_MS) {
				session.lastAimHintAt = now
				client.gui.hud.setOverlayMessage(Component.literal("Auto Experiments: $problem").withStyle(ChatFormatting.GRAY), false)
				GuiRecorder.note("experiments") { "not opening the table: $problem (hit=${client.hitResult?.let(::describeHit)}, anchor=${anchor?.let(::describeEntity)})" }
			}
			return
		}
		if (now - session.lastOpenClickAt < OPEN_RETRY_MS) return
		if (session.openAttempts >= MAX_OPEN_ATTEMPTS) {
			stopMacro("Could not open the Experimentation Table")
			return
		}
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyUse))
		session.openAttempts++
		session.lastOpenClickAt = now
	}

	/** Why the use key would not hit the table right now, or null when it would. */
	private fun aimProblem(client: Minecraft, player: LocalPlayer, anchor: Entity?): String? = when (val hit = client.hitResult) {
		// Interaction hitboxes and armor stands answer the click themselves; the held item is never used.
		is EntityHitResult -> when {
			hit.entity !is ArmorStand && hit.entity !is Interaction -> "look at your Experimentation Table"
			anchor != null && nearTable(hit.entity.position(), anchor) -> null
			anchor == null && hit.entity is ArmorStand -> null
			anchor == null -> "Experimentation Table not found nearby"
			else -> "look at your Experimentation Table"
		}
		is BlockHitResult -> when {
			hit.type != HitResult.Type.BLOCK -> "look at your Experimentation Table"
			anchor == null -> "Experimentation Table not found nearby"
			!nearTable(Vec3.atCenterOf(hit.blockPos), anchor) -> "look at your Experimentation Table"
			// A block click falls through to the held item when the server ignores it: never fire an ability that way.
			else -> player.mainHandItem.takeUnless { it.isEmpty }?.let(::useClickHazard)?.let { "hold an empty hand or a plain tool, not $it" }
		}
		else -> "look at your Experimentation Table"
	}

	/** What a use click with [stack] could trigger besides the table (teleport, placement, a throw or an ability), or null. */
	private fun useClickHazard(stack: ItemStack): String? {
		val item = stack.item
		return when {
			AotvItems.isAotv(stack) -> "the Aspect of the Void (a click would teleport)"
			item is BlockItem -> "a block (a click would try to place it)"
			item is ProjectileItem || item is EnderpearlItem || item is FishingRodItem -> "a throwable item or rod (a click would use it)"
			loreLines(stack).any { it.contains("RIGHT CLICK") } -> "an item with a right-click ability (a click would fire it)"
			else -> null
		}
	}

	private fun nearTable(position: Vec3, anchor: Entity): Boolean {
		val dx = position.x - anchor.x
		val dz = position.z - anchor.z
		return dx * dx + dz * dz <= TABLE_HORIZONTAL_REACH * TABLE_HORIZONTAL_REACH && kotlin.math.abs(position.y - anchor.y) <= TABLE_VERTICAL_REACH
	}

	/** The table's textured head stand, or the "Experimentation Table" title label of the newer table model. */
	private fun findTableAnchor(client: Minecraft): Entity? {
		val player = client.player ?: return null
		val level = client.level ?: return null
		val nearby = level.getEntities(player, player.boundingBox.inflate(TABLE_SEARCH_RADIUS)) { it is ArmorStand || it is Display.TextDisplay }
		return nearby.filter(::isTableStand).minByOrNull { it.distanceToSqr(player) }
			?: nearby.filter(::isTableLabel).minByOrNull { it.distanceToSqr(player) }
	}

	private fun isTableStand(stand: Entity): Boolean = stand is ArmorStand && runCatching {
		val profile = stand.getItemBySlot(EquipmentSlot.HEAD).get(DataComponents.PROFILE) ?: return false
		val value = profile.partialProfile().properties().get("textures").firstOrNull()?.value() ?: return false
		if (value.length > 8192) return false
		String(Base64.getDecoder().decode(value), Charsets.UTF_8).contains(TABLE_TEXTURE_HASH)
	}.getOrDefault(false)

	private fun isTableLabel(entity: Entity): Boolean {
		val names = listOfNotNull(entity.customName?.string, (entity as? Display.TextDisplay)?.text?.string)
		return names.any { cleanText(it).lineSequence().any { line -> line.trim().equals(TABLE_TITLE, ignoreCase = true) } }
	}

	private fun describeEntity(entity: Entity): String =
		"${entity.type.descriptionId}@${"%.1f %.1f %.1f".format(entity.x, entity.y, entity.z)}"

	private fun describeHit(hit: HitResult): String = when (hit) {
		is EntityHitResult -> describeEntity(hit.entity)
		is BlockHitResult -> "${hit.type} ${hit.blockPos.toShortString()}"
		else -> hit.type.toString()
	}

	private fun closeScreen(client: Minecraft, session: MacroSession, now: Long) {
		client.player?.closeContainer()
		session.scheduleAfterClose(now)
	}

	private fun menuLoaded(menu: AbstractContainerMenu): Boolean = containerSlots(menu).lastOrNull()?.hasRawItem() == true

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
		if (TIER_PATTERN.containsMatchIn(cleanName(slot.raw))) {
			parseRoundsNeeded(loreLines(slot.raw))?.let { targetRounds[kind.game] = it }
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
		title == "Bottles of Enchanting" -> TableScreen.Bottles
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
		private var litBefore: Set<Int> = emptySet()
		private var lastLitSlot = -1

		override fun currentRound(slots: List<Slot>): Int =
			slots.firstNotNullOfOrNull { ROUND_PATTERN.find(cleanName(it.raw))?.groupValues?.get(1)?.toIntOrNull() }
				?: slots.firstOrNull { it.raw.`is`(Items.BOOKSHELF) }?.raw?.count
				?: order.size

		override fun nextClick(clock: Boolean, previousClock: Boolean, slots: List<Slot>, now: Long): Int? {
			val lit = slots.filter { it.index in BOARD_SLOTS_START..BOARD_SLOTS_END && it.raw.hasFoil() }.mapTo(HashSet()) { it.index }
			// Remember the note that lit up last while the pattern played; the clock arrives with the newest note.
			if (!clock || !previousClock) (lit - litBefore).minOrNull()?.let { lastLitSlot = it }
			litBefore = lit
			if (!clock) {
				val lastSlot = order.lastOrNull() ?: 0
				val shown = slots.firstOrNull { it.index == lastSlot }
				if (shown != null && !shown.raw.hasFoil()) {
					recorded = false
				}
			}
			if (!recorded && clock) {
				(lastLitSlot.takeIf { it in lit } ?: lit.minOrNull())?.let {
					order += it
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
			return if (upper.raw.item == lower.raw.item) lower.index else slotIndex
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
					if (slot.index in 9..44 && isSequenceItem(slot.raw)) {
						order[slot.raw.count - 1] = slot.index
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
		private var secondClickFirstSlot = -1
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
			secondClickFirstSlot = -1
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

		fun isBoardCard(slotIndex: Int): Boolean = slotIndex in boardSlots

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
				if (isPowerup(stack)) {
					// A powerup is not part of a pair: as first card it ends the turn, as second card the turn goes on.
					if (slotIndex == turnFirstSlot) turnFirstSlot = -1
					else if (secondClickFirstSlot != -1) turnFirstSlot = secondClickFirstSlot
				}
				secondClickFirstSlot = -1
			}
		}

		fun onClicked(slotIndex: Int, now: Long) {
			pendingSlot = slotIndex
			pendingSince = now
			// Track the turn ourselves so a stale "Click any button!" name cannot hide an open first card.
			secondClickFirstSlot = turnFirstSlot
			turnFirstSlot = if (turnFirstSlot == -1 && state != PairState.PICK_INSTANT) slotIndex else -1
		}

		fun tick(slots: List<Slot>, now: Long, autoClick: Boolean): Pick? {
			slots.forEach { observe(it.index, it.raw) }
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

			val hidden = slots.filter { it.index in BOARD_SLOTS_START..BOARD_SLOTS_END && isHiddenCard(it.raw) }.map { it.index }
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
			// Collect the most valuable known pair first, in case the clicks run out.
			val best = pairs.filterKeys { takeXp || !isXpReward(it) }.maxByOrNull { (key, _) -> rewardValue(key) } ?: return null
			return Pick(best.value.random(), "known pair ${best.key.name}")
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
			val best = known.filterNot { isPowerup(remembered.getValue(it)) }
				.map { it to rewardKey(remembered.getValue(it)) }
				.filter { (_, key) -> takeXp || !isXpReward(key) }
				.maxByOrNull { (_, key) -> rewardValue(key) } ?: return null
			return Pick(best.first, "instant reward ${best.second.name}")
		}

		/** Non-XP rewards (books, bottles, serums, pets) rank above every Enchanting Exp card, which rank by amount. */
		private fun rewardValue(key: RewardKey): Double {
			if (!isXpReward(key)) return Double.MAX_VALUE
			val match = XP_AMOUNT_PATTERN.find(key.name) ?: return 0.0
			val amount = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return 0.0
			return amount * when (match.groupValues[2].lowercase()) {
				"k" -> 1_000.0
				"m" -> 1_000_000.0
				else -> 1.0
			}
		}

		private fun detectState(slots: List<Slot>): PairState {
			remainingClicks = slots.firstOrNull { it.index == REMAINING_CLICKS_SLOT }?.let { slot ->
				(listOf(cleanName(slot.raw)) + loreLines(slot.raw)).firstNotNullOfOrNull { REMAINING_CLICKS_PATTERN.find(it)?.groupValues?.get(1)?.toIntOrNull() }
			}
			if (remainingClicks == 0) return PairState.FINISHED
			val names = slots.map { cleanName(it.raw) }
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
		var actionReadyAt = 0L
		var currentGame: Game? = null
		var pendingGame: Game? = null
		var pendingGameAt = 0L
		var pendingTier: String? = null
		var pendingTierAt = 0L
		var refillTargetLevels = 0
		var refillStartedAt = 0L
		var refillPurchases = 0
		var bottlesRequestedAt = 0L
		var bottleClickedAt = 0L
		var bottleLevelBefore = 0.0
		var superpairsPlayed = false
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
		var tableAnchor: Entity? = null
		var openAttempts = 0
		var lastOpenClickAt = 0L
		var lastAimHintAt = 0L
		private var settledContainerId = -1

		fun markDone(game: Game) {
			if (game == Game.SUPERPAIRS) {
				// Superpairs spends one charge. The reopened menu decides what is left: Superpairs while it shows
				// charges, the add-ons once they are off cooldown again (they give the next Superpairs bonus clicks).
				superpairsPlayed = true
				doneGames.clear()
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
			openAttempts = 0
			lastOpenClickAt = 0L
		}

		fun debugLine(): String =
			"done=$doneGames, superpairsPlayed=$superpairsPlayed, current=$currentGame, pending=${pendingGame ?: pendingTier ?: "none"}, awaitingClaim=$awaitingClaim, renewals=$renewalsBought, " +
				"guardianPending=$guardianPending, openAttempts=$openAttempts, refillTarget=$refillTargetLevels, bottles=$refillPurchases/$MAX_REFILL_BOTTLES, bottlePending=${bottleClickedAt > 0L}"
	}
}
