package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.MineshaftWarpFlow.Command
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A party member in a mineshaft of their own holds the warp back until the player okays it. */
class MineshaftAutoWarpAskTest {
	private val start = 1_000_000L
	private val delay = 3_500L
	private val window = 55_000L
	private val t0 = start + delay

	private fun report(raw: String, at: Long = start) = MineshaftChat.shaftReport(MineshaftChat.normalize(raw), "Me", at)

	/** One visit fed like MineshaftAutoWarpFeature does; [asked] are the names of each question. */
	private inner class Visit(val party: MineshaftPartyTracker, names: List<String> = emptyList(), private val askFirst: Boolean = true) {
		val flow = MineshaftWarpFlow().apply { enter(start, null, names) }
		val asked = mutableListOf<List<String>>()

		fun hear(now: Long, raw: String) {
			val line = MineshaftChat.normalize(raw)
			MineshaftChat.shaftReport(line, "Me", now)?.let { report ->
				if (flow.isOwnShaftReport(report.name, now)) party.onShaftReport(report)
				return
			}
			party.onMessage(line)
			MineshaftChat.warpFailure(line)?.let { flow.onWarpFailure(it, now, party) }
			MineshaftChat.partyEvent(line, "Me")?.let { event ->
				if (event is MineshaftPartyEvent.InShaft) party.forgetShaftReport(event.name)
				flow.onPartyEvent(event, now)
			}
		}

		fun run(from: Long, to: Long): List<Command> = (from..to step 50L).mapNotNull { now ->
			val command = flow.next(now, delay, window, true, party, askFirst)
			flow.takeQuestion()?.let { question -> asked += question.map { it.name } }
			command?.also { flow.onSent(it, now, party) }
		}
	}

	private fun member(vararg reports: MineshaftShaftReport?) = party("Lead", "Me", "__m9", reports = reports)

	private fun leader(vararg reports: MineshaftShaftReport?) = party("Me", "A", "__m9", reports = reports)

	private fun party(leader: String, vararg members: String, reports: Array<out MineshaftShaftReport?>) =
		MineshaftPartyTracker { "Me" }.apply {
			onMessage("Party Members (${members.size + 1})")
			onMessage("Party Leader: [MVP+] $leader ●")
			onMessage("Party Members: ${members.joinToString(" ") { "[VIP] $it ●" }}")
			reports.filterNotNull().forEach(::onShaftReport)
		}

	private fun onyx(secondsBefore: Long) = report("Party > [MVP+] __m9: Entered a Onyx 1 mineshaft!", start - secondsBefore * 1_000)

	@Test
	fun `shaft reports are read from other members' party chat only`() {
		val report = report("§9Party §8> §b[MVP§c+§b] __m9§f: §rEntered a Onyx 1 mineshaft!")
		assertEquals("__m9" to "Onyx 1", report?.let { it.name to it.shaft })
		assertEquals("Littlefoot's Den", report("Party > [VIP] kittencoasi: Entered a Littlefoot's Den mineshaft!")?.shaft)
		assertEquals("GeorgeTurban", report("Party > GeorgeTurban: Entered an Amber 1 mineshaft!")?.name)
		assertNull(report("Party > [VIP+] Me: Entered a Citrine 2 mineshaft!"), "the player's own report")
		assertNull(report("Guild > [MVP+] __m9: Entered a Onyx 1 mineshaft!"))
		assertNull(report("[SkyHanni] You entered a Citrine 2 mineshaft!"))
		assertNull(report("Party > [MVP+] __m9: I entered a mineshaft!"))
	}

	@Test
	fun `a member's own shaft holds lead request and warp until the player okays it`() {
		val visit = Visit(member(onyx(secondsBefore = 5)))
		assertEquals(emptyList(), visit.run(start, t0 + 20_000))
		assertEquals(listOf(listOf("__m9")), visit.asked, "asked once")
		assertTrue(visit.flow.okay())
		assertFalse(visit.flow.okay(), "a second click has nothing left to okay")
		assertEquals(listOf(Command.REQUEST_LEAD), visit.run(t0 + 20_050, t0 + 21_000))
		visit.hear(t0 + 21_000, "The party was transferred to [VIP] Me by [MVP+] Lead")
		assertEquals(listOf(Command.PARTY_WARP), visit.run(t0 + 21_050, start + window))
		assertEquals(1, visit.asked.size)
	}

	@Test
	fun `without the okay nobody is warped, also when the report grows old during the visit`() {
		val visit = Visit(leader(onyx(secondsBefore = 100)))
		assertEquals(emptyList(), visit.run(start, start + window + 5_000))
		assertEquals(listOf(listOf("__m9")), visit.asked)
	}

	@Test
	fun `old reports, members who left and the switched-off setting do not hold the warp`() {
		val old = Visit(leader(onyx(secondsBefore = 121)))
		val left = Visit(leader(onyx(secondsBefore = 5))).apply { hear(start + 1_000, "[MVP+] __m9 has left the party.") }
		val off = Visit(leader(onyx(secondsBefore = 5)), askFirst = false)
		for (visit in listOf(old, left, off)) {
			assertEquals(listOf(Command.PARTY_WARP), visit.run(start, start + window))
			assertEquals(emptyList(), visit.asked)
			assertFalse(visit.flow.okay(), "nothing was asked")
		}
	}

	@Test
	fun `nothing is asked before the delay or without a matching shaft`() {
		val visit = Visit(leader(onyx(secondsBefore = 5)))
		assertEquals(emptyList(), visit.run(start, t0 - 50))
		assertNull(visit.flow.next(t0, delay, window, false, visit.party))
		assertNull(visit.flow.takeQuestion())
	}

	@Test
	fun `a report after the okay asks again, also for a member chat never showed joining`() {
		val visit = Visit(member(onyx(secondsBefore = 5)))
		visit.run(start, t0)
		visit.flow.okay()
		visit.hear(t0 + 10, "Party > [VIP] Stranger: Entered a Jade 1 mineshaft!")
		assertEquals(emptyList(), visit.run(t0 + 50, t0 + 5_000))
		assertEquals(listOf(listOf("__m9"), listOf("Stranger")), visit.asked)
		visit.flow.okay()
		assertEquals(listOf(Command.REQUEST_LEAD), visit.run(t0 + 5_050, t0 + 6_000))
	}

	@Test
	fun `an unknown party is still listed first`() {
		val visit = Visit(MineshaftPartyTracker { "Me" }.apply { onyx(secondsBefore = 5)?.let(::onShaftReport) })
		assertEquals(listOf(Command.PARTY_LIST), visit.run(start, t0 + 100))
		assertEquals(emptyList(), visit.asked)
		listOf("Party Members (3)", "Party Leader: [MVP+] Lead ●", "Party Members: [VIP] Me ● [MVP+] __m9 ●").forEach { visit.hear(t0 + 150, it) }
		assertEquals(emptyList(), visit.run(t0 + 200, start + window))
		assertEquals(listOf(listOf("__m9")), visit.asked)
	}

	@Test
	fun `a member the warp brought in reports this shaft, not one of their own`() {
		val visit = Visit(leader(), names = listOf("B"))
		assertEquals(listOf(Command.invite("B"), Command.PARTY_WARP), visit.run(start, t0 + 500))
		visit.hear(t0 + 700, "⚔ [VIP] A warped to your instance")
		visit.hear(t0 + 900, "Party > [VIP] A: Entered a Citrine 2 mineshaft!")
		visit.hear(t0 + 2_000, "[VIP] B joined the party.")
		assertEquals(listOf(Command.PARTY_WARP), visit.run(t0 + 2_050, t0 + 10_000), "the joiner is still warped")
		assertEquals(emptyList(), visit.asked)
	}

	@Test
	fun `a member who left this shaft for their own holds the warp of a later joiner`() {
		val visit = Visit(leader(), names = listOf("B"))
		visit.run(start, t0 + 500)
		visit.hear(t0 + 700, "⚔ [VIP] A warped to your instance")
		visit.hear(t0 + 20_000, "Party > [VIP] A: Entered a Jade 1 mineshaft!")
		assertEquals(emptyList(), visit.run(t0 + 20_050, t0 + 22_000))
		assertEquals(emptyList(), visit.asked, "nothing to warp, nothing to ask")
		visit.hear(t0 + 22_000, "[VIP] B joined the party.")
		assertEquals(emptyList(), visit.run(t0 + 22_050, t0 + 30_000))
		assertEquals(listOf(listOf("A")), visit.asked)
	}

	@Test
	fun `a shaft reported between a warp and its refusal holds the retry`() {
		val visit = Visit(leader())
		assertEquals(listOf(Command.PARTY_WARP), visit.run(start, t0))
		visit.hear(t0 + 100, "Party > [VIP] A: Entered a Jade 1 mineshaft!")
		visit.hear(t0 + 200, "Please wait 3 seconds between SkyBlock warps!")
		assertEquals(emptyList(), visit.run(t0 + 250, start + window))
		assertEquals(listOf(listOf("A")), visit.asked)
	}

	@Test
	fun `a member warped out of their shaft does not count as busy in the next one`() {
		val visit = Visit(leader(onyx(secondsBefore = 5)))
		visit.run(start, t0)
		visit.flow.okay()
		assertEquals(listOf(Command.PARTY_WARP), visit.run(t0 + 50, t0 + 100))
		visit.hear(t0 + 300, "⚔ [MVP+] __m9 warped to your instance")
		visit.hear(t0 + 800, "Party > [MVP+] __m9: Entered a Citrine 2 mineshaft!")
		visit.flow.enter(start + 60_000, null)
		assertEquals(listOf(Command.PARTY_WARP), visit.run(start + 60_000, start + 60_000 + window))
		assertEquals(1, visit.asked.size)
	}
}
