package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkRescue.Step
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import java.util.EnumMap
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The way out of a stall ([WalkRescue]) on real blocks, moved by a [BlockBody]. The feet want to go east (+x). */
class WalkRescueTest {
	init {
		BlockWorld.boot()
	}

	private val floor = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())

	private fun BlockWorld.with(block: Block, x: Int, y: Int, z: Int): BlockWorld = set(x, y, z, block.defaultBlockState())

	private class Teleports(var hops: Boolean = false, var warps: Boolean = false) {
		var hopped = 0
		var warped = 0
	}

	private fun WalkRescue.stall(
		world: BlockWorld = floor, tick: Long = 0, x: Double = 0.5, y: Double = 100.0, z: Double = 0.5, dx: Double = 1.0, dz: Double = 0.0,
		remaining: Double = 100.0, teleports: Teleports = Teleports(), hurt: Boolean = false,
	): Step = next(
		world.cells, tick, x, y, z, dx, dz, remaining, { teleports.hops.also { teleports.hopped++ } }, { teleports.warps.also { teleports.warped++ } }, hurt,
	)

	/** Ticks of the step under way for a body that stays where it is, and the ticks jump was held. */
	private fun WalkRescue.run(world: BlockWorld = floor, x: Double = 0.5, y: Double = 100.0, z: Double = 0.5, each: () -> Unit = {}): Int {
		var ticks = 0
		val body = WalkSteering.Body().also {
			it.x = x
			it.y = y
			it.z = z
			it.yaw = EAST
		}
		while (tick(world.cells, body)) {
			ticks++
			each()
		}
		return ticks
	}

	private fun ticksUntilStall(rescue: WalkRescue, held: Boolean = false): Int = (1..200).first { rescue.stands(5.0, 100.0, held) }

	@Test
	fun `sixteen ticks without progress are a stall, sixty in a cobweb`() {
		val rescue = WalkRescue()
		assertFalse(rescue.stands(5.0, 100.0))
		assertEquals(16, ticksUntilStall(rescue))
		rescue.begin()
		rescue.stands(5.0, 100.0)
		assertEquals(60, ticksUntilStall(rescue, held = true))
		assertTrue(WalkRescue.held(BlockWorld().with(Blocks.COBWEB, 0, 101, 0).cells, 0.5, 100.0, 0.5))
		assertTrue(WalkRescue.held(BlockWorld().with(Blocks.COBWEB, 0, 101, 1).cells, 0.5, 100.0, 0.75), "a shoulder in the one beside")
		assertFalse(WalkRescue.held(BlockWorld().with(Blocks.COBWEB, 0, 101, 1).cells, 0.5, 100.0, 0.65))
		assertFalse(WalkRescue.held(BlockWorld().with(Blocks.SWEET_BERRY_BUSH, 0, 100, 0).cells, 0.5, 100.0, 0.5))
	}

	@Test
	fun `ticks in the air, of an aimed warp and right after a teleport do not count`() {
		val rescue = WalkRescue()
		rescue.stands(5.0, 100.0)
		repeat(15) { assertFalse(rescue.stands(5.1, 100.0)) }
		repeat(30) { assertFalse(rescue.stands(5.1, 99.0 - it)) }
		assertTrue(rescue.stands(5.1, 70.0))
		rescue.begin()
		repeat(100) { assertFalse(rescue.stands(5.0, 100.0, waits = true)) }
		rescue.landed()
		assertEquals(20 + 16, ticksUntilStall(rescue))
	}

	@Test
	fun `up and down on the spot is a stall after sixty ticks, a deep fall is none`() {
		// Jumps against something: twelve ticks each.
		val jumps = doubleArrayOf(0.42, 0.75, 1.0, 1.17, 1.25, 1.24, 1.17, 1.02, 0.79, 0.49, 0.1, 0.0)
		val rescue = WalkRescue()
		rescue.stands(5.0, 100.0)
		val until = (0..200).first { rescue.stands(5.0, 100.0 + jumps[it % 12]) }
		assertTrue(until in 40..62, "$until ticks")
		// Bouncing on slime, never on the ground.
		rescue.begin()
		rescue.stands(5.0, 100.0)
		assertTrue((0..200).first { rescue.stands(5.0, 100.0 + 3.0 * abs(kotlin.math.sin(it * 0.15))) } in 55..75)
		rescue.begin()
		rescue.stands(5.0, 200.0)
		repeat(120) { assertFalse(rescue.stands(5.0, 199.0 - it), "a fall of $it") }
	}

	@Test
	fun `a slow way, a push back and a turn are no stall`() {
		val rescue = WalkRescue()
		// Sneaking at Speed 100: 0.065 blocks a tick.
		repeat(100) { assertFalse(rescue.stands(it * 0.065, 100.0)) }
		// Pushed back three blocks, then up again at a walk.
		repeat(8) { assertFalse(rescue.stands(6.4 - it * 0.4, 100.0)) }
		repeat(40) { assertFalse(rescue.stands(3.3 + it * 0.1, 100.0), "after $it ticks") }
		// Standing for a turn of the camera, the keys up.
		repeat(30) { assertFalse(rescue.stands(7.2, 100.0, keys = false, turns = true)) }
		assertEquals(16, (1..16).first { rescue.stands(7.2, 100.0) })
	}

	@Test
	fun `to and fro is a stall, on the spot or over a longer stretch, and so is standing without a key, sooner still`() {
		val stutter = WalkRescue()
		stutter.stands(5.0, 100.0)
		assertEquals(16, (1..200).first { stutter.stands(4.5 + (it % 4) * 0.16, 100.0) })
		// The first way back up counts as getting on, it could be a push; the second one is the same again.
		val shuttle = WalkRescue()
		shuttle.stands(5.0, 100.0)
		assertEquals(22, (1..200).first { shuttle.stands(3.0 + (it % 10) * 0.2, 100.0) })
		val still = WalkRescue()
		still.stands(5.0, 100.0)
		assertEquals(8, (1..200).first { still.stands(5.0, 100.0, keys = false) })
		still.begin()
		still.stands(5.0, 100.0)
		assertEquals(60, (1..200).first { still.stands(5.0, 100.0, keys = false, turns = true) })
		// Held at an edge they are about to creep on, that is no quicker one.
		still.begin()
		still.stands(5.0, 100.0)
		assertEquals(16, (1..200).first { still.stands(5.0, 100.0, keys = false, sneaks = true) })
	}

	@Test
	fun `in the water it takes longer, and coming up or a turn of the camera is no stall`() {
		val rescue = WalkRescue()
		rescue.stands(5.0, 100.0, floats = true)
		// It bobs up and down against something.
		assertTrue((1..200).first { rescue.stands(5.0, 100.0 + 0.2 * (it % 3), floats = true) } in 40..41)
		// Coming up from the ground of a lake with the forward key up.
		rescue.begin()
		rescue.stands(5.0, 100.0, floats = true)
		repeat(280) { assertFalse(rescue.stands(5.0, 100.0 + it * 0.1, keys = false, turns = true, floats = true)) }
		// A block takes up to thirty ticks against a current.
		repeat(300) { assertFalse(rescue.stands(5.0 + it / 30.0, 100.0 + 0.2 * (it % 3), floats = true), "after $it ticks") }
		// In and out at a bank it does not get up is a stall all the same.
		rescue.begin()
		rescue.stands(5.0, 100.0)
		assertTrue((1..200).first { rescue.stands(5.0, 100.0, floats = it % 8 != 0) } in 20..40)
	}

	@Test
	fun `a jump only over a lip that no step gets over`() {
		fun jumps(world: BlockWorld, step: Double, jump: Double = 1.2): Boolean = WalkRescue.onlyJumps(world.cells, 0.69, 100.0, 0.5, 3.0, 0.2, step, jump)
		fun ground() = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
		val lip = ground().with(Blocks.STONE, 1, 100, 0)
		assertTrue(jumps(lip, 0.6))
		assertFalse(jumps(lip, 1.0), "Autostep")
		assertFalse(jumps(lip, 0.6, jump = 0.88), "Gravity Talisman")
		assertFalse(jumps(ground(), 0.6), "nothing in the way")
		assertFalse(jumps(ground().with(Blocks.STONE, 1, 100, 0).with(Blocks.STONE, 1, 101, 0), 0.6), "a wall")
		assertFalse(jumps(ground().with(Blocks.STONE, 1, 100, 0).with(Blocks.STONE, 0, 102, 0), 0.6), "no room above")
	}

	@Test
	fun `at one place a step back, a step aside, a jump`() {
		for (seed in 0L until 40) {
			val rescue = WalkRescue(random = Random(seed))
			assertEquals(Step.BACK_OFF, rescue.stall(tick = 0))
			assertTrue(rescue.run { assertTrue(rescue.forward <= 0 && rescue.left == 0 && !rescue.jump) } in 11..13)
			assertEquals(Step.STEP_ASIDE, rescue.stall(tick = 60, x = 2.0))
			assertTrue(rescue.run { assertTrue(rescue.forward <= 0 && !rescue.jump) } in 11..13)
			assertEquals(Step.JUMP, rescue.stall(tick = 120, x = 1.0, z = 1.5))
			var jumps = 0
			assertTrue(rescue.run { if (rescue.jump) jumps++ } in 11..13)
			assertEquals(3, jumps)
		}
	}

	@Test
	fun `another place or a later time begins again`() {
		val rescue = WalkRescue()
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 0))
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 60, x = 3.6))
		assertEquals(Step.STEP_ASIDE, rescue.stall(tick = 260, x = 3.6))
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 461, x = 3.6))
		assertEquals(Step.BACK_OFF, rescue.stall(tick = 470, x = 3.6, y = 104.0))
	}

	@Test
	fun `aside goes to the wider side, the other one the next time, and is left out without one`() {
		// Facing east, north (-z) is left. A wall one block to the north leaves 0.2.
		val north = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState()).box(-3, 100, -2, 3, 102, -1, Blocks.STONE.defaultBlockState())
		repeat(20) { seed ->
			val rescue = WalkRescue(random = Random(seed.toLong()))
			rescue.stall(north)
			assertEquals(Step.STEP_ASIDE, rescue.stall(north, tick = 30))
			rescue.run(north) { assertTrue(rescue.left <= 0) }
		}
		val both = BlockWorld().box(-12, 99, 0, 12, 99, 0, Blocks.STONE.defaultBlockState()).box(-3, 100, -1, 3, 102, -1, Blocks.STONE.defaultBlockState())
			.box(-3, 100, 1, 3, 102, 1, Blocks.STONE.defaultBlockState())
		val rescue = WalkRescue()
		rescue.stall(both)
		assertNotEquals(Step.STEP_ASIDE, rescue.stall(both, tick = 30))
		for (seed in 0L until 20) {
			val open = WalkRescue(random = Random(seed))
			val sides = List(2) { round ->
				open.stall(tick = round * 1000L)
				open.stall(tick = round * 1000L + 30)
				var side = 0
				open.run { if (open.left != 0) side = open.left }
				side
			}
			assertEquals(0, sides.sum(), "sides $sides")
		}
	}

	@Test
	fun `aside past a wall the feet press against at a slant`() {
		// The wall in front stops them, and the way goes on a little to one side: straight aside they would brush it.
		val world = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState()).box(1, 100, -12, 1, 103, 12, Blocks.STONE.defaultBlockState())
		for (slant in listOf(-0.3, -0.1, 0.1, 0.3)) {
			val rescue = WalkRescue()
			assertEquals(Step.BACK_OFF, rescue.stall(world, x = 0.7, dz = slant))
			assertEquals(Step.STEP_ASIDE, rescue.stall(world, x = 0.7, dz = slant, tick = 40), "slant $slant")
		}
	}

	@Test
	fun `out of a cobweb over a hole the feet may fall`() {
		// Hung up in a web over a floor three blocks down, nothing under the feet: every key ends down there.
		val world = BlockWorld().box(-12, 96, -12, 12, 96, 12, Blocks.STONE.defaultBlockState()).with(Blocks.COBWEB, 0, 101, 0)
		val body = BlockBody(world, 0.5, 99.9, 0.5, 0.4, 1.2).also { it.yaw = EAST }
		val rescue = WalkRescue()
		assertEquals(Step.BACK_OFF, rescue.stall(world, y = body.y))
		var pressed = 0
		drive(rescue, world, body) { if (rescue.forward != 0 || rescue.left != 0) pressed++ }
		assertTrue(pressed >= 5, "$pressed ticks of keys")
		assertFalse(WalkRescue.held(world.cells, body.x, body.y, body.z), "still in the web at ${body.x},${body.y},${body.z}")
	}

	@Test
	fun `out of the edge of a cobweb the shortest way`() {
		// Fallen past a web with the head in it: from there a tenth of a block to the side is out, straight on two whole ones.
		for (side in listOf(-1, 1)) {
			val world = BlockWorld().box(-12, 96, -12, 12, 96, 12, Blocks.STONE.defaultBlockState())
			for (x in 0..2) for (y in 100..102) world.with(Blocks.COBWEB, x, y, side)
			val body = BlockBody(world, 0.5, 99.9, 0.5 + side * 0.3, 0.4, 1.2).also { it.yaw = EAST }
			val rescue = WalkRescue()
			assertEquals(Step.BACK_OFF, rescue.stall(world, y = body.y, z = body.z))
			val ticks = drive(rescue, world, body)
			assertFalse(WalkRescue.held(world.cells, body.x, body.y, body.z), "still in the web at ${body.x},${body.y},${body.z}")
			assertTrue(ticks < 60, "$ticks ticks")
		}
	}

	@Test
	fun `a trip that begins in a cobweb goes out of it first`() {
		// On the floor in a web three blocks wide, and hung up in it with nothing under the feet, at its edge and in the middle.
		for (feet in listOf(100.0, 102.4)) for (x in listOf(0.5, 1.2)) {
			val world = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
			world.box(-1, 100, -1, 1, 104, 1, Blocks.COBWEB.defaultBlockState())
			val body = BlockBody(world, x, feet, 0.5, 0.4, 1.2).also { it.yaw = EAST }
			val rescue = WalkRescue()
			assertTrue(rescue.toKnownCell(world.cells, body.x, body.y, body.z, DROP), "from $feet")
			drive(rescue, world, body)
			assertFalse(WalkRescue.held(world.cells, body.x, body.y, body.z), "still in the web at ${body.x},${body.y},${body.z}")
			repeat(20) { body.tick(0, 0, false, false, false) }
			assertNotNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z), "no cell at ${body.x},${body.y},${body.z}")
		}
	}

	@Test
	fun `out of the middle of a patch of cobwebs, not into the lava beside it`() {
		// On the floor in the middle of three by three it takes 1.8 blocks, of five by five 2.8.
		for (half in 1..2) for (speed in listOf(0.1, 0.4)) for (lava in listOf(false, true)) {
			val world = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
				.box(-half, 100, -half, half, 102, half, Blocks.COBWEB.defaultBlockState())
			// Only to the north it is dry: neither where the feet want to go nor where a step back leads.
			if (lava) for (x in -6..6) for (z in -6..6) if (z > -half - 1 && maxOf(abs(x), abs(z)) > half) world.with(Blocks.LAVA, x, 100, z)
			val body = BlockBody(world, 0.5, 100.0, 0.5, speed, 1.2).also { it.yaw = EAST }
			val rescue = WalkRescue()
			assertEquals(Step.BACK_OFF, rescue.stall(world), "$half around, lava $lava")
			val ticks = drive(rescue, world, body)
			val where = "${body.x},${body.y},${body.z} after $ticks ticks, $half around at speed $speed, lava $lava"
			assertFalse(WalkRescue.held(world.cells, body.x, body.y, body.z), "still in the web at $where")
			assertEquals(100.0, body.y, 1.0E-6, where)
			if (lava) assertTrue(body.z < -half.toDouble(), where)
		}
		// Lava all around: there no key helps.
		val island = BlockWorld().box(-6, 99, -6, 6, 99, 6, Blocks.STONE.defaultBlockState()).box(-6, 100, -6, 6, 100, 6, Blocks.LAVA.defaultBlockState())
			.box(-1, 100, -1, 1, 102, 1, Blocks.COBWEB.defaultBlockState())
		assertEquals(Step.HOP, WalkRescue().stall(island, teleports = Teleports(hops = true)))
	}

	@Test
	fun `no jump in a cobweb, powder snow or water, under a low ceiling or towards a hole`() {
		fun third(world: BlockWorld): Step {
			val rescue = WalkRescue()
			rescue.stall(world)
			rescue.stall(world, tick = 30)
			return rescue.stall(world, tick = 60, teleports = Teleports(warps = true))
		}
		fun ground() = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
		assertEquals(Step.JUMP, third(ground()))
		for (block in listOf(Blocks.COBWEB, Blocks.POWDER_SNOW, Blocks.WATER)) assertEquals(Step.WARP, third(ground().with(block, 0, 100, 0)), "$block")
		assertEquals(Step.WARP, third(ground().box(-12, 102, -12, 12, 102, 12, Blocks.STONE.defaultBlockState())), "ceiling")
		assertEquals(Step.WARP, third(BlockWorld().box(-12, 99, -12, 0, 99, 12, Blocks.STONE.defaultBlockState())), "hole ahead")
		val low = BlockWorld().box(-12, 99, -12, 0, 99, 12, Blocks.STONE.defaultBlockState()).box(1, 96, -12, 12, 96, 12, Blocks.STONE.defaultBlockState())
		assertEquals(Step.JUMP, third(low), "a floor three blocks lower")
	}

	@Test
	fun `then a hop, a jump, the warp, the alarm`() {
		val teleports = Teleports(hops = true, warps = true)
		val rescue = WalkRescue()
		val steps = List(6) { rescue.stall(tick = it * 40L, teleports = teleports) }
		assertEquals(Step.entries, steps)
		assertEquals(1, teleports.hopped)
		assertEquals(1, teleports.warped)
	}

	@Test
	fun `without a warp the feet try once more on the other side, then the alarm`() {
		for (seed in 0L until 20) {
			val rescue = WalkRescue(random = Random(seed))
			val sides = ArrayList<Int>()
			val steps = List(7) {
				val step = rescue.stall(tick = it * 25L)
				var side = 0
				if (step == Step.STEP_ASIDE) {
					rescue.run { if (rescue.left != 0) side = rescue.left }
					sides += side
				}
				step
			}
			assertEquals(listOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.ALARM), steps)
			assertEquals(2, sides.size)
		}
	}

	@Test
	fun `after the warp a new start, and no second round`() {
		val banned = LongOpenHashSet()
		val rescue = WalkRescue(banned)
		val path = path(0 to 0, 1 to 0, 2 to 0, 3 to 0)
		rescue.stall()
		rescue.stall(tick = 30)
		rescue.ban(path, 1, 0.5, 0.5, null)
		assertEquals(1, banned.size)
		rescue.warpedOut()
		assertTrue(banned.isEmpty())
		assertEquals(listOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.ALARM), List(4) { rescue.stall(tick = 1000 + it * 40L) })
	}

	@Test
	fun `what hurts is left by a teleport at once`() {
		val rescue = WalkRescue()
		assertFalse(rescue.hurts(100))
		assertFalse(rescue.hurts(130))
		assertTrue(rescue.hurts(140))
		assertEquals(Step.HOP, rescue.stall(hurt = true, teleports = Teleports(hops = true)))
	}

	@Test
	fun `without a teleport what hurts is left on foot, the hop only comes first`() {
		fun steps(teleports: Teleports, count: Int): List<Step> = WalkRescue().let { rescue -> List(count) { rescue.stall(tick = it * 25L, hurt = true, teleports = teleports) } }
		assertEquals(listOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.ALARM), steps(Teleports(), 7))
		assertEquals(listOf(Step.HOP, Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP, Step.WARP, Step.ALARM), steps(Teleports(hops = true, warps = true), 6))
		// A mob that begins to hit after the first step does not start it all over.
		val rescue = WalkRescue()
		assertEquals(Step.BACK_OFF, rescue.stall())
		assertEquals(Step.STEP_ASIDE, rescue.stall(tick = 25, hurt = true))
	}

	@Test
	fun `no step back into something harmful`() {
		for (block in listOf(Blocks.FIRE, Blocks.SWEET_BERRY_BUSH, Blocks.COBWEB, Blocks.CACTUS, Blocks.LAVA)) for (far in 1..2) {
			val world = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState())
			for (z in -3..3) world.with(block, -far, 100, z)
			for (speed in listOf(0.1, 0.4, 0.5)) for (seed in 0L until 5) {
				val body = BlockBody(world, 0.4, 100.0, 0.5, speed).also { it.yaw = EAST + 17f }
				val rescue = WalkRescue(random = Random(seed))
				val step = rescue.stall(world, x = body.x)
				assertEquals(if (far == 1) Step.STEP_ASIDE else Step.BACK_OFF, step, "$block $far")
				drive(rescue, world, body)
				repeat(15) { body.tick(0, 0, false, false, false).also { assertFalse(body.hurt, "$block $far, $step at Speed $speed: ${body.x} ${body.z}") } }
			}
		}
	}

	@Test
	fun `whatever lies around, no step out of a stall ends in fire or in a hole`() {
		val harm = listOf(Blocks.FIRE, Blocks.SWEET_BERRY_BUSH, Blocks.CACTUS, Blocks.COBWEB, Blocks.MAGMA_BLOCK, Blocks.LAVA)
		val taken = EnumMap<Step, Int>(Step::class.java)
		for (seed in 0L until 400) {
			val random = Random(seed)
			val world = BlockWorld().box(-6, 99, -6, 6, 99, 6, Blocks.STONE.defaultBlockState())
			for (x in -4..4) for (z in -4..4) if (x != 0 || z != 0) when (random.nextInt(9)) {
				0 -> harm[random.nextInt(4)].let { world.with(it, x, 100, z) }
				1 -> world.with(harm[4 + random.nextInt(2)], x, 99, z)
				2 -> world.with(Blocks.AIR, x, 99, z)
				3 -> world.with(Blocks.STONE, x, 100, z)
			}
			val speed = listOf(0.1, 0.25, 0.4, 0.5)[random.nextInt(4)]
			val body = BlockBody(world, 0.5, 100.0, 0.5, speed, listOf(0.6, 1.0)[random.nextInt(2)]).also { it.yaw = random.nextFloat() * 360f }
			val rescue = WalkRescue(random = random)
			val dx = random.nextDouble() - 0.5
			val dz = random.nextDouble() - 0.5
			for (round in 0 until 6) {
				val step = rescue.stall(world, tick = round * 30L, x = body.x, y = body.y, z = body.z, dx = dx, dz = dz)
				if (step == Step.ALARM) break
				taken.merge(step, 1, Int::plus)
				drive(rescue, world, body) { assertFalse(body.hurt, "seed $seed: $step at Speed $speed into ${body.touched} at ${body.x} ${body.y} ${body.z}") }
				// The walker holds the edge until the feet stand.
				repeat(15) { body.tick(0, 0, false, false, true) }
				assertFalse(body.hurt, "seed $seed: after $step at Speed $speed in ${body.touched} at ${body.x} ${body.y} ${body.z}")
				assertTrue(body.y > 99.0, "seed $seed: $step at Speed $speed fell to ${body.y}")
			}
		}
		for (step in listOf(Step.BACK_OFF, Step.STEP_ASIDE, Step.JUMP)) assertTrue((taken[step] ?: 0) > 100, "$taken")
	}

	@Test
	fun `a trip that stalls everywhere without getting nearer ends`() {
		val rescue = WalkRescue()
		val teleports = Teleports(hops = true)
		val steps = List(20) { rescue.stall(tick = it * 1000L, x = it % 3 * 5.0, remaining = 100.0, teleports = teleports) }
		assertEquals(Step.BACK_OFF, steps[11])
		assertEquals(Step.HOP, steps[12])
		assertEquals(Step.ALARM, steps[14])
		val nearer = WalkRescue()
		repeat(30) { assertEquals(Step.BACK_OFF, nearer.stall(tick = it * 1000L, x = it % 3 * 5.0, remaining = 400.0 - it * 5.0, teleports = teleports)) }
	}

	@Test
	fun `a stalled step gets dear, then banned, and dear again once nothing else leads on`() {
		val banned = LongOpenHashSet()
		val rescue = WalkRescue(banned)
		// A corridor one block wide: the only way is the banned one.
		val grid = WalkGrid.floor(0, 7, 0, 0)
		val start = BlockPos.asLong(0, 100, 0)
		val goal = BlockPos.asLong(7, 100, 0)
		fun way(): WalkPath? = WalkSearch(grid, start, goal, bannedEdges = banned, floorCost = rescue.prices()).also { it.runAll() }.partialPath()
			?.takeIf { it.cells.last() == goal }?.let { WalkPath.smooth(grid, it) }
		val path = assertNotNull(way())
		rescue.stall()
		rescue.ban(path, 1, 0.5, 0.5, start)
		assertTrue(assertNotNull(way()).cost > path.cost + 50.0)
		assertFalse(rescue.giveIn())
		rescue.stall(tick = 30)
		rescue.ban(path, 1, 0.5, 0.5, start)
		assertNull(way())
		assertTrue(rescue.giveIn())
		assertTrue(assertNotNull(way()).cost > path.cost + 50.0)
		assertFalse(rescue.giveIn())
		assertEquals(0.0, rescue.prices()(0, 100, 0))
	}

	@Test
	fun `the first stall at a place bans nothing, whatever the first step is`() {
		val path = path(0 to 0, 1 to 0, 2 to 0, 3 to 0)
		val wall = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState()).box(-1, 100, -12, -1, 102, 12, Blocks.STONE.defaultBlockState())
		val banned = LongOpenHashSet()
		val rescue = WalkRescue(banned)
		assertEquals(Step.STEP_ASIDE, rescue.stall(wall, x = 0.3))
		rescue.ban(path, 1, 0.3, 0.5, null)
		assertTrue(banned.isEmpty())
		assertTrue(rescue.prices()(1, 100, 0) > 0.0)
		rescue.stall(wall, x = 0.3, tick = 30)
		rescue.ban(path, 1, 0.3, 0.5, null)
		assertEquals(1, banned.size)
		// At another place it is the first one again.
		rescue.stall(x = 8.5, tick = 60)
		rescue.ban(path(8 to 0, 9 to 0, 10 to 0), 1, 8.5, 0.5, null)
		assertEquals(1, banned.size)
	}

	@Test
	fun `back onto the way only behind what the feet stalled on`() {
		// Half over the corner the feet are as near to the cell behind it as the way they did says they are before it.
		val path = path(0 to 0, 1 to 0, 2 to 0, 2 to 1, 2 to 2, 2 to 3)
		val rescue = WalkRescue()
		assertEquals(0, rescue.behindStall(path))
		rescue.stall()
		val next = rescue.ban(path, 1, 2.4, 1.2, null)
		assertTrue(next > path.cellAt(0.9) + 1, "$next")
		assertEquals(next, rescue.behindStall(path))
		assertEquals(0, rescue.behindStall(path(0 to 0, 1 to 0, 2 to 0)))
		rescue.reset()
		assertEquals(0, rescue.behindStall(path))
	}

	@Test
	fun `from the top of a fence to the nearest known floor`() {
		for (block in listOf(Blocks.OAK_FENCE, Blocks.COBBLESTONE_WALL, Blocks.CAULDRON, Blocks.COMPOSTER, Blocks.OAK_FENCE_GATE)) for (step in listOf(0.6, 1.2)) {
			val world = BlockWorld().box(-12, 99, -12, 12, 99, 12, Blocks.STONE.defaultBlockState()).with(block, 0, 100, 0)
			val body = BlockBody(world, 0.5, 102.0, 0.5, 0.4, step)
			repeat(20) { body.tick(0, 0, false, false, false) }
			assertNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z), "$block")
			val rescue = WalkRescue()
			assertTrue(rescue.toKnownCell(world.cells, body.x, body.y, body.z, DROP), "$block step $step")
			val ticks = drive(rescue, world, body)
			assertTrue(ticks <= 30, "$block step $step: $ticks ticks")
			assertNotNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z), "$block step $step at ${body.x} ${body.y} ${body.z}")
		}
		assertFalse(WalkRescue().toKnownCell(BlockWorld().with(Blocks.OAK_FENCE, 0, 100, 0).cells, 0.5, 101.5, 0.5, DROP))
	}

	@Test
	fun `to a known cell only on a line that is clear, held and harmless`() {
		val fence = Blocks.OAK_FENCE
		fun island(gap: Block?): BlockWorld {
			// A fence on a block of its own, the floor begins one block further on all sides.
			val world = BlockWorld().box(-6, 99, -6, 6, 99, 6, Blocks.STONE.defaultBlockState()).with(fence, 0, 100, 0)
			for (x in -1..1) for (z in -1..1) if (x != 0 || z != 0) world.with(gap ?: Blocks.AIR, x, 99, z)
			return world
		}
		assertFalse(WalkRescue().toKnownCell(island(Blocks.LAVA).cells, 0.5, 101.5, 0.5, DROP), "lava")
		assertFalse(WalkRescue().toKnownCell(island(null).cells, 0.5, 101.5, 0.5, DROP), "void")
		assertFalse(WalkRescue().toKnownCell(island(Blocks.MAGMA_BLOCK).cells, 0.5, 101.5, 0.5, DROP), "magma")
		// One side is open: that way, though it is no nearer.
		for (seed in 0L until 20) for (speed in listOf(0.1, 0.4)) {
			val world = island(Blocks.LAVA).with(Blocks.STONE, 1, 99, 0)
			val body = BlockBody(world, 0.5, 101.5, 0.5, speed).also { it.yaw = seed * 18f }
			val rescue = WalkRescue(random = Random(seed))
			assertTrue(rescue.toKnownCell(world.cells, body.x, body.y, body.z, DROP))
			drive(rescue, world, body) { assertFalse(body.hurt) }
			assertEquals(BlockPos.asLong(1, 100, 0), WalkCells.standingCell(world.cells, body.x, body.y, body.z), "Speed $speed, yaw ${body.yaw}")
		}
		// A drop within what does no harm is one too, a deeper one is not.
		val high = BlockWorld().box(-6, 97, -6, 6, 97, 6, Blocks.STONE.defaultBlockState()).box(0, 98, 0, 0, 99, 0, Blocks.STONE.defaultBlockState()).with(fence, 0, 100, 0)
		assertFalse(WalkRescue().toKnownCell(high.cells, 0.5, 101.5, 0.5, DROP))
		assertTrue(WalkRescue().toKnownCell(high.cells, 0.5, 101.5, 0.5, 4))
	}

	@Test
	fun `a cell the feet did not get to is not tried again`() {
		val world = BlockWorld().box(-6, 99, -6, 6, 99, 6, Blocks.STONE.defaultBlockState()).with(Blocks.OAK_FENCE, 0, 100, 0)
		val rescue = WalkRescue()
		val cells = HashSet<Pair<Int, Int>>()
		var tries = 0
		while (rescue.toKnownCell(world.cells, 0.5, 101.5, 0.5, DROP)) {
			// Something nobody sees holds the feet.
			rescue.run(world, 0.5, 101.5, 0.5) { cells += rescue.forward to rescue.left }
			assertTrue(++tries < 60)
		}
		assertTrue(tries > 7 && cells.size > 6, "$tries tries, keys $cells")
		rescue.reset()
		assertTrue(rescue.toKnownCell(world.cells, 0.5, 101.5, 0.5, DROP))
	}

	@Test
	fun `a cell harm holds the feet back from is not tried again either`() {
		// From the fence to the only cell: the keys go eleven degrees off that way, into the lava the shoulder nearly touches.
		val world = BlockWorld().with(Blocks.OAK_FENCE, 0, 100, 0).with(Blocks.STONE, 1, 100, 0).box(0, 101, 1, 2, 101, 1, Blocks.LAVA.defaultBlockState())
		val body = WalkSteering.Body().also {
			it.x = 0.5
			it.y = 101.5
			it.z = 0.69
			it.yaw = EAST + 11.0f
			it.onGround = true
			it.physics = WalkPhysics(speed = 0.4)
		}
		val rescue = WalkRescue()
		assertTrue(rescue.toKnownCell(world.cells, body.x, body.y, body.z, DROP))
		assertTrue((1..40).first { !rescue.tick(world.cells, body) } < 5, "nothing holds the feet")
		assertFalse(rescue.toKnownCell(world.cells, body.x, body.y, body.z, DROP))
	}

	@Test
	fun `from a ledge beside the way back onto the way`() {
		val world = BlockWorld().box(-2, 99, 0, 12, 99, 0, Blocks.STONE.defaultBlockState()).with(Blocks.STONE, 4, 100, 1)
		val cells = LongArray(8) { BlockPos.asLong(it, 100, 0) }
		val path = WalkPath.smooth(world.cells, WalkPath.Raw(cells, ByteArray(8), 0.0, 1.2))
		for (speed in listOf(0.1, 0.4)) for (seed in 0L until 5) {
			val body = BlockBody(world, 4.6, 101.0, 1.5, speed, 1.2).also { it.yaw = EAST }
			val rescue = WalkRescue(random = Random(seed))
			val ledge = assertNotNull(WalkCells.standingCell(world.cells, body.x, body.y, body.z))
			assertTrue(rescue.toWay(world.cells, path, 4.0, ledge, body.x, body.y, body.z, DROP))
			val ticks = drive(rescue, world, body)
			assertTrue(ticks < 30, "Speed $speed: $ticks ticks")
			assertEquals(100.0, body.y)
			assertEquals(BlockPos.asLong(4, 100, 0), WalkCells.standingCell(world.cells, body.x, body.y, body.z))
		}
		assertFalse(WalkRescue().toWay(world.cells, path, 0.0, cells[0], 0.5, 100.0, 0.5, DROP), "it stands there")
		assertFalse(WalkRescue().toWay(world.cells, path, 4.0, 0L, 4.5, 97.0, 1.5, DROP), "too high")
	}

	@Test
	fun `backing off holds at an edge`() {
		// Over nothing, and where it goes only two blocks down: no way leads up again from there.
		for (behind in listOf(0.4, 0.8, 1.2, 1.5, 1.7, 2.5)) for (speed in listOf(0.1, 0.2, 0.4, 0.5)) for (step in listOf(0.6, 1.2)) for (seed in 0L until 10) {
			val world = BlockWorld().box(0, 99, -5, 12, 99, 5, Blocks.STONE.defaultBlockState())
			if (seed % 2 == 1L) world.box(-5, 97, -5, -1, 97, 5, Blocks.STONE.defaultBlockState())
			val body = BlockBody(world, behind, 100.0, 0.5, speed, step).also { it.yaw = EAST }
			val rescue = WalkRescue(random = Random(seed))
			rescue.stall(world, x = body.x)
			drive(rescue, world, body)
			// The walker holds the edge until the feet stand, then lets go.
			repeat(12) { body.tick(0, 0, false, false, true) }
			repeat(20) { body.tick(0, 0, false, false, false) }
			assertEquals(100.0, body.y, "edge $behind behind at speed $speed, step $step")
		}
	}

	@Test
	fun `feet that hang over an edge do not slide off it while they still think`() {
		val world = BlockWorld().box(-5, 99, -5, 0, 99, 5, Blocks.STONE.defaultBlockState()).box(1, 97, -5, 5, 97, 5, Blocks.STONE.defaultBlockState())
		for (speed in listOf(0.1, 0.4)) for (slide in listOf(0.005, 0.01, 0.017)) for (seed in 0L until 10) {
			val body = BlockBody(world, 1.28, 100.0, 0.5, speed, 1.2).also { it.yaw = EAST }
			body.tick(0, 0, false, false, true)
			body.vx = slide
			val rescue = WalkRescue(random = Random(seed))
			assertEquals(Step.BACK_OFF, rescue.stall(world, x = body.x))
			drive(rescue, world, body) { assertEquals(100.0, body.y, 1.0E-6, "speed $speed, slide $slide") }
			assertTrue(body.x < 1.0, "back to ${body.x} at speed $speed, slide $slide")
		}
	}

	@Test
	fun `every step moves the body its way, about a block at every speed`() {
		for (speed in listOf(0.1, 0.2, 0.4, 0.5)) for (seed in 0L until 10) {
			val body = BlockBody(floor, 0.5, 100.0, 0.5, speed).also { it.yaw = EAST + 20f }
			val rescue = WalkRescue(random = Random(seed))
			rescue.stall()
			drive(rescue, floor, body)
			repeat(10) { body.tick(0, 0, false, false, false) }
			assertTrue(body.x in -0.8..0.0, "back to ${body.x} at $speed")
			body.x = 0.5
			body.z = 0.5
			rescue.stall(tick = 60)
			drive(rescue, floor, body)
			repeat(10) { body.tick(0, 0, false, false, false) }
			assertTrue(hypot(body.x - 0.5, body.z - 0.5) in 0.5..1.3 && abs(body.z - 0.5) > 0.3 && body.x < 0.5, "aside to ${body.x} ${body.z} at $speed")
		}
	}

	@Test
	fun `in the water a step back or aside keeps it at the surface`() {
		val water = Blocks.WATER.defaultBlockState()
		for (depth in 1..4) for (speed in listOf(0.1, 0.4)) for (seed in 0L until 6) {
			val pool = BlockWorld().box(-8, 90, -8, 8, 99, 8, Blocks.STONE.defaultBlockState()).box(-4, 100 - depth, -4, 4, 99, 4, water)
			val body = BlockBody(pool, 0.5, if (depth == 1) 99.0 else 99.4, 0.5, speed).also { it.yaw = EAST }
			val rescue = WalkRescue(random = Random(seed))
			for (step in listOf(Step.BACK_OFF, Step.STEP_ASIDE)) {
				val x = body.x
				val z = body.z
				assertEquals(step, rescue.stall(pool, tick = 1, x = body.x, y = body.y, z = body.z), "$depth deep")
				val input = WalkSteering.Body()
				while (rescue.tick(pool.cells, input.also { read(body, it) }, afloat = true)) {
					assertFalse(rescue.sneak || rescue.jump)
					// The traveler's own key keeps it up.
					body.tick(rescue.forward, rescue.left, body.waterHeight > 0.4, false, false)
				}
				repeat(8) { body.tick(0, 0, body.waterHeight > 0.4, false, false) }
				val far = hypot(body.x - x, body.z - z)
				assertTrue(far in 0.3..1.5 && body.y > 98.9, "$step to ${body.x} ${body.y} ${body.z}, $depth deep at $speed")
			}
		}
		// Not towards the lava behind it.
		val pool = BlockWorld().box(-8, 90, -8, 8, 99, 8, Blocks.STONE.defaultBlockState()).box(0, 97, -4, 4, 99, 4, water).box(-1, 99, -4, -1, 99, 4, Blocks.LAVA.defaultBlockState())
		val rescue = WalkRescue(random = Random(1))
		assertNotEquals(Step.BACK_OFF, rescue.stall(pool, x = 0.5, y = 99.4, z = 0.5))
	}

	/** Runs the step under way on [body]: the ticks it took. */
	private fun drive(rescue: WalkRescue, world: BlockWorld, body: BlockBody, each: () -> Unit = {}): Int {
		val autostep = body.stepHeight
		var ticks = 0
		var sinceSneak = 99
		val input = WalkSteering.Body()
		while (rescue.tick(world.cells, input.also { read(body, it) })) {
			// The Autostep talisman is off for a few ticks around a sneak, and only after the server saw it.
			body.stepHeight = if (sinceSneak in 1..4 || rescue.sneak && sinceSneak <= 4) 0.6 else autostep
			body.tick(rescue.forward, rescue.left, rescue.jump, false, rescue.sneak)
			each()
			sinceSneak = if (rescue.sneak) 1 else sinceSneak + 1
			ticks++
		}
		return ticks
	}

	private fun read(body: BlockBody, input: WalkSteering.Body) {
		input.x = body.x
		input.y = body.y
		input.z = body.z
		input.vx = body.vx
		input.vy = body.vy
		input.vz = body.vz
		input.onGround = body.onGround
		input.friction = body.friction
		input.stepHeight = body.stepHeight
		input.yaw = body.yaw
		input.physics = WalkPhysics(speed = body.speed, stepHeight = body.stepHeight)
	}

	private fun path(vararg cells: Pair<Int, Int>): WalkPath =
		WalkPath.smooth(floor.cells, WalkPath.Raw(cells.map { BlockPos.asLong(it.first, 100, it.second) }.toLongArray(), ByteArray(cells.size) { WalkCells.WALK.toByte() }, 0.0, 0.6))

	private companion object {
		const val EAST = -90.0f
		const val DROP = 3
	}
}
