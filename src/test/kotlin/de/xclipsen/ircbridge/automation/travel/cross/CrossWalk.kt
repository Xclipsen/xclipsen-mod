package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.travel.BlockBody
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import de.xclipsen.ircbridge.automation.travel.IslandMemory
import de.xclipsen.ircbridge.automation.travel.StandCache
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WarpLimits
import de.xclipsen.ircbridge.automation.travel.WarpView
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import de.xclipsen.ircbridge.automation.travel.WarpWorld
import de.xclipsen.ircbridge.automation.travel.Warps
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.world.entity.player.Input
import java.util.SplittableRandom
import kotlin.math.floor

/** The player of a walk, as the simulation's profiles (docs/testing.md): P1 is la, each other one changes one thing. */
internal class CrossProfile(val name: String, val speed: Int = 400, val step: Double = 1.2, val jumpBoost: Int = 4, val mana: Int = 1362, val leech: Boolean = false) {
	/** Walks all the way: no AOTV. */
	val foot: Boolean get() = !name.removeSuffix("s").endsWith("w")
	/** Takes a `/warp` where it is quicker. */
	val scrolls: Boolean get() = name.endsWith("s")

	companion object {
		/** `p1` to `p8` as in the simulation, on foot; with a `w` behind it with warps, with an `s` with `/warp` (`p1s`, `p1ws`). */
		fun of(name: String): CrossProfile = when (body(name)) {
			"p1" -> CrossProfile(name)
			"p1b" -> CrossProfile(name, jumpBoost = 0)
			"p1j" -> CrossProfile(name, jumpBoost = 6)
			"p2" -> CrossProfile(name, step = 0.6)
			"p4" -> CrossProfile(name, speed = 100)
			"p5" -> CrossProfile(name, speed = 200)
			"p6" -> CrossProfile(name, speed = 300)
			"p7" -> CrossProfile(name, speed = 500)
			"p8" -> CrossProfile(name, step = 0.6, jumpBoost = 0)
			// In the Rift, where only the Aspect of the Leech warps.
			"rift" -> CrossProfile(name, speed = 105, step = 0.6, jumpBoost = 0, mana = 100, leech = true)
			else -> error("no profile $name")
		}

		/** The same player on foot. */
		fun body(name: String): String = name.removeSuffix("s").removeSuffix("w")
	}
}

/**
 * Walks from one place to a row of others with the mod's own walker on a stored island: the walker sees a [CrossMinecraft],
 * its keys move a [BlockBody], and the server's part (chunks in view, warps, mana, the talisman that a sneak switches off)
 * comes as late as measured. One tick is one tick of the game, in its order: packets, clicks, movement, walker, frames.
 */
internal class CrossWalk(
	private val terrain: CrossTerrain, dimension: String, private val island: IslandType, private val profile: CrossProfile, private val pads: List<CrossPad>, private val seed: Long,
	view: Int = VIEW, private val reach: Double = CrossTraveler.GOAL_REACHED,
) {
	private val speed = profile.speed / 1000.0
	val player = CrossPlayer.create(profile.leech)
	private val level = CrossLevel.create(terrain, dimension, view, player)
	private val client = CrossMinecraft.create(level, player)
	private val random = SplittableRandom(seed)
	lateinit var walker: CrossWalker
		private set
	private lateinit var body: BlockBody
	val track = CrossTrack(speed * 1.3 * 2.16)

	private var tick = 0
	var mana = profile.mana
	/** Ticks the server answers a warp later than usual. */
	var late = 0
	/** What the server sends and when it is there: teleports, the talisman's step height, chat. */
	private class Packet(val due: Int, val apply: () -> Unit)
	private val packets = ArrayList<Packet>()
	private var sneaked = false
	private var burnt = 0
	/** Why the walker gave its goal up, in its own words. */
	private var gaveUp = ""
	var log: ((String) -> Unit)? = null
	/** Called before every tick of the walker on its way. */
	var onTick: (() -> Unit)? = null

	/** A hit or another body pushes the player. */
	fun push(vx: Double, vy: Double, vz: Double) {
		body.vx += vx
		body.vy += vy
		body.vz += vz
	}

	private fun send(delay: Int, apply: () -> Unit) {
		packets += Packet(tick + delay, apply)
	}

	/** The body at rest on [cell], or null when it does not fit there. */
	private fun settle(cell: BlockPos): BlockBody? {
		for (sixteenth in 0..15) {
			val body = newBody(cell.x + 0.5, cell.y + sixteenth / 16.0 + 0.001, cell.z + 0.5)
			if (!body.fits()) continue
			// Some places of the lists are a little over the ground.
			var ticks = 0
			do body.tick(0, 0, false, false, false) while (++ticks < SETTLE_TICKS && !(body.onGround && ticks > 5))
			return body.takeIf { it.onGround && it.y > cell.y - SETTLE_DEPTH }
		}
		return null
	}

	private fun newBody(x: Double, y: Double, z: Double) = BlockBody(terrain, x, y, z, speed, profile.step, jumpBoost = profile.jumpBoost)

	/** False when the start is no place to stand. [stay]: ticks at every goal before the next one; [limit]: most ticks for the way to one. */
	fun run(start: BlockPos, goals: List<BlockPos>, stay: Int = 0, limit: (Int) -> Int): Boolean {
		CrossClock.restart(seed)
		CrossClock.minecraft = client
		CrossMemory.forget()
		if (KNOWS) StandCache.island.recall(CrossIsland.known(terrain)) else StandCache.island.lacksMap = island in IslandMemory.LASTING
		LocationTracker.javaClass.getDeclaredField("currentIsland").apply { isAccessible = true }.set(null, island)
		body = settle(start) ?: return false
		player.place(level, speed, profile.jumpBoost, SAFE_FALL)
		// People do not stand with their back to where they came from; the first turn may be any.
		player.setYRot((random.nextDouble() * 360.0 - 180.0).toFloat())
		player.setXRot(10.0f)
		body.yaw = player.yRot
		player.follow(body, speed, Input.EMPTY)
		level.look(body.x, body.z)
		HumanRotation.onRotationSent(player.yRot, player.xRot)
		AutomationInput.activate()
		AutomationInput.playerMovement = true
		showMana()
		walker = newWalker(client, profile, reach, Scrolls(), { kind, detail -> track.event(kind, detail); log?.invoke("$tick EVENT $kind $detail") }) { line ->
			if (line.startsWith("GIVE UP") || line.startsWith("STOP")) gaveUp = line.substringAfter(": ")
			log?.invoke("$tick $line")
		}
		repeat(5) { step(false) }
		repeat(IDLE) { step(true) }
		for ((index, goal) in goals.withIndex()) {
			track.leg(goal)
			walker.goTo(client, goal)
			var left = limit(index)
			while (true) {
				step(true)
				val end = when {
					walker.outcome != null -> walker.outcome
					track.left != null -> track.left
					body.y < terrain.lowest - VOID -> "fell into the void"
					--left <= 0 -> "timeout"
					else -> null
				} ?: continue
				track.endLeg(if (gaveUp.isEmpty() || gaveUp in end) end else "$end: $gaveUp")
				if (end != "arrived") {
					finish()
					return true
				}
				repeat(stay) { step(true) }
				break
			}
		}
		finish()
		return true
	}

	private fun finish() {
		// The keys are let go: the run still slides out.
		repeat(COAST) { step(true) }
		walker.stop()
		AutomationInput.deactivate()
	}

	private fun step(travelling: Boolean) {
		tick++
		HotbarSwapGuard.onStartTick()
		var landed = false
		val from = body
		packets.filter { it.due <= tick }.also { packets.removeAll(it) }.forEach { it.apply() }
		if (body !== from) landed = true
		if (tick % MANA_TICKS == 0) mana = minOf(profile.mana, mana + profile.mana / MANA_PULSE)
		if (tick % (MANA_TICKS / 2) == 0) showMana()
		clicks()
		val keys = Input(WalkKeys.forward, WalkKeys.back, WalkKeys.left, WalkKeys.right, WalkKeys.jump, AutomationInput.sneak, WalkKeys.sprint).takeIf { WalkKeys.active || AutomationInput.sneak } ?: Input.EMPTY
		sneak(keys.shift())
		body.yaw = player.yRot
		body.pitch = player.xRot
		body.tick(axis(keys.forward(), keys.backward()), axis(keys.left(), keys.right()), keys.jump(), keys.sprint(), keys.shift())
		player.follow(body, speed, keys)
		level.look(body.x, body.z)
		HumanRotation.onRotationSent(player.yRot, player.xRot)
		if (travelling) {
			onTick?.invoke()
			walker.tick(client)
		}
		record(keys, landed)
		repeat(FRAMES) {
			CrossClock.forward(TICK_NANOS / FRAMES)
			if (travelling) walker.onFrame(player)
		}
	}

	private fun axis(plus: Boolean, minus: Boolean): Int = (if (plus) 1 else 0) - (if (minus) 1 else 0)

	/** The server takes the talisman's step height away while it sees the sneak: known here two ticks after the key, back three to four after it went up. */
	private fun sneak(down: Boolean) {
		if (profile.step > VANILLA_STEP && down != sneaked) {
			val delay = if (down) 2 else 3 + random.nextInt(2)
			packets.removeAll { it.apply is StepHeight }
			send(delay, StepHeight(if (down) VANILLA_STEP else profile.step))
		}
		sneaked = down
	}

	private inner class StepHeight(private val height: Double) : () -> Unit {
		override fun invoke() {
			body.stepHeight = height
		}
	}

	/** Hotbar and use key as vanilla's key handling asks for them at the start of a tick. */
	private fun clicks() {
		val options = client.options
		// Vanilla picks every frame: a click the crosshair guard drops must not leave an old block under the crosshair.
		client.hitResult = level.pick(player.eyePosition, net.minecraft.world.entity.Entity.calculateViewVector(player.xRot, player.yRot))
		for (slot in options.keyHotbarSlots.indices) {
			if (AutomationInput.overrideConsumeClick(options.keyHotbarSlots[slot]) != 1) continue
			player.inventory.selectedSlot = slot
			HotbarSwapGuard.shouldCancel(ServerboundSetCarriedItemPacket(slot))
		}
		if (AutomationInput.overrideConsumeClick(options.keyUse) == 1) use()
	}

	/** The server has the click with the place and the sneak of the last movement packet; the new place is here 4 to 5 ticks after the click. */
	private fun use() {
		val cells = EtherwarpRays.levelCells(level)
		val x = player.x
		val y = player.y
		val z = player.z
		val etherwarp = player.lastSentInput.shift() && !profile.leech
		val cost = if (etherwarp) ETHERWARP_MANA else if (profile.leech) LEECH_MANA else TRANSMISSION_MANA
		val delay = 3 + random.nextInt(2) + late
		if (mana < cost) return send(2) { walker.onMessage("You do not have enough mana to do this!") }
		var tx = 0
		var ty = 0
		var tz = 0
		if (etherwarp) {
			val look = EtherwarpRays.look(player.yRot, player.xRot)
			val target = EtherwarpRays.etherwarpTarget(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, look[0], look[1], look[2], ETHERWARP_RANGE)
			if (target == EtherwarpRays.NONE) {
				track.warp("no target")
				return send(2) { walker.onMessage("No valid etherwarp target!") }
			}
			val landing = EtherwarpRays.etherwarpLanding(cells, target)
			tx = BlockPos.getX(landing)
			ty = BlockPos.getY(landing)
			tz = BlockPos.getZ(landing)
		} else {
			val landing = Transmission.landingCell(cells, x, y, z, player.yRot, player.xRot, if (profile.leech) LEECH_RANGE else TRANSMISSION_RANGE)
			if (landing == EtherwarpRays.NONE) {
				track.warp("blocked")
				return send(2) { walker.onMessage("There are blocks in the way!") }
			}
			tx = BlockPos.getX(landing)
			ty = BlockPos.getY(landing)
			tz = BlockPos.getZ(landing)
		}
		mana -= cost
		track.warp(if (etherwarp) "etherwarp" else "transmission")
		send(delay) {
			track.event("PLACE", "$tx,$ty,$tz")
			teleport(tx + 0.5, ty.toDouble(), tz + 0.5)
		}
	}

	private fun teleport(x: Double, y: Double, z: Double) {
		place(x, y, z)
		EtherwarpStep.onServerTeleport()
		HumanRotation.onRotationSent(player.yRot, player.xRot)
	}

	/** The server takes every `/warp` to a landing it knows, on the same server: "Warping...", and the teleport after a guessed time. */
	private inner class Scrolls : WarpWorld {
		override val screenOpen = false

		override fun view() = WarpView(player.x, player.y, player.z, player.yRot, player.xRot, level, player.onGround(), island, "offline")

		override fun maySend(now: Long): Boolean = true

		override fun situation() = WarpLimits.Situation()

		override fun send(command: String, now: Long) {
			WarpWatch.limits.onBotSent(now)
			val landing = Warps.byName(command.removePrefix("warp "))?.landing ?: return
			log?.invoke("$tick /$command")
			send(ANSWER_TICKS) { walker.onMessage("Warping...") }
			send(SCROLL_TICKS) {
				track.warp("scroll")
				player.setYRot((random.nextDouble() * 360.0 - 180.0).toFloat())
				teleport(landing.x, landing.y, landing.z)
			}
		}
	}

	/** The body is at ([x], [y], [z]) from one tick to the next, at rest: a warp, or whatever a scene does to it. */
	fun place(x: Double, y: Double, z: Double, air: Int = body.air) {
		val before = body
		body = newBody(x, y, z)
		body.poseOf(before)
		body.stepHeight = before.stepHeight
		body.air = air
		body.yaw = player.yRot
		player.follow(body, speed, player.lastSentInput)
		level.look(x, z)
	}

	private fun showMana() = AotvMana.onActionBar(Component.literal("40/40❤     %,d/%,d✎ Mana".format(java.util.Locale.ROOT, mana, profile.mana)))

	private fun record(keys: Input, landed: Boolean) {
		val feet = BlockPos.containing(body.x, body.y + 1.0E-4, body.z)
		val pad = if (body.onGround) pads.firstOrNull { it.covers(body.x, body.y, body.z) } else null
		if (body.left) track.leave("left through ${body.touched?.block?.descriptionId?.substringAfterLast('.')}")
		burnt = if (body.hurt) burnt + 1 else maxOf(0, burnt - 1)
		if (body.air == -1) track.event("DROWNS", "at ${body.x.toInt()},${body.y.toInt()},${body.z.toInt()}")
		if (burnt > BURNT) track.leave("stays in ${body.touched?.let { CrossTrack.family(it) }}")
		if (pad != null) if (pad.leaves) track.leave("stepped on the pad to ${pad.to}") else track.event("PAD", "${pad.kind} ${pad.to}")
		track.add(
			body.x, body.y, body.z, player.yRot, player.xRot, keys, body.sprinting, body.onGround, body.stepHeight, walker.phase, walker.path, landed, body.hurt, body.wet, body.pushes,
			harmDistance(feet), under(), profile.step, player.inventory.selectedSlot,
		)
	}

	private fun under(): String {
		val state = terrain.state(floor(body.x).toInt(), floor(body.y - 0.01).toInt(), floor(body.z).toInt())
		if (state.isAir) return "edge"
		return CrossTrack.family(state)
	}

	/** Blocks from the feet to the nearest harmful block at their height, 9 when there is none within 2. */
	private fun harmDistance(feet: BlockPos): Double {
		var nearest = 9.0
		for (dx in -2..2) for (dz in -2..2) for (dy in -1..1) {
			val x = feet.x + dx
			val z = feet.z + dz
			if (de.xclipsen.ircbridge.automation.travel.BlockWorld.info(terrain.state(x, feet.y + dy, z)).flags and WarpBlocks.HARMFUL == 0) continue
			// Below the floor it does nothing; a cell under the feet's own only counts beside an open side.
			if (dy < 0 && !WalkCells.passable(terrain.cells.flags(x, feet.y, z))) continue
			val ax = maxOf(x - body.x, 0.0, body.x - x - 1.0)
			val az = maxOf(z - body.z, 0.0, body.z - z - 1.0)
			nearest = minOf(nearest, maxOf(ax, az))
		}
		return nearest
	}

	companion object {
		/** As in the simulation (scripts/sim-autotest.sh). */
		const val VIEW = 10
		/** So many ticks the module is on already before it has somewhere to go (`-Dcross.idle=100`). */
		private val IDLE = Integer.getInteger("cross.idle", 0)
		/** The mod remembers the whole island from before (`-Dcross.memory=1`). */
		private val KNOWS = Integer.getInteger("cross.memory", 0) > 0
		private const val SAFE_FALL = 53.0
		private const val VANILLA_STEP = 0.6
		private const val FRAMES = 3
		private const val TICK_NANOS = 50_000_000L
		private const val COAST = 20
		private const val SETTLE_TICKS = 30
		private const val SETTLE_DEPTH = 4.0
		private const val VOID = 20
		/** Three seconds in fire or lava end a walk: nobody lives on from there. */
		private const val BURNT = 60
		/** This part of all mana comes back at every pulse. */
		private const val MANA_PULSE = 35
		private const val MANA_TICKS = 20
		private const val ETHERWARP_MANA = 81
		private const val TRANSMISSION_MANA = 21
		private const val ETHERWARP_RANGE = 61.0
		private const val TRANSMISSION_RANGE = 12.0
		private const val LEECH_MANA = 60
		private const val LEECH_RANGE = 4.0
		private const val ANSWER_TICKS = 4
		private const val SCROLL_TICKS = 30
	}
}

/** A launch pad, portal or lift of `pads.csv`: blocks [x1]..[x2], [y1]..[y2], [z1]..[z2]. */
internal class CrossPad(val kind: String, val to: String, private val x1: Int, private val x2: Int, private val y1: Int, private val y2: Int, private val z1: Int, private val z2: Int) {
	val leaves: Boolean get() = kind == "exit"

	fun covers(x: Double, y: Double, z: Double): Boolean = floor(x).toInt() in x1..x2 && floor(z).toInt() in z1..z2 && y > y1 + 0.5 && y < y2 + 1.2
}
