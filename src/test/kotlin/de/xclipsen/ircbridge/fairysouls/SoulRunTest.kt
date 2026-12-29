package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.BodyStep
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of a run, with a game that only counts ticks. */
class SoulRunTest {
	private val souls = souls(3)

	private fun souls(count: Int) = (1..count).map { FairySoul("safari_${it * 30}_70_0", IslandType.SAFARI, BlockPos(it * 30, 70, 0), BlockPos(it * 30, 70, 1), emptySet(), null) }

	private inner class Game(val profile: FairySoulProfile = FairySoulProfile(), val all: List<FairySoul> = souls) : SoulBody {
		override var tick = 1_000L
		override var x = 0.0
		override val y = 70.0
		override val z = 0.0

		/** A new one for every trip, as the bot goes to another stand each time. */
		var cells: () -> Long? = { trips.size.toLong() }
		override val cell: Long? get() = cells()
		override var counts = SoulCountWalk.Result.NONE
		override var countsProblem = ""
		override var trip = SoulBody.Trip.RUNNING
		override var tripProblem = ""
		override var clickDropped = false
		override var isBack = true

		/** Whether no way leads to a soul from where the player is. */
		var noWay: (FairySoul) -> Boolean = { false }
		override var hasNoWay = false
		override var isShutOff = false

		/** What a `/warp` out does, and where it leads. */
		var ways: (Int) -> SoulBody.Exit = { SoulBody.Exit.OUT }
		var opens = 500.0
		override var exit = SoulBody.Exit.RUNNING
		override var exitProblem = ""
		var exits = 0

		/** Ids whose way fails with this reason, that have no armor stand, or cannot be clicked from anywhere. */
		val broken = HashMap<String, String>()
		val gone = HashSet<String>()
		val hidden = HashSet<String>()

		/** Ids no look meets, wherever the bot stands. */
		val covered = HashSet<String>()

		/** What the click number so and so on a soul says; no entry: nothing. */
		var answers: (FairySoul, Int) -> SoulEvidence? = { _, _ -> SoulEvidence.CLICK }

		/** Stops the bot on the way to a soul: the player dies there. */
		val deadly = HashSet<String>()
		val trips = ArrayList<String>()
		val clicks = ArrayList<String>()
		val said = ArrayList<String>()
		var reads = 0
		var stops = 0
		private var goal: FairySoul? = null
		private var goalX = 0.0
		private var arrives = 0L
		private var next = false
		private var opensAt = -1L
		lateinit var run: SoulRun

		override fun status() = SoulLedger.status(profile, all)

		override fun readCounts() {
			reads++
			counts = SoulCountWalk.Result.RUNNING
		}

		override fun stopReading() {
			counts = SoulCountWalk.Result.NONE
			stops++
		}

		override fun goNear(soul: FairySoul) = go(soul, "near")

		/** Whether a way leads to a place in reach of a soul no way leads next to. */
		var inReach: (FairySoul) -> Boolean = { false }
		override fun goInReach(soul: FairySoul) = go(soul, "reach")

		override fun goAlong(soul: FairySoul, at: BlockPos, isExact: Boolean) = go(soul, if (isExact) "cell" else "leg", at.x)

		override fun move(points: List<BodyStep>) = go(goal!!, "move", points.last().x.toInt())

		override fun etherwarp(onto: BlockPos) = go(goal!!, "warp", onto.x)

		/** How it ends to dig: the reason not to go on, and whether that is so everywhere. */
		var digEnd: () -> Pair<DigSteps.State, String> = { DigSteps.State.DONE to "" }
		override var hasBoom = true
		private var dug = Long.MAX_VALUE
		override val digging: DigSteps.State get() = if (tick < dug) DigSteps.State.RUNS else digEnd().first
		override val digProblem: String get() = digEnd().second

		override fun dig(step: SoulStep.Dig) {
			trips += (if (step.isBoom) "boom " else "dig ") + step.blocks.joinToString(",") { it.x.toString() }
			goal = null
			dug = tick + 30
		}

		override fun isLoaded(at: BlockPos): Boolean = true

		/** How to get to one of the souls. */
		var recipe: SoulRecipe? = null
		var recipes: Map<String, SoulRecipe> = emptyMap()

		/** Blocks. */
		var seesFrom = 5

		override fun sees(soul: FairySoul) = soul.id !in gone && kotlin.math.abs(x - soul.at.x) < seesFrom

		/** The kinds of stands a soul has; no entry: any middle of a cell. How many ticks the steps to a spot take, and who never gets there. */
		val kinds = HashMap<String, Set<SoulBody.Stand>>()
		val offSpot = HashSet<String>()
		var steps = 0

		/** Why the body does not get where it goes by itself, or etherwarps; empty: it does. */
		var brokenMoves = ""

		/** Whether there is a place of the kind outside of these cells, and the kinds asked for. */
		var has: (SoulBody.Stand, Set<Long>) -> Boolean = { _, _ -> true }
		val asked = ArrayList<SoulBody.Stand>()

		/** The body fell off its spot or is in lava. */
		var fallen: () -> Boolean = { false }
		override val isOffSpot: Boolean get() = fallen()

		/** How many ticks a way takes. */
		var way = 20

		override fun goToStand(soul: FairySoul, stand: SoulBody.Stand, without: Set<Long>): Boolean {
			asked += stand
			if (!has(stand, without)) return false
			if (soul.id in hidden && without.size >= 2) return false
			if (stand !in (kinds[soul.id] ?: setOf(SoulBody.Stand.MIDDLE))) return false
			go(soul, if (stand == SoulBody.Stand.MIDDLE) "stand" else stand.name.lowercase())
			return true
		}

		override fun step(soul: FairySoul): Boolean {
			steps++
			return soul.id !in offSpot && tick >= arrives + 15
		}

		private fun go(soul: FairySoul, what: String, x: Int = soul.at.x) {
			trips += "$what $x"
			goal = soul
			goalX = x.toDouble()
			arrives = tick + way
			trip = SoulBody.Trip.RUNNING
		}

		override fun click(soul: FairySoul): SoulBody.Click {
			if (soul.id in gone) return SoulBody.Click.NO_STAND
			if (soul.id in hidden) return SoulBody.Click.NOT_YET
			if (soul.id in covered) return SoulBody.Click.NO_SIGHT
			clicks += soul.id
			next = true
			return SoulBody.Click.SENT
		}

		override fun getOut(souls: List<FairySoul>) {
			exits++
			exit = SoulBody.Exit.RUNNING
			opensAt = tick + 40
		}

		override fun hold() {
			opensAt = -1
		}

		override fun say(text: String) {
			said += text
		}

		override fun taken(soul: FairySoul, by: SoulEvidence, clicks: Int, ticks: Long) = Unit

		fun step() {
			tick++
			val goal = goal
			if (goal != null && trip == SoulBody.Trip.RUNNING && tick >= arrives) {
				when {
					(trips.last().startsWith("move") || trips.last().startsWith("warp")) && brokenMoves.isNotEmpty() -> {
						trip = SoulBody.Trip.FAILED
						tripProblem = brokenMoves
					}
					goal.id in broken || noWay(goal) && !(trips.last().startsWith("reach") && inReach(goal)) -> {
						trip = SoulBody.Trip.FAILED
						hasNoWay = goal.id !in broken
						tripProblem = broken[goal.id].orEmpty()
					}
					goal.id in deadly -> {
						this.goal = null
						x = 0.0
						run.onDeath()
					}
					else -> {
						trip = SoulBody.Trip.ARRIVED
						x = goalX
					}
				}
			}
			if (tick == opensAt) {
				exit = ways(exits)
				if (exit == SoulBody.Exit.OUT) x = opens
			}
			run.tick()
			if (!next) return
			next = false
			val soul = all.first { it.id == clicks.last() }
			val by = answers(soul, clicks.count { it == soul.id }) ?: return
			SoulLedger.found(profile, soul, by, tick * 50)
			run.onAnswer(by, soul)
		}

		fun play(readsCounts: Boolean = false, ticks: Int = 5_000): SoulRun {
			run = SoulRun(this, readsCounts) { soul -> recipe?.takeIf { it.soul === soul } ?: recipes[soul.id] }
			repeat(ticks) { if (!run.isDone) step() }
			return run
		}
	}

	private fun counted(found: Int, vararg known: Int) = FairySoulProfile().also { profile ->
		known.forEach { SoulLedger.found(profile, souls[it], SoulEvidence.ALREADY_FOUND, 0) }
		SoulLedger.count(profile, souls, found, souls.size, 1)
	}

	/** Nine souls, none found. */
	private fun many(): Game {
		val all = souls(9)
		return Game(FairySoulProfile().also { SoulLedger.count(it, all, 0, all.size, 1) }, all)
	}

	/** To the first soul: a cell, two blocks to dig, and the cell behind them. */
	private fun Game.behindBlocks(isBoom: Boolean = false) {
		val blocks = if (isBoom) listOf(BlockPos(21, 71, 0)) else listOf(BlockPos(21, 71, 0), BlockPos(21, 70, 0))
		recipe = SoulRecipe(all[0], true, listOf(SoulStep.Go(BlockPos(20, 70, 0)), SoulStep.Dig(blocks, isBoom), SoulStep.Go(BlockPos(29, 70, 0))))
	}

	@Test
	fun `behind blocks it goes to the very cell, digs, goes on and clicks`() {
		val game = Game(counted(0))
		game.behindBlocks()
		// In sight from the start, but no way leads there before it has dug.
		game.seesFrom = 25
		val run = game.play()
		assertEquals(3, run.foundNow)
		assertEquals(listOf("cell 20", "dig 21,21", "leg 29", "stand 30"), game.trips.take(4))
	}

	@Test
	fun `what does not break is not tried again`() {
		val game = Game(counted(0))
		game.behindBlocks()
		game.digEnd = { DigSteps.State.HOPELESS to "the gravel in front of it does not break" }
		val run = game.play()
		assertEquals(1, game.trips.count { it.startsWith("dig") })
		assertEquals("Safari: 2 found now, 0 already found, 1 left out: 30 70 0 (the gravel in front of it does not break).", run.summary("Safari"))
	}

	@Test
	fun `pushed off the place it digs once more, and then no more`() {
		val game = Game(counted(0))
		game.behindBlocks()
		var pushes = 1
		game.digEnd = { if (game.trips.count { it.startsWith("dig") } <= pushes) DigSteps.State.FAILED to "something took it off the way" else DigSteps.State.DONE to "" }
		assertEquals(3, game.play().foundNow)
		assertEquals(listOf("cell 20", "dig 21,21", "cell 20", "dig 21,21", "leg 29"), game.trips.take(5))

		val pushed = Game(counted(0))
		pushed.behindBlocks()
		pushes = 9
		pushed.digEnd = { DigSteps.State.FAILED to "something took it off the way" }
		assertEquals(listOf("something took it off the way"), pushed.play().leftOut.map { it.reason })
		assertEquals(2, pushed.trips.count { it.startsWith("dig") })
	}

	@Test
	fun `at most twice it digs to one soul, whatever comes after`() {
		val game = Game(counted(0))
		game.behindBlocks()
		// It closed again before the bot was through, and once the others are taken it is the same.
		game.noWay = { it === souls[0] && !game.trips.last().startsWith("cell") }
		val run = game.play()
		assertEquals(2, run.foundNow)
		assertTrue(game.trips.count { it.startsWith("dig") } == 2, "${game.trips}")
		assertTrue(run.isDone)

		val deadly = Game(counted(0))
		deadly.behindBlocks()
		deadly.digEnd = {
			if (deadly.trips.last().startsWith("dig")) {
				deadly.x = 0.0
				deadly.run.onDeath()
			}
			DigSteps.State.RUNS to ""
		}
		val end = deadly.play()
		assertEquals(2, deadly.trips.count { it.startsWith("dig") })
		assertEquals(listOf("digging there 2 times did not help"), end.leftOut.map { it.reason })
	}

	@Test
	fun `without Superboom TNT it does not even set out for a wall`() {
		val game = Game(counted(0))
		game.behindBlocks(isBoom = true)
		game.hasBoom = false
		val run = game.play()
		assertEquals(listOf("no Superboom TNT in the hotbar"), run.leftOut.map { it.reason })
		assertTrue(game.trips.none { it.endsWith(" 20") || it.startsWith("boom") }, "${game.trips}")
		assertEquals(2, run.foundNow)

		val armed = Game(counted(0))
		armed.behindBlocks(isBoom = true)
		assertEquals(3, armed.play().foundNow)
		assertEquals(listOf("cell 20", "boom 21", "leg 29"), armed.trips.take(3))
		// Gravel needs none.
		val gravel = Game(counted(0))
		gravel.behindBlocks()
		gravel.hasBoom = false
		assertEquals(3, gravel.play().foundNow)
	}

	@Test
	fun `every missing soul is taken with one click and the run ends`() {
		val game = Game(counted(0))
		val run = game.play()
		assertTrue(run.isDone)
		assertEquals(souls.map { it.id }, game.clicks)
		assertEquals(3, run.foundNow)
		assertEquals("Safari: 3 found now, 0 already found; every soul with a fixed place here is found.", run.summary("Safari"))
	}

	@Test
	fun `a found soul is never gone to`() {
		val game = Game(counted(1, 1))
		game.play()
		assertEquals(listOf(souls[0].id, souls[2].id), game.clicks)
		assertTrue(game.trips.none { it.endsWith(" 60") }, "${game.trips}")
	}

	@Test
	fun `with unsure souls it ends as soon as the count is full`() {
		// Two of the three are found, nobody knows which.
		val game = Game(counted(2))
		game.answers = { soul, _ -> if (soul === souls[1]) SoulEvidence.CLICK else SoulEvidence.ALREADY_FOUND }
		val run = game.play()
		assertEquals(listOf(souls[0].id, souls[1].id), game.clicks)
		assertEquals(1, run.foundNow)
		assertEquals(1, run.foundBefore)
	}

	@Test
	fun `a soul the trip to fails is left out at once with its reason, the rest is taken`() {
		val game = Game(counted(0))
		game.broken[souls[0].id] = "it got stuck."
		val run = game.play()
		assertEquals(listOf(souls[1].id, souls[2].id), game.clicks)
		assertEquals(1, game.trips.count { it.endsWith(" 30") })
		assertEquals("Safari: 2 found now, 0 already found, 1 left out: 30 70 0 (it got stuck).", run.summary("Safari"))
	}

	@Test
	fun `a soul no way leads to comes up once more from elsewhere`() {
		val game = Game(counted(0))
		// From the start it is behind a wall, from the others' side it is not.
		game.noWay = { it === souls[0] && game.x < 30 }
		val run = game.play()
		assertEquals(3, run.foundNow)
		assertEquals(0, game.exits)

		val shut = Game(counted(0))
		shut.noWay = { it === souls[0] }
		val end = shut.play()
		assertEquals(2, shut.trips.count { it == "near 30" })
		assertEquals("Safari: 2 found now, 0 already found, 1 left out: 30 70 0 (no way there).", end.summary("Safari"))
		assertEquals(0, shut.exits)
	}

	@Test
	fun `the last soul is tried once more from the same place`() {
		val game = Game(counted(2, 1, 2))
		var fails = 1
		game.noWay = { fails-- > 0 }
		assertEquals(1, game.play().foundNow)
	}

	@Test
	fun `two souls no way leads to from the same place are the place's fault, and it gets out`() {
		val game = many()
		// A pit around the first soul: once in there nothing else can be reached.
		game.noWay = { game.x < 40 && it !== game.all[0] }
		game.run = SoulRun(game, readsCounts = false)
		while (game.run.state != SoulRun.State.FREE) game.step()
		assertEquals(listOf("near 30", "stand 30", "near 60", "reach 60", "near 90", "reach 90"), game.trips)
		assertNull(game.run.current)
		repeat(5_000) { if (!game.run.isDone) game.step() }
		assertEquals(9, game.run.foundNow)
		assertEquals(1, game.exits)
		assertEquals("", game.run.problem)
	}

	@Test
	fun `a soul no way leads next to is taken from a place in reach of it`() {
		val game = many()
		game.noWay = { it === game.all[0] && game.x < 25 }
		game.inReach = { true }
		val run = game.play()
		assertEquals(listOf("near 30", "reach 30", "stand 30"), game.trips.take(3))
		assertEquals(9, run.foundNow)
		assertEquals(0, game.exits)
	}

	@Test
	fun `in reach but nothing to see is no way there, and looked for once only`() {
		val game = many()
		game.noWay = { it === game.all[0] }
		game.inReach = { true }
		game.gone += game.all[0].id
		val run = game.play()
		assertEquals(1, game.trips.count { it == "reach 30" })
		assertEquals(listOf("no way there"), run.leftOut.map { it.reason })
		assertEquals(8, run.foundNow)
	}

	@Test
	fun `seen from afar with no place to click it from it still gets its second try from elsewhere`() {
		val game = many()
		game.noWay = { it === game.all[0] && game.x < 25 }
		game.inReach = { true }
		// From the other side of the gap none of it can be clicked.
		game.has = { _, _ -> game.trips.last() != "reach 30" }
		val run = game.play()
		assertEquals(9, run.foundNow, run.summary("Safari"))
		assertEquals(listOf("near 30", "reach 30", "near 60"), game.trips.take(3))
		assertEquals(listOf("near 30", "stand 30"), game.trips.takeLast(2))
	}

	@Test
	fun `souls that are shut off from everywhere are not the place's fault`() {
		val game = many()
		game.noWay = { it !== game.all[0] && it.at.x < 100 }
		game.isShutOff = true
		val run = game.play()
		assertEquals(0, game.exits)
		assertEquals("", run.problem)
		assertEquals(game.all.count { it.at.x < 100 } - 1, run.leftOut.size)
	}

	@Test
	fun `souls no way led to come after the ones not tried yet, also right next to where it got out`() {
		val game = many()
		game.noWay = { game.x < 40 && it !== game.all[0] }
		// Between the two it failed at.
		game.opens = 75.0
		val run = game.play()
		assertEquals(9, run.foundNow)
		assertEquals(1, game.exits)
		assertEquals(listOf(60, 90), game.clicks.takeLast(2).map { id -> game.all.first { it.id == id }.at.x }.sorted())
	}

	@Test
	fun `what failed in the pit does not count for a soul that had failed elsewhere before`() {
		val game = many()
		// No way leads to the first soul from the start, and the second one hangs in a pit.
		game.noWay = { it === game.all[0] && game.x < 30 || it !== game.all[1] && game.x in 55.0..65.0 }
		val run = game.play()
		assertEquals(1, game.exits)
		assertEquals(9, run.foundNow, run.summary("Safari"))
		assertTrue(run.leftOut.isEmpty())
	}

	@Test
	fun `without a warp out they are left out for that reason, once each from there`() {
		val game = many()
		game.noWay = { game.x < 40 && it !== game.all[0] }
		game.ways = { SoulBody.Exit.NO_WARP }
		val run = game.play()
		assertEquals(1, run.foundNow)
		assertEquals(setOf("stuck here, no /warp leads out"), run.leftOut.map { it.reason }.toSet())
		assertEquals(8, run.leftOut.size)
		// To the first one and its stand, then next to each other one and in reach of it.
		assertEquals(18, game.trips.size)
		assertEquals("", run.problem)
	}

	@Test
	fun `it gets out three times at most and then ends with the reason`() {
		val game = many()
		game.noWay = { true }
		val run = game.play()
		assertEquals(3, game.exits)
		assertEquals("stuck again after 3 times /warp", run.problem)
		assertEquals(9, run.leftOut.size)
		val summary = run.summary("Safari")
		assertTrue(summary.startsWith("Safari: 0 found now, 0 already found, 9 left out: ") && summary.endsWith(" 70 0 (stuck again after 3 times /warp) and 4 more."), summary)
	}

	@Test
	fun `a warp that does not come off is one of the three and named in the end`() {
		val game = many()
		game.noWay = { true }
		game.ways = { SoulBody.Exit.FAILED }
		game.exitProblem = "no /warp for 60 s because of a fight"
		val run = game.play()
		assertEquals(3, game.exits)
		assertEquals("stuck here, no way out in 3 tries (no /warp for 60 s because of a fight)", run.problem)
	}

	@Test
	fun `two souls that really have no way cost one warp and not the run`() {
		val game = many()
		game.noWay = { it === game.all[0] || it === game.all[1] }
		val run = game.play()
		assertEquals(1, game.exits)
		assertEquals(7, run.foundNow)
		assertEquals(listOf("no way there", "no way there"), run.leftOut.map { it.reason })
		assertEquals("", run.problem)
	}

	@Test
	fun `a death on the way out ends it`() {
		val game = many()
		game.noWay = { game.x < 20 }
		game.run = SoulRun(game, readsCounts = false)
		while (game.run.state != SoulRun.State.FREE) game.step()
		game.run.onDeath()
		assertEquals(SoulRun.State.RESPAWN, game.run.state)
		game.x = 300.0
		game.step()
		assertEquals(SoulRun.State.PICK, game.run.state)
		repeat(5_000) { if (!game.run.isDone) game.step() }
		assertEquals(9, game.run.foundNow)
	}

	@Test
	fun `without an answer it clicks twice from each of three places, and that is no mark`() {
		val game = Game(counted(0))
		game.answers = { soul, _ -> if (soul === souls[0]) null else SoulEvidence.CLICK }
		val run = game.play()
		assertEquals(6, game.clicks.count { it == souls[0].id })
		assertEquals(3, game.trips.count { it == "stand 30" })
		assertEquals("no answer to 6 clicks", run.leftOut.single().reason)
		assertTrue(souls[0].id !in game.profile.found)
	}

	@Test
	fun `with places of every kind eight clicks are enough`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = SoulBody.Stand.entries.toSet()
		game.answers = { _, _ -> null }
		assertEquals("no answer to 8 clicks", game.play().leftOut.single().reason)
		assertEquals(listOf("near 30", "stand 30", "stand 30", "stand 30", "spot 30"), game.trips)
	}

	@Test
	fun `another place may do it`() {
		val game = Game(counted(2, 1, 2))
		game.answers = { _, _ -> if (game.trips.count { it == "stand 30" } == 2) SoulEvidence.CLICK else null }
		assertEquals(1, game.play().foundNow)
		assertEquals(3, game.clicks.size)
	}

	@Test
	fun `a second click may do it`() {
		val game = Game(counted(0))
		game.answers = { _, click -> if (click == 2) SoulEvidence.CLICK else null }
		val run = game.play()
		assertEquals(6, game.clicks.size)
		assertTrue(run.leftOut.isEmpty())
	}

	@Test
	fun `a click that was dropped does not count`() {
		val game = Game(counted(2, 1, 2))
		var dropped = 0
		game.answers = { _, _ -> if (dropped++ < 5) null.also { game.clickDropped = true } else SoulEvidence.CLICK.also { game.clickDropped = false } }
		assertEquals(1, game.play().foundNow)
	}

	@Test
	fun `a soul that is not there or never under the crosshair is left out`() {
		val game = Game(counted(0))
		game.gone += souls[0].id
		game.hidden += souls[1].id
		val run = game.play()
		assertEquals(listOf("nothing hangs there", "it never came under the crosshair"), run.leftOut.map { it.reason })
		assertEquals(1, run.foundNow)
	}

	@Test
	fun `a soul that never comes under the crosshair is given up after three places, whatever cells the feet are in`() {
		for (cell in listOf<Long?>(7L, null)) {
			val game = Game(counted(2, 1, 2))
			game.hidden += souls[0].id
			game.cells = { cell }
			val run = game.play(ticks = 600)
			assertEquals("it never came under the crosshair", run.leftOut.singleOrNull()?.reason, "feet in $cell: ${game.trips}")
			assertEquals(3, game.trips.count { it == "stand 30" })
		}
	}

	@Test
	fun `a place the soul cannot be seen from is left after a few ticks`() {
		val game = Game(counted(2, 1, 2))
		game.covered += souls[0].id
		val before = game.tick
		val run = game.play()
		assertEquals("something is in front of it from every place tried", run.leftOut.singleOrNull()?.reason)
		assertEquals(3, game.trips.count { it == "stand 30" })
		// Four trips of 20 ticks, and next to nothing at each of the three places.
		assertTrue(game.tick - before < 130, "${game.tick - before} ticks")
	}

	@Test
	fun `where no middle of a cell will do it steps to an exact spot and clicks from there`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.SPOT, SoulBody.Stand.HOP)
		game.run = SoulRun(game, readsCounts = false)
		while (game.run.state != SoulRun.State.STEP) game.step()
		assertEquals(listOf("near 30", "spot 30"), game.trips)
		assertEquals(emptyList(), game.clicks)
		repeat(100) { if (!game.run.isDone) game.step() }
		assertEquals(1, game.run.foundNow)
		assertTrue(game.steps in 10..20, "${game.steps}")
	}

	@Test
	fun `the middle of a cell comes first, then a spot and a jump, and without a free look at the head last`() {
		val order = listOf("stand 30", "spot 30", "hop 30", "part_middle 30", "part_spot 30", "part_hop 30")
		for ((index, trip) in order.withIndex()) {
			val kinds = SoulBody.Stand.entries.drop(index).toSet()
			val game = Game(counted(2, 1, 2))
			game.kinds[souls[0].id] = kinds
			assertEquals(1, game.play().foundNow)
			assertEquals(trip, game.trips.last())
			assertEquals(!kinds.first().isExact, game.steps == 0)
		}
	}

	@Test
	fun `without a way to the middle of a cell it tries a spot before the soul has none`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.MIDDLE, SoulBody.Stand.SPOT)
		game.noWay = { game.trips.last().startsWith("stand") }
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("near 30", "stand 30", "spot 30"), game.trips)
	}

	@Test
	fun `a spot the steps do not get to is a failed try, and after three the soul is left out`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.SPOT)
		game.offSpot += souls[0].id
		val before = game.tick
		val run = game.play()
		assertEquals("the exact spot to click it from was not reached", run.leftOut.single().reason)
		assertEquals(3, game.trips.count { it == "spot 30" })
		assertEquals(emptyList(), game.clicks)
		assertTrue(game.tick - before in 240..360, "${game.tick - before} ticks")
	}

	@Test
	fun `a soul that is not to be seen from the spot is tried from another`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.SPOT)
		game.covered += souls[0].id
		assertEquals("something is in front of it from every place tried", game.play().leftOut.single().reason)
		assertEquals(3, game.trips.count { it == "spot 30" })
	}

	@Test
	fun `a death on the last steps does not end it`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.SPOT)
		game.run = SoulRun(game, readsCounts = false)
		while (game.run.state != SoulRun.State.STEP) game.step()
		game.x = 0.0
		game.run.onDeath()
		repeat(300) { if (!game.run.isDone) game.step() }
		assertEquals(listOf("near 30", "spot 30", "near 30", "spot 30"), game.trips)
		assertEquals(1, game.run.foundNow)
	}

	@Test
	fun `a soul whose clicks are always dropped is left after three places`() {
		for (kind in listOf(SoulBody.Stand.MIDDLE, SoulBody.Stand.HOP)) {
			val game = Game(counted(2, 1, 2))
			game.kinds[souls[0].id] = setOf(kind)
			game.answers = { _, _ -> null.also { game.clickDropped = true } }
			val before = game.tick
			assertEquals("it never came under the crosshair", game.play().leftOut.singleOrNull()?.reason, "$kind")
			assertEquals(3, game.trips.count { !it.startsWith("near") })
			assertTrue(game.tick - before < 350, "${game.tick - before} ticks")
		}
	}

	@Test
	fun `ten minutes for a soul are over while it aims and while it waits for the answer too`() {
		for (isHidden in listOf(true, false)) {
			val game = Game(counted(2, 1, 2))
			game.way = 5_990
			if (isHidden) game.hidden += souls[0].id else game.answers = { _, _ -> null }
			assertEquals("it took too long", game.play(ticks = 13_000).leftOut.singleOrNull()?.reason)
			assertEquals(2, game.trips.size)
		}
	}

	@Test
	fun `an armor stand that goes away on the last steps is the reason`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.SPOT)
		game.offSpot += souls[0].id
		game.run = SoulRun(game, readsCounts = false)
		while (game.run.state != SoulRun.State.STEP) game.step()
		game.gone += souls[0].id
		repeat(200) { if (!game.run.isDone) game.step() }
		assertEquals("nothing hangs there", game.run.leftOut.singleOrNull()?.reason)
	}

	@Test
	fun `a body that falls off its spot or into lava leaves it at once`() {
		for (state in listOf(SoulRun.State.STEP, SoulRun.State.CLICK, SoulRun.State.ANSWER)) {
			val game = Game(counted(2, 1, 2))
			game.kinds[souls[0].id] = setOf(SoulBody.Stand.SPOT)
			game.answers = { _, _ -> null }
			game.run = SoulRun(game, readsCounts = false)
			while (game.run.state != state) game.step()
			game.fallen = { true }
			game.step()
			assertEquals(SoulRun.State.STAND, game.run.state, "$state")
			assertEquals(listOf("near 30", "spot 30", "spot 30"), game.trips)
			// The way to the next one gets it out of there.
			game.fallen = { false }
			game.answers = { _, _ -> SoulEvidence.CLICK }
			repeat(200) { if (!game.run.isDone) game.step() }
			assertEquals(1, game.run.foundNow)
		}
		// In the middle of a cell the traveler looks after the body itself.
		val game = Game(counted(2, 1, 2))
		game.fallen = { true }
		assertEquals(1, game.play().foundNow)
	}

	@Test
	fun `the cell whose middle will not do is still good for an exact spot`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.MIDDLE, SoulBody.Stand.SPOT)
		// The only cell there is.
		game.cells = { 7L }
		game.has = { _, without -> 7L !in without }
		game.covered += souls[0].id
		game.run = SoulRun(game, readsCounts = false)
		while (game.run.state != SoulRun.State.STEP && !game.run.isDone) game.step()
		game.covered.clear()
		repeat(200) { if (!game.run.isDone) game.step() }
		assertEquals(listOf("near 30", "stand 30", "spot 30"), game.trips)
		assertEquals(1, game.run.foundNow)
	}

	@Test
	fun `three bad middles do not hide an exact spot`() {
		val game = Game(counted(2, 1, 2))
		game.kinds[souls[0].id] = setOf(SoulBody.Stand.MIDDLE, SoulBody.Stand.SPOT)
		game.covered += souls[0].id
		game.run = SoulRun(game, readsCounts = false)
		while (!game.run.isDone && !game.trips.any { it == "spot 30" }) game.step()
		game.covered.clear()
		repeat(200) { if (!game.run.isDone) game.step() }
		assertEquals(listOf("near 30", "stand 30", "stand 30", "stand 30", "spot 30"), game.trips)
		assertEquals(1, game.run.foundNow)
	}

	@Test
	fun `the exact spots are looked for once after the way, when the armor stand is there`() {
		for (isLate in listOf(false, true)) {
			val game = Game(counted(2, 1, 2))
			game.has = { _, _ -> false }
			if (isLate) game.gone += souls[0].id
			game.run = SoulRun(game, readsCounts = false)
			while (game.trip != SoulBody.Trip.ARRIVED) game.step()
			repeat(15) { game.step() }
			game.gone.clear()
			repeat(100) { if (!game.run.isDone) game.step() }
			assertEquals("no place to click it from", game.run.leftOut.single().reason)
			for (kind in SoulBody.Stand.entries - SoulBody.Stand.MIDDLE) assertEquals(1, game.asked.count { it == kind }, "$kind, late $isLate")
		}
	}

	@Test
	fun `a soul that answered is not clicked again, however wrong the count is`() {
		// The count says one is found, but all three are.
		val game = Game(counted(1))
		game.answers = { _, _ -> SoulEvidence.ALREADY_FOUND }
		val run = game.play()
		assertEquals(souls.map { it.id }.sorted(), game.clicks.sorted())
		assertTrue(run.isDone)
		assertEquals(3, run.foundBefore)
	}

	@Test
	fun `a death while the menu is read drops the menu, and it is read again after the way back`() {
		val game = Game(counted(0))
		game.run = SoulRun(game, readsCounts = true)
		repeat(5) { game.step() }
		game.isBack = false
		game.run.onDeath()
		assertEquals(1, game.stops)
		repeat(50) { game.step() }
		assertEquals(1, game.reads)
		game.isBack = true
		repeat(5) { game.step() }
		assertEquals(SoulRun.State.COUNT, game.run.state)
		assertEquals(2, game.reads)
		assertEquals(emptyList(), game.trips)
		game.counts = SoulCountWalk.Result.READ
		repeat(3) { game.step() }
		assertEquals(listOf("near 30"), game.trips)
	}

	@Test
	fun `after a death it goes on with the same soul, and leaves it after three`() {
		val game = Game(counted(0))
		game.deadly += souls[1].id
		val run = game.play()
		assertEquals("you died there 3 times", run.leftOut.single().reason)
		assertEquals(3, game.trips.count { it == "near 60" })
		assertEquals(2, run.foundNow)
	}

	@Test
	fun `after a death it waits until the player is back`() {
		val game = Game(counted(0))
		game.run = SoulRun(game, readsCounts = false)
		repeat(5) { game.step() }
		game.isBack = false
		game.run.onDeath()
		repeat(100) { game.step() }
		assertEquals(SoulRun.State.RESPAWN, game.run.state)
		assertEquals(1, game.trips.size)
		game.isBack = true
		game.x = 0.0
		game.step()
		assertEquals(listOf("near 30", "near 30"), game.trips)
	}

	@Test
	fun `away for another reason than a death, it goes on with the same soul as often as it takes`() {
		val game = Game(counted(0))
		game.run = SoulRun(game, readsCounts = false)
		repeat(5) {
			repeat(5) { game.step() }
			game.isBack = false
			game.run.onAway()
			repeat(50) { game.step() }
			assertEquals(SoulRun.State.RESPAWN, game.run.state)
			game.isBack = true
			game.step()
			assertEquals(souls[0], game.run.current)
		}
		repeat(2_000) { if (!game.run.isDone) game.step() }
		assertTrue(game.run.leftOut.isEmpty())
		assertEquals(3, game.run.foundNow)
	}

	@Test
	fun `a long wait for the way back is not the soul's time`() {
		val game = Game(counted(0))
		game.run = SoulRun(game, readsCounts = false)
		repeat(5) { game.step() }
		val soul = game.run.current
		game.isBack = false
		game.run.onAway()
		repeat(12_500) { game.step() }
		game.isBack = true
		repeat(2) { game.step() }
		assertEquals(soul, game.run.current)
		repeat(2_000) { if (!game.run.isDone) game.step() }
		assertTrue(game.run.leftOut.isEmpty(), "${game.run.leftOut.map { it.reason }}")
		assertEquals(3, game.run.foundNow)
	}

	@Test
	fun `a soul an NPC sells is left out before the first step`() {
		val sold = FairySoul("safari_9_70_0", IslandType.SAFARI, BlockPos(9, 70, 0), BlockPos(9, 70, 1), setOf("coins"), null)
		val all = souls + sold
		val game = Game(FairySoulProfile().also { SoulLedger.count(it, all, 0, all.size, 1) }, all)
		val run = game.play()
		assertEquals("an NPC wants coins for it", run.leftOut.single().reason)
		assertTrue(game.trips.none { it.endsWith(" 9") }, "${game.trips}")
		assertEquals(3, run.foundNow)
	}

	@Test
	fun `an old count is read first, and a menu that fails does not stop the run`() {
		val game = Game()
		game.run = SoulRun(game, readsCounts = true)
		repeat(10) { game.step() }
		assertEquals(1, game.reads)
		assertEquals(SoulRun.State.COUNT, game.run.state)
		game.counts = SoulCountWalk.Result.FAILED
		game.countsProblem = "the Quest Log did not open"
		repeat(3) { game.step() }
		assertTrue("the Quest Log did not open" in game.said.single())
		assertEquals(listOf("near 30"), game.trips)
	}

	@Test
	fun `an answer that belongs to no soul for sure leaves it out and has the counts read again`() {
		val game = Game(counted(0))
		game.answers = { _, _ -> null }
		// Takes a while, so that the menu is not behind any more.
		game.hidden += souls[1].id
		game.run = SoulRun(game, readsCounts = false)
		while (game.clicks.isEmpty()) game.step()
		game.run.onAnswer(SoulEvidence.CLICK, null)
		assertEquals(souls[0].id, game.run.leftOut.single().soul.id)
		repeat(1_000) { if (game.reads == 0) game.step() }
		assertEquals(1, game.reads)
	}

	@Test
	fun `an unclear answer of the last soul is cleared up by the counts before the end`() {
		val game = Game(counted(2, 1, 2))
		game.answers = { _, _ -> null }
		game.run = SoulRun(game, readsCounts = false)
		while (game.clicks.isEmpty()) game.step()
		game.run.onAnswer(SoulEvidence.CLICK, null)
		repeat(1_000) { if (game.reads == 0) game.step() }
		assertEquals(SoulRun.State.COUNT, game.run.state)
		SoulLedger.count(game.profile, souls, 3, 3, game.tick * 50)
		game.counts = SoulCountWalk.Result.READ
		repeat(5) { game.step() }
		assertTrue(game.run.isDone)
	}

	@Test
	fun `the player's own click on another soul counts and does not disturb`() {
		val game = Game(counted(0))
		game.run = SoulRun(game, readsCounts = false)
		repeat(5) { game.step() }
		SoulLedger.found(game.profile, souls[2], SoulEvidence.CLICK, 5)
		game.run.onAnswer(SoulEvidence.CLICK, souls[2])
		assertEquals(souls[0], game.run.current)
		repeat(2_000) { if (!game.run.isDone) game.step() }
		assertEquals(listOf(souls[0].id, souls[1].id), game.clicks)
		assertEquals(3, game.run.foundNow)
		assertNull(game.run.current)
	}

	// ── By a recipe ───────────────────────────────────────────────────

	/** One soul at x 210, and a way with a place every ten blocks from x 0 to [end]. */
	private fun byRecipe(only: Boolean = false, end: Int = 210, vararg more: SoulStep): Game {
		val soul = FairySoul("safari_210_70_0", IslandType.SAFARI, BlockPos(210, 70, 0), BlockPos(210, 70, 1), emptySet(), null)
		val along = SoulStep.Along((0..end step 10).map { BlockPos(it, 70, 0) })
		return Game(FairySoulProfile().also { SoulLedger.count(it, listOf(soul), 0, 1, 1) }, listOf(soul)).also { it.recipe = SoulRecipe(soul, only, listOf(along, *more)) }
	}

	/** Only by the known way. */
	private fun Game.usualWayFails() {
		noWay = { trips.last().startsWith("near") }
	}

	@Test
	fun `a soul the usual way leads to does not need its recipe`() {
		val game = byRecipe()
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("near 210", "stand 210"), game.trips)
	}

	@Test
	fun `where the usual way does not lead it goes by the recipe, leg by leg`() {
		val game = byRecipe(end = 200, more = arrayOf(SoulStep.Go(BlockPos(208, 70, 0))))
		game.usualWayFails()
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("near 210", "leg 40", "leg 80", "leg 120", "leg 160", "leg 200", "leg 208", "stand 210"), game.trips)
		assertEquals(0, game.exits)
	}

	@Test
	fun `where only the recipe leads there it does not try without`() {
		val game = byRecipe(only = true)
		game.x = 150.0
		assertEquals(1, game.play().foundNow)
		// It joins the way where it is.
		assertEquals(listOf("leg 190", "leg 210", "stand 210"), game.trips)
	}

	@Test
	fun `a leg without a way is made shorter, and at a real end the soul waits as ever`() {
		val game = byRecipe()
		game.noWay = { game.trips.last().let { it.startsWith("near") || it.substringAfter(' ').toInt() > 95 } }
		val run = game.play()
		assertEquals("no way there", run.leftOut.singleOrNull()?.reason)
		assertEquals(90.0, game.x)
		val first = listOf("near 210", "leg 40", "leg 80", "leg 120", "leg 100", "leg 90", "leg 130", "leg 110", "leg 100", "reach 210")
		assertEquals(first, game.trips.take(first.size))
		// The second time from there, and not once more over the usual way or to anywhere in reach.
		assertEquals(1, game.trips.count { it.startsWith("near") })
		assertEquals(1, game.trips.count { it.startsWith("reach") })
		assertEquals(0, game.exits)
	}

	@Test
	fun `after a death it follows the recipe again from where it stands then`() {
		val game = byRecipe()
		game.usualWayFails()
		game.run = SoulRun(game, readsCounts = false) { game.recipe }
		while (game.trips.lastOrNull() != "leg 120") game.step()
		game.x = 61.0
		game.run.onDeath()
		repeat(500) { if (!game.run.isDone) game.step() }
		assertEquals(1, game.run.foundNow)
		assertEquals(listOf("leg 120", "leg 100", "leg 140"), game.trips.dropWhile { it != "leg 120" }.take(3))
	}

	@Test
	fun `an armor stand behind a wall is looked for once and then at the end of the recipe`() {
		val game = byRecipe()
		// From x 120 on it is seen, but no way leads there before the end.
		game.seesFrom = 100
		game.noWay = { game.trips.last().let { it.startsWith("near") || it.startsWith("stand") && game.x < 200 } }
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("leg 120", "stand 210", "leg 160", "leg 200", "leg 210", "stand 210"), game.trips.takeLast(6))
	}

	@Test
	fun `stuck on the usual way it goes by the recipe too, but only once`() {
		val game = byRecipe()
		val id = game.all[0].id
		game.broken[id] = "it got stuck."
		game.run = SoulRun(game, readsCounts = false) { game.recipe }
		while (game.trips.size < 2) game.step()
		assertEquals(listOf("near 210", "leg 40"), game.trips)
		game.broken.clear()
		repeat(500) { if (!game.run.isDone) game.step() }
		assertEquals(1, game.run.foundNow)
		// Stuck on that way as well, the soul is left out.
		val again = byRecipe()
		again.broken[id] = "it got stuck."
		assertEquals("it got stuck", again.play().leftOut.singleOrNull()?.reason)
		assertEquals(listOf("near 210", "leg 40"), again.trips)
	}

	@Test
	fun `what stops a leg other than a missing way ends it as before`() {
		val game = byRecipe(only = true)
		game.broken[game.all[0].id] = "it got stuck."
		assertEquals("it got stuck", game.play().leftOut.singleOrNull()?.reason)
		assertEquals(listOf("leg 40"), game.trips)
	}

	/** To x 200, from there by itself through water to 208, and on from there or not. */
	private fun throughWater(vararg more: SoulStep): Game = byRecipe(only = true).also {
		val moves = SoulStep.Move(listOf(BodyStep(204.5, 60.0, 0.5), BodyStep(208.5, 65.0, 0.5)))
		it.recipe = SoulRecipe(it.all[0], true, listOf(SoulStep.Go(BlockPos(200, 70, 0)), moves, *more))
	}

	@Test
	fun `the body goes by itself from the very cell on, and what comes next is as ever`() {
		val game = throughWater(SoulStep.Go(BlockPos(209, 65, 0)))
		// The armor stand is there all the time, but no other way leads to it.
		game.seesFrom = 500
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("cell 200", "move 208", "leg 209", "stand 210"), game.trips)
	}

	@Test
	fun `a recipe that ends with that ends where the soul is clicked from`() {
		val game = throughWater()
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("cell 200", "move 208"), game.trips)
	}

	@Test
	fun `what goes wrong there is tried once more from the start, and then the soul is left out`() {
		val once = listOf("cell 200", "move 208")
		val stuck = throughWater()
		stuck.brokenMoves = "its breath ran low"
		assertEquals("its breath ran low", stuck.play().leftOut.singleOrNull()?.reason)
		assertEquals(once + once, stuck.trips)
		// Not to be seen from there, or not held there.
		val blind = throughWater()
		blind.covered += blind.all[0].id
		assertEquals("something is in front of it from every place tried", blind.play().leftOut.singleOrNull()?.reason)
		assertEquals(once + once, blind.trips)
		val carried = throughWater()
		carried.answers = { _, _ -> null }
		carried.fallen = { carried.clicks.isNotEmpty() }
		assertEquals(0, carried.play().foundNow)
		assertEquals(once + once, carried.trips)
	}

	/** To x 200, from there by an etherwarp to 206, and on from there or not. */
	private fun byWarp(vararg more: SoulStep): Game = byRecipe(only = true).also {
		it.recipe = SoulRecipe(it.all[0], true, listOf(SoulStep.Go(BlockPos(200, 70, 0)), SoulStep.Etherwarp(BlockPos(206, 69, 0)), *more))
	}

	@Test
	fun `it etherwarps from the very cell, and what comes next is as ever`() {
		val game = byWarp(SoulStep.Move(listOf(BodyStep(208.5, 65.0, 0.5))), SoulStep.Go(BlockPos(209, 65, 0)))
		game.seesFrom = 500
		assertEquals(1, game.play().foundNow)
		assertEquals(listOf("cell 200", "warp 206", "move 208", "leg 209", "stand 210"), game.trips)
		val last = byWarp()
		assertEquals(1, last.play().foundNow)
		assertEquals(listOf("cell 200", "warp 206"), last.trips)
	}

	@Test
	fun `an etherwarp that fails is tried once more from the start, and then the soul is left out with the reason`() {
		val game = byWarp(SoulStep.Go(BlockPos(209, 65, 0)))
		game.brokenMoves = "no room to etherwarp onto 206, 69, 0"
		assertEquals("no room to etherwarp onto 206, 69, 0", game.play().leftOut.singleOrNull()?.reason)
		assertEquals(listOf("cell 200", "warp 206", "cell 200", "warp 206"), game.trips)
	}

	/** Every soul but the last one only by the body itself, into a place no way leads on from. */
	private fun pockets(): Game = many().also { game ->
		game.recipes = game.all.dropLast(1).associate { it.id to SoulRecipe(it, true, listOf(SoulStep.Go(BlockPos(it.at.x - 5, 70, 0)), SoulStep.Move(listOf(BodyStep(it.at.x + 0.5, 60.0, 0.5))))) }
		game.noWay = { game.all.dropLast(1).any { soul -> soul !== it && soul.at.x.toDouble() == game.x } }
	}

	@Test
	fun `where a recipe took the body by itself one soul without a way is enough to get out, as often as that is`() {
		val game = pockets()
		val run = game.play()
		assertEquals(9, run.foundNow, run.summary("Safari"))
		assertEquals(7, game.exits)
		assertEquals("", run.problem)
	}

	@Test
	fun `without a warp out of there it goes on as at any other place`() {
		val game = pockets()
		game.ways = { SoulBody.Exit.NO_WARP }
		val run = game.play()
		assertEquals(1, run.foundNow)
		assertEquals(setOf("stuck here, no /warp leads out"), run.leftOut.map { it.reason }.toSet())
		assertTrue(run.isDone)
	}

	@Test
	fun `a soul nothing leads to from anywhere is not a reason to get out of there`() {
		val game = pockets()
		game.isShutOff = true
		game.noWay = { it === game.all[8] }
		val run = game.play()
		assertEquals(0, game.exits)
		assertEquals(listOf(game.all[8]), run.leftOut.map { it.soul })
	}

	@Test
	fun `without an answer to three clicks from where the recipe ends it is over, and not all done again`() {
		val game = throughWater()
		game.answers = { _, _ -> null }
		assertEquals("no answer to 3 clicks", game.play().leftOut.singleOrNull()?.reason)
		assertEquals(3, game.clicks.size)
		assertEquals(listOf("cell 200", "move 208"), game.trips)
	}

	@Test
	fun `a recipe that leads no further after a move is tried once more, from outside`() {
		val game = throughWater(SoulStep.Go(BlockPos(209, 65, 0)))
		game.noWay = { game.x == 208.0 }
		game.opens = 100.0
		val run = game.play()
		assertEquals("no way there", run.leftOut.singleOrNull()?.reason)
		assertEquals(1, game.exits)
		assertEquals(listOf("cell 200", "move 208", "leg 209", "stand 210", "cell 200", "move 208", "leg 209", "stand 210"), game.trips)
	}

	@Test
	fun `out of a pit it follows the recipe from where the warp leads`() {
		val game = Game(counted(0))
		// The last soul only by the recipe, from far away; after the first one nothing is to be reached from the pit.
		game.recipe = SoulRecipe(souls[2], true, listOf(SoulStep.Along((660 downTo 90 step 10).map { BlockPos(it, 70, 0) })))
		game.noWay = { game.x < 40 && it !== souls[0] }
		val run = game.play()
		assertEquals(1, game.exits)
		assertEquals(3, run.foundNow, run.summary("Safari"))
		assertEquals(listOf("near 60", "reach 60", "leg 90", "reach 90", "leg 460", "leg 420"), game.trips.drop(2).take(6))
	}
}
