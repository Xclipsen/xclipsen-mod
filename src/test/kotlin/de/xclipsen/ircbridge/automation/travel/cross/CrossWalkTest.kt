package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.IslandType
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The offline crossings on a small made-up island: they still know everything the walker reads from the game. */
class CrossWalkTest {
	@TempDir
	lateinit var folder: File

	/** Writes an island of [width] by [DEPTH] blocks whose corner is at [west], 60, [north]; [block]: 1 air, 2 stone, 3 stairs, 4 slime, 5 water, 6 lava. */
	private fun island(width: Int = WIDTH, west: Int = 0, north: Int = 0, block: (x: Int, y: Int, z: Int) -> Int) {
		val names = listOf("void", "air", "stone", "oak_stairs[facing=east]", "slime_block", "water", "lava")
		val states = ByteArray(HEIGHT * DEPTH * width * 2)
		for (y in 0 until HEIGHT) for (z in 0 until DEPTH) for (x in 0 until width) states[((y * DEPTH + z) * width + x) * 2] = block(x, y, z).toByte()
		File(folder, "test.bin").writeBytes(states)
		File(folder, "test.json").writeText("""{"x0":$west,"y0":60,"z0":$north,"shape":[$HEIGHT,$DEPTH,$width],"names":[${names.joinToString(",") { "\"$it\"" }}]}""")
		File(folder, "pads.csv").writeText("island,kind,block,leads_to,x1,x2,y1,y2,z1,z2,source\n")
	}

	/** A floor of stone with two flights of stairs up to a higher half. */
	private fun stairs() = island { x, y, _ ->
		val top = FLOOR + (x - STAIRS).coerceIn(0, STEPS)
		if (y < top) 2 else if (y == top && x in STAIRS until STAIRS + STEPS) 3 else 1
	}

	/** Tunnels in stone, high enough to run: [open] says where. */
	private fun tunnels(width: Int, open: (x: Int, z: Int) -> Boolean) = island(width) { x, y, z -> if (y in FLOOR until FLOOR + 5 && open(x, z)) 1 else 2 }

	/** How the scene [name] of [CrossScenes] ends: arrived or what failed, the reason, how far the feet are from the goal, and the events on the way. */
	private fun scene(name: String): List<String> {
		@Suppress("UNCHECKED_CAST")
		val scenes = CrossLoader(javaClass.classLoader).loadClass(CrossScenes::class.java.name).getConstructor().newInstance() as Function<String, String>
		return scenes.apply("$name\t$folder").split('\t')
	}

	/** The result lines of one walk by [places] (the stairs up and down again [from] there) on an island of [type]. */
	private fun walk(profile: String, type: IslandType = IslandType.NONE, from: String = "8,${60 + FLOOR},20", places: String = "$from;100,${60 + FLOOR + STEPS},40;10,${60 + FLOOR},50"): List<String> =
		play("profile=$profile\tseed=1\tplaces=$places\tlimits=600;600", type)

	/** The lines of [CrossWorker] for a walk on an island of [type]; [job]: its profile, seed, places and limits. */
	private fun play(job: String, type: IslandType = IslandType.NONE): List<String> {
		@Suppress("UNCHECKED_CAST")
		val worker = CrossLoader(javaClass.classLoader).loadClass(CrossWorker::class.java.name).getConstructor().newInstance() as Function<String, String>
		return worker.apply("folder=$folder\tterrain=test\tisland=test\tdimension=overworld\ttype=$type\tpads=$folder/pads.csv\tid=1a\t$job").lines()
	}

	/** The fields of the legs of such a walk. */
	private fun legs(lines: List<String>): List<List<String>> = lines.filter { it.startsWith("W\t") }.map { it.split('\t') }

	@Test
	fun `walks there and back over stairs, the same every time`() {
		stairs()
		val first = walk("p1")
		val legs = legs(first)
		assertEquals(listOf("arrived", "arrived"), legs.map { it[6] }, first.joinToString("\n"))
		assertTrue(legs.all { it[7].toInt() < 200 }, "95 blocks take about 90 ticks at a run: ${legs.map { it[7] }}")
		assertEquals(first, walk("p1"))
	}

	@Test
	fun `warps on the way`() {
		stairs()
		val legs = legs(walk("p1w"))
		assertEquals(listOf("arrived", "arrived"), legs.map { it[6] })
		assertTrue(legs.sumOf { it[13].toInt() } > 0, "95 blocks are long enough for a warp")
	}

	@Test
	fun `slime in no list is walked around, there and back`() {
		// The patch fills the middle of a hall, eight blocks stay free on one side of it.
		island { x, y, z -> if (y == FLOOR - 1 && x in 40..56 && z in 12..40) 4 else if (y < FLOOR || z !in 10..50) 2 else 1 }
		File(folder, "pads.csv").appendText("test,exit,slime_block,anywhere,40,56,${59 + FLOOR},${59 + FLOOR},12,40,test\n")
		for (profile in listOf("p1", "p1w")) {
			val lines = walk(profile, places = "8,${60 + FLOOR},26;100,${60 + FLOOR},26;8,${60 + FLOOR},26")
			assertEquals(listOf("arrived", "arrived"), legs(lines).map { it[6] }, "$profile: $lines")
		}
	}

	@Test
	fun `a warp command is sent where it saves time and not for a short way`() {
		// A plain in the Hub's place; `/warp stonks` lands on it at -36.5 70 -81.5.
		island(width = 420, west = -64, north = -112) { _, y, _ -> if (y < 10) 2 else 1 }
		val places = "340,70,-80;-20,70,-80;60,70,-80"
		for (profile in listOf("p1s", "p1ws")) {
			val legs = legs(walk(profile, IslandType.HUB, places = places))
			assertEquals(listOf("arrived", "arrived"), legs.map { it[6] }, profile)
			assertTrue(legs[0][9].toDouble() > 100.0, "$profile: flown ${legs[0][9]}")
			assertTrue(legs[0][7].toInt() < 150, "$profile: 360 blocks take about 310 ticks at a run and 200 with the AOTV, not ${legs[0][7]}")
			if (profile == "p1s") assertEquals("0", legs[1][13], "80 blocks are walked")
		}
	}

	@Test
	fun `stuck for good a trip takes one warp command, and stuck again it ends`() {
		// The feet get no further than x 40; `/warp taylor` lands behind that, on a platform.
		island(width = 200, west = -64, north = -96) { x, y, z -> if (y < 10 || y < 12 && x in 88..98 && z in 50..58) 2 else 1 }
		for ((name, end) in listOf("held" to "ARRIVED", "held again" to "STUCK")) {
			val (status, reason, _, events) = scene(name)
			assertEquals(end, status, "$name: $reason $events")
			assertEquals(1, Regex("SCROLL landed").findAll(events).count(), "$name: $events")
			assertTrue(events.indexOf("STALL 4") in 0 until events.indexOf("SCROLL landed"), "$name: the feet try to get out first: $events")
		}
	}

	@Test
	fun `a goal found while a warp flies is where the trip ends`() {
		// One tunnel to the first goal, and off it another one to the new goal.
		tunnels(WIDTH) { x, z -> z in 8..12 || x in 88..92 && z in 8..58 }
		val (status, reason, off, events) = scene("turn")
		assertTrue(events.indexOf("TRIP new goal") in 0 until events.indexOf("landed"), "not in flight: $events")
		assertEquals("ARRIVED", status, reason)
		assertTrue(off.toDouble() < 1.5, "$off blocks from the new goal: $events")
	}

	@Test
	fun `feet that get nowhere are warped out standing`() {
		tunnels(WIDTH) { _, z -> z in 8..12 }
		val (status, reason, off, events) = scene("stuck")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(off.toDouble() < 1.5, "$off blocks from the goal: $events")
		assertTrue("WARP landed" in events, events)
	}

	@Test
	fun `a trip on a known way goes on in legs when a new one leads out of the loaded world`() {
		// Six tunnels to and fro up to the goal, which begin beside the start; the first one also leads on to the east, out of sight.
		tunnels(176) { x, z ->
			val row = (z - 2) / 4
			z in 2..24 && (x in 3..66 && ((z - 2) % 4 != 3 || (if (row % 2 == 0) x <= 5 else x >= 64)) || x in 67..170 && z <= 4)
		}
		val (status, reason, off, events) = scene("border")
		assertTrue("REPLAN attributes changed" in events, events)
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(off.toDouble() < 1.5, "$off blocks from the goal")
	}

	@Test
	fun `a leg is walked to its end when nothing leads on from there yet`() {
		tunnels(128) { x, z -> x in 3..59 && z in 2..4 }
		val (status, reason, off, events) = scene("leg")
		assertTrue("REPLAN attributes changed" in events, events)
		assertEquals("NO_WAY", status)
		assertTrue("no way leads closer" in reason, reason)
		assertTrue(off.toDouble() < 41.5, "$off blocks from the goal, the wall is 41 away")
	}

	@Test
	fun `comes up from under a pier and swims through a canal`() {
		// Ten wide and three deep from one side of the island to the other, the pier low enough over it to hold a body down.
		island { x, y, z ->
			val top = FLOOR + (x - STAIRS).coerceIn(0, STEPS)
			if (x in 20..29 && y in 1 until FLOOR) 5 else if (y < top || y == top && x in 20..29 && z in 16..22) 2 else if (y == top && x in STAIRS until STAIRS + STEPS) 3 else 1
		}
		val lines = walk("p1", from = "25,61,19")
		val legs = legs(lines)
		assertEquals(listOf("arrived", "arrived"), legs.map { it[6] }, lines.joinToString("\n"))
		assertTrue(legs.all { it[7].toInt() < 400 }, "through ten blocks of water: ${legs.map { it[7] }}")
	}

	/** A path of three blocks between two lakes of lava. */
	private fun causeway() = island { _, y, z -> if (y >= FLOOR) 1 else if (y == 0 || z in 29..31) 2 else 6 }

	@Test
	fun `pushed into lava it warps out, on a way on foot too, and goes on`() {
		causeway()
		val (status, reason, _, events) = scene("lava")
		assertEquals("ARRIVED", status, "$reason $events")
		val ticks = Regex("LAVA_OUT \\S+ after (\\d+)t").find(events)?.groupValues?.get(1)?.toInt()
		assertTrue("LAVA_IN" in events && ticks != null && ticks <= 25, events)
	}

	@Test
	fun `pushed into lava twice it stops`() {
		causeway()
		val (status, reason, _, events) = scene("lava again")
		assertEquals("LAVA", status, "$reason $events")
		assertTrue("twice within 2 minutes" in reason, reason)
	}

	@Test
	fun `without an AOTV it swims out of the lava`() {
		causeway()
		val (status, reason, _, events) = scene("lava without wand")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("LAVA_OUT" in events, events)
	}

	@Test
	fun `with no way out of the lava a trip takes one warp command, and the second time it ends`() {
		// A lake of 40 by 40 blocks in the Hub's place; `/warp taylor` lands beside it, on a platform.
		island(width = 200, west = -64, north = -96) { x, y, z ->
			if (x in 120..159 && z in 0..39 && y in 1 until 10) 6 else if (y < 10 || y < 12 && x in 88..98 && z in 50..58) 2 else 1
		}
		for ((name, end) in listOf("lake" to "ARRIVED", "lake again" to "LAVA")) {
			val (status, reason, _, events) = scene(name)
			assertEquals(end, status, "$name: $reason $events")
			assertEquals(1, Regex("SCROLL landed").findAll(events).count(), "$name: $events")
			// Ten ticks of looking, thirty until the teleport, a jump with the key still down, and a moment on the ground.
			val ticks = Regex("LAVA_OUT \\S+ after (\\d+)t").find(events)?.groupValues?.get(1)?.toInt()
			assertTrue("LAVA_IN" in events && ticks != null && ticks <= 80, "$name: $events")
		}
	}

	@Test
	fun `steps down onto a single block at the water's edge without a dance around it`() {
		// The shore runs along x = 60, a step above the water; in it one block each, beside a straight bank or in a corner of it.
		val spots = listOf(8, 16, 24, 32, 40, 48, 56)
		island { x, y, z ->
			val land = x < 60 || x == 60 && z % 16 == 9
			if (y < FLOOR - 2 || y < FLOOR && land) 2 else if (y == FLOOR - 2) (if (x == 60 && z in spots) 2 else 5) else 1
		}
		val places = "50,${60 + FLOOR},4;" + spots.joinToString(";") { "60,${59 + FLOOR},$it;${40 + it % 5},${60 + FLOOR},${it + 3}" }
		for (profile in listOf("p1", "p4", "p6")) for (seed in 1..4) {
			val lines = play("profile=$profile\tseed=$seed\tplaces=$places\tlimits=${spots.joinToString(";") { "600;600" }}\ttrace=1")
			val legs = lines.filter { it.startsWith("W\t") }.map { it.split('\t')[6] }
			assertEquals(spots.flatMap { listOf("arrived", "arrived") }, legs, "$profile, seed $seed")
			assertEquals(emptyList(), lines.filter { " STALL " in it }, "$profile, seed $seed")
		}
	}

	@Test
	fun `a planned drop beside lava is no fall into it`() {
		island { x, y, z -> if (x < 40) { if (y < FLOOR + 14) 2 else 1 } else if (y >= FLOOR) 1 else if (y == 0 || x in 40..42) 2 else 6 }
		val (status, reason, _, events) = scene("lava below")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("LAVA" !in events, events)
	}

	@Test
	fun `a deep fall onto the rim of a pool is a fall`() {
		island { x, y, _ -> if (y >= FLOOR) 1 else if (x in 21..30 && y > 0) 5 else 2 }
		val (status, reason, _, events) = scene("rim")
		assertEquals("FALL", status, "$reason $events")
		assertTrue("fell 17.0 blocks" in reason, reason)
	}

	@Test
	fun `nothing is planned on the way up from under a pier`() {
		// Eight blocks back to its only open side: that takes longer than a trip waits for ground.
		island { x, y, z -> if (z < 50 && x in 10..26 && y in 1 until FLOOR) 5 else if (y < FLOOR || y == FLOOR && z < 50 && x in 19..27) 2 else 1 }
		for (name in listOf("lid", "diver")) {
			val (status, reason, off, events) = scene(name)
			assertEquals("ARRIVED", status, "$name: $reason $events")
			assertTrue(off.toDouble() < 3.5, "$off blocks from the goal")
		}
	}

	private companion object {
		const val WIDTH = 128
		const val DEPTH = 64
		const val HEIGHT = 24
		const val FLOOR = 4
		const val STAIRS = 50
		const val STEPS = 8
	}
}
