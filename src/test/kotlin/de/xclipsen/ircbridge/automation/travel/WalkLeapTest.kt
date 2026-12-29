package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkLeap.Leap
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.VineBlock
import java.lang.reflect.Modifier
import java.util.Random
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Leaps for the plan ([WalkLeap]) and the keys over them ([LeapDrive]), driven by a [BlockBody] on the game's own shapes. */
class WalkLeapTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val lava = Blocks.LAVA.defaultBlockState()

	private fun physics(speed: Double = 0.4, boost: Int = 0, step: Double = 1.2) =
		WalkPhysics(stepHeight = step, safeFallDistance = 3.0 + boost, jumpStrength = 0.42 + 0.1 * boost, speed = speed)

	/** Ground at [FLOOR] west of x 1 and from x [gap] + 1 on, [deep] blocks lower between them, a stair out of the gap at its south end. */
	private fun gap(gap: Int, deep: Int = 3, wayOut: Boolean = true): BlockWorld {
		val world = BlockWorld().box(-12, FLOOR - 1, -4, 0, FLOOR - 1, 9, stone).box(gap + 1, FLOOR - 1, -4, gap + 12, FLOOR - 1, 9, stone)
			.box(1, FLOOR - 1 - deep, -4, gap, FLOOR - 1 - deep, 9, stone)
		// The walls of the gap.
		world.box(0, FLOOR - deep, -4, 0, FLOOR - 2, 9, stone).box(gap + 1, FLOOR - deep, -4, gap + 1, FLOOR - 2, 9, stone)
		if (wayOut) for (up in 1 until deep) world.box(1, FLOOR - 1 - deep, 9 - deep + up, 1, FLOOR - 1 - deep + up, 9 - deep + up, stone)
		return world
	}

	/** A ledge [high] blocks over the ground east of x 0. */
	private fun ledge(high: Int): BlockWorld =
		BlockWorld().box(-12, FLOOR - 1, -5, 12, FLOOR - 1, 5, stone).box(1, FLOOR, -5, 12, FLOOR + high - 1, 5, stone)

	private fun cell(x: Int, y: Int = FLOOR, z: Int = 0): Long = BlockPos.asLong(x, y, z)

	/** The leaps off the cell at x 0 towards the east, or another [direction], that are taken, by where they lead. */
	private fun leaps(world: BlockWorld, physics: WalkPhysics, direction: Int = EAST): Map<Long, Leap> {
		val leap = WalkLeap(world.cells, physics)
		val found = LinkedHashMap<Long, Leap>()
		leap.over(0, FLOOR, 0, direction) { it, _ -> if (leap.flies(it)) found[it.to] = it }
		return found
	}

	private fun plan(world: BlockWorld, from: Long, to: Long, physics: WalkPhysics, leaps: Boolean = true): WalkPath.Raw? {
		val search = WalkSearch(world.cells, from, goal = to, maxNodes = 50_000, maxBlocks = 5_000.0, physics = physics, leaps = if (leaps) WalkLeap(world.cells, physics) else null)
		while (search.run(1_000) == WalkSearch.Status.RUNNING) Unit
		return if (search.run(1) == WalkSearch.Status.FOUND) search.pathTo(to) else null
	}

	private fun leapsOf(raw: WalkPath.Raw): Int = raw.kinds.count { it.toInt() == WalkLeap.LEAP }

	/** Where the body stands after the leap from up to [beside] the middle of its first cell, null when it does not arrive within [ticks]. */
	private fun drive(
		world: BlockWorld, leap: Leap, physics: WalkPhysics, boost: Int, seed: Long, beside: Double = 0.2, ticks: Int = 200, begins: DoubleArray? = null,
		aside: Float? = null, each: (BlockBody) -> Unit = {},
	): BlockBody? {
		val random = Random(seed)
		fun off() = (random.nextDouble() - 0.5) * 2.0 * beside
		// Not into the wall of a ledge.
		val start = BlockPos.getX(leap.from) + 0.5
		val x = (start + off()).let { if (Transmission.noCollision(world.cells, it, FLOOR.toDouble(), 0.5)) it else start }
		val z = 0.5 + off()
		val body = BlockBody(world, begins?.get(0) ?: x, begins?.get(1) ?: FLOOR.toDouble(), begins?.get(2) ?: z, physics.speed, physics.stepHeight, jumpBoost = boost)
		val drive = LeapDrive(world.cells, leap, physics, random)
		body.yaw = if (aside == null) random.nextFloat() * 360.0f else EtherwarpRays.yawOf(leap.toX - body.x, leap.toZ - body.z) + aside
		val turns = 0.25f + random.nextFloat() * 0.3f
		var sneaked = -AUTOSTEP_BACK
		repeat(ticks) { tick ->
			drive.stepHeight = body.stepHeight
			drive.isBlocked = body.pushes && !body.grazes
			drive.press(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.yaw, body.onGround, body.friction)
			// The camera turns while the frames go by, before the body moves in the next tick.
			body.yaw += (Mth.wrapDegrees(drive.yaw - body.yaw) * turns).coerceIn(-24.0f, 24.0f)
			if (drive.isDone) return body
			if (drive.hasFailed) return null
			// Sneaking, the talisman is off, and the server gives its step back a few ticks later.
			if (drive.sneak) sneaked = tick
			body.stepHeight = if (tick - sneaked < AUTOSTEP_BACK) WalkPhysics.VANILLA_STEP_HEIGHT else physics.stepHeight
			body.tick(drive.forward, drive.left, drive.jump, drive.sprint, drive.sneak)
			each(body)
		}
		return null
	}

	@Test
	fun `the live jump height decides how high a ledge may be`() {
		// Vanilla jumps 1.25 blocks high, Jump Boost IV four and a bit; a rise of one is the walk's own.
		for ((boost, most) in listOf(0 to 1, 1 to 1, 2 to 2, 4 to 4)) for (high in 2..5) {
			val found = leaps(ledge(high), physics(boost = boost))[cell(1, FLOOR + high)]
			if (high <= most) assertNotNull(found, "boost $boost up $high") else assertNull(found, "boost $boost up $high")
		}
	}

	@Test
	fun `speed and run-up decide how wide a gap may be`() {
		fun widest(speed: Double, boost: Int): Int = (2..16).last { leaps(gap(it), physics(speed, boost))[cell(it + 1)] != null }
		assertEquals(listOf(3, 5, 6), listOf(0.1, 0.25, 0.4).map { widest(it, 0) })
		assertEquals(listOf(5, 8, 10), listOf(0.1, 0.25, 0.4).map { widest(it, 4) })
		// Without room for the run-up the same gap is too wide.
		val short = gap(3).box(-12, FLOOR, -4, -1, FLOOR + 3, 9, stone)
		assertNull(leaps(short, physics(0.1))[cell(4)])
	}

	@Test
	fun `no leap where a miss would do harm or end in a pit`() {
		val physics = physics()
		assertNotNull(leaps(gap(5), physics)[cell(6)])
		assertNull(leaps(gap(5).box(1, FLOOR - 4, -4, 5, FLOOR - 4, 9, lava), physics)[cell(6)], "over lava")
		assertNull(leaps(gap(5).box(2, FLOOR - 4, 1, 2, FLOOR - 4, 1, lava), physics)[cell(6)], "lava beside the line")
		assertNull(leaps(gap(5, deep = 30), physics)[cell(6)], "over a deep hole")
		assertNull(leaps(gap(5).box(1, FLOOR - 4, -4, 5, FLOOR - 4, 9, Blocks.AIR.defaultBlockState()), physics)[cell(6)], "over the void")
		assertNull(leaps(gap(5, wayOut = false), physics)[cell(6)], "no way out of the gap")
	}

	@Test
	fun `no leap comes down so deep that it hurts`() {
		// Ground [deep] blocks lower from the edge on.
		fun lands(deep: Int, physics: WalkPhysics): Boolean {
			val world = BlockWorld().box(-12, FLOOR - 1, -4, 0, FLOOR - 1, 9, stone).box(0, FLOOR - 1 - deep, -4, 14, FLOOR - 1 - deep, 9, stone)
			return (2..8).any { leaps(world, physics)[cell(it, FLOOR - deep)] != null }
		}
		// From the top of a jump, 1.25 up, vanilla's body falls just under four blocks without damage.
		assertTrue(lands(2, physics()))
		assertTrue(!lands(3, physics()), "three blocks and the jump")
		assertTrue(lands(3, physics(boost = 4)), "with Jump Boost")
		assertTrue(lands(3, WalkPhysics(stepHeight = 1.2, speed = 0.4, fallDamageMultiplier = 0.0)), "without fall damage")
	}

	@Test
	fun `no leap through a wall or under a low ceiling`() {
		assertNull(leaps(gap(5).box(3, FLOOR, -4, 3, FLOOR + 6, 9, stone), physics())[cell(6)])
		assertNull(leaps(ledge(3).box(0, FLOOR + 4, 0, 0, FLOOR + 4, 0, stone), physics(boost = 4))[cell(1, FLOOR + 3)])
	}

	@Test
	fun `no leap into vines, where the body would hang`() {
		// Hub, a tree at -227,94,85: it held on to them for ten seconds.
		val vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true)
		val physics = physics(boost = 4)
		assertNotNull(leaps(ledge(4), physics)[cell(1, FLOOR + 4)])
		assertNull(leaps(ledge(4).box(0, FLOOR, 0, 0, FLOOR + 3, 0, vine), physics)[cell(1, FLOOR + 4)], "vines up the ledge")
		assertNull(leaps(gap(5).box(3, FLOOR, -4, 3, FLOOR + 6, 9, vine), physics)[cell(6)], "vines over the gap")
	}

	@Test
	fun `no leap that comes down with a wall between it and its cell`() {
		// Two floors touch at a corner of a wall: the body slides down it onto the first one, a block short of the other.
		val southEast = (0 until 8).first { WalkCells.DIRECTIONS_X[it] == 1 && WalkCells.DIRECTIONS_Z[it] == 1 }
		fun corner(wall: Boolean): BlockWorld {
			val world = BlockWorld().box(-8, FLOOR - 1, -8, 0, FLOOR - 1, 0, stone).box(-8, FLOOR - 2, -8, 12, FLOOR - 2, 12, stone)
				.box(3, FLOOR - 1, 3, 3, FLOOR - 1, 3, stone).box(4, FLOOR - 1, 4, 10, FLOOR - 1, 10, stone)
			return if (wall) world.box(4, FLOOR, 3, 4, FLOOR + 4, 3, stone).box(3, FLOOR, 4, 3, FLOOR + 4, 4, stone) else world
		}
		assertNotNull(leaps(corner(wall = false), physics(), southEast)[cell(4, z = 4)])
		assertNull(leaps(corner(wall = true), physics(), southEast)[cell(4, z = 4)])
	}

	@Test
	fun `no leap up a ledge from under it`() {
		// Wizard Tower, 47,97,95 to 48,101,94: only from under the floating ledge and beyond it, back onto it with S.
		val physics = physics(boost = 4)
		var up = 0
		for (near in 1..3) {
			val world = BlockWorld().box(-12, FLOOR - 1, -12, 12, FLOOR - 1, 12, stone).box(near, FLOOR + 3, near, near + 1, FLOOR + 3, near + 1, stone)
			val under = near - 0.25..near + 2.25
			for (direction in 0 until 8) for (leap in leaps(world, physics, direction).values) {
				if (BlockPos.getY(leap.to) == FLOOR) continue
				up++
				for (seed in 1L..5L) assertNotNull(drive(world, leap, physics, 4, seed) { body ->
					if (body.y < FLOOR + 3) assertTrue(body.x !in under || body.z !in under, "under it at ${body.x} ${body.y} ${body.z}")
				}, "${Traveler.short(leap.to)} seed $seed")
			}
		}
		assertTrue(up > 0)
	}

	@Test
	fun `where a leap failed its neighbours are not tried either, until nothing else leads on`() {
		val physics = physics()
		val world = gap(5)
		val missed = MissedLeaps()
		fun taken(z: Int): Boolean {
			var found = false
			WalkLeap(world.cells, physics, missed.copy()).over(0, FLOOR, z, EAST) { it, _ -> if (it.to == cell(6, z = z)) found = true }
			return found
		}
		assertTrue(taken(0) && taken(2))
		var failed: Leap? = null
		WalkLeap(world.cells, physics).over(0, FLOOR, 0, EAST) { it, _ -> if (it.to == cell(6)) failed = it }
		missed.add(assertNotNull(failed).from, cell(6))
		assertTrue(!taken(0) && !taken(2) && !taken(-3) && taken(4))
		assertTrue(missed.giveIn())
		assertTrue(!taken(0) && taken(2))
		assertTrue(!missed.giveIn())
	}

	@Test
	fun `no leap to a floor under the one the feet are on`() {
		// Two storeys, the upper one with a hole two blocks beside: the leap there would come down on the upper floor.
		val world = BlockWorld().box(-12, FLOOR - 1, -6, 12, FLOOR - 1, 6, stone).box(-12, FLOOR - 4, -6, 12, FLOOR - 4, 6, stone)
		for (z in 1..2) world.set(1, FLOOR - 1, z, Blocks.AIR.defaultBlockState())
		assertTrue(leaps(world, physics(boost = 4)).keys.none { BlockPos.getY(it) < FLOOR }, "a leap through the floor")
	}

	@Test
	fun `a way leaps only where that is quicker, and never over a step`() {
		val physics = physics(boost = 4)
		// Round the wall of the ledge there is no way, so up it goes.
		val up = assertNotNull(plan(ledge(3), cell(-6), cell(6, FLOOR + 3), physics))
		assertEquals(1, leapsOf(up))
		assertNull(plan(ledge(3), cell(-6), cell(6, FLOOR + 3), physics, leaps = false))
		// A step the talisman takes stays a step.
		assertEquals(0, leapsOf(assertNotNull(plan(ledge(1), cell(-6), cell(6, FLOOR + 1), physics))))
		// Flat ground is run.
		assertEquals(0, leapsOf(assertNotNull(plan(BlockWorld().box(-12, FLOOR - 1, -4, 12, FLOOR - 1, 4, stone), cell(-10), cell(10), physics))))
		// One block of a gap less than a run through it: not worth a hop.
		assertEquals(0, leapsOf(assertNotNull(plan(gap(2, deep = 1), cell(-6), cell(8), physics))))
	}

	@Test
	fun `over a gap the feet may not come back, from a ledge they do`() {
		fun survey(world: BlockWorld, physics: WalkPhysics) = WalkSearch(world.cells, cell(-5), maxBlocks = 60.0, physics = physics, leaps = WalkLeap(world.cells, physics)).also { while (it.run(1_000) == WalkSearch.Status.RUNNING) Unit }
		// Boots: a miss into the gap does no harm.
		val soft = WalkPhysics(stepHeight = 1.2, safeFallDistance = 8.0, speed = 0.4)
		val level = survey(gap(3, deep = 5), soft)
		assertEquals(1, leapsOf(assertNotNull(level.pathTo(cell(8)))))
		assertFalse(level.leadsBack(cell(8)), "over there may be no room for the run-up")
		val lower = survey(gap(3, deep = 5).box(4, FLOOR - 2, -4, 15, FLOOR - 1, 9, Blocks.AIR.defaultBlockState()).box(4, FLOOR - 3, -4, 15, FLOOR - 3, 9, stone), soft)
		assertEquals(1, leapsOf(assertNotNull(lower.pathTo(cell(8, FLOOR - 2)))))
		assertFalse(lower.leadsBack(cell(8, FLOOR - 2)))
		val ledge = survey(ledge(2), physics(boost = 2))
		assertEquals(1, leapsOf(assertNotNull(ledge.pathTo(cell(5, FLOOR + 2)))))
		assertTrue(ledge.leadsBack(cell(5, FLOOR + 2)), "down again they only have to walk")
	}

	@Test
	fun `the search finds the leap again on its path`() {
		val physics = physics()
		val world = gap(6)
		val raw = assertNotNull(plan(world, cell(-8), cell(14), physics))
		assertEquals(1, leapsOf(raw))
		val at = raw.kinds.indexOfFirst { it.toInt() == WalkLeap.LEAP }
		val leap = assertNotNull(WalkLeap(world.cells, physics).planned(raw.cells[at - 1], raw.cells[at]))
		assertEquals(raw.cells[at], leap.to)
		assertNull(WalkLeap(world.cells, physics).planned(cell(-4), cell(-2)))
		// The blocks changed since: a wall over the gap, no floor under it any more.
		assertNull(WalkLeap(gap(6).box(3, FLOOR, -4, 3, FLOOR + 6, 9, stone).cells, physics).planned(leap.from, leap.to))
		assertNull(WalkLeap(gap(6).box(1, FLOOR - 4, -4, 6, FLOOR - 4, 9, Blocks.AIR.defaultBlockState()).cells, physics).planned(leap.from, leap.to))
	}

	@Test
	fun `every leap that is planned is flown, from any spot of its first cell`() {
		var flown = 0
		for (speed in listOf(0.1, 0.2, 0.4)) for (boost in listOf(0, 2, 4)) {
			val physics = physics(speed, boost)
			for (world in (2..11).map(::gap) + (2..4).map(::ledge)) for (leap in leaps(world, physics).values) for (seed in 1L..3L) {
				val body = assertNotNull(drive(world, leap, physics, boost, seed), "speed $speed boost $boost ${Traveler.short(leap.from)} > ${Traveler.short(leap.to)} seed $seed")
				assertTrue(kotlin.math.abs(body.y - BlockPos.getY(leap.to)) < 0.01, "lands at ${body.y}")
				flown++
			}
		}
		assertTrue(flown > 200, "$flown")
	}

	@Test
	fun `from beside the start it goes back there without a to and fro`() {
		// The slide of the walk before it may end half a block off, where no tick is good to jump.
		for (speed in listOf(0.1, 0.25, 0.4, 0.5)) {
			val physics = physics(speed, 4)
			for (world in listOf(gap(4), gap(6), ledge(2), ledge(4))) for (leap in leaps(world, physics).values) for (seed in 1L..10L) {
				assertNotNull(drive(world, leap, physics, 4, seed, beside = 0.5, ticks = 90), "speed $speed ${Traveler.short(leap.from)} > ${Traveler.short(leap.to)} seed $seed")
			}
		}
	}

	@Test
	fun `from a block beside the run-up it goes back down to the start, and at once gives up where no step leads there`() {
		for (speed in listOf(0.1, 0.25, 0.4, 0.5)) for (step in listOf(0.6, 1.2)) for (boost in listOf(0, 4)) {
			val physics = physics(speed, boost, step)
			val width = (2..16).last { leaps(gap(it), physics)[cell(it + 1)] != null }
			val leap = checkNotNull(leaps(gap(width), physics)[cell(width + 1)])
			for (high in 1..2) for (seed in 1L..5L) {
				// Too low a roof over the block to jump from there.
				val world = gap(width).box(-1, FLOOR, 2, 0, FLOOR + high - 1, 2, stone).box(-1, FLOOR + high + 2, 2, 1, FLOOR + high + 2, 2, stone)
				var ticks = 0
				val body = drive(world, leap, physics, boost, seed, begins = doubleArrayOf(0.5, FLOOR + high.toDouble(), 2.5)) { ticks++ }
				val called = "speed $speed step $step boost $boost gap $width high $high seed $seed: $ticks ticks"
				if (high == 1) assertNotNull(body, called) else assertNull(body, called)
				assertTrue(ticks < if (high == 1) 100 else 40, called)
			}
		}
	}

	@Test
	fun `the run-up to a leap goes through no campfire`() {
		// Critter Safari, -117,81,42 to -120,84,45: lower than a step, beside the start, and the feet came half a block beside the line.
		val fire = Blocks.CAMPFIRE.defaultBlockState()
		val southEast = (0 until 8).first { WalkCells.DIRECTIONS_X[it] == 1 && WalkCells.DIRECTIONS_Z[it] == 1 }
		for (speed in listOf(0.1, 0.2, 0.4, 0.5)) {
			val physics = physics(speed, 4)
			fun ledge() = BlockWorld().box(-12, FLOOR - 1, -12, 12, FLOOR - 1, 12, stone).box(3, FLOOR, 3, 12, FLOOR + 2, 12, stone)
			val leap = checkNotNull(leaps(ledge(), physics, southEast)[cell(3, FLOOR + 3, 3)])
			for ((fireX, fireZ) in listOf(-1 to 0, 0 to -1)) {
				val world = ledge().set(fireX, FLOOR, fireZ, fire)
				var joined = 0
				for (back in 0..30) for (beside in -4..4) {
					val x = 0.5 - back * 0.1 + beside * 0.08
					val z = 0.5 - back * 0.1 - beside * 0.08
					val body = BlockBody(world, x, FLOOR.toDouble(), z, physics.speed, physics.stepHeight, jumpBoost = 4)
					body.vx = physics.runSpeed * WalkFollower.NORMAL_FRICTION / sqrt(2.0)
					body.vz = body.vx
					body.yaw = leap.yaw
					val drive = LeapDrive(world.cells, leap, physics, Random(1))
					if (!drive.joins(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.yaw, true, body.friction)) continue
					joined++
					for (tick in 1..60) {
						drive.press(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.yaw, body.onGround, body.friction)
						if (drive.isDone || drive.hasFailed) break
						body.yaw += Mth.wrapDegrees(drive.yaw - body.yaw) * LeapFlight.TURNS
						body.tick(drive.forward, drive.left, drive.jump, drive.sprint, drive.sneak)
						assertFalse(body.hurt, "speed $speed fire at $fireX,$fireZ from $x,$z in tick $tick at ${body.x},${body.y},${body.z}")
					}
				}
				assertTrue(joined > 0, "speed $speed fire at $fireX,$fireZ: it still goes over into the leap where the run-up is free")
			}
		}
	}

	@Test
	fun `back to the start of a leap it goes through no campfire either`() {
		for (speed in listOf(0.1, 0.25, 0.4)) {
			val physics = physics(speed, 4)
			val width = (2..16).last { leaps(gap(it), physics)[cell(it + 1)] != null }
			val leap = checkNotNull(leaps(gap(width), physics)[cell(width + 1)])
			val x = BlockPos.getX(leap.from)
			// Too low a roof over the feet to jump from there.
			val world = gap(width).set(x, FLOOR, 1, Blocks.CAMPFIRE.defaultBlockState()).box(x - 1, FLOOR + 2, 2, 2, FLOOR + 2, 3, stone)
			for (seed in 1L..5L) {
				drive(world, leap, physics, 4, seed, begins = doubleArrayOf(x + 0.5, FLOOR.toDouble(), 2.6)) { assertFalse(it.hurt, "speed $speed seed $seed") }
			}
		}
	}

	@Test
	fun `on the last corner of a block over the start it goes down there and does not stand`() {
		for (speed in listOf(0.2, 0.4, 0.5)) {
			val physics = physics(speed, 4)
			val width = (2..16).last { leaps(gap(it), physics)[cell(it + 1)] != null }
			val leap = checkNotNull(leaps(gap(width), physics)[cell(width + 1)])
			val x = BlockPos.getX(leap.from)
			// The body hangs over the start by all but a hair, under a roof too low to jump.
			val world = gap(width).set(x + 1, FLOOR, 1, stone).box(x - 1, FLOOR + 3, 0, x + 1, FLOOR + 3, 1, stone)
			for (seed in 1L..5L) {
				assertNotNull(drive(world, leap, physics, 4, seed, ticks = 90, begins = doubleArrayOf(x + 0.8, FLOOR + 1.0, 0.8)), "speed $speed seed $seed")
			}
		}
	}

	@Test
	fun `from a corner of the start where no jump is good it steps to the middle first`() {
		// Magma Chamber in the Crimson Isle: up diagonally, with a step and higher blocks beside the way.
		val world = BlockWorld().box(-9, FLOOR - 1, -9, 9, FLOOR - 1, 9, stone).box(0, FLOOR, 1, 0, FLOOR, 1, stone).box(1, FLOOR, 1, 2, FLOOR + 2, 1, stone)
			.box(2, FLOOR, 0, 2, FLOOR + 1, 0, stone).box(3, FLOOR, 0, 3, FLOOR + 3, 1, stone).box(-1, FLOOR, 2, -1, FLOOR + 1, 2, stone)
			.box(0, FLOOR, 2, 0, FLOOR + 3, 2, stone).box(1, FLOOR, 2, 3, FLOOR + 4, 2, stone)
		val physics = physics(boost = 4)
		val leap = Leap(cell(0), cell(1, FLOOR + 3, 1), 0, 0.0)
		for (seed in 1L..20L) assertNotNull(drive(world, leap, physics, 4, seed, begins = doubleArrayOf(0.66, FLOOR.toDouble(), 0.61), aside = 5.0f), "seed $seed")
	}

	@Test
	fun `it jumps off while the camera still turns to the landing`() {
		for (speed in listOf(0.1, 0.2, 0.4, 0.5)) for (world in listOf(gap(4), ledge(2), ledge(4))) {
			val physics = physics(speed, 4)
			for (leap in leaps(world, physics).values) for (aside in listOf(-20.0f, 20.0f)) for (seed in 1L..5L) {
				var stood = 0
				val called = "speed $speed ${Traveler.short(leap.from)} > ${Traveler.short(leap.to)} aside $aside seed $seed"
				assertNotNull(drive(world, leap, physics, 4, seed, beside = 0.0, aside = aside) { if (it.onGround && kotlin.math.hypot(it.vx, it.vz) < 0.03) stood++ }, called)
				assertTrue(stood <= 2, "$called: $stood ticks")
			}
		}
	}

	@Test
	fun `a wall on the way up ends the sprint in the flight ahead as in the game`() {
		val world = ledge(4)
		val physics = physics(boost = 4)
		val leap = leaps(world, physics).getValue(cell(1, FLOOR + 4))
		val turn = { yaw: Float, body: BlockBody, inAir: Boolean -> yaw + Mth.wrapDegrees(leap.look(body.x, body.z, inAir, yaw) - yaw) * LeapFlight.TURNS }
		for (drift in listOf(-0.15, 0.15)) {
			val body = BlockBody(world, BlockPos.getX(leap.from) + 0.5, FLOOR.toDouble(), 0.5, physics.speed, physics.stepHeight, jumpBoost = 4)
			body.vz = drift
			body.yaw = leap.yaw
			val flight = LeapFlight(world.cells, physics)
			flight.begin(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.friction, body.yaw)
			assertTrue(flight.lands(leap, sprint = true), "drift $drift")
			val keys = AirKeys()
			body.yaw = turn(body.yaw, body, false)
			body.tick(1, 0, jump = true, sprint = true)
			var slowed = false
			while (!body.onGround) {
				slowed = slowed || !body.sprinting
				keys.towards(body.x, body.y, body.z, body.vx, body.vy, body.vz, physics.gravity, leap.toX, FLOOR + 4.0, leap.toZ, body.yaw)
				body.yaw = turn(body.yaw, body, true)
				body.tick(keys.forward, keys.left, sprint = true)
			}
			assertTrue(slowed, "drift $drift")
			assertEquals(kotlin.math.hypot(leap.toX - body.x, leap.toZ - body.z), flight.miss, 0.01, "drift $drift")
		}
	}

	@Test
	fun `pressed against a wall it jumps off without a sprint, in the flight ahead as in the game`() {
		// Spider's Den: up diagonally past a wall higher than the ledge.
		val world = BlockWorld().box(-5, FLOOR - 1, -5, 5, FLOOR - 1, 5, stone).box(1, FLOOR, 0, 1, FLOOR + 6, 0, stone).box(1, FLOOR, 1, 1, FLOOR + 3, 1, stone)
		val physics = physics(boost = 4)
		val leap = Leap(cell(0), cell(1, FLOOR + 4, 1), 0, 0.0)
		fun pressed(): BlockBody {
			val body = BlockBody(world, 0.69, FLOOR.toDouble(), 0.5, physics.speed, physics.stepHeight, jumpBoost = 4)
			body.tick()
			body.vx = 0.1
			body.tick()
			assertTrue(body.onGround && body.pushes && !body.grazes)
			return body
		}
		fun ahead(body: BlockBody, isBlocked: Boolean): Pair<Boolean, Double> {
			val flight = LeapFlight(world.cells, physics)
			flight.isBlocked = isBlocked
			flight.begin(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.friction, leap.look(body.x, body.z, false, 0.0f))
			return flight.lands(leap, sprint = true) to flight.miss
		}
		val body = pressed()
		body.yaw = leap.look(body.x, body.z, false, 0.0f)
		val flown = ahead(body, isBlocked = true)
		assertTrue(ahead(body, isBlocked = false) != flown)
		val keys = AirKeys()
		body.tick(1, 0, jump = true, sprint = true)
		assertTrue(!body.sprinting)
		while (!body.onGround) {
			keys.towards(body.x, body.y, body.z, body.vx, body.vy, body.vz, physics.gravity, leap.toX, FLOOR + 4.0, leap.toZ, body.yaw)
			body.yaw += Mth.wrapDegrees(leap.look(body.x, body.z, true, body.yaw) - body.yaw) * LeapFlight.TURNS
			body.tick(keys.forward, keys.left, sprint = true)
		}
		val landed = kotlin.math.abs(body.y - FLOOR - 4) < 0.1
		assertEquals(landed, flown.first)
		if (landed) assertEquals(kotlin.math.hypot(leap.toX - body.x, leap.toZ - body.z), flown.second, 0.01)
		// So the drive finds another way up.
		for (seed in 1L..20L) assertNotNull(drive(world, leap, physics, 4, seed, begins = doubleArrayOf(0.7, FLOOR.toDouble(), 0.5), aside = 10.0f), "seed $seed")
	}

	@Test
	fun `over the edge already it takes the jump that was good a tick ago`() {
		val physics = physics(boost = 4)
		var cases = 0
		for (wide in 8..10) {
			val world = gap(wide)
			val leap = leaps(world, physics)[cell(wide + 1)] ?: continue
			for (seed in 1L..20L) {
				// The same run twice: the second time the body has lost most of its speed right before the jump.
				var jumps = -1
				for (slowed in listOf(false, true)) {
					val body = BlockBody(world, BlockPos.getX(leap.from) + 0.5, FLOOR.toDouble(), 0.5, physics.speed, physics.stepHeight, jumpBoost = 4)
					val drive = LeapDrive(world.cells, leap, physics, Random(seed))
					body.yaw = leap.yaw + seed - 10.0f
					for (tick in 0 until 60) {
						if (slowed && tick == jumps) {
							if (WalkEdges.supported(world.cells, body.x, body.y, body.z)) break
							body.vx *= 0.1
							cases++
						}
						drive.press(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.yaw, body.onGround, body.friction)
						if (slowed && tick == jumps) assertTrue(drive.jump && !drive.sneak, "gap $wide seed $seed")
						if (drive.jump && !slowed) jumps = tick
						if (drive.jump) break
						body.yaw += Mth.wrapDegrees(drive.yaw - body.yaw) * 0.4f
						body.tick(drive.forward, drive.left, drive.jump, drive.sprint, drive.sneak)
					}
				}
			}
		}
		assertTrue(cases > 0)
	}

	@Test
	fun `a body that becomes another one moves on like it`() {
		val one = WalkMotion(gap(3).cells)
		val other = WalkMotion(gap(3).cells)
		// Every state it has, whatever comes to it later: only what is worked out anew in each move is its own.
		val states = WalkMotion::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) && it.name != "boxes" && it.name != "boxCount" }
		states.forEachIndexed { number, field ->
			field.isAccessible = true
			field.set(one, when (field.type) {
				Boolean::class.java -> !field.getBoolean(one)
				Int::class.java -> number + 1
				else -> number + 0.5
			})
		}
		other.become(one)
		for (field in states) assertEquals(field.get(one), field.get(other), field.name)
		assertTrue(states.size > 20)
	}

	private companion object {
		const val FLOOR = 64
		const val AUTOSTEP_BACK = 5
		val EAST = (0 until 8).first { WalkCells.DIRECTIONS_X[it] == 1 && WalkCells.DIRECTIONS_Z[it] == 0 }
	}
}
