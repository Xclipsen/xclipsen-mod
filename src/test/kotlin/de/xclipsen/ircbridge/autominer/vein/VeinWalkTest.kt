package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.TravelKeys
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkMotion
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [VeinWalk] on real veins: a sneaking body with vanilla's physics and a rough miner (its camera, digs, Mining Spread and regrowth). */
class VeinWalkTest {
	@Test
	fun `works back and forth over a level vein`() {
		for (seed in 1L..3L) {
			val run = Run("dwarven-122", seed)
			run.go(MINUTES)
			run.flows(steps = 0)
		}
	}

	@Test
	fun `takes the steps up and down of the tunnels`() {
		for (seed in 1L..3L) {
			val long = Run("tunnels-80", seed)
			long.go(MINUTES)
			long.flows(steps = 40)
			val short = Run("tunnels-173", seed)
			short.go(MINUTES)
			short.flows(steps = 40)
		}
	}

	@Test
	fun `the feet wait while Titanium is mined`() {
		val run = Run("dwarven-122", 1L)
		run.go(1)
		run.hold = true
		repeat(20) { run.tick() }
		val keys = run.keyTicks
		repeat(100) { run.tick() }
		assertEquals(keys, run.keyTicks)
	}

	@Test
	fun `the feet go on where the ore in reach is hidden`() {
		val run = Run("dwarven-122", 1L)
		run.go(1)
		run.stares = true
		repeat(200) { run.tick() }
		val keys = run.keyTicks
		repeat(100) { run.tick() }
		val seen = run.keyTicks - keys
		assertTrue(seen <= 20, "caught up with a block they can see, but $seen ticks with a key down")
		run.blind = true
		repeat(100) { run.tick() }
		assertTrue(run.keyTicks - keys - seen > seen + 15, "${run.keyTicks - keys - seen} after $seen")
	}

	@Test
	fun `no key carries the body into lava that came after the line was planned`() {
		for (seed in 1L..3L) {
			val run = Run("dwarven-122", seed)
			assertTrue(run.spillLava() >= 6)
			run.go(MINUTES)
			assertEquals(0, run.lavaTicks)
			assertTrue(run.keyTicks > MINUTES * 60 * 20 / 10, "${run.keyTicks} ticks with a key down")
		}
	}

	@Test
	fun `a body beside the line is off it until it is back`() {
		val run = Run("dwarven-122", 1L)
		run.go(1)
		assertFalse(run.walk.isOff)
		run.shove(4.0)
		repeat(15) { run.tick() }
		assertTrue(run.walk.isOff)
		val keys = run.keyTicks
		repeat(20) { run.tick() }
		assertEquals(keys, run.keyTicks)
		run.toStart()
		repeat(3) { run.tick() }
		assertFalse(run.walk.isOff)
	}

	private class Run(private val vein: String, private val seed: Long) {
		private val world = VeinWorld.load(vein)
		private val random = Random(seed)
		private val plan = world.plan(world.cell, world.ore)
		private val map = plan.map
		private val line = plan.line
		private val cells = world.cells
		private val body = WalkMotion(cells)
		val walk = VeinWalk(cells, map, line, Random(seed + 100))
		private val input = WalkSteering.Body()
		private var yaw = 0.0f
		private var yawSpeed = 0.0
		private var crouched = false
		private var target = -1
		private var dig = 0
		private val regrow = HashMap<Int, Int>()
		private var ticks = 0
		private var own = 0
		private var movedTicks = 0
		var keyTicks = 0
			private set
		private var worstBeside = 0.0
		private var ground = Double.NaN
		private var worstDrop = 0.0
		private var offTicks = 0
		var lavaTicks = 0
			private set
		private var noTarget = 0
		private var burst = 0
		private var gap = 0
		private var wayTicks = 0
		private var wayYaw = 0.0f
		private val bursts = ArrayList<Int>()
		private var minS = Double.MAX_VALUE
		private var maxS = 0.0

		/** Titanium under the crosshair. */
		var hold = false

		/** The crosshair stays where it is and digs nothing; [blind]: no ore can be seen, the eyes turn to the next one ahead ([lookOn]). */
		var stares = false
		var blind = false

		init {
			toStart()
			body.speed = 0.4
		}

		fun go(minutes: Int) = repeat(minutes * 60 * 20) { tick() }

		/** Lava on the ground everywhere beside the line, half a block to one and a half away from it; how many blocks of it. */
		fun spillLava(): Int {
			val points = (0..(line.length * 5).toInt()).map { it / 5.0 }
			val y = floor(line.feetY(0.0) + 0.5).toInt()
			var blocks = 0
			for (x in floor(points.minOf(line::x)).toInt() - 2..floor(points.maxOf(line::x)).toInt() + 2) {
				for (z in floor(points.minOf(line::z)).toInt() - 2..floor(points.maxOf(line::z)).toInt() + 2) {
					val away = points.minOf { hypot(maxOf(x - line.x(it), line.x(it) - x - 1, 0.0), maxOf(z - line.z(it), line.z(it) - z - 1, 0.0)) }
					if (away !in 0.5..1.5 || !WalkCells.standable(cells, x, y, z)) continue
					(cells as WalkGrid).set(x, y, z, WalkGrid.LAVA)
					blocks++
				}
			}
			return blocks
		}

		private fun inLava(): Boolean = (0 until 4).any {
			val x = floor(body.x + if (it and 1 == 0) -0.3 else 0.3).toInt()
			val z = floor(body.z + if (it and 2 == 0) -0.3 else 0.3).toInt()
			cells.info(x, floor(body.y).toInt(), z) === WalkGrid.LAVA
		}

		fun toStart() {
			val s = line.along(BlockPos.getX(world.cell) + 0.5, BlockPos.getZ(world.cell) + 0.5)
			body.place(line.x(s), line.feetY(s), line.z(s))
		}

		/** Sets the body down beside the line, on the side further from it, on the ground there or in the air. */
		fun shove(blocks: Double) {
			val way = line.tangentAt(walk.s)
			val places = listOf(blocks, -blocks).map { (body.x - way.z * it) to (body.z + way.x * it) }
			val (x, z) = places.maxBy { (x, z) -> line.along(x, z).let { hypot(line.x(it) - x, line.z(it) - z) } }
			body.place(x, body.y, z)
		}

		fun tick() {
			ticks++
			regrow.entries.removeIf { (block, at) -> (at <= ticks).also { if (it) map.onBlockChanged(map.position(block), VeinMap.MITHRIL, cells) } }
			if (!stares) mine() else if (blind) lookOn()
			input.x = body.x
			input.y = body.y
			input.z = body.z
			input.vx = body.vx
			input.vy = body.vy
			input.vz = body.vz
			input.onGround = body.onGround
			input.fallen = body.fallen
			input.friction = body.friction
			input.sneaking = crouched
			input.stepHeight = 0.6
			input.physics = WalkPhysics(speed = 0.4)
			input.yaw = yaw
			input.yawSpeed = yawSpeed
			walk.tick(input, target.takeIf { it >= 0 }?.let { BlockPos.of(map.position(it)) }, hold, blind = blind)
			val push = TravelKeys.keyPush(yaw, walk.forward, walk.left, TravelKeys.keyInputScale(walk.forward, walk.left, crouched, 0.3))
			val fromX = body.x
			val fromZ = body.z
			body.tick(push[0], push[1], walk.jump, yaw, walk.sneak)
			crouched = walk.sneak
			if (hypot(body.x - fromX, body.z - fromZ) > 0.01) movedTicks++
			val keys = walk.forward != 0 || walk.left != 0
			if (keys) {
				keyTicks++
				burst += gap + 1
				gap = 0
			} else if (burst > 0 && ++gap > BURST_GAP) {
				bursts.add(burst)
				burst = 0
				gap = 0
			}
			if (walk.isOff) offTicks++
			if (inLava()) lavaTicks++
			if (body.onGround) {
				if (!ground.isNaN()) worstDrop = maxOf(worstDrop, ground - body.y)
				ground = body.y
			}
			worstBeside = maxOf(worstBeside, hypot(line.x(walk.s) - body.x, line.z(walk.s) - body.z))
			minS = minOf(minS, walk.s)
			maxS = maxOf(maxS, walk.s)
		}

		private fun mine() {
			if (target >= 0 && (!map.isAlive(target) || !line.canReach(walk.s, target))) target = -1
			if (target < 0) {
				target = choose()
				dig = 0
			}
			if (target < 0) {
				noTarget++
				walk.nextOre()?.let(::look)
				return
			}
			val pos = map.position(target)
			val wanted = look(BlockPos.of(pos))
			if (abs(Mth.wrapDegrees(wanted - yaw)) > 12.0) return
			if (++dig < 5) return
			own++
			breaks(target)
			var spread = 3
			for (block in 0 until line.blocks) {
				if (spread == 0) break
				val other = map.position(block)
				if (map.isAlive(block) && abs(BlockPos.getX(other) - BlockPos.getX(pos)) <= 1 && abs(BlockPos.getY(other) - BlockPos.getY(pos)) <= 1 &&
					abs(BlockPos.getZ(other) - BlockPos.getZ(pos)) <= 1
				) {
					breaks(block)
					spread--
				}
			}
			target = -1
		}

		/** To the next ore ahead, or for a moment to the way when that lies behind the look, as [VeinFeet.leadOn] does. */
		private fun lookOn() {
			if (wayTicks == 0 && !walk.wayBehind.isNaN()) {
				wayTicks = 12
				wayYaw = walk.wayBehind
			}
			if (wayTicks > 0) {
				wayTicks--
				turn(wayYaw)
			} else {
				walk.nextOre()?.let(::look)
			}
		}

		private fun look(at: BlockPos): Float = turn(EtherwarpRays.yawOf(at.x + 0.5 - body.x, at.z + 0.5 - body.z))

		private fun turn(wanted: Float): Float {
			repeat(10) {
				val error = Mth.wrapDegrees(wanted - yaw).toDouble()
				yawSpeed += (LOOK_SPEED * LOOK_SPEED * error - 2.0 * LOOK_SPEED * yawSpeed) * 0.005
				yaw += (yawSpeed * 0.005).toFloat()
			}
			return wanted
		}

		private fun breaks(block: Int) {
			map.onBlockChanged(map.position(block), VeinMap.NONE, cells)
			regrow[block] = ticks + 160 + random.nextInt(80)
		}

		private fun choose(): Int {
			var best = -1
			var lowest = Double.MAX_VALUE
			var rear = Double.MAX_VALUE
			if (walk.s.isNaN()) return -1
			val live = ArrayList<Int>()
			line.forEachInReach(walk.s) { if (map.isAlive(it)) live.add(it) }
			for (block in live) {
				val along = walk.pass.direction * (line.along(block) - walk.s)
				if (along > -1.5) rear = minOf(rear, along)
			}
			for (block in live) {
				val pos = map.position(block)
				val along = walk.pass.direction * (line.along(block) - walk.s)
				val turn = abs(Mth.wrapDegrees(EtherwarpRays.yawOf(BlockPos.getX(pos) + 0.5 - body.x, BlockPos.getZ(pos) + 0.5 - body.z) - yaw))
				val cost = turn + 9.0 * (along - rear) + (if (along < -1.5) 60.0 else 0.0) + random.nextGaussian() * 4.0
				if (cost < lowest) {
					lowest = cost
					best = block
				}
			}
			return best
		}

		/** The run kept going, on the line and over its steps, in bursts like a player's. */
		fun flows(steps: Int) {
			val minutes = ticks / 1200.0
			bursts.sort()
			val report = "$vein seed=$seed own/min=%.0f moving=%.0f%% bursts/min=%.0f burst p50=%.2fs max=%.2fs beside=%.2f off=%d idle=%.1f%% s=%.1f..%.1f of %.1f steps=%d turns=%d sidesteps=%d givenUp=%d".format(
				own / minutes, 100.0 * movedTicks / ticks, bursts.size / minutes, bursts[bursts.size / 2] / 20.0, bursts.last() / 20.0,
				worstBeside, offTicks, 100.0 * noTarget / ticks, minS, maxS, line.length, walk.stepsTaken, walk.turns, walk.sidesteps, walk.givenUp,
			)
			println(report)
			assertEquals(0, offTicks, report)
			assertTrue(worstDrop <= 1.01, "dropped $worstDrop blocks: $report")
			assertTrue(worstBeside <= 1.0, report)
			assertTrue(minS < 0.5 && maxS > line.length - 0.5, report)
			assertTrue(movedTicks in ticks * 25 / 100..ticks * 60 / 100, report)
			assertTrue(bursts.size / minutes in 20.0..60.0, report)
			assertTrue(bursts[bursts.size / 2] in 6..14 && bursts.last() <= 40, report)
			assertTrue(walk.stepsTaken >= steps, report)
			assertTrue(noTarget < ticks / 4, report)
		}
	}

	private companion object {
		const val MINUTES = 5
		/** The look is as brisk as the Auto Miner's camera: a quarter turn takes about five ticks. */
		const val LOOK_SPEED = 30.0
		/** Keys up for this many ticks do not end a burst (as in scripts/miner-replay.py). */
		const val BURST_GAP = 3
	}
}
