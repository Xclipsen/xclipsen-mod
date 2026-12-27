package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import de.xclipsen.ircbridge.autominer.AutoMinerCamera
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import java.util.Locale

/**
 * The player's keys on the line of a [VeinSurvey] (client thread): sneak held all the time, also while the line is still
 * planned, the movement keys as [VeinWalk] wants them, through the game's own key mappings. While something else moves the
 * player ([letGo]) every key is the player's again.
 */
internal class VeinFeet {
	private var walk: VeinWalk? = null
	private val body = WalkSteering.Body()
	private var lastYaw = Float.NaN
	/** Sneak and the movement keys are ours. */
	private var driving = false
	/** The ore the eyes look at while none can be mined, and since how many ticks. */
	private var lead: BlockPos? = null
	private var leadTicks = 0
	/** Ticks the eyes yet look where the feet go, because the way lay behind them. */
	private var wayTicks = 0

	/** The order along the line for the next pick, null without a line. */
	var order: VeinOrder? = null
		private set

	private var throws: VeinThrows? = null

	/** The feet work along a line now, or stand sneaking until there is one. */
	val isActive: Boolean get() = driving
	/** No line, beside or below it, or without ore for too long: a walk to ore is due. */
	val needsWalk: Boolean get() = walk?.isOff != false || leadTicks > MAX_LEAD_TICKS
	/** Beside the line for so long that the ore in reach there has to wait. */
	val isLost: Boolean get() = offTicks > MAX_OFF_TICKS
	private var offTicks = 0

	/**
	 * A tick of the feet along the line of [survey], with [target] the block being mined; [settle] keeps the feet still (an
	 * ability throw), [goOn] moves them on whatever is in reach (no throw starts here).
	 */
	fun tick(client: Minecraft, player: LocalPlayer, survey: VeinSurvey, target: BlockPos?, settle: Boolean, goOn: Boolean) {
		val map = survey.map
		val line = survey.line
		val level = client.level ?: return stop()
		val ground = survey.ground
		if (map == null || line == null || ground == null) {
			walk = null
			order = null
			throws = null
			driving = true
			AutomationInput.sneak = true
			WalkKeys.deactivate()
			return
		}
		var walk = walk
		if (walk == null || walk.line !== line) {
			walk = VeinWalk(EtherwarpRays.levelCells(level), map, line, ground = ground)
			this.walk = walk
			order = VeinOrder(map, walk)
			throws = VeinThrows(ground, map, line)
		} else if (!driving) {
			walk.resume()
		}
		driving = true
		if (target != null) {
			lead = null
			leadTicks = 0
			wayTicks = 0
		}
		val yawSpeed = if (lastYaw.isNaN()) 0.0 else (player.yRot - lastYaw) * TICKS_PER_SECOND
		lastYaw = player.yRot
		val friction = level.getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble()
		body.read(player, WalkPhysics.read(player), friction, player.fallDistance, yawSpeed, Float.NaN)
		val titanium = target != null && map.indexOf(target.asLong()).let { it >= 0 && map.kind(it) == VeinMap.TITANIUM }
		walk.tick(body, target ?: lead, hold = titanium, settle = settle, blind = goOn || leadTicks > BLIND_TICKS)
		offTicks = if (walk.isOff) offTicks + 1 else 0
		AutomationInput.sneak = walk.sneak
		if (walk.forward == 0 && walk.left == 0 && !walk.jump) {
			WalkKeys.deactivate()
			return
		}
		WalkKeys.activate()
		WalkKeys.forward = walk.forward > 0
		WalkKeys.left = walk.left > 0
		WalkKeys.right = walk.left < 0
		WalkKeys.jump = walk.jump
	}

	/**
	 * Nothing to mine: the eyes turn to the next ore along the line, or first where the feet go, and the feet go on. In an
	 * empty vein they wait on the block [due] back first. False when there is neither, or the ore takes too long.
	 */
	fun leadOn(client: Minecraft, player: LocalPlayer, due: () -> BlockPos?): Boolean {
		val walk = walk?.takeIf { driving && !it.isOff } ?: return false
		val stands = walk.nextOre() != null
		if (stands && ++leadTicks > MAX_LEAD_TICKS) return false
		if (wayTicks > 0) {
			wayTicks--
			return true
		}
		if (leadTicks > BLIND_TICKS && !walk.wayBehind.isNaN()) {
			wayTicks = WAY_TICKS
			lead = null
			HumanRotation.setTarget(player, walk.wayBehind, WAY_PITCH, slack = LEAD_SLACK, pace = AutoMinerCamera.HOP_PACE, overshoot = false, fresh = true)
			return true
		}
		val eye = player.eyePosition
		val hidden = { pos: BlockPos -> AutoMinerTargeting.playerInLine(client, eye, Vec3.atCenterOf(pos)) }
		val next = if (stands) walk.nextOre(hidden) else due() ?: return false
		// Not at ore behind another player: the eyes rest while the feet go past.
		val ore = next?.takeUnless(hidden) ?: return true
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, ore.x + 0.5, ore.y + 0.5, ore.z + 0.5)
		if (ore != lead) {
			lead = ore
			HumanRotation.setTarget(player, rotation[0], rotation[1], slack = LEAD_SLACK, pace = AutoMinerCamera.HOP_PACE, overshoot = false, fresh = true)
		} else {
			HumanRotation.glide(player, rotation[0], rotation[1], 0.0f, 0.0f, LEAD_SLACK, null)
		}
		return true
	}

	/** The keys are the player's (or the walker's) again; the line stays for later. */
	fun letGo() {
		if (!driving) return
		driving = false
		lastYaw = Float.NaN
		lead = null
		leadTicks = 0
		wayTicks = 0
		offTicks = 0
		AutomationInput.sneak = false
		WalkKeys.deactivate()
	}

	fun stop() {
		letGo()
		walk = null
		order = null
		throws = null
	}

	/** The densest place for a Pickobulus further along the line ([VeinThrows.ahead]), null while the feet do not work along one. */
	fun throwAhead(now: Int, lossPerTick: Double): VeinThrows.Spot? = walk?.takeIf { driving && !it.isOff }?.let { throws?.ahead(it, now, lossPerTick) }

	/** How long the last [throwAhead] took. */
	val throwAheadMs: Double get() = throws?.millis ?: 0.0

	fun statusLine(): String {
		val walk = walk ?: return "off"
		return String.format(
			Locale.ROOT, "%s s=%.1f/%.1f way=%+d%s reach=%d behind=%d ahead=%.1f bursts=%d turns=%d steps=%d sidesteps=%d givenUp=%d",
			if (!driving) "resting" else if (walk.isOff) "beside the line" else if (walk.stride.going) "going" else "standing",
			walk.s, walk.line.length, walk.pass.direction, if (walk.pass.isShortened) " (shortened)" else "", walk.inReach, walk.behind, walk.stride.lead,
			walk.stride.bursts, walk.turns, walk.stepsTaken, walk.sidesteps, walk.givenUp,
		)
	}

	private companion object {
		const val TICKS_PER_SECOND = 20.0
		/** Drift (degrees) of a look at ore that is still out of reach. */
		const val LEAD_SLACK = 1.5f
		const val MAX_LEAD_TICKS = 200
		/** So long without a block to mine: what is in reach is hidden, only a few steps show more. */
		const val BLIND_TICKS = 4
		/** Eyes that turn to the way look there this long, a little down. */
		const val WAY_TICKS = 12
		const val WAY_PITCH = 12.0f
		const val MAX_OFF_TICKS = 100
	}
}
