package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Planned drops as deep as the body takes them: where they are planned, what they cost, and that the feet land where the path goes on. */
class WalkDropTest {
	private val out = LongArray(1)

	/** Feather Falling X at this [speed]. */
	private fun boots(speed: Double = 0.4) = WalkPhysics(speed = speed, featherFalling = 10)

	/** A plateau west of x 1 at y 100 and ground [depth] lower east of it. */
	private fun cliff(depth: Int, far: Int = 40): WalkGrid =
		WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 99 - depth, -12, far, 99 - depth, 12)

	private fun east(grid: WalkGrid, physics: WalkPhysics = boots()): Int = WalkCells.move(grid, 0, 100, 0, 0, out, physics)

	private fun plan(grid: WalkGrid, from: Long, to: Long, physics: WalkPhysics = boots()): WalkSearch =
		WalkSearch(grid, from, to, physics = physics).also { it.runAll() }

	// ── The walk ────────────────────────────────────────────────────────

	@Test
	fun `at every speed the feet run off the edge and land where the path goes on`() {
		for (speed in SPEEDS) for (depth in listOf(3, 6, 12, 25, 53)) for (runUp in listOf(1, 4, 12)) {
			val path = WalkPath.smooth(cliff(depth), assertNotNull(plan(cliff(depth), cell(-runUp, 100, 0), cell(30, 100 - depth, 0), boots(speed)).partialPath()))
			assertEquals(depth, path.deepestDrop(1))
			val body = WalkBody(cliff(depth), 0.5 - runUp, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(cliff(depth), body, cell(30, 100 - depth, 0), planned = boots(speed)))
			val where = "speed $speed, $depth deep after $runUp blocks"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(depth.toDouble(), outcome.deepest, 0.01, where)
			assertEquals(0, outcome.sneaked, where)
		}
	}

	@Test
	fun `onto a small landing the run is held back, at every speed and height`() {
		// Three by three under the edge, twelve deeper around it: harmless, but not where the path goes on.
		for (speed in SPEEDS) for (depth in listOf(3, 6, 12, 25)) for (runUp in listOf(1, 4, 12)) {
			val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 87 - depth, -12, 40, 87 - depth, 12).box(1, 99 - depth, -1, 3, 99 - depth, 1)
			// The way on: a one wide ledge to the side.
			grid.box(2, 99 - depth, 2, 2, 99 - depth, 10)
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(grid, body, cell(2, 100 - depth, 9), planned = boots(speed)))
			val where = "speed $speed, $depth deep after $runUp blocks"
			assertEquals(depth.toDouble(), outcome.deepest, 0.6, where)
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
		}
	}

	@Test
	fun `a one wide ledge right under the edge is reached too`() {
		for (speed in SPEEDS) for (depth in listOf(1, 2, 4, 8)) {
			val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 80 - depth, -12, 40, 80 - depth, 12).box(1, 99 - depth, -9, 1, 99 - depth, 9)
			val body = WalkBody(grid, -7.5, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(grid, body, cell(1, 100 - depth, 8), planned = boots(speed)))
			val where = "speed $speed, $depth deep"
			assertEquals(depth.toDouble(), outcome.deepest, 0.6, where)
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
		}
	}

	@Test
	fun `down a hole in the floor the run does not carry on over it`() {
		// One and two wide, the floor goes on behind it, level or a step higher.
		for (speed in SPEEDS) for (width in 1..2) for (rise in 0..1) for (runUp in listOf(1, 4, 12)) {
			val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 99, -6, 30, 99 + rise, 6).carve(1, 90, 0, width, 101, 0)
			grid.box(-20, 90, -6, 30, 90, 6)
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(grid, body, cell(12, 91, 0), planned = boots(speed)))
			val where = "speed $speed, a hole $width wide, ground $rise higher behind it, after $runUp blocks"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(9.0, outcome.deepest, 0.01, where)
		}
	}

	@Test
	fun `a hole in front of a wall takes the feet from beside its middle too`() {
		// One block of floor behind the hole, then the wall, and on the left the wall is one nearer (Crystal Hollows at 503.7,78,288): the
		// run gets past the hole there and is not to push on against the wall.
		for (speed in listOf(0.3, 0.4, 0.5)) for (runUp in 2..6) for (off in -4..4) {
			val grid = WalkGrid(30).box(-20, 99, -6, 2, 99, 6).box(3, 99, -6, 3, 104, 6).box(2, 100, -6, 2, 104, -1).clear(1, 99, 0).box(-20, 92, -6, 6, 92, 6)
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5 + off * 0.12, speed)
			body.yaw = -90.0f
			body.vx = speed
			val outcome = assertNotNull(walk(grid, body, cell(-2, 93, 3), planned = boots(speed)))
			val where = "speed $speed, ${off * 0.12} beside after $runUp blocks"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(0, outcome.stalls, where)
		}
	}

	@Test
	fun `a shaft a little beside the feet lets them in`() {
		// The way goes down a step onto thin snow and there to the side between two walls (Glacite at -102.3,128,476.3): feet that
		// rest against the wall beside it are not to push on there.
		val snow = WarpBlockInfo(WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.PASSABLE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.125, 1.0), "snow")
		for (speed in listOf(0.3, 0.4, 0.5)) for (yaw in listOf(-150, -135, -120)) for (step in 1..14) {
			val z = 0.68 + step * 0.05
			val grid = WalkGrid(30).box(-6, 97, -12, 12, 97, 8).box(-6, 98, 1, 0, 99, 8).box(-6, 98, 0, 0, 98, 0).box(-6, 99, 0, 0, 99, 0, snow).box(-6, 98, -1, 1, 104, -1).box(1, 98, 1, 1, 104, 8)
			val body = WalkBody(grid, 0.7, 100.0, z, speed)
			body.yaw = yaw.toFloat()
			val outcome = assertNotNull(walk(grid, body, cell(8, 98, -8), planned = boots(speed), from = cell(0, 100, 1)))
			val where = "speed $speed, view $yaw from $z"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(0, outcome.stalls, where)
		}
	}

	@Test
	fun `feet against the wall behind a drop go sideways into it`() {
		// The floor goes on beside the drop as far as the wall right behind it, and that holds the feet exactly at the far edge of its
		// column (Farming Islands at 263.0,81,-477.7): not on against the wall, down beside the feet.
		for (speed in listOf(0.3, 0.4, 0.5)) for (yaw in listOf(-150, -135, -120)) for (step in 0..6) {
			val x = -0.25 + step * 0.05
			val grid = WalkGrid(50).box(-6, 99, 0, 6, 99, 6).box(1, 100, 0, 6, 100, 6).box(-1, 99, -1, -1, 99, -1).box(-6, 94, -1, -2, 104, -1).box(-6, 94, -8, 0, 104, -2).box(-20, 78, -20, 20, 78, 20)
			val body = WalkBody(grid, x, 100.0, -0.7, speed)
			body.yaw = yaw.toFloat()
			val outcome = assertNotNull(walk(grid, body, cell(12, 79, -12), planned = boots(speed), from = cell(0, 100, 0)))
			val where = "speed $speed, view $yaw from $x"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(0, outcome.stalls, where)
		}
	}

	@Test
	fun `a landing on a step beside the foot of the drop goes on down to the way`() {
		// Two down at the edge, a ledge half way behind it that a run lands on.
		for (speed in SPEEDS) for (runUp in listOf(1, 4, 12)) {
			val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 97, -6, 1, 97, 12).box(2, 98, -6, 3, 98, 12).box(4, 98, -6, 4, 102, 12)
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val outcome = assertNotNull(walk(grid, body, cell(1, 98, 11), planned = boots(speed)))
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, speed $speed after $runUp blocks")
		}
	}

	@Test
	fun `from rest beside the edge the keys take the feet into a narrow drop, not onto what lies beside it`() {
		// The way comes from the east and goes down at (0, 1) only; the feet came to rest one higher behind it, a ledge ten deep below them.
		for (speed in listOf(0.3, 0.4, 0.5)) for (z in listOf(0.6, 0.73, 0.8)) {
			val grid = WalkGrid(30).box(0, 98, -6, 20, 98, 0).box(-20, 99, -6, -1, 99, 0).box(-20, 69, -6, 20, 69, 20).box(-20, 89, 1, -1, 89, 20).box(1, 70, 1, 20, 104, 1)
			val body = WalkBody(grid, -0.82, 100.0, z, speed)
			body.yaw = 32.0f
			val outcome = assertNotNull(walk(grid, body, cell(6, 70, 8), planned = boots(speed), from = cell(8, 99, 0)))
			val where = "speed $speed from $z"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(30.0, outcome.deepest, 0.01, where)
		}
	}

	@Test
	fun `feet that crouched beside a narrow drop get off its edge again`() {
		// The same place, but the feet still slide away from the drop and the sneak key catches them: a slow first step alone gets nobody into it.
		for (speed in listOf(0.3, 0.4)) for (z in listOf(0.3, 0.5, 0.7)) {
			val grid = WalkGrid(30).box(0, 98, -6, 20, 98, 0).box(-20, 99, -6, -1, 99, 0).box(-20, 69, -6, 20, 69, 20).box(-20, 89, 1, -1, 89, 20).box(1, 70, 1, 20, 104, 1)
			val body = WalkBody(grid, -0.6, 100.0, z, speed)
			body.yaw = -90.0f
			body.vx = -0.2
			val outcome = assertNotNull(walk(grid, body, cell(6, 70, 8), planned = boots(speed), from = cell(8, 99, 0)))
			val where = "speed $speed from $z"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			assertEquals(0, outcome.stalls, where)
		}
	}

	@Test
	fun `feet that hold on to the edge of a landing in a chain of drops are on the way`() {
		// Ledges one wide, each twelve below the one before: the next drop begins right behind the landing.
		val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6)
		for (step in 1..4) grid.box(step, 99 - 12 * step, -6, step, 99 - 12 * step, 6)
		grid.box(5, 40, -6, 20, 40, 6)
		val path = WalkPath.smooth(grid, assertNotNull(plan(grid, cell(-6, 100, 0), cell(4, 52, 0)).partialPath()))
		assertEquals(4, path.drops)
		for (ledge in 1..4) for (over in listOf(-0.7, -0.3, 0.0, 0.3, 0.7)) {
			val x = ledge + 0.5 + over
			val y = 100.0 - 12 * ledge
			val follower = WalkFollower(grid, path, physics = boots())
			follower.update(-1.0, 100.0, 0.5, 0.5, 0.0, true, WalkFollower.NORMAL_FRICTION)
			for (at in 1..ledge) follower.update(at + 0.5, 100.0 - 12 * at + if (at == ledge) 2.0 else 0.0, 0.5, 0.1, 0.0, at < ledge, WalkFollower.NORMAL_FRICTION)
			assertTrue(follower.onWay(x, y, 0.5, y + 12.0), "ledge $ledge, $over from its middle")
		}
	}

	@Test
	fun `feet beside the foot of a drop and below it go on down the next one`() {
		val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 87, -6, 1, 87, 6).box(2, 75, -6, 20, 75, 6)
		val path = WalkPath.smooth(grid, assertNotNull(plan(grid, cell(-6, 100, 0), cell(12, 76, 0)).partialPath()))
		assertEquals(2, path.drops)
		for ((x, y) in listOf(2.4 to 95.0, 2.4 to 86.5, 1.9 to 84.0, 2.4 to 78.0)) {
			val follower = WalkFollower(grid, path, physics = boots())
			follower.update(0.4, 100.0, 0.5, 0.5, 0.0, true)
			val steer = follower.update(x, y, 0.5, 0.2, 0.0, false)
			assertEquals(76.0, path.pointFeet(steer.segment), "from $x,$y")
		}
	}

	@Test
	fun `a drop is aimed in front of a ledge half way down, not behind it and not between two of them`() {
		// From two blocks behind the edge on: right over the way, or on both sides of it.
		val worlds = mapOf(
			"over the way" to cliff(26).box(3, 87, -6, 4, 87, 6),
			"beside the way" to cliff(26).box(3, 87, -6, 12, 87, -1).box(3, 87, 1, 12, 87, 6),
		)
		for ((name, grid) in worlds) {
			val way = WalkPath.smooth(grid, assertNotNull(plan(grid, cell(-12, 100, 0), cell(20, 74, 0)).partialPath()))
			for (speed in listOf(0.2, 0.6, 1.0)) for (ground in listOf(true, false)) {
				val follower = WalkFollower(grid, way, physics = boots())
				val body = WalkSteering.Body().also { it.x = 0.4; it.y = if (ground) 100.0 else 99.9; it.z = 0.5; it.vx = speed; it.onGround = ground; it.physics = boots() }
				follower.update(0.2, 100.0, 0.5, speed, 0.0, true)
				follower.update(body.x, body.y, body.z, speed, 0.0, ground)
				val aim = DoubleArray(3)
				val where = "a ledge $name at $speed, on the ground: $ground"
				assertTrue(follower.landing(body, aim), where)
				assertEquals(74.0, aim[1], 0.01, where)
				assertTrue(aim[0] in 1.3..2.0, "aims at x ${aim[0]}, $where")
			}
			for (speed in SPEEDS) for (runUp in listOf(1, 4, 12)) {
				val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5, speed)
				body.yaw = -90.0f
				val outcome = assertNotNull(walk(grid, body, cell(20, 74, 0), planned = boots(speed)))
				val where = "a ledge $name, speed $speed after $runUp blocks"
				assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
				assertEquals(26.0, outcome.deepest, 0.01, where)
			}
		}
	}

	@Test
	fun `a body that would come down on a ledge half way and slide off it onto the way falls beside the way`() {
		val grid = cliff(26).box(2, 87, -6, 4, 87, -1, WalkGrid.ICE)
		val way = WalkPath.smooth(grid, assertNotNull(plan(grid, cell(-12, 100, 0), cell(12, 74, 0)).partialPath()))
		fun falls(z: Double, vz: Double): WalkEdges.Rest {
			val body = WalkMotion(grid).apply {
				place(3.5, 96.0, z)
				vx = 0.2
				this.vz = vz
				onGround = false
			}
			val follower = WalkFollower(grid, way, physics = boots())
			follower.update(0.2, 100.0, 0.5, 0.4, 0.0, true)
			follower.update(3.5, 96.0, z, 0.2, vz, false)
			return WalkEdges.slide(grid, body, 100.0, follower)
		}
		assertEquals(WalkEdges.Rest.LANDS, falls(0.5, 0.0))
		assertEquals(WalkEdges.Rest.FALLS, falls(0.5, -0.1))
	}

	@Test
	fun `keys that turn after the way in the air leave a ledge under it alone`() {
		// The shaft of Glacite at -12,146,239: a small step at its edge, at the foot the way turns under an icy ledge half way down.
		for (speed in SPEEDS) for (runUp in listOf(1, 4, 12)) for (end in 2..4) for (from in listOf(-1, 1)) {
			val grid = cliff(26).box(1, 98, -6, 1, 98, 6).box(1, 73, -12, 1, 73, 12).box(2, 87, -6, end, 87, -1, WalkGrid.ICE)
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5 + from * minOf(runUp, 5), speed)
			body.yaw = -90.0f
			var ledge = false
			val outcome = assertNotNull(walk(grid, body, cell(8, 74, -5), planned = boots(speed)) { _, _ -> ledge = ledge || body.onGround && body.y == 88.0 })
			val where = "speed $speed after $runUp blocks from $from, ledge up to $end"
			assertTrue(outcome.arrived, "stuck at ${outcome.at}, $where")
			// Some ways go down in two drops, over the ledge.
			val planned = outcome.path.waypoints.indices.any { outcome.path.pointFeet(it) == 88.0 }
			assertTrue(planned || !ledge, "on the ledge, $where")
		}
	}

	@Test
	fun `over the last steps before a drop the run does not stop`() {
		// Two steps down, and behind them a shaft one wide; at its foot the way goes on straight ahead.
		val grid = WalkGrid(30).box(-20, 77, -12, 20, 77, 12).box(-20, 99, -6, 0, 99, 6).box(1, 98, -6, 1, 98, 6).box(2, 97, -6, 2, 97, 6)
		grid.box(3, 90, -6, 3, 104, -1).box(3, 90, 1, 3, 104, 6).box(4, 90, -6, 4, 104, 6)
		for (runUp in listOf(5, 12)) {
			val body = WalkBody(grid, 0.5 - runUp, 100.0, 0.5, 0.4)
			body.yaw = -90.0f
			var ran = false
			var stood = 0
			val outcome = assertNotNull(walk(grid, body, cell(12, 78, 0), planned = boots(0.4)) { _, _ ->
				val pace = hypot(body.vx, body.vz)
				if (pace > 0.12) ran = true
				if (ran && body.y > 97.0 && pace < 0.06) stood++
			})
			assertTrue(outcome.arrived, "after $runUp blocks: $outcome")
			assertTrue(stood <= 2, "after $runUp blocks it stands $stood ticks before the drop")
		}
	}

	// ── The plan ────────────────────────────────────────────────────────

	@Test
	fun `no deep drop beside anything a miss would hurt in`() {
		assertEquals(WalkCells.DROP, east(cliff(8)))
		val harms = mapOf("lava" to WalkGrid.LAVA, "cactus" to harm("cactus"), "fire" to harm("fire"), "web" to harm("cobweb"))
		for ((name, block) in harms) for ((x, z) in listOf(1 to 1, 2 to 0, 3 to -1)) {
			assertEquals(WalkCells.NONE, east(cliff(8).set(x, 92, z, block)), "$name on the ground at $x,$z")
			assertEquals(WalkCells.NONE, east(cliff(8).set(x, 96, z, block)), "$name on the way down at $x,$z")
			assertEquals(WalkCells.DROP, east(cliff(2).set(x, 98, z, block)).let { if (x == 1) WalkCells.DROP else it }, "$name beside a short drop at $x,$z")
		}
		// Out of reach, or behind a wall as high as the feet.
		assertEquals(WalkCells.DROP, east(cliff(8).set(5, 92, 0, WalkGrid.LAVA)))
		assertEquals(WalkCells.DROP, east(cliff(8).set(3, 92, 0, WalkGrid.LAVA).box(2, 92, -6, 2, 100, 6)))
		// The void, and a hole deeper than the body falls.
		assertEquals(WalkCells.NONE, east(cliff(8).carve(3, 91, -12, 40, 91, 12)))
		assertEquals(WalkCells.NONE, east(cliff(4).carve(3, 95, -12, 40, 95, 12).box(3, 40, -12, 40, 40, 12)))
		// Not through water, nor onto what holds the feet only at the side of the cell.
		assertEquals(WalkCells.NONE, east(cliff(8).set(1, 95, 0, WalkGrid.WATER)))
		val plate = WarpBlockInfo(WalkGrid.STONE.flags, WalkGrid.STONE.aotv, doubleArrayOf(0.0, 0.0, 0.0, 0.1875, 1.0, 1.0), "open trapdoor")
		for (depth in listOf(2, 8)) assertEquals(WalkCells.NONE, east(cliff(depth + 1).set(1, 99 - depth, 0, plate)))
		// Vines hold a falling body.
		for (depth in listOf(2, 8)) assertEquals(WalkCells.NONE, east(cliff(depth).set(1, 99, 0, WalkGrid.VINE)))
		// Water around it is harmless.
		assertEquals(WalkCells.DROP, east(cliff(8).box(2, 91, -3, 6, 91, 3, WalkGrid.WATER).box(2, 90, -3, 6, 90, 3)))
	}

	@Test
	fun `the look ahead sees what a fast fall passes between two ticks, and right beside it`() {
		val way = WalkPath.smooth(cliff(50), assertNotNull(plan(cliff(50), cell(-6, 100, 0), cell(20, 50, 0)).partialPath()))
		for (start in 0..9) for (across in listOf(0.7, 1.41)) {
			val grid = cliff(50).set(1, 60, 0, harm("cobweb"))
			val body = WalkMotion(grid).apply {
				place(1.5, 90.0 + start * 0.3, across)
				vy = -3.0
				onGround = false
			}
			assertEquals(WalkEdges.Rest.HARMS, WalkEdges.slide(grid, body, 100.0, WalkFollower(grid, way, physics = boots())), "from ${90.0 + start * 0.3} at $across")
		}
	}

	@Test
	fun `stairs beside a small drop are taken where they are faster`() {
		// Six down either at the edge or over stairs one block a step beside it, both on the way.
		val grid = cliff(6)
		val straight = plan(grid, cell(-6, 100, 0), cell(20, 94, 0))
		assertEquals(WalkSearch.Status.FOUND, straight.status)
		assertEquals(94, BlockPos.getY(assertNotNull(straight.partialPath()).cells.first { BlockPos.getX(it) == 1 }), "off the edge")
		// With vanilla's body the drop of six is none and the way round over the stairs is.
		assertEquals(WalkSearch.Status.EXHAUSTED, plan(grid, cell(-6, 100, 0), cell(20, 94, 0), WalkPhysics.VANILLA).status)
		for (step in 1..5) grid.box(step, 99 - step, 4, step, 99 - step, 6)
		val round = plan(grid, cell(-6, 100, 0), cell(20, 94, 0), WalkPhysics.VANILLA)
		assertEquals(WalkSearch.Status.FOUND, round.status)
		assertTrue(assertNotNull(round.partialPath()).cells.any { BlockPos.getZ(it) >= 4 })
		// A drop of 4 for one heart is left alone where stairs start beside it.
		val low = cliff(5)
		for (step in 1..4) low.box(step, 99 - step, 1, step, 99 - step, 3)
		val stairs = assertNotNull(plan(low, cell(-6, 100, 0), cell(20, 95, 0), WalkPhysics.VANILLA).partialPath()).cells
		assertTrue(stairs.toList().zipWithNext().all { (a, b) -> BlockPos.getY(a) - BlockPos.getY(b) <= 3 }, "damage instead of the stairs")
	}

	@Test
	fun `nobody drops into a pocket on the way to somewhere else`() {
		// A pit eight deep without a way out, nearer to the goal than anything on the plateau.
		val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 91, -6, 12, 91, 6)
		grid.box(1, 91, -7, 13, 110, -7).box(1, 91, 7, 13, 110, 7).box(13, 91, -7, 13, 110, 7)
		val beyond = plan(grid, cell(-6, 100, 0), cell(30, 100, 0))
		assertEquals(WalkSearch.Status.EXHAUSTED, beyond.status)
		assertTrue((beyond.partialPath()?.cells ?: longArrayOf()).all { BlockPos.getY(it) == 100 }, "into the pit")
		// The goal in it is one.
		val inside = plan(grid, cell(-6, 100, 0), cell(8, 92, 0))
		assertEquals(WalkSearch.Status.FOUND, inside.status)
		// A way out of it, over stairs, makes it a way.
		val out = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 91, -6, 12, 91, 6)
		for (step in 1..8) out.box(12 + step, 91 + step, -6, 12 + step, 91 + step, 6)
		out.box(21, 99, -6, 40, 99, 6)
		assertEquals(WalkSearch.Status.FOUND, plan(out, cell(-6, 100, 0), cell(30, 100, 0)).status)
	}

	@Test
	fun `a way knows how far along it the feet could still turn back`() {
		// A step of one down at x 1, eight down at x 7.
		val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 98, -6, 6, 98, 6).box(7, 90, -6, 40, 90, 6)
		val way = WalkPath.smooth(grid, assertNotNull(plan(grid, cell(-6, 100, 0), cell(20, 91, 0)).partialPath()))
		val last = way.cells.indexOfFirst { BlockPos.getX(it) == 6 }
		for (from in 0..last) assertEquals(last, way.returnsUntil(from))
		for (from in last + 1 until way.cells.size) assertEquals(way.cells.size - 1, way.returnsUntil(from))
	}

	@Test
	fun `a survey knows from where the feet come back`() {
		// A step of one down at x 1, two down at x 7.
		val grid = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 98, -6, 6, 98, 6).box(7, 96, -6, 40, 96, 6)
		val survey = WalkSearch(grid, cell(-6, 100, 0), maxBlocks = 40.0, physics = boots()).also { it.runAll() }
		assertTrue(survey.leadsBack(cell(-6, 100, 0)), "where they are")
		assertTrue(survey.leadsBack(cell(-18, 100, 3)))
		assertTrue(survey.leadsBack(cell(6, 99, 0)), "a step down is one up")
		assertFalse(survey.costOf(cell(12, 97, 0)).isNaN())
		assertFalse(survey.leadsBack(cell(12, 97, 0)), "down in the hole")
		assertFalse(survey.leadsBack(cell(80, 97, 0)), "never came there")
		// One and a half down onto slabs: a cell lower, and out of a jump's reach.
		val slabs = WalkGrid(30).box(-20, 99, -6, 0, 99, 6).box(1, 97, -6, 20, 97, 6).box(1, 98, -6, 20, 98, 6, WalkGrid.SLAB)
		val onto = WalkSearch(slabs, cell(-6, 100, 0), maxBlocks = 40.0, physics = boots()).also { it.runAll() }
		assertFalse(onto.costOf(cell(8, 99, 0)).isNaN())
		assertFalse(onto.leadsBack(cell(8, 99, 0)), "on the slabs")
	}

	@Test
	fun `the deepest drop is what the body takes`() {
		assertEquals(WalkSearch.Status.FOUND, plan(cliff(53), cell(-3, 100, 0), cell(8, 47, 0)).status)
		assertEquals(WalkSearch.Status.EXHAUSTED, plan(cliff(54), cell(-3, 100, 0), cell(8, 46, 0)).status)
		// Without boots, as in the Rift: five for one heart, three with little health left.
		val rift = WalkPhysics(speed = 0.2)
		assertEquals(WalkSearch.Status.FOUND, plan(cliff(5), cell(-3, 100, 0), cell(8, 95, 0), rift).status)
		assertEquals(WalkSearch.Status.EXHAUSTED, plan(cliff(6), cell(-3, 100, 0), cell(8, 94, 0), rift).status)
		assertEquals(WalkSearch.Status.EXHAUSTED, plan(cliff(4), cell(-3, 100, 0), cell(8, 96, 0), WalkPhysics(speed = 0.2, weak = true)).status)
	}

	@Test
	fun `feet in the air over a bump of the way do not steer for a drop further on`() {
		val way = WalkPath.smooth(cliff(8), assertNotNull(plan(cliff(8), cell(-12, 100, 0), cell(20, 92, 0)).partialPath()))
		fun aims(x: Double, ground: Boolean): Boolean {
			val follower = WalkFollower(cliff(8), way, physics = boots())
			val body = WalkSteering.Body().also { it.x = x; it.y = if (ground) 100.0 else 100.2; it.z = 0.5; it.vx = 0.3; it.onGround = ground; it.physics = boots() }
			follower.update(body.x, 100.0, body.z, body.vx, 0.0, true)
			follower.update(body.x, body.y, body.z, body.vx, 0.0, ground)
			return follower.landing(body, DoubleArray(3))
		}
		for (ground in listOf(true, false)) {
			assertFalse(aims(-8.5, ground))
			assertTrue(aims(-0.5, ground))
		}
	}

	@Test
	fun `a planned drop is no fall for the run`() {
		val falls = WalkFalls()
		falls.update(0.0, 100.0, 0.0, true, WalkPhysics.MAX_FALL)
		for (y in 99 downTo 60) assertNull(falls.stopReason(falls.update(1.0, y.toDouble(), 0.0, false, WalkPhysics.MAX_FALL), harmful = false, boots(), 10L))
		assertNull(falls.stopReason(falls.update(1.0, 60.0, 0.0, true, WalkPhysics.MAX_FALL), harmful = false, boots(), 11L))
	}

	private fun harm(name: String) = WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), name)

	private companion object {
		val SPEEDS = listOf(0.1, 0.2, 0.3, 0.4, 0.5)
	}
}
