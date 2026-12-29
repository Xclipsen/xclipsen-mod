package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.WalkCells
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

	/** Writes an island of [width] by [depth] blocks whose corner is at [west], 60, [north]; [block]: 1 air, 2 stone, 3 stairs, 4 water, 5 lava, 6 a ladder on a wall to the east, 7 slime. */
	private fun island(width: Int = WIDTH, west: Int = 0, north: Int = 0, depth: Int = DEPTH, block: (x: Int, y: Int, z: Int) -> Int) {
		val names = listOf("void", "air", "stone", "oak_stairs[facing=east]", "water", "lava", "ladder[facing=west]", "slime_block")
		val states = ByteArray(HEIGHT * depth * width * 2)
		for (y in 0 until HEIGHT) for (z in 0 until depth) for (x in 0 until width) states[((y * depth + z) * width + x) * 2] = block(x, y, z).toByte()
		File(folder, "test.bin").writeBytes(states)
		File(folder, "test.json").writeText("""{"x0":$west,"y0":60,"z0":$north,"shape":[$HEIGHT,$depth,$width],"names":[${names.joinToString(",") { "\"$it\"" }}]}""")
		File(folder, "pads.csv").writeText("island,kind,block,leads_to,x1,x2,y1,y2,z1,z2,source\n")
	}

	/** A floor of stone with two flights of stairs up to a higher half. */
	private fun stairs() = island { x, y, _ ->
		val top = FLOOR + (x - STAIRS).coerceIn(0, STEPS)
		if (y < top) 2 else if (y == top && x in STAIRS until STAIRS + STEPS) 3 else 1
	}

	/** Tunnels in stone, high enough to run: [open] says where. */
	private fun tunnels(width: Int, depth: Int = DEPTH, open: (x: Int, z: Int) -> Boolean) = island(width, depth = depth) { x, y, z -> if (y in FLOOR until FLOOR + 5 && open(x, z)) 1 else 2 }

	/** How the scene [name] of [CrossScenes] ends: arrived or what failed, the reason, how far the feet are from the goal, and the events on the way. */
	private fun scene(name: String): List<String> {
		@Suppress("UNCHECKED_CAST")
		val scenes = CrossLoader(javaClass.classLoader).loadClass(CrossScenes::class.java.name).getConstructor().newInstance() as Function<String, String>
		return scenes.apply("$name\t$folder").split('\t')
	}

	/** The result lines of one walk by [places] (the stairs up and down again [from] there) on an island of [type]. */
	private fun walk(profile: String, type: IslandType = IslandType.NONE, from: String = "8,${60 + FLOOR},20", places: String = "$from;100,${60 + FLOOR + STEPS},40;10,${60 + FLOOR},50", seed: Int = 1): List<String> =
		play("profile=$profile\tseed=$seed\tplaces=$places\tlimits=600;600", type)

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
	fun `a shown walk reads like a trip of the simulation, from and to the nearest places to stand`() {
		stairs()
		val lines = play("mode=show\tprofile=p1\tseed=1\tplaces=8,${60 + FLOOR},20;100,${60 + FLOOR + STEPS + 2},40\tlimits=600\treach=1.0")
		assertTrue(lines.any { it.endsWith("PLACE goal asked=100,${60 + FLOOR + STEPS + 2},40 taken=100,${60 + FLOOR + STEPS},40") }, lines.take(5).joinToString("\n"))
		assertTrue(lines.none { "PLACE start" in it })
		val ticks = lines.single { " end arrived " in it }.substringAfter("ticks=").substringBefore(' ').toInt()
		val walked = lines.filter { "TICK 1a#1 " in it && " COAST " !in it }
		assertEquals(ticks, walked.size)
		val (x, _, z) = walked.last().substringAfter("TICK 1a#1 ").split(' ').take(3).map(String::toDouble)
		assertTrue(x in 99.0..102.0 && z in 39.0..42.0, walked.last())
	}

	@Test
	fun `up to a jump the camera turns on the run, and the feet hardly ever stand before it`() {
		// Along a ledge three blocks high, up onto it, and back the way it came.
		island { x, y, z -> if (y < FLOOR || y < FLOOR + 3 && z >= 34 && x >= 30) 2 else 1 }
		val stands = ArrayList<String>()
		for (goal in listOf(44, 60, 90)) for (seed in 1..8) {
			val lines = play("profile=p1\tseed=$seed\tplaces=8,${60 + FLOOR},20;$goal,${60 + FLOOR + 3},50\tlimits=600\ttrace=1")
			assertEquals(listOf("arrived"), legs(lines).map { it[6] }, "goal $goal seed $seed")
			assertTrue(lines.any { "LEAP done" in it }, "goal $goal seed $seed: no leap")
			lines.filterTo(stands) { it.startsWith("F\t") && "\tstand\tkeys up" in it }
		}
		// Now and then no tick of the run is good for the jump (2 of 80 walks); without the turn on the run they stand in 9 of these 24.
		assertTrue(stands.size <= 2, "${stands.size} of 24: $stands")
	}

	@Test
	fun `a chunk section knows whether it is empty`() {
		BlockWorld.boot()
		stairs()
		val terrain = CrossTerrain(folder, "test")
		fun empty(y: Int) = CrossSection.create(terrain, 0, y, 0).hasOnlyAir()
		assertTrue(!empty(48) && empty(64) && empty(112))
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
		island { x, y, z -> if (y == FLOOR - 1 && x in 40..56 && z in 12..40) 7 else if (y < FLOOR || z !in 10..50) 2 else 1 }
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
	fun `shut in, a trip takes a warp command that lands farther from the goal too`() {
		// A room without a door around 60, 70, -80; the goal is 30 blocks away, `/warp taylor` lands 72 from it, on a platform.
		island(width = 200, west = -64, north = -96) { x, y, z ->
			if (y < 10 || y < 20 && x in 118..130 && z in 10..22 && !(x in 120..128 && z in 12..20) || y < 12 && x in 88..98 && z in 50..58) 2 else 1
		}
		val leg = legs(walk("p1s", IslandType.HUB, places = "60,70,-80;90,70,-80")).single()
		assertEquals("arrived", leg[6])
		assertTrue(leg[9].toDouble() > 40.0, "flown ${leg[9]}")
		assertTrue(legs(walk("p1", IslandType.HUB, places = "60,70,-80;90,70,-80")).single()[6].startsWith("no_way"), "without the warp there is none")
	}

	@Test
	fun `a warp that is begun lands, around corners too, and is not waited for in vain`() {
		// To and fro through tunnels: every long stretch shows only once the feet are around the corner.
		tunnels(WIDTH) { x, z -> (z - 4) % 12 in 0..3 && z >= 4 && x in 3..104 || x in 100..104 && z in 4..40 && z !in 20..27 || x in 3..7 && z in 16..60 && z !in 32..39 }
		for (seed in 1..24) {
			val lines = walk("p1w", places = "50,${60 + FLOOR},5;50,${60 + FLOOR},41;10,${60 + FLOOR},50", seed = seed)
			assertEquals(listOf("arrived", "arrived"), legs(lines).map { it[6] }, lines.joinToString("\n"))
			val warps = lines.filter { it.startsWith("H\t") }.map { it.split('\t') }
			val lost = warps.filter { !it[6].startsWith("landed") }
			assertTrue(warps.size >= 6 && lost.size <= warps.size / 10, "seed $seed: ${warps.map { it[6] }}")
			assertTrue(lost.all { it[10].toInt() <= 3 }, "seed $seed: stood for nothing: $lost")
		}
	}

	@Test
	fun `up a tower no way leads to it warps, once there is mana for it, and only when it may`() {
		island { x, y, z -> if (y < FLOOR || y < FLOOR + 12 && x in 96..104 && z in 28..36) 2 else 1 }
		for (name in listOf("tower", "tower without mana", "tower with a soul")) {
			val (status, reason, off, events, height) = scene(name)
			assertEquals("ARRIVED", status, "$name: $reason $events")
			assertTrue(off.toDouble() < 3.5 && height.toDouble() > 75.9, "$name: $off blocks off at $height, $events")
		}
		assertTrue(legs(walk("p1w", places = "8,${60 + FLOOR},32;100,${72 + FLOOR},32")).single()[6].startsWith("no_way"))
	}

	@Test
	fun `over a gap too wide for one warp it takes the pillar in it`() {
		island(176) { x, y, z -> if (y < FLOOR && (x < 40 || x > 146) || y < FLOOR + 3 && x in 88..98 && z in 27..37) 2 else 1 }
		val (status, reason, _, events) = scene("gap")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(Regex("WARP landed").findAll(events).count() >= 2, events)
	}

	@Test
	fun `out of a room with a window high up it warps, and then goes on to a goal far away`() {
		island(176) { x, y, z ->
			val wall = x in 6..18 && z in 26..38 && !(x in 7..17 && z in 27..37)
			if (y < FLOOR || wall && y < 18 && !(x == 18 && z in 31..33 && y in FLOOR + 8..FLOOR + 10) || y == 18 && x in 6..18 && z in 26..38) 2 else 1
		}
		val (status, reason, _, events) = scene("room")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("WARP landed" in events, events)
	}

	@Test
	fun `a long way to where the warp out begins is not dropped for a next leg`() {
		island(176) { x, y, z ->
			val wall = x in 50..110 && z in 26..46 && !(x in 51..109 && z in 27..45) || x == 66 && z in 27..43
			if (y < FLOOR || wall && y < 18 && !(x == 50 && z in 28..30 && y in FLOOR + 8..FLOOR + 10) || y in 18..19 && x in 50..110 && z in 26..46) 2 else 1
		}
		val (status, reason, _, events) = scene("long room")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("WARP landed" in events, events)
	}

	@Test
	fun `a warp that ends over a ledge beside a pit comes down on it`() {
		// A step down to the last two blocks before the pit: the warp often ends a block over them, with the run still in the keys.
		val low = FLOOR + 6
		island { x, y, z -> if (z in 18..22 && y >= (if (x > LEDGE) 1 else if (x > LEDGE - 2) low else low + 1)) 1 else 2 }
		for (seed in 1..60) {
			val lines = play("profile=p1w\tseed=$seed\tplaces=${20 + seed % 25},${61 + low},20;${LEDGE - 1},${60 + low},20\tlimits=600\ttrace=1")
			val lowest = lines.filter { it.startsWith("T\t") }.minOf { it.split('\t')[3].toDouble() }
			assertTrue(lowest >= 60 + low, "seed $seed: down to $lowest\n" + lines.joinToString("\n"))
		}
	}

	@Test
	fun `a warp that ends the way leaves the feet on a goal of one cell`() {
		// The transmission comes down on the goal or a block beside it, with the run still in the keys.
		island { _, y, _ -> if (y < FLOOR) 2 else 1 }
		for (blocks in 16..60) {
			val lines = play("profile=p1w\tseed=$blocks\treach=0\tplaces=8,${60 + FLOOR},10;${8 + blocks},${60 + FLOOR},${10 + blocks % 30}\tlimits=600")
			val walk = lines.first { it.startsWith("W\t") }.split('\t')
			assertEquals("arrived", walk[6], lines.joinToString("\n"))
			assertTrue(walk[13].toInt() > 0, "no warp: $walk")
			assertTrue(walk[23].toDouble() < 0.8, "$blocks blocks: came to rest ${walk[23]} from the middle of the goal\n" + lines.joinToString("\n"))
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
		tunnels(176) { x, z -> x in 3..59 && z in 2..4 }
		val (status, reason, off, events) = scene("leg")
		assertTrue("REPLAN attributes changed" in events, events)
		assertEquals("NO_WAY", status)
		assertTrue("no way leads closer" in reason, reason)
		assertTrue(off.toDouble() < 109.5, "$off blocks from the goal, the wall is 109 away")
	}

	@Test
	fun `a goal shut off in the loaded world gets one look at the rest and no tour`() {
		// The goal's room has no door, but nobody knows what is a chunk behind it. The tunnel beside it leads on out of sight, to a dead end 110 blocks from the start.
		tunnels(176) { x, z -> x in 3..170 && z in 2..4 || x in 80..84 && z in 20..24 }
		val (status, reason, off, events) = scene("closed")
		assertEquals("NO_WAY", status, "$reason $events")
		assertTrue(off.toDouble() < 45.0, "gave up $off blocks from the start: $events")
	}

	@Test
	fun `for a goal shut off well inside the loaded world it goes nowhere`() {
		// The same with a room two chunks inside of what is known. It may set off before the chunks around are looked up.
		tunnels(176, depth = 80) { x, z -> x in 3..170 && z in 2..4 || x in 80..84 && z in 36..40 }
		val end = scene("shut off")
		val (status, reason, off, events) = end
		assertEquals("NO_WAY", status, "$reason $events")
		assertEquals(listOf("true", "false"), end.takeLast(2), "nothing leads there from anywhere, and the tunnel goes on: $reason")
		assertTrue("no way leads to" in reason, reason)
		assertTrue(off.toDouble() < 12.0, "gave up $off blocks from the start: $events")
	}

	@Test
	fun `feet in a hole and a goal in another are both shut off`() {
		tunnels(176, depth = 80) { x, z -> x in 58..62 && z in 2..4 || x in 80..84 && z in 36..40 }
		val end = scene("shut off")
		val (status, reason, _, events) = end
		assertEquals("NO_WAY", status, "$reason $events")
		assertEquals(listOf("true", "true"), end.takeLast(2), "$reason $events")
	}

	@Test
	fun `leaps up a ledge and over a gap on the run`() {
		// A ledge of three blocks at x 40, and in the ground on it a gap six blocks wide with steps out of it far off.
		island { x, y, z ->
			val gap = x in 66..71
			if (y < if (x < 40) FLOOR else if (gap) FLOOR + ((z - 55).coerceIn(0, 3)) else FLOOR + 3) 2 else 1
		}
		val (status, reason, off, events) = scene("leaps")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(off.toDouble() < 1.5, "$off blocks from the goal")
		assertEquals(2, Regex("LEAP done").findAll(events).count(), events)
		assertTrue("REPLAN" !in events && "FALL" !in events, events)
	}

	@Test
	fun `a leap that lands two blocks below its edge is no fall`() {
		// From the top of a jump with Jump Boost IV that is over six blocks down; a fall counts from the ground it left.
		island { x, y, z -> if (y < if (x < 40) FLOOR + 6 else if (x in 40..45) FLOOR + 1 + (z - 55).coerceIn(0, 3) else FLOOR + 4) 2 else 1 }
		val (status, reason, off, events) = scene("leap down")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(off.toDouble() < 1.5, "$off blocks from the goal")
		assertTrue("LEAP done" in events, events)
		assertTrue("REPLAN" !in events && "FALL" !in events, events)
	}

	@Test
	fun `what comes up on a ladder waits until the feet are off it`() {
		island { x, y, z -> if (y < FLOOR || x >= 40 && y < FLOOR + 9) 2 else if (x == 39 && z == 10 && y < FLOOR + 9) 6 else 1 }
		val (status, reason, off, events) = scene("climb")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(off.toDouble() < 1.5, "$off blocks from the new goal: $events")
		assertEquals(1, Regex("CLIMB start").findAll(events).count(), events)
		assertTrue(events.indexOf("CLIMB done") in 0 until events.lastIndexOf("TRIP start"), events)
	}

	/** The scene [name] goes as it should over one climb; how often a transmission landed on it. */
	private fun climb(name: String): Int {
		val (status, reason, off, events) = scene(name)
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue(off.toDouble() < 1.5, "$off blocks from the goal: $events")
		assertEquals(1, Regex("CLIMB done").findAll(events).count(), events)
		assertTrue("REPLAN" !in events && "FALL" !in events && "CLIMB failed" !in events, events)
		return Regex("landed \\S+ on the climb").findAll(events).count()
	}

	/** A wall from one side of the island to the other, 16 high under a ceiling, with a ladder up its west face. */
	private fun ladder() = island { x, y, z ->
		val wall = FLOOR + 16
		if (y < FLOOR || y >= wall + 3 || x in 50..58 && y < wall) 2 else if (z == 10 && x == 49 && y < wall) 6 else 1
	}

	@Test
	fun `goes up a ladder by transmission`() {
		ladder()
		assertEquals(2, climb("ladder"))
	}

	@Test
	fun `goes on up a ladder by hand when the mana is gone`() {
		ladder()
		assertEquals(1, climb("ladder without mana"))
	}

	@Test
	fun `waits on a rung for the late answer to a click`() {
		ladder()
		assertEquals(2, climb("ladder late"))
	}

	@Test
	fun `in the Rift the leech spares a long way round, once and only with the mana for it`() {
		// Three blocks up at x 40, the steps far off.
		island { x, y, z -> if (y < if (x < 40) FLOOR + (if (z >= 55) (x - 37).coerceAtLeast(0) else 0) else FLOOR + 3) 2 else 1 }
		for ((name, warps) in listOf("leech" to 1, "leech with a reserve" to 0, "leech without mana" to 0)) {
			val (status, reason, off, events) = scene(name)
			assertEquals("ARRIVED", status, "$name: $reason $events")
			assertTrue(off.toDouble() < 3.5, "$name: $off blocks from the goal: $events")
			assertEquals(warps, Regex("AOTV landed").findAll(events).count(), "$name: $events")
			// Without the mana nothing is clicked either: the server would only turn it down.
			assertTrue("refused" !in events && "FALL" !in events, "$name: $events")
		}
	}

	@Test
	fun `goes down a narrow shaft by transmission`() {
		// One block wide through sixteen of stone into a tunnel, too narrow for the feet at Speed 400 by hand.
		island { x, y, z -> if (y >= FLOOR + 16 || y in FLOOR..FLOOR + 1 && x in 4..40 && z == 10) if (x == 40 && z == 10 && y < FLOOR + 2) 6 else 1 else if (x == 40 && z == 10 && y >= FLOOR) 6 else 2 }
		assertTrue(climb("shaft") > 0)
	}

	@Test
	fun `comes up from under a pier and swims through a canal`() {
		// Ten wide and three deep from one side of the island to the other, the pier low enough over it to hold a body down.
		island { x, y, z ->
			val top = FLOOR + (x - STAIRS).coerceIn(0, STEPS)
			if (x in 20..29 && y in 1 until FLOOR) 4 else if (y < top || y == top && x in 20..29 && z in 16..22) 2 else if (y == top && x in STAIRS until STAIRS + STEPS) 3 else 1
		}
		val lines = walk("p1", from = "25,61,19")
		val legs = legs(lines)
		assertEquals(listOf("arrived", "arrived"), legs.map { it[6] }, lines.joinToString("\n"))
		assertTrue(legs.all { it[7].toInt() < 400 }, "through ten blocks of water: ${legs.map { it[7] }}")
	}

	/** A path of three blocks between two lakes of lava. */
	private fun causeway() = island { _, y, z -> if (y >= FLOOR) 1 else if (y == 0 || z in 29..31) 2 else 5 }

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
	fun `falling towards lava with nothing in reach it warps up, out from under a path too, and from there back onto it`() {
		island { _, y, z -> if (y == 0 || y == FLOOR + 15 && z in 29..31) 2 else if (y < FLOOR) 5 else 1 }
		for (from in listOf("lava ravine", "under the path")) {
			val (status, reason, _, events) = scene(from)
			assertEquals("ARRIVED", status, "$from: $reason $events")
			assertTrue("SCROLL" !in events, events)
		}
	}

	@Test
	fun `out of a pool in the air it goes off its open side, not through where it is thin`() {
		for (thin in listOf(true, false)) {
			// Two blocks of water over air, or one on the straight way from the bank; the only gap in the wall behind it is aside.
			island { x, y, z ->
				val room = z in 28..34
				when {
					y < FLOOR -> 2
					x > 45 -> 1
					x == 45 -> if (z == 33) 1 else 2
					!room -> 2
					y >= FLOOR + 10 -> 1
					x < 40 -> 2
					y == FLOOR + 9 -> 4
					x == 40 -> 2
					else -> if (y == FLOOR + 8 && !(thin && x == 41 && z < 32)) 4 else 1
				}
			}
			val (status, reason, _, events) = scene("pool")
			assertEquals("ARRIVED", status, "thin $thin: $reason $events")
			assertTrue("REPLAN" !in events, "thin $thin: $events")
		}
	}

	@Test
	fun `with no way out of the lava a trip takes one warp command, and the second time it ends`() {
		// A lake of 40 by 40 blocks in the Hub's place; `/warp taylor` lands beside it, on a platform.
		island(width = 200, west = -64, north = -96) { x, y, z ->
			if (x in 120..159 && z in 0..39 && y in 1 until 10) 5 else if (y < 10 || y < 12 && x in 88..98 && z in 50..58) 2 else 1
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
			if (y < FLOOR - 2 || y < FLOOR && land) 2 else if (y == FLOOR - 2) (if (x == 60 && z in spots) 2 else 4) else 1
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
	fun `a goal right beside lava is run up to and stood on`() {
		island { x, y, _ -> if (y >= FLOOR) 1 else if (x < 60 || y == 0) 2 else 5 }
		val places = "8,${60 + FLOOR},20;59,${60 + FLOOR},20;30,${60 + FLOOR},44;59,${60 + FLOOR},50;59,${60 + FLOOR},8"
		for (profile in listOf("p1", "p4", "p7", "p1w")) for (seed in 1..4) {
			val lines = play("profile=$profile\tseed=$seed\tplaces=$places\tlimits=600;600;600;600\ttrace=1")
			val legs = lines.filter { it.startsWith("W\t") }.map { it.split('\t')[6] }
			assertEquals(List(4) { "arrived" }, legs, "$profile, seed $seed")
			val feet = lines.filter { it.startsWith("T\t") }.map { it.split('\t') }
			assertTrue(feet.any { it[2].toDouble() > 59.0 } && feet.all { it[3].toDouble() >= 60.0 + FLOOR }, "$profile, seed $seed: into the lava")
		}
	}

	@Test
	fun `a planned drop beside lava is no fall into it`() {
		island { x, y, z -> if (x < 40) { if (y < FLOOR + 14) 2 else 1 } else if (y >= FLOOR) 1 else if (y == 0 || x in 40..42) 2 else 5 }
		val (status, reason, _, events) = scene("lava below")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("LAVA" !in events, events)
	}

	@Test
	fun `a deep fall onto the rim of a pool is a fall`() {
		island { x, y, _ -> if (y >= FLOOR) 1 else if (x in 21..30 && y > 0) 4 else 2 }
		val (status, reason, _, events) = scene("rim")
		assertEquals("FALL", status, "$reason $events")
		assertTrue("fell 17.0 blocks" in reason, reason)
	}

	@Test
	fun `nothing is planned on the way up from under a pier`() {
		// Eight blocks back to its only open side: that takes longer than a trip waits for ground.
		island { x, y, z -> if (z < 50 && x in 10..26 && y in 1 until FLOOR) 4 else if (y < FLOOR || y == FLOOR && z < 50 && x in 19..27) 2 else 1 }
		for (name in listOf("lid", "diver")) {
			val (status, reason, off, events) = scene(name)
			assertEquals("ARRIVED", status, "$name: $reason $events")
			assertTrue(off.toDouble() < 3.5, "$off blocks from the goal")
		}
	}

	@Test
	fun `stands on the ground of a lake, comes up for air and gets out again`() {
		island { x, y, _ -> if (y >= 10) 1 else if (x in 12..40 && y in 2..9) 4 else 2 }
		for (name in listOf("seabed", "seabed with warps")) {
			val (status, reason, off, events) = scene(name)
			assertEquals("ARRIVED", status, "$name: $reason $events")
			assertTrue(off.toDouble() < 3.5, "$off blocks from the goal")
			assertTrue(Regex("DIVE stands").findAll(events).count() >= 4 && "AIR goes up" in events && "DROWNS" !in events, "$name: $events")
		}
	}

	@Test
	fun `comes up through a hole in the ice and climbs out of it`() {
		island { x, y, z -> if (y >= 10) 1 else if (x in 12..40 && y in 2..9 && (y < 9 || x == 24 && z == 32)) 4 else 2 }
		for (name in listOf("ice", "ice ahead", "ice aside")) {
			val (status, reason, _, events) = scene(name)
			assertEquals("ARRIVED", status, "$name: $reason $events")
			val ticks = Regex("WATER_OUT \\S+ after (\\d+)t").find(events)?.groupValues?.get(1)?.toInt()
			assertTrue("STALL" !in events && ticks != null && ticks < 80, "$name: $events")
		}
	}

	@Test
	fun `pushed away down there it comes back to the cell`() {
		island { x, y, _ -> if (y >= 10) 1 else if (x in 12..40 && y in 2..9) 4 else 2 }
		val (status, reason, off, events) = scene("seabed pushed")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("DIVE off" in events && off.toDouble() < 0.5, "$off blocks off: $events")
	}

	@Test
	fun `pushed under a ledge on its way down it still goes to the cell, not to other water`() {
		island { x, y, _ -> if (y > 10 || y == 10 && x != 27) 1 else if (x in 12..40 && y in 2..9) 4 else 2 }
		val (status, reason, off, events) = scene("seabed ledge")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("DIVE rises" !in events.substringBefore("DIVE stands") && "DIVE off" !in events && off.toDouble() < 0.5, "$off blocks off: $events")
	}

	@Test
	fun `carried off into deep water after it arrived it goes back before its air is up`() {
		island { x, y, _ -> if (y >= 10) 1 else if (x in 12..40 && y in 2..9) 4 else 2 }
		val (status, reason, off, events) = scene("seabed drifted")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("DROWNS" !in events && off.toDouble() < 1.5, "$off blocks off: $events")
	}

	@Test
	fun `gives up at the bottom of a well once it breathes, or at once when the air does not last for that`() {
		// 20 blocks of water between walls that reach higher than it.
		island { x, y, z -> if (x in 22..30 && z in 28..36) { if (y in 1..20) 4 else if (y == 0) 2 else 1 } else if (y < 10 || x in 21..31 && z in 27..37) 2 else 1 }
		val surface = 81.0
		for (name in listOf("well", "well without air")) {
			val ended = scene(name)
			assertEquals("NO_WAY", ended[0], "$name: $ended")
			assertEquals(name == "well", ended[4].toDouble() + WalkCells.EYE_HEIGHT > surface - 0.2, "$name: $ended")
			assertTrue("DROWNS" !in ended[3], "$name: $ended")
		}
	}

	@Test
	fun `a module that ended by itself leaves the body at the surface until the player takes over`() {
		island { x, y, _ -> if (y >= 10) 1 else if (x in 12..40 && y in 2..9) 4 else 2 }
		val events = scene("module ends")[3]
		assertTrue("DROWNS" !in events && "KEYS false" in events, events)
		assertTrue(Regex("KEYS true at (\\S+)").find(events)?.let { it.groupValues[1].trimEnd(',').toDouble() > 68.0 } == true, events)
	}

	@Test
	fun `a long swim comes up for air`() {
		island(176) { x, y, _ -> if (y >= 10) 1 else if (x in 12..160 && y in 2..9) 4 else 2 }
		val (status, reason, _, events) = scene("channel")
		assertEquals("ARRIVED", status, "$reason $events")
		assertTrue("DROWNS" !in events, events)
	}

	private companion object {
		const val WIDTH = 128
		const val DEPTH = 64
		const val HEIGHT = 24
		const val FLOOR = 4
		const val STAIRS = 50
		const val LEDGE = 90
		const val STEPS = 8
	}
}
