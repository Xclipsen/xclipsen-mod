package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.AutoMinerDebug
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.slf4j.LoggerFactory

/**
 * Walk to Ore of a module on the shared mining engine ([AutoMinerBot]): drives its [OreTrips] from the driver's
 * hooks, used by the Commission Macro and the Auto Miner (client thread).
 *
 * - Waiting ([tickWaiting]): after [WALK_DELAY_TICKS] without ore in reach and [WALK_YIELD_MS] without the player's
 *   own input ([playerActive]), with the run's tool in hand, the walker searches the next spot of [settings]' ore; once
 *   it walks, so does the run (state WALKING: the mouse is locked again while the walker turns the camera).
 * - Walking ([tickWalking]): the attack key stays up, the player's own input pauses the walk at once, and the walk's
 *   failsafes stop the run: a bad fall ([Traveler.Failure.FALL]) or one without a way back (after any other fall the walk
 *   goes on from its landing), [WALK_MAX_GIVE_UPS] walks given up in a row, [WALK_STILL_TICKS] without movement, a teleport
 *   after the walker's own warp landing elsewhere. Arrived, the engine mines.
 * - Warping ([warps]): the walker takes the AOTV itself; the run's tool goes back in hand once no further warp is near
 *   ([takeToolBack]). The driver expects the walk's teleports ([expectsTeleport]) and passes on what Hypixel says to a warp ([onMessage]).
 * - The driver says when the walk may run ([allowed]), what to walk to ([settings]) and whether it may warp ([warps]); its
 *   far spots and what happens without a spot ([onNoSpot]) stay the driver's.
 */
internal class MinerWalk(
	familyOf: (BlockState) -> String?,
	/** The walk may run now (this tick's plan, the place); off, a running walk stops. */
	private val allowed: () -> Boolean,
	/** What to walk to now, or null when there is nothing to walk to. */
	private val settings: () -> OreTrips.Settings?,
	/** The walk may use the AOTV. */
	private val warps: () -> Boolean = { false },
	/** The walker found no spot for these ore families (at this time, ms). */
	private val onNoSpot: (Set<String>, Long) -> Unit = { _, _ -> },
	/** What the answers of [familyOf] depend on besides the block ([OreIndex.place]). */
	placeOf: () -> Any? = { null },
) {
	val walker = OreTrips(familyOf, stepsRotation = false, placeOf = placeOf) { line -> AutoMinerDebug.log { "WALKER $line" } }
		.also { it.listener = ::onEvent }

	/** Walks given up in a row (an excluded spot); an arrival resets it. */
	var giveUps = 0
		private set
	var trips = 0
		private set
	var arrivals = 0
		private set
	/** The walk's own etherwarps and instant transmissions, and those that did not come off. */
	var warpCount = 0
		private set
	var warpFails = 0
		private set
	/** Of [warpCount], the instant transmissions. */
	private var transmissions = 0
	/** A warp takes or held the AOTV: the run's tool goes back in hand once the warp is over. */
	private var toolBack = false
	/** Last tick the walk moved the player (or did not drive the keys). */
	private var moveTick = 0L
	/** When the last walk arrived; a Pickobulus throw waits for the player to stand ([holdsAbility]). */
	private var endTick = Long.MIN_VALUE / 2

	/** The last unplanned fall, and whether the walk is not yet under way again after it. */
	private var fallTick = -1L
	private var recovering = false

	/** A new run: the walker stops and the counts start over. */
	fun reset() {
		walker.stop()
		walker.index.clear()
		giveUps = 0
		moveTick = 0L
		trips = 0
		arrivals = 0
		warpCount = 0
		warpFails = 0
		transmissions = 0
		toolBack = false
		endTick = Long.MIN_VALUE / 2
		recovering = false
	}

	fun stop() = walker.stop()

	/** The driver heads for something else after its goal had no way: the walks given up on the way there are done with. */
	fun forgetGiveUps() {
		giveUps = 0
	}

	/**
	 * Waiting without ore in reach: the walker searches the next spot and, once it walks, the run's state turns to
	 * WALKING. True when the walk took this tick.
	 */
	fun tickWaiting(client: Minecraft, nowMs: Long): Boolean {
		if (!allowed()) {
			if (walker.phase != OreTrips.Phase.IDLE) walker.stop()
			return false
		}
		if (playerActive(nowMs)) {
			walker.pause("your own input")
			return false
		}
		if (!toolInHand(client)) {
			walker.pause("another item in hand")
			// The AOTV of the walk's own warp, still in hand since the player took over: they rest now, so the tool comes back.
			if (toolBack && client.player?.mainHandItem?.let(AotvItems::transmits) == true) {
				toolBack = false
				AutoMinerBot.resumeTool("the walk left the AOTV in hand")
				return true
			}
			return false
		}
		toolBack = false
		val settings = settings() ?: return false
		val phase = walker.phase
		val starting = phase == OreTrips.Phase.IDLE || phase == OreTrips.Phase.ARRIVED || phase == OreTrips.Phase.PAUSED
		// On the way to a place there is nothing to wait for.
		if (starting && walker.place == null && AutoMinerBot.stateTicks < WALK_DELAY_TICKS) return false
		when {
			phase == OreTrips.Phase.IDLE -> walker.start(settings)
			walker.settings?.families != settings.families -> walker.retarget(settings)
			phase == OreTrips.Phase.ARRIVED -> walker.requestSpot()
			phase == OreTrips.Phase.PAUSED -> walker.resume()
		}
		tickWalker(client)
		if (stopOnFailure()) return true
		if (walker.phase == OreTrips.Phase.NO_SPOT) onNoSpot(walker.settings?.families.orEmpty(), nowMs)
		if (walker.phase != OreTrips.Phase.TRAVELLING) return false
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
		// The walker's own warp holds the AOTV, until the tool is back in hand after it.
		val ownItem = walker.traveler.phase == Traveler.Phase.WARPING || toolBack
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
		tickWalker(client)
		if (stopOnFailure()) return
		takeToolBack(player)
		val tick = HotbarSwapGuard.currentTick()
		// Under way again on a new plan: a spot missing later has nothing to do with the fall.
		if (tick - fallTick > REPLAN_START_TICKS && walker.traveler.phase == Traveler.Phase.WALKING) recovering = false
		if (recovering && walker.phase == OreTrips.Phase.NO_SPOT) return stopWalk("no way back after a fall while walking")
		if (giveUps >= WALK_MAX_GIVE_UPS) {
			return stopWalk("the walk got stuck $giveUps times in a row", "gave up $giveUps walks in a row")
		}
		// Only ticks the walker drives the keys count as standing still (not its searches).
		if (!walker.traveler.isWalking || AutoMinerBot.lastMoveTick == tick) {
			moveTick = tick
		} else if (tick - moveTick > WALK_STILL_TICKS) {
			val seconds = (tick - moveTick) / TICKS_PER_SECOND
			return stopWalk("the walk did not move for $seconds s", "no movement for $seconds s")
		}
		if (walker.phase == OreTrips.Phase.NO_SPOT) onNoSpot(walker.settings?.families.orEmpty(), now)
		when (walker.phase) {
			OreTrips.Phase.ARRIVED -> AutoMinerBot.setState(AutoMinerBot.State.MINING, "arrived")
			OreTrips.Phase.NO_SPOT, OreTrips.Phase.IDLE, OreTrips.Phase.PAUSED ->
				AutoMinerBot.setState(AutoMinerBot.State.MINING, "walk ${walker.phase}")
			else -> Unit
		}
	}

	private fun tickWalker(client: Minecraft) {
		val warps = warps()
		if (walker.traveler.options.warps != warps) walker.traveler.options = TravelOptions(warps)
		walker.tick(client)
	}

	/**
	 * After the walker's own warps the tool goes back in hand ([toolBack]), once no further one is near. A warp may end in the
	 * tick it asked for the AOTV: the tool is still in hand then, the swap yet to come.
	 */
	private fun takeToolBack(player: LocalPlayer) {
		if (toolBack && !walker.traveler.keepsAotv && !AutomationInput.hasPendingHotbarSwap && AutomationInput.selectHotbar(player, AutoMinerBot.toolSlot)) toolBack = false
	}

	/** The walk's own warps: [de.xclipsen.ircbridge.autominer.MinerDriver.expectsTeleport]. */
	fun expectsTeleport(tick: Long): Boolean = walker.traveler.ownTeleport(tick)

	/** For the log of a teleport: [de.xclipsen.ircbridge.autominer.MinerDriver.describeTeleports]. */
	fun describeTeleports(tick: Long): String? =
		walker.traveler.lastWarpClickTick.takeIf { it >= 0 }?.let { "the walk's last AOTV click ${tick - it}t ago" }

	/** Hypixel's refusal of a warp may come in the chat or the action bar (mana). */
	fun onMessage(text: String) = walker.traveler.onMessage(text)

	/** A bad fall, lava, or a teleport that was not the walk's own warp, ends the run; true when it did. */
	private fun stopOnFailure(): Boolean {
		val failure = walker.failure ?: return false
		val reason = walker.traveler.failureText
		if (failure == Traveler.Failure.FOREIGN_TELEPORT) {
			AutoMinerBot.failsafe.record("teleport", reason, "stop")
			AutoMinerBot.stop("unexpected teleport after the walk's etherwarp ($reason)", BotStopCause.FAILSAFE)
		} else {
			stopWalk(reason)
		}
		return true
	}

	private fun stopWalk(reason: String, detail: String = reason) {
		AutoMinerBot.failsafe.record("walk", detail, "stop")
		AutoMinerBot.stop(reason, BotStopCause.FAILSAFE)
	}

	/** [de.xclipsen.ircbridge.autominer.MinerDriver.movesBody]: walking or searching a way. */
	fun movesBody(): Boolean = walker.phase == OreTrips.Phase.TRAVELLING || walker.phase == OreTrips.Phase.SEARCHING

	fun holdsMovementKeys(): Boolean = walker.phase == OreTrips.Phase.TRAVELLING

	/** Ore came into reach while the walker searched: its search started elsewhere; it searches again after this ore. */
	fun onOreInReach() {
		recovering = false
		if (walker.phase == OreTrips.Phase.SEARCHING || walker.phase == OreTrips.Phase.NO_SPOT) walker.pause("ore in reach")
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
	fun statusText(): String =
		"trips=$trips arrived=$arrivals giveUps=$giveUps warps=$warpCount (transmissions=$transmissions) warpFails=$warpFails " +
			"gear='${walker.traveler.gearNote.ifEmpty { "not read yet" }}'"

	private fun onEvent(event: Traveler.Event) {
		val trip = event.trip
		if (event.kind == "TRIP" && event.detail == "end" && trip != null) {
			AutoMinerDebug.log {
				"WALK TRIP #${trip.id} ${trip.outcome} ${Traveler.short(trip.from)}->${Traveler.short(trip.spot)} " +
					"ticks=${trip.endTick - trip.startTick} walked=${AutomationDebug.d2(trip.walked)} planned=${AutomationDebug.d2(trip.plannedLength)} " +
					"ores=${walker.choice?.ores ?: 0} stalls=${trip.stalls} replans=${trip.replans} falls=${trip.falls} offPaths=${trip.offPaths}"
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
				fallTick = HotbarSwapGuard.currentTick()
				recovering = true
				LOGGER.info("Walk fall: {}", event.detail)
			}
			"PLAYER" -> AutoMinerBot.inWay.blocked(HotbarSwapGuard.currentTick())
			// WARP: an etherwarp; AOTV: an instant transmission (the plain right click).
			"WARP", "AOTV" -> {
				AutoMinerDebug.log { "WALK ${event.kind} #${trip?.id ?: 0} ${event.detail}" }
				onWarp(event.detail, transmission = event.kind == "AOTV")
			}
		}
	}

	private fun onWarp(detail: String, transmission: Boolean) {
		when {
			detail.startsWith("landed") || detail.startsWith("elsewhere") -> {
				warpCount++
				if (transmission) transmissions++
			}
			detail.startsWith("refused") || detail.startsWith("failed") -> warpFails++
			// On its way, on a climb while the traveler walks on; or given up on the run before the click. The AOTV may be in hand already.
			detail.startsWith("start") || detail.startsWith("cancelled") -> Unit
			else -> return
		}
		toolBack = true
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
