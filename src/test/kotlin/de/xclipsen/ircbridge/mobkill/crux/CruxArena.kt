package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The server's side of a fight: what the mob does and shows, and what it costs. */
internal abstract class ArenaMob(val label: String, var health: Double) {
	var x = 0.0
	var y = 100.0
	var z = 0.0

	/** The health its tag shows, or null while it shows none. */
	open val tag: Double? get() = health.takeIf { it > 0.0 }
	open val texture: String? get() = null
	open val names: List<NameAt> get() = emptyList()
	open val blocks: Collection<Long> get() = emptyList()
	open val bumps: Int get() = 0
	open fun sees(block: Long): Boolean = true
	abstract val isVulnerable: Boolean

	/** A click on the block. */
	open fun clicked(block: Long) = Unit
	abstract fun tick(arena: CruxArena)
}

/**
 * Plays a fight tick by tick on open ground: the player does what the [tactic] orders about as fast as the bot does, the [mob] what the
 * server would. The player starts 2.5 blocks south of the mob and looks at it.
 */
internal class CruxArena(val tactic: MobTactic, val mob: ArenaMob) {
	var tick = 0L
	var x = 0.0
	var z = 2.5
	val y = 100.0
	var yaw = 180.0f
	var pitch = 0.0f
	var speed = 0.0
	var secondsLost = 0
	private var losses = 0
	var hits = 0
	private var clicks = 0
	private var lastHit = -100L
	private var vain = 0
	private var vainSince = 0L
	var order: MobOrder = MobOrder.Hit
	val orders = ArrayList<MobOrder>()

	val distance: Double get() = hypot(x - mob.x, z - mob.z)

	/** Damage of the player. */
	var damage = 23.0

	/** What else is done with the body while the mob is to be kept away from. */
	var elsewhere: (CruxArena) -> Unit = {}

	fun lose(seconds: Int) {
		secondsLost += seconds
		losses++
	}

	fun angleTo(x: Double, y: Double, z: Double): Double = Bearings.angle(yaw.toDouble(), pitch.toDouble(), this.x, this.y + EYE, this.z, x, y, z)

	fun step() {
		tick++
		val fromX = x
		val fromZ = z
		val view = MobView(
			tick, x, y, z, y + EYE, yaw, pitch, mob.x, mob.y, mob.z, mob.tag, mob.texture,
			vainTicks = if (vain >= 6) tick - vainSince else 0, names = mob.names, blocks = mob.blocks, sees = mob::sees, bumps = mob.bumps, losses = losses,
		)
		val before = tactic.inPhase
		order = tactic.order(view)
		if (before != tactic.inPhase) vain = 0
		orders += order
		obey(order)
		speed = hypot(x - fromX, z - fromZ)
		mob.tick(this)
	}

	/** Runs until [done], at most [most] ticks. */
	fun run(most: Int = 2_000, done: CruxArena.() -> Boolean): Boolean {
		repeat(most) {
			step()
			if (done()) return true
		}
		return false
	}

	private fun obey(order: MobOrder) {
		when (order) {
			MobOrder.Hit -> hit()
			is MobOrder.Avert -> {
				turn(order.yaw, order.pitch)
				if (hypot(x - order.x, z - order.z) < order.distance && order.pitch == 0.0f) walk(-sin(Math.toRadians(order.yaw.toDouble())), cos(Math.toRadians(order.yaw.toDouble())), WALK)
			}
			is MobOrder.KeepAway -> if (hypot(x - order.x, z - order.z) < order.radius + 0.5) walk(x - order.x, z - order.z, RUN) else elsewhere(this)
			MobOrder.Run -> walk(-(z - mob.z), x - mob.x, RUN)
			is MobOrder.Gaze -> {
				look(order.x, order.y, order.z)
				if (order.moving) walk(-(z - mob.z), x - mob.x, WALK)
			}
			is MobOrder.StepOn -> walk(BlockPos.getX(order.block) + 0.5 - x, BlockPos.getZ(order.block) + 0.5 - z, WALK)
			is MobOrder.Break -> {
				val block = order.block ?: return
				look(BlockPos.getX(block) + 0.5, BlockPos.getY(block) + 0.5, BlockPos.getZ(block) + 0.5)
				if (tick % 4 == 0L && angleTo(BlockPos.getX(block) + 0.5, BlockPos.getY(block) + 0.5, BlockPos.getZ(block) + 0.5) < 8.0) {
					tactic.clicked(block, tick)
					mob.clicked(block)
				}
			}
			is MobOrder.Leave -> Unit
		}
	}

	private fun hit() {
		look(mob.x, mob.y + 1.0, mob.z)
		if (distance > 2.8) walk(mob.x - x, mob.z - z, RUN)
		if (distance > 3.2 || angleTo(mob.x, mob.y + 1.0, mob.z) > 12.0 || tick % 3 != 0L || mob.health <= 0.0) return
		clicks++
		if (vain++ == 0) vainSince = tick
		if (!mob.isVulnerable || tick - lastHit < 10) return
		lastHit = tick
		hits++
		vain = 0
		mob.health -= damage
	}

	private fun look(x: Double, y: Double, z: Double) {
		val dx = x - this.x
		val dz = z - this.z
		turn(Bearings.yaw(this.x, this.z, x, z).toFloat(), -Math.toDegrees(kotlin.math.atan2(y - this.y - EYE, hypot(dx, dz))).toFloat())
	}

	/** Half a turn takes 8 ticks. */
	private fun turn(yaw: Float, pitch: Float) {
		val off = Bearings.wrap((yaw - this.yaw).toDouble())
		this.yaw += off.coerceIn(-TURN, TURN).toFloat()
		this.pitch += (pitch - this.pitch).toDouble().coerceIn(-TURN, TURN).toFloat()
	}

	private fun walk(dx: Double, dz: Double, blocks: Double) {
		val length = hypot(dx, dz)
		if (length < 1.0E-6) return
		val share = blocks.coerceAtMost(length) / length
		x += dx * share
		z += dz * share
	}

	companion object {
		const val EYE = 1.62
		private const val TURN = 22.5

		/** Blocks a tick at speed 100. */
		const val WALK = 0.215
		const val RUN = 0.28
	}
}
