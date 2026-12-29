package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.FakeMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.travel.BodyStep
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of a run over all islands, with a game that only counts ticks and a Tia with a menu. */
class IslandRunTest {
	private inner class Game(vararg missing: Pair<IslandType, Int>) : IslandBody, SoulBody, TiaBody {
		val profile = FairySoulProfile()

		init {
			for (island in FairySouls.islands) {
				val souls = FairySouls.on(island)
				val open = missing.toMap()[island] ?: 0
				souls.drop(open).forEach { SoulLedger.found(profile, it, SoulEvidence.ALREADY_FOUND, 0) }
				SoulLedger.count(profile, souls, souls.size - open, souls.size, 1)
			}
		}

		override var tick = 1_000L
		var at: IslandType? = IslandType.HUB
		override val here: IslandType? get() = at
		override var x = 0.0
		override var y = 70.0
		override var z = 0.0
		override val cell: Long? get() = ways.size.toLong()
		override val isBack: Boolean get() = at == island
		private var island = IslandType.HUB
		lateinit var run: IslandRun

		// ── The guide ──
		override var counts = SoulCountWalk.Result.NONE
		override val countsProblem = ""
		var reads = 0

		override fun readCounts() {
			reads++
			counts = SoulCountWalk.Result.RUNNING
		}

		override fun stopReading() {
			counts = SoulCountWalk.Result.NONE
		}

		// ── Trips ──
		/** Islands no trip can lead to. */
		val blocked = HashMap<IslandType, String>()

		/** How the next trips to an island end, instead of getting there. */
		val failures = HashMap<IslandType, ArrayDeque<IslandTrip.Failure>>()
		val travels = ArrayList<IslandType>()
		private var target: IslandTrip.Target? = null
		private var lands = 0L
		override var travel = IslandTrip.State.IDLE
		override var travelFailure: IslandTrip.Failure? = null
		override var travelProblem = ""

		override fun travel(target: IslandTrip.Target) {
			assertFalse(isAtSpot, "leaves for ${target.label} with the keys of a spot down")
			travels += target.island
			this.target = target
			lands = tick + 30
			travel = IslandTrip.State.GOING
			trip = SoulBody.Trip.RUNNING
			goal = null
		}

		private fun land(target: IslandTrip.Target) {
			val failure = failures[target.island]?.removeFirstOrNull()
			if (failure != null) {
				travel = IslandTrip.State.FAILED
				travelFailure = failure
				travelProblem = "no luck with ${target.label}"
				return
			}
			at = target.island
			travel = IslandTrip.State.ARRIVED
		}

		var asides = 0
		override fun stepAside() {
			asides++
		}

		override val isAside = true

		// ── Souls ──
		override fun souls(island: IslandType) = SoulLedger.status(profile, FairySouls.on(island))

		override fun collect(island: IslandType): SoulRun {
			this.island = island
			return SoulRun(this, readsCounts = false) { null }
		}

		val collected = ArrayList<IslandType>()

		override fun collected(island: IslandType, run: SoulRun) {
			collected += island
		}

		override fun status() = souls(island)
		override var trip = SoulBody.Trip.RUNNING
		override val tripProblem = "no way there"
		override val clickDropped = false

		/** An island no way leads on from where the bot stands, and how often it got out by `/warp`. */
		var trap: IslandType? = null
		var exits = 0
		override val hasNoWay get() = trip == SoulBody.Trip.FAILED
		override val isShutOff get() = false
		override val exit = SoulBody.Exit.OUT
		override val exitProblem = ""

		override fun getOut(souls: List<FairySoul>) {
			exits++
		}

		private var goal: FairySoul? = null
		private var arrives = 0L
		val ways = ArrayList<String>()
		val clicks = ArrayList<FairySoul>()

		/** What happens in the tick of so many clicks. */
		val events = HashMap<Int, () -> Unit>()

		/** Islands whose souls can only be clicked from an exact spot, and whether the bot steps to one or stands at it. */
		val spots = HashSet<IslandType>()
		var isAtSpot = false
			private set
		private var steps = 0
		override val isOffSpot = false

		override fun step(soul: FairySoul): Boolean {
			isAtSpot = true
			return ++steps % 10 == 0
		}

		override fun goNear(soul: FairySoul) = go(soul)
		override fun goInReach(soul: FairySoul) = go(soul)

		override fun goAlong(soul: FairySoul, at: BlockPos, isExact: Boolean) = error("there is no recipe")

		override fun isLoaded(at: BlockPos): Boolean = error("there is no recipe")

		override fun move(points: List<BodyStep>) = error("there is no recipe")
		override fun dig(step: SoulStep.Dig) = error("there is no recipe")
		override val digging = DigSteps.State.DONE
		override val digProblem = ""
		override val hasBoom = false

		override fun etherwarp(onto: BlockPos) = error("there is no recipe")

		private fun go(soul: FairySoul) {
			assertEquals(soul.island, at, "walks to ${soul.id} from another island")
			isAtSpot = false
			ways += soul.id
			goal = soul
			arrives = tick + 5
			trip = if (soul.island == trap) SoulBody.Trip.FAILED else SoulBody.Trip.RUNNING
		}

		override fun sees(soul: FairySoul) = at == soul.island && abs(x - soul.place.x) < 3 && abs(z - soul.place.z) < 3

		override fun goToStand(soul: FairySoul, stand: SoulBody.Stand, without: Set<Long>): Boolean {
			if (stand != (if (soul.island in spots) SoulBody.Stand.SPOT else SoulBody.Stand.MIDDLE)) return false
			go(soul)
			return true
		}

		private var clicked: FairySoul? = null

		override fun click(soul: FairySoul): SoulBody.Click {
			clicks += soul
			clicked = soul
			return SoulBody.Click.SENT
		}

		override fun hold() {
			isAtSpot = false
		}

		val said = ArrayList<String>()

		override fun say(text: String) {
			said += text
		}

		override fun taken(soul: FairySoul, by: SoulEvidence, clicks: Int, ticks: Long) = Unit

		// ── Tia ──
		/** Souls she would take, before this run. */
		var waiting = 0
		var knows = true
		val menus = FakeMenuWorld()
		override val exchange = TiaExchange(menus) { said += "log: $it" }
		var talks = 0

		override fun unspent(foundNow: Int) = TiaExchange.unspent(if (knows) waiting + foundNow else null, foundNow)

		override fun visitTia() = TiaVisit(this)

		override fun goToTia() {
			assertEquals(IslandType.HUB, at)
			assertFalse(isAtSpot)
			goal = null
			trip = SoulBody.Trip.ARRIVED
		}

		override val seesTia get() = at == IslandType.HUB

		override fun goToTiaStand(without: Set<Long>) = true

		override fun clickTia(): SoulBody.Click {
			talks++
			menus.later { menus.show("Fairy", listOf(souls())) }
			return SoulBody.Click.SENT
		}

		private fun souls() = MenuItem(22, "Exchange Fairy Souls", listOf("Fairy Souls: ${waiting + clicks.size}/5"))

		init {
			menus.onClick = {
				menus.later(6) {
					waiting -= 5
					menus.open?.let { menu -> menus.put(menu.id, 22, souls()) }
				}
			}
		}

		// ── Time ──
		fun start(only: IslandType? = null, islands: Set<IslandType> = FairySouls.islands, readsCounts: Boolean = false): Game {
			val order = IslandOrder(::souls, { blocked[it.island] }, { true })
			run = IslandRun(this, only, if (only != null) setOf(only) else islands, order, readsCounts)
			return this
		}

		fun step() {
			tick++
			menus.advance()
			exchange.tick(menus.tick * 50L)
			target?.takeIf { travel == IslandTrip.State.GOING && tick >= lands }?.let(::land)
			goal?.takeIf { trip == SoulBody.Trip.RUNNING && tick >= arrives }?.let {
				x = it.place.x
				y = it.place.y
				z = it.place.z
				trip = SoulBody.Trip.ARRIVED
			}
			run.tick()
			val soul = clicked ?: return
			clicked = null
			SoulLedger.found(profile, soul, SoulEvidence.CLICK, tick * 50)
			run.onAnswer(SoulEvidence.CLICK, soul)
			events.remove(clicks.size)?.invoke()
		}

		fun play(ticks: Int = 20_000): Game {
			repeat(ticks) { if (!run.isDone) step() }
			assertTrue(run.isDone, run.statusText())
			return this
		}
	}

	private val hub = IslandType.HUB
	private val end = IslandType.THE_END
	private val galatea = IslandType.GALATEA

	@Test
	fun `one island after another, and Tia at the end`() {
		val game = Game(hub to 2, end to 3, galatea to 1).start().play()
		assertEquals(listOf(hub, end, galatea), game.collected)
		assertEquals(listOf(end, galatea, hub), game.travels)
		assertEquals(6, game.run.foundNow)
		assertEquals("going to Hub (2), The End (3), Galatea (1).", game.said.first())
		assertEquals("Tia took 5 Fairy Souls, 1 left.", game.said.last())
		assertEquals(listOf("all in all 6 found now on 3 islands, 0 souls left out."), game.run.summary())
		assertEquals("", game.run.problem)
	}

	@Test
	fun `on one island it stays there and says what waits for Tia`() {
		val game = Game(end to 6, hub to 1).apply { at = end }.start(only = end).play()
		assertEquals(listOf(end), game.collected)
		assertTrue(game.travels.isEmpty())
		assertEquals("6 souls or more to exchange at Tia the Fairy in the Hub.", game.said.last())
		assertTrue(game.run.summary().isEmpty())
	}

	@Test
	fun `on the Hub alone it goes to her on foot`() {
		val game = Game(hub to 5).start(only = hub).play()
		assertTrue(game.travels.isEmpty())
		assertEquals("Tia took 5 Fairy Souls, 0 left.", game.said.last())
	}

	@Test
	fun `stuck on one island the run ends and says so, in a row it goes on with the next`() {
		val alone = Game(end to 9).apply { at = end; trap = end }.start(only = end).play()
		assertEquals(3, alone.exits)
		assertEquals("stuck again after 3 times /warp", alone.run.problem)
		val row = Game(end to 9, galatea to 1).apply { trap = end }.start().play()
		assertEquals(listOf(end, galatea), row.collected)
		assertEquals("", row.run.problem)
		assertTrue(row.said.any { "stuck again after 3 times /warp" in it }, "${row.said}")
	}

	@Test
	fun `given up on the way back to the only island it says why`() {
		val game = Game(end to 3).apply { at = end }
		game.events[1] = { game.at = hub }
		game.failures[end] = ArrayDeque(List(9) { IslandTrip.Failure.BLOCKED })
		game.start(only = end).play()
		assertEquals("no luck with The End", game.run.problem)
	}

	@Test
	fun `fewer than five are no reason to go to her`() {
		val game = Game(end to 2).apply { waiting = 1 }.start().play()
		assertEquals(listOf(end), game.travels)
		assertEquals(0, game.talks)
		// 14 before and 2 now: 4 of them cannot have been exchanged, so one more run is needed.
		assertEquals(6, TiaExchange.unspent(16, 2))
		assertEquals(4, TiaExchange.unspent(14, 0))
		assertEquals(2, TiaExchange.unspent(null, 2))
		assertEquals(3, TiaExchange.unspent(3, 3))
	}

	@Test
	fun `only the chosen islands are gone to`() {
		val game = Game(hub to 1, end to 3, galatea to 1).start(islands = setOf(galatea)).play()
		assertEquals(listOf(galatea), game.collected)
		assertEquals(listOf(galatea), game.travels)
	}

	@Test
	fun `an island without a warp is named and left out, the rest goes on`() {
		val game = Game(hub to 1, IslandType.SPIDER_DEN to 5, galatea to 1)
		game.blocked[IslandType.SPIDER_DEN] = "no unlocked warp leads to Spider's Den (/warp spider)"
		game.start().play()
		assertEquals(listOf(hub, galatea), game.collected)
		assertTrue("Left out: Spider's Den (no unlocked warp" in game.said.first(), game.said.first())
		assertTrue("not done: Spider's Den (no unlocked warp" in game.run.summary().last())
	}

	@Test
	fun `what turns out to be locked is planned again, and left out once nothing leads there`() {
		val game = Game(end to 3, galatea to 1)
		game.failures[end] = ArrayDeque(listOf(IslandTrip.Failure.NO_WARP, IslandTrip.Failure.NO_WARP))
		game.start().play()
		assertEquals(listOf(end, end, end, galatea), game.travels)
		assertEquals(listOf(end, galatea), game.collected)
		val stubborn = Game(end to 3, galatea to 1)
		stubborn.failures[end] = ArrayDeque(List(20) { IslandTrip.Failure.NO_WARP })
		stubborn.start().play()
		assertEquals(4, stubborn.travels.count { it == end })
		assertEquals(listOf(galatea), stubborn.collected)
	}

	@Test
	fun `Hypixel turning warps down twice ends the run, once only leaves the island out`() {
		val game = Game(end to 3, galatea to 1)
		game.failures[end] = ArrayDeque(listOf(IslandTrip.Failure.REFUSED))
		game.start().play()
		assertEquals(listOf(galatea), game.collected)
		assertEquals("", game.run.problem)
		val closed = Game(end to 3, galatea to 1, IslandType.THE_PARK to 1)
		for (island in FairySouls.islands) closed.failures[island] = ArrayDeque(listOf(IslandTrip.Failure.REFUSED))
		closed.start().play()
		assertEquals(2, closed.travels.size)
		assertTrue(closed.run.problem.startsWith("no luck with"))
	}

	@Test
	fun `a fight is left before the next try, and not for ever`() {
		val game = Game(end to 1)
		game.failures[end] = ArrayDeque(List(2) { IslandTrip.Failure.BLOCKED })
		game.start().play()
		assertEquals(2, game.asides)
		assertEquals(listOf(end), game.collected)
		game.failures[end] = ArrayDeque(List(9) { IslandTrip.Failure.BLOCKED })
		val stuck = Game(end to 1)
		stuck.failures[end] = ArrayDeque(List(9) { IslandTrip.Failure.BLOCKED })
		stuck.start().play()
		assertEquals(3, stuck.travels.size)
		assertTrue(stuck.run.problem.isNotEmpty())
	}

	@Test
	fun `after a restart it goes back to the island and the soul it was after`() {
		val game = Game(end to 3)
		game.events[1] = {
			game.at = null
			game.run.onAway()
		}
		game.start()
		repeat(400) { game.step() }
		assertEquals(SoulRun.State.RESPAWN, game.run.souls?.state)
		val next = assertNotNull(game.run.souls)
		game.at = hub
		game.play()
		assertEquals(listOf(end, end), game.travels)
		assertEquals(listOf(end), game.collected)
		assertEquals(3, next.foundNow)
		assertTrue(next.leftOut.isEmpty())
	}

	@Test
	fun `an exact spot is let go before every trip, and at once by a restart or a death there`() {
		val game = Game(hub to 2, end to 3).apply { spots += listOf(hub, end) }.start()
		for (state in listOf(SoulRun.State.STEP, SoulRun.State.CLICK)) {
			repeat(2_000) { if (game.at != end || !game.isAtSpot || game.run.souls?.state != state) game.step() }
			assertEquals(state, game.run.souls?.state)
			assertTrue(game.isAtSpot)
			game.at = if (state == SoulRun.State.STEP) null else hub
			if (state == SoulRun.State.STEP) game.run.onAway() else game.run.onDeath()
			assertFalse(game.isAtSpot, "$state")
			repeat(5) { game.step() }
			game.at = hub
		}
		game.play()
		assertEquals(listOf(hub, end), game.collected)
		assertEquals(5, game.run.foundNow)
		assertEquals("Tia took 5 Fairy Souls, 0 left.", game.said.last())
	}

	@Test
	fun `a death that leads to another island is followed by a trip back`() {
		val game = Game(end to 2).apply { at = end }
		game.events[1] = {
			game.at = hub
			game.run.onDeath()
		}
		game.start(only = end).play()
		assertEquals(listOf(end), game.travels)
		assertEquals(2, game.run.foundNow)
		assertTrue("back to The End." in game.said)
	}

	@Test
	fun `without a way back the island ends with what was found there`() {
		val game = Game(end to 3, galatea to 1)
		game.events[1] = {
			game.at = hub
			game.failures[end] = ArrayDeque(listOf(IslandTrip.Failure.NOT_FROM_HERE))
			game.run.onDeath()
		}
		game.start().play()
		assertEquals(listOf(end, end, galatea), game.travels)
		assertEquals(listOf(end, galatea), game.collected)
		assertEquals(2, game.run.foundNow)
		assertTrue(game.said.any { it.startsWith("The End: 1 found now") }, "${game.said}")
		assertTrue("not done: The End (no luck" in game.run.summary().single())
	}

	@Test
	fun `a warp that turns out to be locked on the way back is planned once more`() {
		fun died(locks: Int): Game {
			val game = Game(end to 3, galatea to 1)
			game.events[1] = {
				game.at = hub
				game.failures[end] = ArrayDeque(List(locks) { IslandTrip.Failure.NO_WARP })
				game.run.onDeath()
			}
			return game.start().play()
		}
		val again = died(1)
		assertEquals(listOf(end, end, end, galatea), again.travels)
		assertEquals(4, again.run.foundNow)
		assertEquals(listOf("all in all 4 found now on 2 islands, 0 souls left out."), again.run.summary())
		val gone = died(9)
		assertEquals(listOf(end, end, end, galatea), gone.travels)
		assertEquals(2, gone.run.foundNow)
		assertTrue("not done: The End (no luck" in gone.run.summary().single())
	}

	@Test
	fun `the counts are read once before the first island, again after a death meanwhile`() {
		val game = Game(hub to 1, end to 1).start(readsCounts = true)
		repeat(20) { game.step() }
		assertEquals(1, game.reads)
		assertTrue(game.said.isEmpty())
		game.at = null
		game.run.onDeath()
		repeat(20) { game.step() }
		assertEquals(1, game.reads)
		game.at = hub
		repeat(20) { game.step() }
		assertEquals(2, game.reads)
		game.counts = SoulCountWalk.Result.READ
		game.play()
		assertEquals(2, game.reads)
		assertEquals(listOf(hub, end), game.collected)
	}

	@Test
	fun `taken away from Tia it comes back to her`() {
		val game = Game(hub to 1).apply { waiting = 9 }.start()
		while (game.talks == 0) game.step()
		repeat(12) { game.step() }
		game.at = galatea
		game.menus.serverClose()
		game.run.onAway()
		game.play()
		assertEquals(listOf(hub), game.travels)
		assertEquals(2, game.talks)
		assertTrue(game.waiting + 1 < 5)
		assertTrue(game.said.last().startsWith("Tia took "), game.said.last())
	}

	@Test
	fun `the place for the HUD`() {
		val game = Game(hub to 1, end to 3, galatea to 1).start()
		assertNull(game.run.place)
		repeat(5) { game.step() }
		assertEquals("Hub, 1 of 3", game.run.place)
		while (game.travels.isEmpty()) game.step()
		assertEquals("The End, 2 of 3", game.run.place)
		assertEquals("To another island", game.run.label)
		assertFalse(game.run.isBetween)
	}
}
