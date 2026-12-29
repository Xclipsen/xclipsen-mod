package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.FakeMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.state.properties.Half
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import java.io.File
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The small parts of Auto Fairy Souls: the menu way, deaths, breaks, and where a soul can be clicked from. */
class SoulBotPartsTest {
	// ── The way to the counts ─────────────────────────────────────────

	private val questLog = listOf(MenuItem(10, "Find all Fairy Souls", listOf("", "✖ Found: 106/295", "", "Click to view details!")), MenuItem(49, "Close", emptyList()))
	private val guide = listOf(MenuItem(12, "The End", listOf("Fairy Souls: 0/12")), MenuItem(23, "Hub", listOf("Fairy Souls: 80/81")))
	private val quests = listOf(MenuItem(24, "Quest Log", listOf("/quests", "", "Click to view!")))
	private val menu = listOf(MenuItem(23, "Quests & Chapters", emptyList()))
	private var isRead = false

	private fun world(vararg known: String) = FakeMenuWorld().apply {
		onCommand = { command ->
			if (command in known) later { if (command == "quests") show("Quest Log", questLog) else show("SkyBlock Menu", menu) }
		}
		onClick = { item ->
			later {
				when (item.name) {
					"Quests & Chapters" -> show("Quests & Chapters", quests)
					"Quest Log" -> show("Quest Log", questLog)
					"Find all Fairy Souls" -> show("Fairy Souls Guide", guide)
				}
			}
		}
	}

	private fun play(world: FakeMenuWorld, reads: Boolean = true): SoulCountWalk {
		val walk = SoulCountWalk(world) { if (isRead) emptyList() else listOf(IslandType.THE_END) }
		walk.start()
		var open = 0
		repeat(1_000) {
			if (walk.result != SoulCountWalk.Result.RUNNING) return walk
			world.advance()
			// The tracker needs two looks at the guide.
			if (world.open?.title == "Fairy Souls Guide" && ++open >= 10) isRead = reads
			walk.tick(world.tick * 50L)
		}
		return walk
	}

	@Test
	fun `the guide is opened, stays open until it is read, and is closed`() {
		val world = world("quests")
		assertEquals(SoulCountWalk.Result.READ, play(world).result)
		assertEquals(listOf("quests"), world.sent)
		assertEquals(listOf("Quest Log" to 10), world.clicks)
		assertNull(world.open)
	}

	@Test
	fun `without quests it goes through the SkyBlock Menu`() {
		val world = world("sbmenu")
		assertEquals(SoulCountWalk.Result.READ, play(world).result)
		assertEquals(listOf("quests", "sbmenu"), world.sent)
		assertEquals(listOf("SkyBlock Menu" to 23, "Quests & Chapters" to 24, "Quest Log" to 10), world.clicks)
	}

	@Test
	fun `no menu at all, or a guide without the island, is a failure with a reason`() {
		val nothing = play(world())
		assertEquals(SoulCountWalk.Result.FAILED, nothing.result)
		assertTrue(nothing.problem.isNotEmpty())
		val other = play(world("quests"), reads = false)
		assertEquals(SoulCountWalk.Result.FAILED, other.result)
		assertEquals("it does not show The End", other.problem)
	}

	// ── Deaths and breaks ─────────────────────────────────────────────

	@Test
	fun `only the player's own death line counts`() {
		assertTrue(DeathWatch.isDeath("§c ☠ §7You were killed by §cCrypt Ghoul§7."))
		assertTrue(DeathWatch.isDeath(" ☠ You fell into the void."))
		assertFalse(DeathWatch.isDeath(" ☠ Steve was killed by Crypt Ghoul."))
		assertFalse(DeathWatch.isDeath("[MVP+] Steve: You were killed"))
	}

	@Test
	fun `a jump waits a second for the death line before it counts as foreign`() {
		val watch = DeathWatch()
		assertEquals(DeathWatch.Verdict.NOTHING, watch.check(10))
		watch.onJump("moved", 10)
		assertEquals(DeathWatch.Verdict.WAITING, watch.check(15))
		watch.onMessage("☠ You died.", 16)
		assertEquals(DeathWatch.Verdict.DEATH, watch.check(16))
		assertEquals(DeathWatch.Verdict.NOTHING, watch.check(17))
		watch.onJump("moved", 20)
		assertEquals(DeathWatch.Verdict.WAITING, watch.check(20 + DeathWatch.WAIT_TICKS - 1))
		assertEquals(DeathWatch.Verdict.FOREIGN, watch.check(20 + DeathWatch.WAIT_TICKS))
		assertEquals("moved", watch.reason)
		assertEquals(DeathWatch.Verdict.NOTHING, watch.check(60))
	}

	@Test
	fun `a long fall into the void is a death, however late the line comes`() {
		val watch = DeathWatch()
		watch.onJump("fell 12.0 blocks while walking", 10)
		for (tick in 11L..100L) assertEquals(DeathWatch.Verdict.WAITING, watch.check(tick, isDying = true), "tick $tick")
		// Back at the spawn, the line a moment after it.
		watch.onJump("unexpected teleport", 101)
		assertEquals(DeathWatch.Verdict.WAITING, watch.check(101 + DeathWatch.WAIT_TICKS - 1))
		watch.onMessage("☠ You fell into the void.", 120)
		assertEquals(DeathWatch.Verdict.DEATH, watch.check(120))
	}

	@Test
	fun `a fall that ends on the ground, or never, is no death`() {
		val watch = DeathWatch()
		watch.onJump("fell 12.0 blocks while walking", 10)
		assertEquals(DeathWatch.Verdict.WAITING, watch.check(60, isDying = true))
		assertEquals(DeathWatch.Verdict.WAITING, watch.check(79))
		assertEquals(DeathWatch.Verdict.FOREIGN, watch.check(80))
		assertEquals("fell 12.0 blocks while walking", watch.reason)
		watch.onJump("in lava with no way out", 100)
		val end = (101L..1_000L).first { watch.check(it, isDying = true) != DeathWatch.Verdict.WAITING }
		assertEquals(100 + DeathWatch.MOST_TICKS, end)
	}

	@Test
	fun `a death line that another mod hides counts too, and each line once`() {
		val client = File("src/main/kotlin/de/xclipsen/ircbridge/XclipsenIrcBridgeClient.kt").readText()
		for (event in listOf("GAME", "GAME_CANCELED")) {
			val handler = client.substringAfter("ClientReceiveMessageEvents.$event.register {").substringBefore("\n\t\t}")
			assertTrue("if (!overlay) onProfileMessage(message.string)" in handler, event)
		}
		assertTrue("AutoFairySoulsBot.onServerLine(text)" in client.substringAfter("private fun onProfileMessage(").substringBefore("\n\t}"))
		val bot = File("src/main/kotlin/de/xclipsen/ircbridge/fairysouls/AutoFairySoulsBot.kt").readText()
		assertEquals(2, bot.split("deathWatch.onMessage(").size)
	}

	@Test
	fun `a break comes after 20 to 40 minutes and lasts 1 to 3`() {
		repeat(50) { seed ->
			val breaks = RandomBreaks(Random(seed))
			breaks.start(100, enabled = true)
			assertNull(breaks.begin(100L + RandomBreaks.BREAK_EVERY_TICKS - 1))
			val tick = 100L + 2 * RandomBreaks.BREAK_EVERY_TICKS
			val length = assertNotNull(breaks.begin(tick))
			assertTrue(length in 1_200L..3_600L)
			assertTrue(breaks.isOn(tick + length - 1))
			assertFalse(breaks.isOn(tick + length))
			assertNull(breaks.begin(tick + length))
		}
		val off = RandomBreaks(Random(1))
		off.start(0, enabled = false)
		assertNull(off.begin(10_000_000))
	}

	// ── Where a soul can be clicked from ──────────────────────────────

	/** An armor stand that stands in the middle of the block ([x], [y], [z]). */
	private fun stand(x: Int, y: Int, z: Int) = AABB(x + 0.25, y.toDouble(), z + 0.25, x + 0.75, y + 1.975, z + 0.75)

	/** Rough, by whole cells: the rays by the outlines are in the tests with a [BlockWorld]. */
	private fun sight(cells: WarpCells) = SoulSight { from, to -> TravelRays.lineOfSight(cells, from.x, from.y, from.z, to.x, to.y, to.z) }

	private fun find(cells: WarpCells, box: AABB, without: Set<Long> = emptySet()) = SoulStands.find(cells, sight(cells), box, without)

	private fun aim(cells: WarpCells, eye: Vec3, box: AABB) = SoulStands.aim(sight(cells), eye, box)

	@Test
	fun `stands reach the soul, see it and are not inside it`() {
		val box = stand(10, 100, 0)
		val grid = WalkGrid.floor()
		val stands = find(grid, box)
		assertTrue(stands.size > 4)
		assertFalse(stands.contains(BlockPos.asLong(10, 100, 0)))
		for (cell in stands.toLongArray()) assertNotNull(aim(grid, Vec3(BlockPos.getX(cell) + 0.5, 101.62, BlockPos.getZ(cell) + 0.5), box), BlockPos.of(cell).toShortString())
		val one = stands.first()
		assertFalse(find(grid, box, setOf(one)).contains(one))
	}

	@Test
	fun `on a slab the cell of the feet is the one the stands name`() {
		val slabs = WalkGrid.floor().box(0, 100, -10, 20, 100, 10, WalkGrid.SLAB)
		val box = stand(10, 101, 0)
		val stands = find(slabs, box)
		val cell = assertNotNull(SoulStands.cellOf(slabs, 12.5, 100.5, 0.5))
		assertTrue(stands.contains(cell), "${BlockPos.of(cell)} of ${stands.map(BlockPos::of)}")
		assertFalse(find(slabs, box, setOf(cell)).contains(cell))
	}

	@Test
	fun `a soul high up is clicked from the middle of the cells below it, one still higher from nowhere`() {
		val stands = find(WalkGrid.floor(), stand(10, 104, 0))
		assertTrue(stands.contains(BlockPos.asLong(10, 100, 0)))
		assertNotNull(aim(WalkGrid.floor(), Vec3(10.5, 101.62, 0.5), stand(10, 104, 0)))
		assertTrue(find(WalkGrid.floor(), stand(10, 105, 0)).isEmpty())
	}

	@Test
	fun `a wall hides the soul and three blocks are the limit`() {
		val box = stand(10, 100, 0)
		val eye = Vec3(12.5, 101.62, 0.5)
		assertNotNull(aim(WalkGrid.floor(), eye, box))
		assertNull(aim(WalkGrid.floor().box(11, 100, -2, 11, 104, 2), eye, box))
		assertNotNull(aim(WalkGrid.floor(), Vec3(13.7, 101.62, 0.5), box))
		assertNull(aim(WalkGrid.floor(), Vec3(13.8, 101.62, 0.5), box))
	}

	private fun sight(world: BlockWorld) = SoulSight { from, to -> world.clip(ray(from, to)).type == HitResult.Type.MISS }

	private fun ray(from: Vec3, to: Vec3) = ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty())

	/** The game's pick with the camera turned to [at]: the first block on the way, or the soul's [box] before that. */
	private fun picks(world: BlockWorld, eye: Vec3, at: Vec3, box: AABB): Boolean {
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, at.x, at.y, at.z)
		val look = EtherwarpRays.look(rotation[0], rotation[1])
		val end = eye.add(look[0] * SoulStands.REACH, look[1] * SoulStands.REACH, look[2] * SoulStands.REACH)
		val soul = box.clip(eye, end).orElse(null) ?: return false
		val block = world.clip(ray(eye, end))
		return block.type == HitResult.Type.MISS || block.location.distanceToSqr(eye) > soul.distanceToSqr(eye)
	}

	/** The feet of the simulation's armor stands are 1.25 blocks below the listed place. */
	private fun low(x: Int, y: Int, z: Int) = AABB(x + 0.25, y - 1.25, z + 0.25, x + 0.75, y + 0.725, z + 0.75)

	private val stone get() = Blocks.STONE.defaultBlockState()

	private fun stair(facing: Direction, half: Half) =
		Blocks.QUARTZ_STAIRS.defaultBlockState().setValue(StairBlock.FACING, facing).setValue(StairBlock.HALF, half)

	/** Spider's Den -198 160 -331: a niche one block high and two deep behind the corner of a cliff. */
	private fun niche(): BlockWorld {
		BlockWorld.boot()
		return BlockWorld().box(-204, 157, -336, -194, 159, -327, stone)
			.box(-204, 160, -331, -194, 163, -327, stone).box(-198, 160, -332, -194, 163, -332, stone)
			.box(-199, 160, -331, -198, 160, -331, Blocks.AIR.defaultBlockState())
	}

	/** Spider's Den -336 111 -253: under slabs, with stairs on its three open sides. */
	private fun quartz(): BlockWorld {
		BlockWorld.boot()
		val slab = Blocks.SMOOTH_QUARTZ_SLAB.defaultBlockState()
		val world = BlockWorld().box(-339, 109, -256, -333, 110, -250, stone).box(-339, 111, -256, -339, 112, -250, stone)
			.box(-338, 111, -256, -333, 112, -256, stone).box(-338, 111, -250, -333, 112, -250, stone)
			.set(-335, 111, -253, stone).set(-336, 112, -253, slab).set(-335, 112, -253, slab)
			.set(-337, 111, -253, stair(Direction.EAST, Half.BOTTOM)).set(-334, 111, -253, stair(Direction.WEST, Half.BOTTOM))
		for (z in listOf(-254, -252)) world.set(-336, 111, z, stair(Direction.EAST, Half.TOP)).set(-335, 111, z, stair(Direction.WEST, Half.BOTTOM))
		return world
	}

	@Test
	fun `past the corner of a block the look goes where the game sees the soul, well clear of the edge`() {
		val world = niche()
		val box = low(-198, 160, -331)
		for (eye in listOf(Vec3(-199.246, 161.62, -331.3), Vec3(-198.442, 161.62, -331.3))) {
			val at = assertNotNull(SoulStands.aim(sight(world), eye, box))
			for (dx in listOf(-0.03, 0.03)) for (dy in listOf(-0.03, 0.03)) assertTrue(picks(world, eye, at.add(dx, dy, 0.0), box), "$eye to $at")
		}
		val stands = SoulStands.find(world.cells, sight(world), box)
		assertFalse(stands.isEmpty())
		for (cell in stands.toLongArray()) {
			val eye = Vec3(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell) + 1.62, BlockPos.getZ(cell) + 0.5)
			assertTrue(picks(world, eye, assertNotNull(SoulStands.aim(sight(world), eye, box)), box), BlockPos.of(cell).toShortString())
		}
	}

	@Test
	fun `a soul only a corner of a cell seems to show is not gone to`() {
		val world = quartz()
		val box = low(-336, 111, -253)
		// Where the run stood: every one of them had a block in the crosshair.
		for (eye in listOf(Vec3(-336.688, 112.62, -253.518), Vec3(-336.719, 113.62, -253.178), Vec3(-336.379, 112.62, -254.339))) assertNull(SoulStands.aim(sight(world), eye, box))
		assertEquals(emptyList(), SoulStands.find(world.cells, sight(world), box).map { BlockPos.of(it).toShortString() })
	}

	@Test
	fun `a stand the soul is seen from all over the cell goes before one that needs its middle`() {
		val box = stand(0, 100, 0)
		// To the south of it something leaves only the middle of a cell free.
		val sight = SoulSight { from, _ -> from.z < 0.0 || from.x - floor(from.x) == 0.5 }
		val open = SoulStands.find(WalkGrid.floor(), sight, box)
		assertTrue(open.contains(BlockPos.asLong(0, 100, -2)) && open.all { BlockPos.getZ(it) < 0 }, open.map(BlockPos::of).toString())
		assertTrue(SoulStands.find(WalkGrid.floor(), sight, box, open).contains(BlockPos.asLong(0, 100, 2)))
	}

	@Test
	fun `a stand belongs to the soul it is nearest to`() {
		val souls = listOf(0, 2).map { FairySoul("safari_${it}_70_0", IslandType.SAFARI, BlockPos(it, 70, 0), BlockPos(it, 70, 1), emptySet(), null) }
		assertTrue(SoulStand.belongs(stand(0, 69, 0), souls[0], souls))
		assertFalse(SoulStand.belongs(stand(0, 69, 0), souls[1], souls))
		assertFalse(SoulStand.belongs(stand(0, 80, 0), souls[0], souls))
	}
}
