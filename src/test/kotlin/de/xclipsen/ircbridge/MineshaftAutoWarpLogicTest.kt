package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
import de.xclipsen.ircbridge.MineshaftWarpFlow.Command
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MineshaftAutoWarpLogicTest {
	private fun counts(vararg pairs: Pair<FrozenCorpseType, Int>) = mapOf(*pairs)

	private fun rule(raw: String) = assertNotNull(MineshaftCorpseRule.parse(raw).rule, "rule '$raw' should parse")

	private fun tracker(vararg lines: String) = MineshaftPartyTracker { "Me" }.apply { lines.forEach(::onMessage) }

	// ── Corpse rule ──────────────────────────────────────────────────────────

	@Test
	fun `rule forms all parse and alternatives are or-ed`() {
		val lapis = FrozenCorpseType.LAPIS
		val umber = FrozenCorpseType.UMBER
		for (raw in listOf("lapis 2", "2 lapis", "lapis2", "L:2", "l=2", "LAPIS 1, lapis 1")) {
			assertTrue(rule(raw).matches(counts(lapis to 2)), raw)
			assertFalse(rule(raw).matches(counts(lapis to 1)), raw)
		}
		val either = rule("lapis 2; vanguard 1 | umber 1, tungsten 1")
		assertTrue(either.matches(counts(FrozenCorpseType.VANGUARD to 1)))
		assertTrue(either.matches(counts(umber to 1, FrozenCorpseType.TUNGSTEN to 1)))
		assertFalse(either.matches(counts(umber to 1, lapis to 1)))
	}

	@Test
	fun `total counts every corpse type`() {
		val total = rule("total 3")
		assertTrue(total.matches(counts(FrozenCorpseType.LAPIS to 2, FrozenCorpseType.UMBER to 1)))
		assertFalse(total.matches(counts(FrozenCorpseType.LAPIS to 2)))
		val umberAndTotal = rule("umber 1, corpses 3")
		assertFalse(umberAndTotal.matches(counts(FrozenCorpseType.LAPIS to 3)))
		assertTrue(umberAndTotal.matches(counts(FrozenCorpseType.LAPIS to 2, FrozenCorpseType.UMBER to 1)))
	}

	@Test
	fun `blank rules are no rule and broken clauses are named`() {
		assertEquals(MineshaftCorpseRule.ParseResult(null, null), MineshaftCorpseRule.parse("  "))
		assertNull(MineshaftCorpseRule.validate(""))
		assertEquals("Invalid rule clause: gold 2", MineshaftCorpseRule.validate("lapis 1; gold 2"))
		assertEquals("Invalid rule clause: lapis 2 umber 1", MineshaftCorpseRule.validate("lapis 2 umber 1"))
		assertEquals("Invalid rule clause: lapis 99999999999", MineshaftCorpseRule.validate("lapis 99999999999"))
	}

	// ── Party tracker ────────────────────────────────────────────────────────

	@Test
	fun `party list reads every name although each ends with the online dot`() {
		val party = tracker(
			"Party Members (4)",
			"Party Leader: [MVP+] CalMWolfs ●",
			"Party Moderators: [VIP] Mod_1 ●",
			"Party Members: [MVP++] Throwpo ● Me ● [VIP+] Other ●",
		)
		assertTrue(party.known)
		assertEquals("CalMWolfs", party.leader)
		assertEquals(setOf("CalMWolfs", "Mod_1", "Throwpo", "Other"), party.members)
		assertFalse(party.isLocalLeader)
	}

	@Test
	fun `party list with the player as leader makes them leader`() {
		val party = tracker("Party Members (2)", "Party Leader: [MVP+] me ●", "Party Members: [VIP] Friend ●")
		assertTrue(party.isLocalLeader)
		assertEquals(setOf("Friend"), party.members)
	}

	@Test
	fun `a party is unknown until chat shows it, and no party is known too`() {
		val unknown = tracker()
		assertFalse(unknown.known)
		val solo = tracker("You are not currently in a party.")
		assertTrue(solo.known)
		assertTrue(solo.members.isEmpty())
		solo.clear()
		assertFalse(solo.known)
	}

	@Test
	fun `joining parties sets the leader, also for names ending in s`() {
		val party = tracker("You have joined [MVP+] Throwpo's party!", "You'll be partying with: [VIP] A_b, Me, [MVP+] Cee")
		assertEquals("Throwpo", party.leader)
		assertEquals(setOf("Throwpo", "A_b", "Cee"), party.members)
		assertEquals("Chris", tracker("You have joined [VIP] Chris' party!").leader)
	}

	@Test
	fun `someone joining makes the player leader only after they were known to be alone`() {
		val created = tracker("You are not in a party.", "[VIP] Friend joined the party.")
		assertTrue(created.isLocalLeader)
		assertEquals(setOf("Friend"), created.members)
		val unknownBefore = tracker("[VIP] Friend joined the party.")
		assertNull(unknownBefore.leader, "a member sees joins too, so the leader stays to be listed")
		assertTrue(unknownBefore.known)
	}

	@Test
	fun `player chat cannot fake party lines`() {
		val party = tracker("You are not in a party.", "[MVP+] Faker: lol joined the party.", "Party > [VIP] X: someone has disbanded the party!")
		assertNull(party.leader)
		assertTrue(party.members.isEmpty())
		val member = tracker("You have joined [MVP+] Lead's party!", "Party > [VIP] Lead: Bob has disbanded the party!")
		assertEquals("Lead", member.leader, "a disband line with a chat prefix is not a disband")
	}

	@Test
	fun `transfers, promotions and leaves update the leader`() {
		val party = tracker("Party Members (3)", "Party Leader: [MVP+] Lead ●", "Party Members: [VIP] Mate ●")
		party.onMessage("The party was transferred to [VIP] Me by [MVP+] Lead")
		assertTrue(party.isLocalLeader)
		assertEquals(setOf("Lead", "Mate"), party.members)
		party.onMessage("[MVP+] Me has promoted [VIP] Mate to Party Leader")
		assertEquals("Mate", party.leader)
		party.onMessage("The party was transferred to [MVP+] Lead because [VIP] Mate left")
		assertEquals("Lead", party.leader)
		assertEquals(setOf("Lead"), party.members)
		party.onMessage("[MVP+] Lead has left the party.")
		assertNull(party.leader)
		assertTrue(party.members.isEmpty())
	}

	@Test
	fun `disbands and kicks leave the party`() {
		for (line in listOf(
			"[MVP+] Lead has disbanded the party!",
			"You have been kicked from the party by [MVP+] Lead",
			"The party was disbanded because the party leader disconnected.",
			"You are not in a party right now.",
		)) {
			val party = tracker("You have joined [MVP+] Lead's party!", line)
			assertTrue(party.members.isEmpty(), line)
			assertNull(party.leader, line)
			assertTrue(party.known, line)
		}
	}

	@Test
	fun `a party warp summon names its leader`() {
		val party = MineshaftPartyTracker { "Me" }
		assertEquals("Lead", party.onMessage("Party Leader, [MVP+] Lead, summoned you to their server."))
		assertEquals("Lead", party.leader)
		assertNull(party.onMessage("Party Leader, [MVP+] Lead joined"))
	}

	// ── Chat lines ───────────────────────────────────────────────────────────

	@Test
	fun `loot, cave-in and warp failures are read from normalized lines`() {
		assertEquals(FrozenCorpseType.UMBER, MineshaftChat.lootedCorpse(MineshaftChat.normalize("  §r§b§l§r§6§lUMBER §r§b§lCORPSE LOOT! ")))
		assertNull(MineshaftChat.lootedCorpse("[MVP+] X: LAPIS CORPSE LOOT!"))
		assertTrue(MineshaftChat.isCaveIn("The mineshaft entrance has caved in... it doesn't look like anyone else will be able to get in here."))
		assertEquals(MineshaftWarpFailure.NOT_LEADER, MineshaftChat.warpFailure("You are not this party's leader!"))
		assertEquals(MineshaftWarpFailure.NOT_IN_PARTY, MineshaftChat.warpFailure("You are not in a party right now."))
		assertEquals(MineshaftWarpFailure.TOO_FAST, MineshaftChat.warpFailure("You are sending commands too fast! Please slow down."))
		assertEquals(MineshaftWarpFailure.TOO_FAST, MineshaftChat.warpFailure("Woah slow down, you're doing that too fast!"))
		assertNull(MineshaftChat.warpFailure("Party Leader, [MVP+] Lead, summoned you to their server."))
		assertNull(MineshaftChat.warpFailure("Party > [VIP] Mate: party leader pls warp"))
	}

	// ── Warp flow ────────────────────────────────────────────────────────────

	private val start = 1_000_000L
	private val delay = 3_500L
	private val window = 55_000L

	private fun MineshaftWarpFlow.step(now: Long, party: MineshaftPartyTracker, ruleMatched: Boolean = true): Command? =
		next(now, delay, window, ruleMatched, party)?.also { onSent(it, now, party) }

	/** Every command the flow sends while ticking each 50 ms from [from] to [to]. */
	private fun MineshaftWarpFlow.run(from: Long, to: Long, party: MineshaftPartyTracker): List<Command> =
		(from..to step 50L).mapNotNull { step(it, party) }

	@Test
	fun `nothing before the delay, after the window, without a match or in a foreign shaft`() {
		val leader = tracker("Party Members (2)", "Party Leader: [MVP+] Me ●", "Party Members: [VIP] Mate ●")
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertNull(flow.step(start + delay - 1, leader))
		assertNull(flow.step(start + delay, leader, ruleMatched = false))
		assertNull(flow.step(start + window + 1, leader))
		val foreign = MineshaftWarpFlow().apply { enter(start, "Lead") }
		assertNull(foreign.step(start + delay, leader))
		val cavedIn = MineshaftWarpFlow().apply { enter(start, null); caveIn = true }
		assertNull(cavedIn.step(start + delay, leader))
	}

	@Test
	fun `a leader warps once`() {
		val leader = tracker("Party Members (2)", "Party Leader: [MVP+] Me ●", "Party Members: [VIP] Mate ●")
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(listOf(Command.PARTY_WARP), flow.run(start, start + window, leader))
	}

	@Test
	fun `alone nothing is sent`() {
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(emptyList(), flow.run(start, start + window, tracker("You are not in a party.")))
	}

	@Test
	fun `an unknown party is listed at most three times, spaced`() {
		val party = tracker()
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(Command.PARTY_LIST, flow.step(start + delay, party))
		assertTrue(party.listPending)
		assertNull(flow.step(start + delay + MineshaftWarpFlow.LIST_INTERVAL_MS - 1, party))
		val rest = flow.run(start + delay + 1, start + window, party)
		assertEquals(List(MineshaftWarpFlow.MAX_LIST_REQUESTS - 1) { Command.PARTY_LIST }, rest)
	}

	@Test
	fun `a listed member asks for lead a few times and warps once it is transferred`() {
		val party = tracker()
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(Command.PARTY_LIST, flow.step(start + delay, party))
		listOf("Party Members (2)", "Party Leader: [MVP+] Lead ●", "Party Members: [VIP] Me ●").forEach(party::onMessage)
		val asks = flow.run(start + delay + 50, start + window, party)
		assertEquals(List(MineshaftWarpFlow.MAX_LEAD_REQUESTS) { Command.REQUEST_LEAD }, asks)

		val second = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(Command.REQUEST_LEAD, second.step(start + delay, party))
		party.onMessage("The party was transferred to [VIP] Me by [MVP+] Lead")
		assertEquals(Command.PARTY_WARP, second.step(start + delay + 1_000, party))
	}

	@Test
	fun `a fresh lead waits before the warp so other mods' party commands go first`() {
		val party = tracker("Party Members (2)", "Party Leader: [MVP+] Lead ●", "Party Members: [VIP] Me ●")
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(Command.REQUEST_LEAD, flow.step(start + delay, party))
		val transferAt = start + delay + 2_000
		party.onMessage("The party was transferred to [VIP] Me by [MVP+] Lead")
		flow.onLeadGained(transferAt)
		assertNull(flow.step(transferAt + 50, party))
		assertNull(flow.step(transferAt + MineshaftWarpFlow.LEAD_SETTLE_MS - 1, party))
		assertEquals(Command.PARTY_WARP, flow.step(transferAt + MineshaftWarpFlow.LEAD_SETTLE_MS, party))
	}

	@Test
	fun `a refused warp lists the party again instead of repeating the warp`() {
		val party = tracker("You are not in a party.", "[VIP] Mate joined the party.")
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		assertEquals(Command.PARTY_WARP, flow.step(start + delay, party))
		assertTrue(flow.onWarpFailure(MineshaftWarpFailure.NOT_LEADER, start + delay + 500, party))
		assertNull(party.leader)
		assertEquals(Command.PARTY_LIST, flow.step(start + delay + 600, party))
	}

	@Test
	fun `warps that are too fast retry later, three times at most`() {
		val party = tracker("Party Members (2)", "Party Leader: [MVP+] Me ●", "Party Members: [VIP] Mate ●")
		val flow = MineshaftWarpFlow().apply { enter(start, null) }
		var now = start + delay
		repeat(MineshaftWarpFlow.MAX_WARP_ATTEMPTS) {
			assertEquals(Command.PARTY_WARP, flow.step(now, party))
			assertTrue(flow.onWarpFailure(MineshaftWarpFailure.TOO_FAST, now + 200, party))
			assertNull(flow.step(now + 200, party), "no retry before the retry delay")
			now += 200 + MineshaftWarpFlow.WARP_RETRY_DELAY_MS
		}
		assertNull(flow.step(now, party))
		assertFalse(flow.onWarpFailure(MineshaftWarpFailure.TOO_FAST, now, party), "late or unrelated failures are ignored")
	}
}
