package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.FakeMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The exchange at Tia the Fairy: her menu ([TiaExchange]) and the visit around it ([TiaVisit]). */
class TiaTest {
	private inner class Hub(var souls: Int) : TiaBody {
		override var tick = 100L
		override val cell: Long? get() = stands.toLong()
		override var trip = SoulBody.Trip.ARRIVED
		override var tripProblem = "stuck"
		override var clickDropped = false
		override var seesTia = true
		val menus = FakeMenuWorld()
		val log = ArrayList<String>()
		override val exchange = TiaExchange(menus) { log += it }
		var clicks = 0
		var stands = 0
		var click = SoulBody.Click.SENT

		/** What a click on her opens, by its number; null: she only talks. */
		var opens: (Int) -> Pair<String, List<MenuItem>>? = { "Fairy" to listOf(MenuItem(4, " ", emptyList()), item()) }

		/** What an exchange does to her menu. */
		var after: (Int) -> Unit = { menus.put(it, 22, item()) }
		var takes = true

		fun item(count: Int = souls) = MenuItem(22, "Exchange Fairy Souls", listOf("Exchange your Fairy Souls!", "", "Fairy Souls: $count/5", "", "Next Reward:"))

		init {
			menus.onClick = {
				val id = menus.open?.id ?: 0
				menus.later(8) {
					if (takes) souls -= 5
					after(id)
				}
			}
		}

		override fun hold() = Unit
		override fun say(text: String) = Unit
		override fun goToTia() = Unit

		override fun goToTiaStand(without: Set<Long>): Boolean {
			stands++
			return true
		}

		override fun clickTia(): SoulBody.Click {
			if (click != SoulBody.Click.SENT) return click
			clicks++
			opens(clicks)?.let { (title, items) -> menus.later { menus.show(title, items) } }
			return click
		}

		val visit = TiaVisit(this)

		fun step() {
			tick++
			menus.advance()
			exchange.tick(menus.tick * 50L)
			visit.tick()
		}

		fun play(ticks: Int = 3_000): String {
			repeat(ticks) { if (!visit.isDone) step() }
			assertTrue(visit.isDone, "${visit.state} ${exchange.statusText()}")
			return visit.outcome
		}
	}

	@Test
	fun `everything is exchanged in one menu that stays open`() {
		val hub = Hub(23)
		assertEquals("Tia took 20 Fairy Souls, 3 left.", hub.play())
		assertEquals(4, hub.menus.clicks.size)
		assertEquals(1, hub.clicks)
		assertNull(hub.menus.open)
	}

	@Test
	fun `a menu that closes after every exchange is opened again`() {
		val hub = Hub(12)
		hub.after = { hub.menus.serverClose() }
		assertEquals("Tia took 10 Fairy Souls, 2 left.", hub.play())
		assertEquals(2, hub.menus.clicks.size)
		assertEquals(3, hub.clicks)
	}

	@Test
	fun `with fewer than five nothing is clicked`() {
		val hub = Hub(4)
		assertEquals("nothing to exchange at Tia the Fairy (4 left).", hub.play())
		assertTrue(hub.menus.clicks.isEmpty())
	}

	@Test
	fun `an unknown menu ends it with what it shows in the log, without a click`() {
		val hub = Hub(9)
		hub.opens = { "Tia the Fairy" to listOf(MenuItem(13, "Fairy Souls: 9", listOf("Click to exchange!"))) }
		val outcome = hub.play()
		assertTrue("\"Tia the Fairy\" is not the known one" in outcome, outcome)
		assertTrue("'Fairy Souls: 9'" in hub.log.single() && "Click to exchange!" in hub.log.single(), hub.log.single())
		assertTrue(hub.menus.clicks.isEmpty())
		assertNull(hub.menus.open)
	}

	@Test
	fun `the known menu without its count is unknown too`() {
		val hub = Hub(9)
		hub.opens = { "Fairy" to listOf(MenuItem(22, "Exchange Fairy Souls", listOf("Click to exchange!"))) }
		assertTrue("is not the known one" in hub.play())
		assertTrue(hub.menus.clicks.isEmpty())
	}

	@Test
	fun `one exchange is never clicked twice, and an answer that changes nothing ends it`() {
		val hub = Hub(9)
		hub.takes = false
		assertTrue("Tia did not take the souls" in hub.play())
		assertEquals(1, hub.menus.clicks.size)
		val closing = Hub(9)
		closing.takes = false
		closing.after = { closing.menus.serverClose() }
		assertTrue("Tia did not take the souls" in closing.play())
		assertEquals(2, closing.menus.clicks.size)
	}

	@Test
	fun `the first time she only talks`() {
		val hub = Hub(5)
		val shown = hub.opens
		hub.opens = { if (it == 1) null else shown(it) }
		assertEquals("Tia took 5 Fairy Souls, 0 left.", hub.play())
		assertEquals(2, hub.clicks)
		val mute = Hub(5)
		mute.opens = { null }
		assertTrue("Tia's menu did not open" in mute.play())
		assertEquals(3, mute.clicks)
	}

	@Test
	fun `the player closing the menu ends it`() {
		val hub = Hub(50)
		while (hub.menus.clicks.size < 2) hub.step()
		hub.menus.escape()
		val outcome = hub.play()
		assertTrue("Tia's menu was closed" in outcome, outcome)
		assertEquals(1, hub.clicks)
	}

	@Test
	fun `no way, no Tia and no line of sight are named`() {
		val far = Hub(9).apply { trip = SoulBody.Trip.FAILED }
		far.seesTia = false
		assertTrue("no way to her (stuck)" in far.play())
		val gone = Hub(9).apply { seesTia = false }
		assertTrue("she is not at 119 65 147" in gone.play())
		val hidden = Hub(9).apply { click = SoulBody.Click.NOT_YET }
		assertTrue("never came under the crosshair" in hidden.play())
		assertEquals(3, hidden.stands)
	}

	@Test
	fun `a click that never went out is made again`() {
		val hub = Hub(5)
		hub.clickDropped = true
		repeat(30) { hub.step() }
		assertTrue(hub.clicks > 1)
		hub.clickDropped = false
		assertEquals("Tia took 5 Fairy Souls, 0 left.", hub.play())
	}
}
