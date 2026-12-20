package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.CommissionTracker
import de.xclipsen.ircbridge.CommissionsFeature
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.HitResult
import java.util.Locale
import kotlin.random.Random

/**
 * The Auto Miner's trip to claim finished commissions ("Claim with Royal Pigeon"): with the attack key up it takes the
 * Royal Pigeon from the hotbar, right-clicks it (Seek the King opens /commissions), lets [CommissionsFeature]'s
 * auto-claim click every finished commission, closes the menu and hands back to the bot, which takes its tool again.
 * Only vanilla inputs: a hotbar swap, one use click (a second one after the pigeon's cooldown when no menu came), the
 * auto-claim's clicks and the close Escape sends.
 */
internal object AutoMinerClaimTrip {
	enum class Phase { SETTLE, SELECT, USE, OPENING, CLAIMING, CLOSING }

	sealed interface Result {
		data object Running : Result

		/** The trip ended; [claimed] commissions were clicked in the menu. */
		data class Done(val claimed: Int) : Result

		/** The trip gave up: no further trip in this run. */
		data class Failed(val reason: String) : Result
	}

	var phase: Phase? = null
		private set
	val isActive: Boolean get() = phase != null
	private var phaseTick = 0L
	private var waitUntil = 0L
	private var slot = -1
	private var uses = 0
	private var doneSince = -1L
	private var doneStableTicks = 0L
	private var claimsAtStart = 0

	// Per run.
	/** The finished commissions when the last trip began, and how many it claimed: no second trip for nothing. */
	private var lastDone: Set<String> = emptySet()
	private var lastClaimed = 0
	private var lastEndTick = NEVER
	private var failedReason: String? = null
	private var pigeonSlot = -1
	private var pigeonCheckTick = NEVER

	fun resetRun() {
		phase = null
		lastDone = emptySet()
		lastClaimed = 0
		lastEndTick = NEVER
		failedReason = null
		pigeonSlot = -1
		pigeonCheckTick = NEVER
	}

	/** The bot stopped: hands the auto-claim back and closes the menu this trip opened. */
	fun cancel(client: Minecraft) {
		if (phase == null) return
		phase = null
		CommissionsFeature.automationClaim = false
		val player = client.player
		if (uses > 0 && player != null && CommissionsFeature.isCommissionsMenu(client.gui.screen())) player.closeContainer()
	}

	/**
	 * The player took over (another hotbar item) mid-trip: ends it like [cancel], without turning the claim off; the
	 * same finished commissions are due again after [MIN_GAP_TICKS].
	 */
	fun abort(client: Minecraft) {
		if (phase == null) return
		cancel(client)
		lastDone = emptySet()
		lastEndTick = HotbarSwapGuard.currentTick()
	}

	/** The /commissions menu this trip opened: not a screen the bot stops on. */
	fun ownsScreen(screen: Screen?): Boolean = phase != null && uses > 0 && CommissionsFeature.isCommissionsMenu(screen)

	/** Lower-case names of the finished commissions in the tracker's list. */
	fun doneNames(commissions: List<CommissionTracker.Commission>): Set<String> =
		commissions.filter(AutoMinerCommissions::isDone).mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }

	/**
	 * A trip is due for the finished commissions [done]: at least [MIN_GAP_TICKS] after the last one (the pigeon's 5 s
	 * cooldown), and for the same ones as last time only when that trip claimed something (the tab list lags behind a
	 * claim), [SAME_DONE_GAP_TICKS] later.
	 */
	fun due(done: Set<String>, tick: Long, lastDone: Set<String>, lastClaimed: Int, lastEndTick: Long): Boolean {
		if (done.isEmpty() || tick - lastEndTick < MIN_GAP_TICKS) return false
		return done != lastDone || (lastClaimed > 0 && tick - lastEndTick >= SAME_DONE_GAP_TICKS)
	}

	/** The hotbar slot of the Royal Pigeon when a trip is due now ([due]), else null. */
	fun pigeonSlotIfDue(player: LocalPlayer, tick: Long): Int? {
		if (!CommissionMacroOptions.pigeonClaim || failedReason != null || !CommissionTracker.widgetSeen) return null
		if (!due(doneNames(CommissionTracker.commissions), tick, lastDone, lastClaimed, lastEndTick)) return null
		return pigeon(player, tick)
	}

	/**
	 * A trip will claim what is finished (the Commission Macro waits for it instead of stopping on "all done"): the
	 * option is on, no trip failed, the pigeon is in the hotbar, and the last trip for these commissions claimed some.
	 */
	fun canClaim(player: LocalPlayer, tick: Long): Boolean {
		if (!CommissionMacroOptions.pigeonClaim || failedReason != null || pigeon(player, tick) == null) return false
		val done = doneNames(CommissionTracker.commissions)
		return done.isNotEmpty() && (done != lastDone || lastClaimed > 0)
	}

	fun begin(slot: Int, tick: Long) {
		this.slot = slot
		uses = 0
		doneSince = -1L
		doneStableTicks = randomTicks(DONE_STABLE_TICKS)
		claimsAtStart = CommissionsFeature.claimCount
		lastDone = doneNames(CommissionTracker.commissions)
		enter(Phase.SETTLE, tick)
		waitUntil = tick + randomTicks(SETTLE_TICKS)
	}

	/** One tick of the trip; [guard] vets the crosshair for the use click (never on an entity). */
	fun tick(client: Minecraft, player: LocalPlayer, guard: (HitResult?) -> String?): Result {
		val now = HotbarSwapGuard.currentTick()
		val current = phase ?: return Result.Failed("no trip running")
		val inPhase = now - phaseTick
		// A late menu after a retry wait is still this trip's.
		if (uses > 0 && (current == Phase.USE || current == Phase.OPENING) &&
			CommissionsFeature.menuClaim(client) != CommissionsFeature.MenuClaim.CLOSED
		) {
			CommissionsFeature.automationClaim = true
			enter(Phase.CLAIMING, now)
			return Result.Running
		}
		when (current) {
			Phase.SETTLE -> {
				AutomationInput.releaseAttack()
				if (now >= waitUntil) enter(Phase.SELECT, now)
			}
			Phase.SELECT -> {
				AutomationInput.releaseAttack()
				if (SkyBlockItemIds.of(player.inventory.getItem(slot)) != SkyBlockItemIds.ROYAL_PIGEON) {
					return fail(now, "the Royal Pigeon is no longer in hotbar slot ${slot + 1}")
				}
				if (AutomationInput.selectHotbar(player, slot)) {
					enter(Phase.USE, now)
					waitUntil = now + randomTicks(USE_DELAY_TICKS)
				} else if (inPhase > SELECT_TIMEOUT_TICKS) {
					return fail(now, "could not take the Royal Pigeon from hotbar slot ${slot + 1}")
				}
			}
			Phase.USE -> {
				if (now < waitUntil) return Result.Running
				if (player.inventory.selectedSlot != slot) return fail(now, "the held slot left the Royal Pigeon")
				// Checked again when the click is consumed: never with another item the player scrolled to meanwhile.
				val heldGuard: (HitResult?) -> String? = { hit ->
					if (player.inventory.selectedSlot != slot) "the Royal Pigeon is no longer in hand" else guard(hit)
				}
				if (AutomationInput.clickUse(client, heldGuard)) {
					uses++
					enter(Phase.OPENING, now)
				} else if (now - waitUntil > USE_TIMEOUT_TICKS) {
					return fail(now, "could not right-click the Royal Pigeon")
				}
			}
			Phase.OPENING -> if (inPhase > OPEN_TIMEOUT_TICKS) {
				if (uses >= MAX_USES) return fail(now, "the Royal Pigeon did not open /commissions")
				// No menu: the pigeon may still be on its cooldown, so one more click once that has run out.
				enter(Phase.USE, now)
				waitUntil = now + RETRY_AFTER_TICKS
			}
			Phase.CLAIMING -> {
				CommissionsFeature.automationClaim = true
				when (CommissionsFeature.menuClaim(client)) {
					CommissionsFeature.MenuClaim.CLOSED -> return finish(now)
					CommissionsFeature.MenuClaim.DONE -> {
						if (doneSince < 0) doneSince = now
						if (now - doneSince >= doneStableTicks) close(now)
					}
					else -> doneSince = -1L
				}
				if (phase == Phase.CLAIMING && inPhase > CLAIM_TIMEOUT_TICKS) close(now)
			}
			Phase.CLOSING -> {
				if (now < waitUntil) return Result.Running
				if (CommissionsFeature.isCommissionsMenu(client.gui.screen())) player.closeContainer()
				return finish(now)
			}
		}
		return Result.Running
	}

	fun statusLine(): String =
		"claimTrip=${phase?.name?.lowercase(Locale.ROOT) ?: "none"} option=${if (CommissionMacroOptions.pigeonClaim) "on" else "off"} " +
			"pigeon=${if (pigeonSlot >= 0) "slot ${pigeonSlot + 1}" else "none"} uses=$uses lastClaimed=$lastClaimed " +
			"failed=${failedReason ?: "no"}"

	private fun close(now: Long) {
		enter(Phase.CLOSING, now)
		waitUntil = now + randomTicks(CLOSE_DELAY_TICKS)
	}

	private fun finish(now: Long): Result {
		val claimed = (CommissionsFeature.claimCount - claimsAtStart).coerceAtLeast(0)
		end(now, claimed)
		return Result.Done(claimed)
	}

	private fun fail(now: Long, reason: String): Result {
		failedReason = reason
		end(now, 0)
		return Result.Failed(reason)
	}

	private fun end(now: Long, claimed: Int) {
		phase = null
		CommissionsFeature.automationClaim = false
		lastEndTick = now
		lastClaimed = claimed
	}

	private fun enter(next: Phase, tick: Long) {
		if (phase != next) AutoMinerDebug.log { "CLAIM ${phase?.name ?: "-"} -> ${next.name} (uses $uses)" }
		phase = next
		phaseTick = tick
	}

	/** The pigeon's hotbar slot, looked up at most every [PIGEON_RECHECK_TICKS] (it copies item data). */
	private fun pigeon(player: LocalPlayer, tick: Long): Int? {
		val known = pigeonSlot
		val stillThere = known >= 0 && SkyBlockItemIds.of(player.inventory.getItem(known)) == SkyBlockItemIds.ROYAL_PIGEON
		if (!stillThere && tick - pigeonCheckTick >= PIGEON_RECHECK_TICKS) {
			pigeonCheckTick = tick
			pigeonSlot = (0 until HOTBAR_SLOTS).firstOrNull {
				SkyBlockItemIds.of(player.inventory.getItem(it)) == SkyBlockItemIds.ROYAL_PIGEON
			} ?: -1
		} else if (!stillThere) {
			pigeonSlot = -1
		}
		return pigeonSlot.takeIf { it >= 0 }
	}

	private fun randomTicks(range: LongRange): Long = Random.nextLong(range.first, range.last + 1)

	private const val NEVER = Long.MIN_VALUE / 2
	private const val HOTBAR_SLOTS = 9
	private const val PIGEON_RECHECK_TICKS = 100L
	/** The pigeon's cooldown is 5 s; trips stay apart a little longer. */
	const val MIN_GAP_TICKS = 140L
	/** The same finished commissions again (the last trip claimed some, the tab list still lags): 30 s later. */
	const val SAME_DONE_GAP_TICKS = 600L
	// Random pauses in ticks: before the swap (the dig stops), between swap and click, with "nothing left" before the
	// close, and before the close itself.
	private val SETTLE_TICKS = 4L..9L
	private val USE_DELAY_TICKS = 2L..6L
	private val DONE_STABLE_TICKS = 6L..12L
	private val CLOSE_DELAY_TICKS = 2L..6L
	private const val SELECT_TIMEOUT_TICKS = 20L
	private const val USE_TIMEOUT_TICKS = 40L
	private const val OPEN_TIMEOUT_TICKS = 50L
	private const val RETRY_AFTER_TICKS = 110L
	private const val MAX_USES = 2
	private const val CLAIM_TIMEOUT_TICKS = 200L
}
