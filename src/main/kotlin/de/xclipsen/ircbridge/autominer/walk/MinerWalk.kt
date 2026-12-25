package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.WalkFalls
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.AutoMinerDebug
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.slf4j.LoggerFactory

/**
 * Walk to Ore of a module on the shared mining engine ([AutoMinerBot]): drives a [CommissionWalker] from the driver's
 * hooks, used by the Commission Macro and the Auto Miner (client thread).
 *
 * - Waiting ([tickWaiting]): after [WALK_DELAY_TICKS] without ore in reach and [WALK_YIELD_MS] without the player's
 *   own input ([playerActive]), with the run's tool in hand, the walker searches the next spot of [settings]' ore; once
 *   it walks, so does the run (state WALKING: the mouse is locked again while the walker turns the camera).
 * - Walking ([tickWalking]): the attack key stays up, the player's own input pauses the walk at once, and the walk's
 *   failsafes stop the run: a very deep fall, one into something harmful, a second one soon after or one without a way
 *   back ([WalkFalls.stopReason]; after any other fall the walk goes on from its landing), [WALK_MAX_GIVE_UPS] walks
 *   given up in a row, [WALK_STILL_TICKS] without movement, a teleport after the walker's own warp landing elsewhere.
 *   Arrived, the engine mines.
 * - The driver says when the walk may run ([allowed]) and what to walk to ([settings]); the walker's warps ([CommissionWalker.warpGear]
 *   and the events, [listener]), its far spots and what happens without a spot ([onNoSpot]) stay the driver's.
 */
internal class MinerWalk(
	familyOf: (BlockState) -> String?,
	/** The walk may run now (this tick's plan, the place); off, a running walk stops. */
	private val allowed: () -> Boolean,
	/** What to walk to now, or null when there is nothing to walk to. */
	private val settings: () -> CommissionWalker.Settings?,
	/** The walker found no spot for these ore families (at this time, ms). */
	private val onNoSpot: (Set<String>, Long) -> Unit = { _, _ -> },
	/** Besides the walker's own warp, the driver holds an item of its own right now (the tool still on its way back). */
	private val ownItem: () -> Boolean = { false },
	/** Right after the walker's tick on a walk, before the failsafes (the driver takes its tool back). */
	private val afterTick: (LocalPlayer) -> Unit = {},
) {
	val walker = CommissionWalker(familyOf, stepsRotation = false) { line -> AutoMinerDebug.log { "WALKER $line" } }
		.also { it.listener = ::onEvent }

	/** The driver's own part of every walker event, after the walk's counts. */
	var listener: ((CommissionWalker.Event) -> Unit)? = null

	/** Walks given up in a row (an excluded spot); an arrival resets it. */
	var giveUps = 0
		private set
	var trips = 0
		private set
	var arrivals = 0
		private set
	/** Last tick the walk moved the player (or did not drive the keys). */
	private var moveTick = 0L
	/** When the last walk arrived; a Pickobulus throw waits for the player to stand ([holdsAbility]). */
	private var endTick = Long.MIN_VALUE / 2

	/** Unplanned falls: one that landed and is not judged yet, the tick of the last one (-1 without), and whether the walk is still on its way after it. */
	private var fall: String? = null
	private var fallBlocks = 0.0
	private var fallTick = -1L
	private var recovering = false

	/** A new run: the walker stops and the counts start over. */
	fun reset() {
		walker.stop()
		giveUps = 0
		moveTick = 0L
		trips = 0
		arrivals = 0
		endTick = Long.MIN_VALUE / 2
		fall = null
		fallTick = -1L
		recovering = false
	}

	fun stop() = walker.stop()

	/**
	 * Waiting without ore in reach: the walker searches the next spot and, once it walks, the run's state turns to
	 * WALKING. True when the walk took this tick.
	 */
	fun tickWaiting(client: Minecraft, nowMs: Long): Boolean {
		if (!allowed()) {
			if (walker.phase != CommissionWalker.Phase.IDLE) walker.stop()
			return false
		}
		if (playerActive(nowMs)) {
			walker.pause("your own input")
			return false
		}
		if (!toolInHand(client)) {
			walker.pause("another item in hand")
			return false
		}
		val settings = settings() ?: return false
		val phase = walker.phase
		val starting = phase == CommissionWalker.Phase.IDLE || phase == CommissionWalker.Phase.ARRIVED || phase == CommissionWalker.Phase.PAUSED
		if (starting && AutoMinerBot.stateTicks < WALK_DELAY_TICKS) return false
		when {
			phase == CommissionWalker.Phase.IDLE -> walker.start(settings)
			walker.settings?.families != settings.families -> walker.retarget(settings)
			phase == CommissionWalker.Phase.ARRIVED -> walker.requestSpot()
			phase == CommissionWalker.Phase.PAUSED -> walker.resume()
		}
		walker.tick(client)
		if (walker.phase == CommissionWalker.Phase.NO_SPOT) onNoSpot(walker.settings?.families.orEmpty(), nowMs)
		if (!walker.isTravelling) return false
		moveTick = HotbarSwapGuard.currentTick()
		AutoMinerBot.setState(AutoMinerBot.State.WALKING, "walking to ${settings.families.sorted().joinToString("/")}")
		return true
	}

	/** Walking to the next spot ([AutoMinerBot.State.WALKING]); arrived or let go, the engine mines again. */
	fun tickWalking(client: Minecraft, player: LocalPlayer) {
		AutomationInput.releaseAttack()
		val now = System.currentTimeMillis()
		if (!allowed()) {
			walker.stop()
			AutoMinerBot.setState(AutoMinerBot.State.MINING, "walk not allowed here")
			return
		}
		// The walker's own warp holds the AOTV, and the driver may still be taking the tool back after it ([ownItem]).
		val ownItem = walker.phase == CommissionWalker.Phase.WARPING || ownItem()
		if (playerActive(now) || (!toolInHand(client) && !ownItem)) {
			walker.pause("your own input")
			recovering = false
			AutoMinerBot.setState(AutoMinerBot.State.MINING, "your own input")
			return
		}
		val settings = settings()
		if (settings != null && walker.settings?.families != settings.families) {
			walker.retarget(settings)
			recovering = false
		}
		walker.tick(client)
		walker.failure?.let { reason ->
			AutoMinerBot.failsafe.record("teleport", reason, "stop")
			AutoMinerBot.stop("unexpected teleport after the walk's etherwarp ($reason)", BotStopCause.FAILSAFE)
			return
		}
		afterTick(player)
		val tick = HotbarSwapGuard.currentTick()
		fallStop(player, tick)?.let { reason ->
			AutoMinerBot.failsafe.record("walk", reason, "stop")
			AutoMinerBot.stop(reason, BotStopCause.FAILSAFE)
			return
		}
		if (giveUps >= WALK_MAX_GIVE_UPS) {
			AutoMinerBot.failsafe.record("walk", "gave up $giveUps walks in a row", "stop")
			AutoMinerBot.stop("the walk got stuck $giveUps times in a row", BotStopCause.FAILSAFE)
			return
		}
		// Only ticks the walker drives the keys count as standing still (not its searches).
		if (!walker.isWalking || AutoMinerBot.lastMoveTick == tick) {
			moveTick = tick
		} else if (tick - moveTick > WALK_STILL_TICKS) {
			AutoMinerBot.failsafe.record("walk", "no movement for ${(tick - moveTick) / TICKS_PER_SECOND} s", "stop")
			AutoMinerBot.stop("the walk did not move for ${(tick - moveTick) / TICKS_PER_SECOND} s", BotStopCause.FAILSAFE)
			return
		}
		if (walker.phase == CommissionWalker.Phase.NO_SPOT) onNoSpot(walker.settings?.families.orEmpty(), now)
		when (walker.phase) {
			CommissionWalker.Phase.ARRIVED -> AutoMinerBot.setState(AutoMinerBot.State.MINING, "arrived")
			CommissionWalker.Phase.NO_SPOT, CommissionWalker.Phase.IDLE, CommissionWalker.Phase.PAUSED ->
				AutoMinerBot.setState(AutoMinerBot.State.MINING, "walk ${walker.phase}")
			else -> Unit
		}
	}

	/** Why a fall ends the run now ([WalkFalls.stopReason]), or null; every unplanned fall leaves its report in the log. */
	private fun fallStop(player: LocalPlayer, tick: Long): String? {
		val depth = walker.falls.depth
		val landed = fall
		fall = null
		// Under way again on a new plan: a spot missing later has nothing to do with the fall.
		if (landed == null && tick - fallTick > REPLAN_START_TICKS && walker.phase == CommissionWalker.Phase.WALKING) recovering = false
		val reason = when {
			landed != null -> WalkFalls.stopReason(fallBlocks, walker.inHarm(player), if (fallTick < 0) -1L else tick - fallTick)
			depth >= WalkFalls.STOP_BLOCKS || (depth > walker.physics.maxDrop && walker.inHarm(player)) -> WalkFalls.stopReason(depth, walker.inHarm(player), -1L)
			recovering && walker.phase == CommissionWalker.Phase.NO_SPOT -> "no way back after a fall while walking"
			else -> null
		}
		if (landed != null) {
			fallTick = tick
			recovering = true
		}
		if (landed != null || reason != null) {
			LOGGER.info("Walk fall ({}): {}", if (reason == null) "walking on" else "stop", landed ?: walker.fallReport(player))
		}
		return reason
	}

	/** [de.xclipsen.ircbridge.autominer.MinerDriver.movesBody]: walking or searching a way. */
	fun movesBody(): Boolean = walker.isTravelling || walker.phase == CommissionWalker.Phase.SEARCHING

	fun holdsMovementKeys(): Boolean = walker.isTravelling

	/** Ore came into reach while the walker searched: its search started elsewhere; it searches again after this ore. */
	fun onOreInReach() {
		recovering = false
		if (walker.phase == CommissionWalker.Phase.SEARCHING || walker.phase == CommissionWalker.Phase.NO_SPOT) walker.pause("ore in reach")
	}

	/** The walk stops with the keys up; it goes on from here once the player rests with the tool ([tickWaiting]). */
	fun onHandOver(why: String) = walker.pause(why)

	/**
	 * Just arrived from a walk and still moving (sliding on the ice, the camera still turning): the server's throw ray
	 * would start from a spot the aim was not made from, so the throw waits until the player stands, at most
	 * [WALK_THROW_SETTLE_TICKS].
	 */
	fun holdsAbility(): Boolean {
		val tick = HotbarSwapGuard.currentTick()
		return tick - endTick < WALK_THROW_SETTLE_TICKS && AutoMinerBot.isMoving(tick)
	}

	/** For the status line: the counts and the walker's own state. */
	fun statusText(): String = "trips=$trips arrived=$arrivals giveUps=$giveUps"

	private fun onEvent(event: CommissionWalker.Event) {
		val trip = event.trip
		if (event.kind == "TRIP" && event.detail == "end" && trip != null) {
			AutoMinerDebug.log {
				"WALK TRIP #${trip.id} ${trip.outcome} ${CommissionWalker.short(trip.from)}->${CommissionWalker.short(trip.spot)} " +
					"ticks=${trip.endTick - trip.startTick} walked=${AutomationDebug.d2(trip.walked)} planned=${AutomationDebug.d2(trip.plannedLength)} " +
					"ores=${trip.choice?.ores ?: 0} stalls=${trip.stalls} replans=${trip.replans} falls=${trip.falls} offPaths=${trip.offPaths}"
			}
		}
		when (event.kind) {
			"TRIP" -> when (event.detail) {
				"start" -> trips++
				"here" -> {
					giveUps = 0
					recovering = false
				}
				"end" -> if (trip?.outcome == "arrived") {
					endTick = HotbarSwapGuard.currentTick()
					arrivals++
					giveUps = 0
					recovering = false
				}
			}
			"EXCLUDE" -> giveUps++
			"FALL" -> {
				fall = event.detail
				fallBlocks = walker.falls.depth
			}
			"PLAYER" -> AutoMinerBot.inWay.blocked(HotbarSwapGuard.currentTick())
		}
		listener?.invoke(event)
	}

	companion object {
		private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/autominer")

		/** Waiting this long without ore in reach starts a walk (two picks found nothing). */
		const val WALK_DELAY_TICKS = 12
		/** The walker yields to the player's own movement keys and walks on this long after they let go. */
		const val WALK_YIELD_MS = 2_000L
		/** Walk failsafes: walks given up in a row, ticks without movement while walking. */
		const val WALK_MAX_GIVE_UPS = 3
		const val WALK_STILL_TICKS = 300L
		/** Within this many ticks of a fall's landing the walker starts to plan the way back. */
		private const val REPLAN_START_TICKS = 2L
		/** After an arrival the Pickobulus throw waits this long at most for the player to stand still (ticks). */
		const val WALK_THROW_SETTLE_TICKS = 40L
		/** The turn and the dig start between two ores, added to their mining ticks for the walker's spot rating. */
		private const val WALK_TURN_TICKS = 6.0
		/** No spot this close (blocks) to another player: they stand there. Players further away do not matter. */
		const val SPOT_PLAYER_RADIUS = 2.0
		/** Mining Speed assumed before one is known (MiningScene's). */
		private const val ASSUMED_MINING_SPEED = 3000.0
		private const val GLACITE = "glacite"
		private const val TICKS_PER_SECOND = 20L
		private const val MS_PER_TICK = 50.0

		/**
		 * The player held one of their own movement keys, or acted themselves (a turn of the free mouse, an own press
		 * while waiting, an own hotbar change), within the last [WALK_YIELD_MS]: their input wins, no walk starts or goes on.
		 */
		fun playerActive(now: Long): Boolean =
			now - AutoMinerBot.playerInputMs < WALK_YIELD_MS ||
				(HotbarSwapGuard.currentTick() - AutoMinerBot.lastPlayerInputTick) * MS_PER_TICK < WALK_YIELD_MS

		/** The run's tool is in hand (not another item the player took, such as the AOTV): only then the walker walks. */
		fun toolInHand(client: Minecraft): Boolean = client.player?.inventory?.selectedSlot == AutoMinerBot.toolSlot

		/** Mining ticks of one block of [family] at the known Mining Speed (an assumed one before it is known). */
		fun oreTicks(family: String): Double {
			val strength = HypixelOres.strength(if (family == GLACITE) Blocks.PACKED_ICE else Blocks.AIR, family)
			return HypixelOres.miningTicks(strength, MiningSpreadFeature.miningSpeed(family) ?: ASSUMED_MINING_SPEED).toDouble()
		}

		/** The walker's mining ticks per ore of [families], the turn to the next one included. */
		fun ticksPerOre(families: Collection<String>): Double = families.map(::oreTicks).average() + WALK_TURN_TICKS

		/** [cell] (a standing cell's block) is within [radius] blocks of the feet at [x], [y], [z]. */
		fun withinRadius(cell: Long, x: Double, y: Double, z: Double, radius: Double): Boolean =
			withinRadius(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5, x, y, z, radius)

		/** Feet at [x], [y], [z] are within [radius] blocks of the feet at [fromX], [fromY], [fromZ]. */
		fun withinRadius(x: Double, y: Double, z: Double, fromX: Double, fromY: Double, fromZ: Double, radius: Double): Boolean {
			val dx = x - fromX
			val dy = y - fromY
			val dz = z - fromZ
			return dx * dx + dy * dy + dz * dz <= radius * radius
		}
	}
}
