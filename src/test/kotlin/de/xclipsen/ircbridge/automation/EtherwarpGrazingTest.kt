package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.hideonleaf.HideonleafEscape
import de.xclipsen.ircbridge.hideonleaf.HideonleafEscapeBudget
import de.xclipsen.ircbridge.hideonleaf.HideonleafGoal
import de.xclipsen.ircbridge.hideonleaf.HideonleafPathPlanner
import de.xclipsen.ircbridge.hideonleaf.HideonleafPlanRequest
import de.xclipsen.ircbridge.hideonleaf.HideonleafStands
import de.xclipsen.ircbridge.hideonleaf.HideonleafStepKind
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Etherwarps along a block edge: the player stands exactly diagonal beside a block, one side closed, the other free. The
 * ray then touches the block's edge, the bot's own ray walk goes past it, and on Hypixel it is a coin toss (10 such clicks
 * in the traces of 2026-12-19: 4 warped, 5 were refused, 1 landed on the block at the edge). An aim must never be such a line.
 */
class EtherwarpGrazingTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	private fun pos(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x, y, z)

	private fun world(blocks: Set<Long>) = WarpCells { x, y, z -> if (blocks.contains(BlockPos.asLong(x, y, z))) solid else air }

	/** Blocks as "x,y,z" or, for a column, "x,y..y2,z"; whole boxes as "x..x2,y,z..z2". */
	private fun blocks(vararg specs: String): Set<Long> = specs.flatMapTo(HashSet()) { spec ->
		val (xs, ys, zs) = spec.split(",").map { part -> part.split("..").map(String::toInt).let { it.first()..it.last() } }
		xs.flatMap { x -> ys.flatMap { y -> zs.map { z -> pos(x, y, z) } } }
	}

	/**
	 * What the server makes of the click, whichever cell it steps into at an edge: the target block only when the ray and its
	 * neighbours a third of a thousandth of a block beside it all hit it (rays that close behave differently on Hypixel).
	 */
	private fun serverHits(cells: WarpCells, eye: DoubleArray, aim: FloatArray, target: Long): Boolean {
		val look = EtherwarpRays.look(aim[0], aim[1])
		for (i in 0 until 27) {
			val x = eye[0] + (i % 3 - 1) * BESIDE
			val y = eye[1] + (i / 3 % 3 - 1) * BESIDE
			val z = eye[2] + (i / 9 - 1) * BESIDE
			if (EtherwarpRays.etherwarpTarget(cells, x, y, z, look[0], look[1], look[2], RANGE) != target) return false
		}
		return true
	}

	private fun eye(x: Double, feetY: Double, z: Double) = doubleArrayOf(x, feetY + EtherwarpRays.SNEAK_EYE_HEIGHT, z)

	private fun aimAt(cells: WarpCells, eye: DoubleArray, target: Long, vary: Long = 0L): FloatArray? =
		EtherwarpRays.aimAt(cells, eye[0], eye[1], eye[2], target, RANGE, vary)

	private fun clearance(cells: WarpCells, eye: DoubleArray, aim: FloatArray, target: Long): Double =
		EtherwarpRays.clearanceAt(cells, eye[0], eye[1], eye[2], aim[0], aim[1], RANGE, target)

	private fun rotationTo(eye: DoubleArray, x: Double, y: Double, z: Double): FloatArray = EtherwarpRays.rotationTo(eye[0], eye[1], eye[2], x, y, z)

	// ── The refused clicks of the traces, with the blocks around their lines ───────────

	/** Refused twice in a row at yaw 45.00 / pitch 22.48: a post in the cell beside the first corner. */
	private val besideThePost = Case(
		blocks(
			"-663,116,-83", "-663,116,-82", "-663,117..119,-82", "-662,118,-82", "-668,113,-78..-76", "-669,113,-77..-75", "-669,114,-78", "-669,114..115,-76",
			"-669,114,-75", "-668,114..115,-76", "-670,113,-76..-75", "-670,114,-75",
		),
		eye(-662.5, 117.0, -82.5), pos(-670, 113, -76), 45.0f, 22.475168f,
	)

	/** Once warped, once refused at yaw -135.00 / pitch 58.09: a wall beside the corner, leaves in front of the target. */
	private val besideTheWall = Case(
		blocks(
			"-700..-699,103..105,31", "-697,102..104,31", "-697,102..104,32", "-697,102..103,30", "-699..-698,102,32..33", "-699..-697,101,31..32", "-698,100,31..32",
		),
		eye(-698.5, 103.0, 32.5), pos(-698, 101, 31), -135.0f, 58.088352f,
	)

	/** Refused twice in a row at yaw 119.05 / pitch 2.36: 27 blocks west and 15 north, so over a corner 22.5 and 12.5 away. */
	private val pastTheFarCorner = Case(
		blocks("-747..-729,119,-13..-1", "-741,120..121,-10", "-740,120,-10", "-742,120,-11", "-731..-730,120,-2", "-730..-729,121,-2..-1", "-729,120,-1", "-719,119,3"),
		eye(-718.5, 120.0, 3.5), pos(-746, 119, -12), 119.0546f, 2.3564003f,
	)

	/** Landed on the post at -665,118,88 instead at yaw 113.20 / pitch 2.26: no other part of the target is in sight. */
	private val behindThePosts = Case(
		blocks(
			"-664..-662,116,86..91", "-668..-664,117,85..88", "-667,117,89", "-664,117,87..88", "-665,118,86", "-665,118,88", "-667..-666,118..119,86..87", "-667,118,85",
			"-668,118,85..86", "-669,117..118,85..88",
		),
		eye(-661.5, 117.0, 90.5), pos(-668, 117, 87), 113.19859f, 2.2641711f,
	)

	private class Case(val blocks: Set<Long>, val eye: DoubleArray, val target: Long, val yaw: Float, val pitch: Float)

	@Test
	fun `the refused clicks hit by the bot's own ray but touch an edge`() {
		for (case in listOf(besideThePost, besideTheWall, pastTheFarCorner, behindThePosts)) {
			val cells = world(case.blocks)
			val aim = floatArrayOf(case.yaw, case.pitch)
			val look = EtherwarpRays.look(case.yaw, case.pitch)
			val hit = EtherwarpRays.etherwarpTarget(cells, case.eye[0], case.eye[1], case.eye[2], look[0], look[1], look[2], RANGE)
			assertTrue(hit == case.target || case === behindThePosts, "yaw ${case.yaw}: ${BlockPos.of(hit)}")
			assertTrue(clearance(cells, case.eye, aim, case.target) < 1.0E-4, "yaw ${case.yaw}")
			assertTrue(!serverHits(cells, case.eye, aim, case.target), "yaw ${case.yaw}")
		}
	}

	@Test
	fun `a warp whose target shows on the free side is aimed there`() {
		for (case in listOf(besideTheWall, pastTheFarCorner)) {
			val cells = world(case.blocks)
			for (seed in 0L..20L) {
				val aim = assertNotNull(aimAt(cells, case.eye, case.target, seed), "yaw ${case.yaw}")
				assertTrue(serverHits(cells, case.eye, aim, case.target), "yaw ${case.yaw} seed $seed: aim ${aim[0]}/${aim[1]}")
				assertTrue(clearance(cells, case.eye, aim, case.target) >= EtherwarpRays.MIN_CLEARANCE)
				assertTrue(EtherwarpRays.hitsClearly(cells, case.eye[0], case.eye[1], case.eye[2], aim[0], aim[1], case.target, RANGE))
			}
		}
	}

	@Test
	fun `a block only an edge line reaches has no aim`() {
		for (case in listOf(besideThePost, behindThePosts)) assertNull(aimAt(world(case.blocks), case.eye, case.target), "yaw ${case.yaw}")
	}

	@Test
	fun `the planner goes a step aside instead of clicking along the post`() {
		// The post's place with the ground the player stood on: free to the north, the post on the other side.
		val cells = world(besideThePost.blocks + blocks("-668..-657,116,-90..-83"))
		val start = pos(-663, 117, -83)
		val shulker = BlockPos.offset(besideThePost.target, 0, 1, 0)
		val goal = HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, -670, 113, -76, 0.0)
		for (seed in 0L..9L) {
			val request = HideonleafPlanRequest(
				1L, start, -662.5, 117.0, -82.5, goal, RANGE, 12.0, allowEther = true, allowAotv = false,
				blocked = LongOpenHashSet.of(shulker), budgetMs = 60_000L, routeSeed = seed, walkCostPerBlock = 0.5,
			)
			val plan = HideonleafPathPlanner.plan(request, cells)
			assertTrue(plan.complete, plan.note)
			assertEquals(shulker, plan.steps.last().to)
			assertTrue(plan.steps.first().target != besideThePost.target, "clicks along the post's edge")
			var from = start
			for (step in plan.steps) {
				if (step.kind == HideonleafStepKind.ETHER) {
					val eye = eye(BlockPos.getX(from) + 0.5, TravelRays.feetY(cells, from), BlockPos.getZ(from) + 0.5)
					assertTrue(serverHits(cells, eye, floatArrayOf(step.yaw, step.pitch), step.target), "from ${BlockPos.of(from)} at ${step.yaw}/${step.pitch}")
				}
				from = step.to
			}
		}
	}

	// ── Only a line along an edge ──────────────────────────────────────────

	/** The feet on a shell's top at 0,64,0: a block 7 by 3 away behind another one, and a [post] at the corner of the only line onto it. */
	private val narrowEye = eye(0.5, 64.0, 0.5)
	private val narrowTarget = pos(7, 64, 3)
	private val post = blocks("2,65,1")
	private val narrow = blocks("7,64,3", "6,64,2") + post + blocks("-20..25,55,-20..25")

	/** Every cell a body can stand in but [open]: where the bot must not land, so only [open] is left. */
	private fun blockedBut(cells: WarpCells, vararg open: Long): LongOpenHashSet {
		val blocked = LongOpenHashSet()
		for (x in -20..25) for (y in 56..70) for (z in -20..25) if (HideonleafStands.isStandable(cells, x, y, z)) blocked.add(pos(x, y, z))
		for (cell in open) blocked.remove(cell)
		return blocked
	}

	private val landing = BlockPos.offset(narrowTarget, 0, 1, 0)

	@Test
	fun `a click along an edge counts only as the last choice`() {
		val eye = besideThePost.eye
		fun target(cells: WarpCells, touching: Boolean) =
			EtherwarpRays.clickTarget(cells, eye[0], eye[1], eye[2], besideThePost.yaw, besideThePost.pitch, RANGE, touching)
		val cells = world(besideThePost.blocks)
		assertEquals(EtherwarpRays.NONE, target(cells, touching = false))
		assertEquals(besideThePost.target, target(cells, touching = true))
		// Without the edges the same click counts anyway.
		assertEquals(besideThePost.target, target(world(besideThePost.blocks - blocks("-663,117..119,-82", "-669,114..115,-78..-76")), touching = false))
	}

	@Test
	fun `the last choice looks closer and still prefers a clear line`() {
		for (case in listOf(besideThePost, besideTheWall, pastTheFarCorner, behindThePosts)) {
			val cells = world(case.blocks)
			val aim = assertNotNull(EtherwarpRays.aimAt(cells, case.eye[0], case.eye[1], case.eye[2], case.target, RANGE, touching = true))
			assertTrue(serverHits(cells, case.eye, aim, case.target), "yaw ${case.yaw}: ${aim[0]}/${aim[1]}")
		}
		// Nothing but the line along the post: taken here only.
		val cells = world(narrow)
		assertNull(aimAt(cells, narrowEye, narrowTarget))
		val aim = assertNotNull(EtherwarpRays.aimAt(cells, narrowEye[0], narrowEye[1], narrowEye[2], narrowTarget, RANGE, touching = true))
		assertTrue(clearance(cells, narrowEye, aim, narrowTarget) in 0.0..EtherwarpRays.MIN_CLEARANCE)
	}

	@Test
	fun `a fall is caught along an edge only when no block has a clear line`() {
		val eye = narrowEye
		fun rescue(cells: WarpCells, blocked: LongOpenHashSet) =
			HideonleafEscape.rescue(cells, eye[0], eye[1], eye[2], Double.NaN, Double.NaN, Double.NaN, RANGE, blocked, Float.NaN, Float.NaN, UNLIMITED_NANOS)
		val cells = world(narrow)
		val only = assertNotNull(rescue(cells, blockedBut(cells, landing)))
		assertEquals(narrowTarget, only.target)
		assertTrue(only.touching)
		// A block on the ground further away, in plain sight: taken instead, though it is dearer.
		val ground = pos(-8, 56, -6)
		val clear = assertNotNull(rescue(cells, blockedBut(cells, landing, ground)))
		assertEquals(ground, clear.landing)
		assertTrue(!clear.touching)
		val open = world(narrow - post)
		assertTrue(!assertNotNull(rescue(open, blockedBut(open, landing))).touching)
	}

	@Test
	fun `an escape goes along an edge only when nothing else is left`() {
		val cells = world(narrow)
		val result = HideonleafEscape.find(
			cells, 0.5, 64.0, 0.5, EtherwarpRays.STAND_EYE_HEIGHT, 0.5, 63.5, 0.5, 0.0, RANGE, blockedBut(cells, landing),
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		assertEquals(narrowTarget, aim.target)
		assertTrue(aim.touching)
		// Still only that line: kept. The post gone, the re-check finds a clear one and says so.
		fun revalidate(world: WarpCells) = HideonleafEscape.revalidate(
			world, aim, 0.5, 64.0, 0.5, EtherwarpRays.STAND_EYE_HEIGHT, 0.5, 63.5, 0.5, 0.0, RANGE, blockedBut(world, landing), true, Long.MAX_VALUE,
		)
		assertTrue(assertNotNull(revalidate(cells)).aim.touching)
		assertTrue(!assertNotNull(revalidate(world(narrow - post))).aim.touching)
	}

	@Test
	fun `the thorough aim falls back to the hit with the most room`() {
		var fallbacks = 0
		for (case in listOf(besideThePost, besideTheWall, pastTheFarCorner, behindThePosts)) for (seed in 0L..5L) {
			if (checkBestAim(world(case.blocks), case.eye, case.target, seed)) fallbacks++
		}
		val random = java.util.Random(8)
		repeat(1_500) {
			// Low ledges and posts between the eye and a block on their far side: mostly slivers of it are left.
			val blocks = HashSet<Long>()
			val target = pos(4 + random.nextInt(4), 100, random.nextInt(5) - 2)
			repeat(14) { blocks += pos(1 + random.nextInt(BlockPos.getX(target)), 99 + random.nextInt(4), random.nextInt(5) - 2) }
			for (dy in 1..2) blocks -= BlockPos.offset(target, 0, dy, 0)
			blocks += target
			if (checkBestAim(world(blocks), eye(0.5, 100.0, 0.5), target, random.nextLong())) fallbacks++
		}
		assertTrue(fallbacks > 20, "fallbacks $fallbacks")
	}

	/** [EtherwarpRays.bestAimPoint] never gives a line along an edge; true when it had to do with a narrow one. */
	private fun checkBestAim(cells: WarpCells, eye: DoubleArray, target: Long, seed: Long): Boolean {
		val point = EtherwarpRays.bestAimPoint(cells, eye[0], eye[1], eye[2], target, RANGE, seed) ?: return false
		val room = clearance(cells, eye, rotationTo(eye, point[0], point[1], point[2]), target)
		assertTrue(room >= EtherwarpRays.MIN_CLEARANCE, "room $room of ${BlockPos.of(target)} seed $seed")
		if (room >= EtherwarpRays.GOOD_CLEARANCE) return false
		// The middles of the 9 x 9 grid on the faces towards the eye: none has more.
		val x = BlockPos.getX(target)
		val y = BlockPos.getY(target)
		val z = BlockPos.getZ(target)
		val faceX = x + if (eye[0] > x + 0.5) 0.999 else 0.001
		val faceZ = z + if (eye[2] > z + 0.5) 0.999 else 0.001
		for (i in 0 until 9) for (j in 0 until 9) {
			val a = (i + 0.5) / 9
			val b = (j + 0.5) / 9
			for (p in listOf(doubleArrayOf(x + a, y + 0.999, z + b), doubleArrayOf(faceX, y + a, z + b), doubleArrayOf(x + a, y + b, faceZ))) {
				if (!EtherwarpRays.sees(cells, eye[0], eye[1], eye[2], p[0] - eye[0], p[1] - eye[1], p[2] - eye[2], target, RANGE)) continue
				assertTrue(clearance(cells, eye, rotationTo(eye, p[0], p[1], p[2]), target) <= room + 1.0E-9, "seed $seed: more room at ${p.joinToString()}")
			}
		}
		return true
	}

	// ── The end of the range ──────────────────────────────────────────

	@Test
	fun `a line that only just reaches the target has no more room than range left`() {
		val cells = world(blocks("60,101,0"))
		val target = pos(60, 101, 0)
		// The face is 59.5 blocks away.
		fun room(range: Double) = EtherwarpRays.clearance(cells, 0.5, 101.5, 0.5, 1.0, 0.0, 0.0, range, target)
		assertEquals(0.25, room(61.0), 1.0E-9)
		assertEquals(0.1, room(59.6), 1.0E-6)
		assertEquals(0.001, room(59.501), 1.0E-6)
		assertEquals(EtherwarpRays.NO_HIT, room(59.4))
		assertTrue(EtherwarpRays.hitsClearly(cells, 0.5, 101.5, 0.5, -90.0f, 0.0f, target, 59.51))
		assertTrue(!EtherwarpRays.hitsRobustly(cells, 0.5, 101.5, 0.5, -90.0f, 0.0f, target, 59.51))
		assertTrue(!EtherwarpRays.hitsClearly(cells, 0.5, 101.5, 0.5, -90.0f, 0.0f, target, 59.501))
	}

	// ── Exactly diagonal beside a block ────────────────────────────────────────

	@Test
	fun `beside a block at 45 degrees no aim runs along its edge at any distance`() {
		var aims = 0
		var edgeLines = 0
		for (distance in intArrayOf(5, 20, 40, 57)) for (rise in doubleArrayOf(-0.35, 0.0, 0.35)) for (corner in 0..3) for (left in booleanArrayOf(true, false)) {
			val sx = if (corner and 1 == 0) 1 else -1
			val sz = if (corner and 2 == 0) 1 else -1
			val away = (distance * sqrt(1.0 - rise * rise) / sqrt(2.0)).toInt()
			val target = pos(sx * away, 101 + (rise * distance).roundToInt(), sz * away)
			val random = java.util.Random(distance * 31L + corner)
			repeat(40) {
				// The block beside the corner, and a few more along the line, as leaves and posts stand on Galatea.
				val blocks = HashSet<Long>()
				blocks += target
				for (y in 100..103) blocks += if (left) pos(sx, y, 0) else pos(0, y, sz)
				repeat(away / 2) {
					val at = 1 + random.nextInt((away - 1).coerceAtLeast(1))
					val y = 101 + (rise * distance * at / away).roundToInt() + random.nextInt(3) - 1
					blocks += pos(sx * (at + random.nextInt(2)), y, sz * at)
				}
				for (dy in 1..2) blocks -= BlockPos.offset(target, 0, dy, 0)
				val cells = world(blocks)
				for (offset in intArrayOf(0, 0, 1, -1, 2, -3)) {
					val eye = eye(0.5 + offset / 16.0, 100.0, 0.5)
					val middle = rotationTo(eye, sx * away + 0.5, BlockPos.getY(target) + 0.5, sz * away + 0.5)
					if (clearance(cells, eye, middle, target) in 0.0..1.0E-4) edgeLines++
					val aim = aimAt(cells, eye, target, random.nextLong()) ?: continue
					aims++
					assertTrue(serverHits(cells, eye, aim, target), "$distance blocks, rise $rise, corner $corner, offset $offset/16: ${aim[0]}/${aim[1]}")
				}
			}
		}
		// Not proven by finding nothing: most of these warps go, and plenty of the middle lines are the doomed ones.
		assertTrue(aims > 5_000, "aims $aims")
		assertTrue(edgeLines > 300, "edge lines $edgeLines")
	}

	@Test
	fun `a turn within the clearance still hits`() {
		val random = java.util.Random(3)
		var compared = 0
		repeat(400) {
			val blocks = HashSet<Long>()
			repeat(120) { blocks += pos(random.nextInt(16), 100 + random.nextInt(8), random.nextInt(16) - 8) }
			for (x in -1..1) for (y in 101..106) for (z in -1..1) blocks -= pos(x, y, z)
			val cells = world(blocks)
			val eye = doubleArrayOf(0.5 + random.nextInt(5) / 16.0, 103.27, 0.5)
			val look = EtherwarpRays.look(-60.0f - random.nextInt(60), random.nextInt(30) - 15.0f)
			val target = EtherwarpRays.etherwarpTarget(cells, eye[0], eye[1], eye[2], look[0], look[1], look[2], RANGE)
			if (target == EtherwarpRays.NONE) return@repeat
			val clear = EtherwarpRays.clearance(cells, eye[0], eye[1], eye[2], look[0], look[1], look[2], RANGE, target)
			// Turned to either side by a little less than the clearance at the target, the ray still hits it.
			val across = doubleArrayOf(-look[2], 0.0, look[0]).let { v -> sqrt(v[0] * v[0] + v[2] * v[2]).let { n -> doubleArrayOf(v[0] / n, 0.0, v[2] / n) } }
			val distance = sqrt(listOf(BlockPos.getX(target) + 0.5 - eye[0], BlockPos.getY(target) + 0.5 - eye[1], BlockPos.getZ(target) + 0.5 - eye[2]).sumOf { it * it })
			if (clear < 0.02 || distance < 4.0) return@repeat
			compared++
			for (side in intArrayOf(-1, 1)) {
				val turn = side * clear * 0.8 / distance
				val turned = doubleArrayOf(look[0] + across[0] * turn, look[1], look[2] + across[2] * turn)
				assertTrue(EtherwarpRays.sees(cells, eye[0], eye[1], eye[2], turned[0], turned[1], turned[2], target, RANGE), "clearance $clear, side $side")
			}
		}
		assertTrue(compared > 100, "compared $compared")
	}

	@Test
	fun `straight along an axis the row beside counts too`() {
		// Straight along x: a block one row over touches nothing from the middle of the row, but is near from its rim.
		val cells = world(blocks("10,101,0", "5,101,1"))
		val target = pos(10, 101, 0)
		assertTrue(EtherwarpRays.clearance(cells, 0.5, 101.5, 0.5, 1.0, 0.0, 0.0, RANGE, target) > 0.2)
		assertEquals(0.05, EtherwarpRays.clearance(cells, 0.5, 101.5, 0.95, 1.0, 0.0, 0.0, RANGE, target), 0.06)
		assertEquals(0.001, EtherwarpRays.clearance(cells, 0.5, 101.5, 0.999, 1.0, 0.0, 0.0, RANGE, target), 1.0E-6)
		assertEquals(EtherwarpRays.NO_HIT, EtherwarpRays.clearance(cells, 0.5, 101.5, 0.5, 0.0, 0.0, 1.0, RANGE, target))
	}

	@Test
	fun `the look vector uses exact sines`() {
		val look = EtherwarpRays.look(45.0f, 0.0f)
		assertEquals(abs(look[0]), look[2], 1.0E-15)
		val far = EtherwarpRays.look(119.0546f, 2.3564003f)
		assertEquals(-27.0 / 15.0, far[0] / -far[2], 1.0E-6)
		// Turned around many times: the same direction but for the float steps of the yaw.
		val turned = EtherwarpRays.look(45.0f - 40 * 360.0f, 0.0f)
		assertEquals(look[0], turned[0], 1.0E-5)
	}

	private companion object {
		const val RANGE = 61.0
		const val BESIDE = 3.0E-4
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}
