package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.hideonleaf.HideonleafItems
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One etherwarp of a bot onto a chosen block (the Auto Miner's travel): takes the Etherwarp AOTV through a hotbar key
 * press ([AutomationInput.selectHotbar]), holds sneak and waits until the feet stand (a run on ice slides on for
 * blocks), turns the camera precisely onto the middle of the block's visible part ([EtherwarpRays.bestAimPoint] from the
 * crouched eye, [HumanRotation] with slack 0), clicks once the server has the sneak and the rotation
 * ([HumanRotation.isSettledPrecise]) and the ray from the exact eye still hits the block, and watches the landing.
 * Only vanilla inputs, no packets: the hotbar, sneak, rotation and use packets come from vanilla.
 *
 * The caller keeps [AutomationInput] active, ticks [tick] every client tick and gets [Result.Landed], or [Result.Failed]
 * with [Result.Failed.refused] when the server turned the warp down (a refusal line, no teleport) and
 * [Result.Failed.surprise] when a teleport went somewhere else. [finish] releases sneak and the camera. Client thread.
 */
internal class EtherwarpStep(private val log: (String) -> Unit = {}) {
	sealed interface Result {
		data object Running : Result

		class Landed(val ticks: Int) : Result

		/** [refused]: the server turned the click down; [surprise]: a teleport landed elsewhere (a failsafe). */
		class Failed(val reason: String, val refused: Boolean = false, val surprise: Boolean = false) : Result
	}

	private enum class Phase { IDLE, SETTLE, AIM, LANDING }

	private var phase = Phase.IDLE
	private var phaseTicks = 0
	private var ticks = 0
	private var slot = -1
	private var target = EtherwarpRays.NONE
	private var landing = EtherwarpRays.NONE
	private var range = AotvItems.ETHERWARP_BASE_RANGE
	private var aimTries = 0
	private var clickX = 0.0
	private var clickY = 0.0
	private var clickZ = 0.0
	private var teleportsAtClick = 0
	private var refusal: String? = null
	private val random = java.util.Random()

	val isActive: Boolean get() = phase != Phase.IDLE

	/** Clicked, waiting for the teleport: a position jump now is this warp's. */
	val isLanding: Boolean get() = phase == Phase.LANDING

	/** Tick the use click went out (for the bot's own-move window), or -1. */
	var clickTick = -1L
		private set

	/**
	 * Starts the warp onto [target] (the block; [landing] the feet cell after it) with the Etherwarp AOTV in hotbar
	 * [slot]; [range] is its etherwarp range.
	 */
	fun begin(slot: Int, target: Long, landing: Long, range: Double) {
		this.slot = slot
		this.target = target
		this.landing = landing
		this.range = range
		aimTries = 0
		refusal = null
		clickTick = -1L
		ticks = 0
		HumanRotation.clear()
		AutomationInput.sneak = true
		setPhase(Phase.SETTLE)
	}

	/** Lets go of sneak and the camera; the warp is over (landed, failed or cancelled). */
	fun finish() {
		if (phase == Phase.IDLE) return
		phase = Phase.IDLE
		AutomationInput.sneak = false
		HumanRotation.clear()
	}

	/** A chat or action-bar line while the warp runs: Hypixel's refusals end the wait for the landing early. */
	fun onMessage(text: String) {
		if (phase != Phase.LANDING && phase != Phase.AIM) return
		refusalOf(text)?.let { refusal = it }
	}

	fun tick(client: Minecraft): Result {
		val player = client.player ?: return fail("no player")
		ticks++
		phaseTicks++
		if (ticks > TOTAL_TIMEOUT_TICKS) return fail("took longer than ${TOTAL_TIMEOUT_TICKS / 20} s")
		return when (phase) {
			Phase.IDLE -> Result.Failed("not started")
			Phase.SETTLE -> tickSettle(player)
			Phase.AIM -> tickAim(client, player)
			Phase.LANDING -> tickLanding(player)
		}
	}

	private fun tickSettle(player: LocalPlayer): Result {
		AutomationInput.sneak = true
		if (!AotvItems.hasEtherwarp(player.inventory.getItem(slot))) return fail("the Aspect of the Void left hotbar slot ${slot + 1}")
		if (!AutomationInput.selectHotbar(player, slot)) {
			return if (phaseTicks > SELECT_TIMEOUT_TICKS) fail("could not take the Aspect of the Void") else Result.Running
		}
		val motion = player.deltaMovement
		val still = player.onGround() && motion.x * motion.x + motion.z * motion.z < STILL_SPEED_SQ
		if (!still && phaseTicks < SETTLE_TIMEOUT_TICKS) return Result.Running
		if (!startAim(player)) return fail("the target is not in sight from where the feet stopped")
		setPhase(Phase.AIM)
		return Result.Running
	}

	private fun tickAim(client: Minecraft, player: LocalPlayer): Result {
		AutomationInput.sneak = true
		if (!AotvItems.hasEtherwarp(player.inventory.getItem(slot))) return fail("the Aspect of the Void left hotbar slot ${slot + 1}")
		if (player.inventory.selectedSlot != slot) {
			AutomationInput.selectHotbar(player, slot)
			return Result.Running
		}
		if (phaseTicks > AIM_TIMEOUT_TICKS) return fail("timed out while aiming")
		if (!HumanRotation.isSettledPrecise(player)) return Result.Running
		// The server decides etherwarp or instant transmission by the sneak it has seen.
		if (!player.lastSentInput.shift()) return Result.Running
		if (client.gui.screen() != null || !AutomationInput.canClickThisTick()) return Result.Running
		if (!hits(player)) {
			// The feet or the crouch moved the eye since the aim: once more from here.
			if (++aimTries > MAX_AIM_TRIES) return fail("the aim kept missing the target")
			if (!startAim(player)) return fail("the target is not in sight any more")
			return Result.Running
		}
		val level = client.level
		// An open fence gate, button or lever under the crosshair would take the click instead of the AOTV.
		WarpBlocks.useClickTaker(level, AotvNoInteract.effectiveHit(client.hitResult, player))?.let {
			return fail("the crosshair is on an interactable block ($it)")
		}
		val clicked = AutomationInput.clickUse(client) { hit ->
			WarpBlocks.useClickTaker(level, AotvNoInteract.effectiveHit(hit, Minecraft.getInstance().player))
		}
		if (!clicked) return Result.Running
		clickTick = de.xclipsen.ircbridge.HotbarSwapGuard.currentTick()
		clickX = player.x
		clickY = player.y
		clickZ = player.z
		teleportsAtClick = serverTeleports
		refusal = null
		HideonleafItems.beginCostObservation(true)
		log("CLICK at ${AutomationDebug.xyz(player.x, player.y, player.z)} onto ${short(target)} rot=${AutomationDebug.rot(player.yRot, player.xRot)}")
		setPhase(Phase.LANDING)
		return Result.Running
	}

	private fun tickLanding(player: LocalPlayer): Result {
		// The camera stays on the aim until vanilla has sent the click; then the mouse and sneak may go.
		if (!AutomationInput.hasPendingClick() && HumanRotation.isActive) HumanRotation.clear()
		val dx = player.x - clickX
		val dy = player.y - clickY
		val dz = player.z - clickZ
		val moved = sqrt(dx * dx + dy * dy + dz * dz)
		val teleported = serverTeleports != teleportsAtClick
		if (moved > JUMP_DISTANCE && (teleported || phaseTicks > 1)) {
			if (landedOn(player)) return Result.Landed(ticks)
			return fail(
				"a teleport went to ${AutomationDebug.xyz(player.x, player.y, player.z)} instead of ${short(landing)}",
				surprise = true,
			)
		}
		refusal?.let { return fail("the server refused: $it", refused = true) }
		if (phaseTicks > LANDING_TIMEOUT_TICKS) return fail("no teleport ${phaseTicks} ticks after the click", refused = true)
		return Result.Running
	}

	/** Aims at the middle of the target's visible part from the crouched eye; false when no ray reaches it. */
	private fun startAim(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val point = EtherwarpRays.bestAimPoint(cells, player.x, eyeY, player.z, target, range, random.nextLong().takeIf { it != 0L } ?: 1L)
			?: return false
		val rotation = EtherwarpRays.rotationTo(player.x, eyeY, player.z, point[0], point[1], point[2])
		if (!EtherwarpRays.hitsRobustly(cells, player.x, eyeY, player.z, rotation[0], rotation[1], target, range)) return false
		HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = LOOK_MS, snappy = true)
		return true
	}

	/** The etherwarp ray from the exact crouched eye and rotation of this tick hits the target. */
	private fun hits(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val direction = EtherwarpRays.look(player.yRot, player.xRot)
		return EtherwarpRays.etherwarpTarget(
			EtherwarpRays.levelCells(level), player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z,
			direction[0], direction[1], direction[2], range,
		) == target
	}

	private fun landedOn(player: LocalPlayer): Boolean =
		abs(player.x - (BlockPos.getX(landing) + 0.5)) < LANDING_TOLERANCE &&
			abs(player.z - (BlockPos.getZ(landing) + 0.5)) < LANDING_TOLERANCE &&
			abs(player.y - BlockPos.getY(landing)) < LANDING_Y_TOLERANCE

	private fun fail(reason: String, refused: Boolean = false, surprise: Boolean = false): Result {
		log("FAILED in $phase after ${ticks}t: $reason")
		finish()
		return Result.Failed(reason, refused, surprise)
	}

	private fun setPhase(next: Phase) {
		phase = next
		phaseTicks = 0
	}

	fun statusLine(): String =
		"phase=$phase ticks=$ticks slot=${slot + 1} target=${if (target == EtherwarpRays.NONE) "none" else short(target)} tries=$aimTries " +
			"refusal=${refusal ?: "-"}"

	companion object {
		/** Server position packets (netty thread, `ClientConnectionMixin`): a landing counts once one arrived. */
		@Volatile
		var serverTeleports = 0
			private set

		fun onServerTeleport() {
			serverTeleports++
		}

		/**
		 * Hypixel's word on a use of the AOTV that did not warp, from a chat or action-bar line, or null: blocks in the
		 * way, no valid target, too little mana.
		 */
		fun refusalOf(text: String): String? {
			val plain = net.minecraft.ChatFormatting.stripFormatting(text).orEmpty()
			return REFUSALS.firstOrNull { plain.contains(it, ignoreCase = true) }
		}

		private val REFUSALS = listOf("There are blocks in the way", "No valid etherwarp target", "not have enough mana", "Not enough mana")

		private fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		private const val TOTAL_TIMEOUT_TICKS = 120
		private const val SELECT_TIMEOUT_TICKS = 20
		/** At most this long for a slide to stop before aiming from wherever the feet are. */
		private const val SETTLE_TIMEOUT_TICKS = 30
		private const val AIM_TIMEOUT_TICKS = 50
		/** Hypixel answers a click within a few ticks; a lag spike is covered. */
		private const val LANDING_TIMEOUT_TICKS = 30
		private const val MAX_AIM_TRIES = 2
		private const val STILL_SPEED_SQ = 0.02 * 0.02
		/** A move this far in one go after the click is the teleport. */
		private const val JUMP_DISTANCE = 3.0
		private const val LANDING_TOLERANCE = 0.6
		private const val LANDING_Y_TOLERANCE = 1.0
		/** The etherwarp waypoint assist's default turn time. */
		private val LOOK_MS = 90..150
	}
}
