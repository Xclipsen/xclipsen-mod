package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
import de.xclipsen.ircbridge.MineshaftWarpFlow.Command
import de.xclipsen.ircbridge.MineshaftWarpFlow.InviteState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MineshaftAutoWarpInviteTest {
	// ── Invite Players setting ───────────────────────────────────────────────

	@Test
	fun `invite names split by commas, deduplicated ignoring case`() {
		assertEquals(
			MineshaftInviteList.ParseResult(listOf("kittencoasi", "Foo_Bar", "baz", "Qux1"), null),
			MineshaftInviteList.parse(" kittencoasi, Foo_Bar;baz  Qux1 ,"),
		)
		assertEquals(listOf("Kitten"), MineshaftInviteList.parse("Kitten, kitten,KITTEN").names)
		assertEquals(MineshaftInviteList.ParseResult(emptyList(), null), MineshaftInviteList.parse("  "))
		assertEquals("a1b, c_d2", MineshaftInviteList.normalize(" a1b, c_d2 ,A1B "))
	}

	@Test
	fun `invalid names and too many names are refused but valid ones kept`() {
		assertEquals("Invalid player name: ab", MineshaftInviteList.validate("ab, kittencoasi"))
		assertEquals(listOf("kittencoasi"), MineshaftInviteList.parse("ab, kittencoasi").names)
		assertEquals("Invalid player name: this_name_is_too_lon", MineshaftInviteList.validate("this_name_is_too_long"))
		assertEquals("Invalid player name: na-me", MineshaftInviteList.validate("na-me"))
		val nine = (1..9).joinToString(", ") { "Player$it" }
		assertEquals("At most ${MineshaftInviteList.MAX_NAMES} players.", MineshaftInviteList.validate(nine))
		assertEquals(MineshaftInviteList.MAX_NAMES, MineshaftInviteList.parse(nine).names.size)
		assertEquals("kittencoasi, Two", MineshaftInviteList.normalize("x, kittencoasi na!me Two"))
	}

	// ── Frozen Corpses tab widget ────────────────────────────────────────────

	@Test
	fun `the corpse widget counts every corpse line between the other widgets`() {
		val tab = listOf(
			"Area: Glacite Mineshafts", "", "Frozen Corpses:", " Lapis: NOT LOOTED", " Lapis: LOOTED", " Umber: NOT LOOTED",
			"", "Commissions:", " Goblin Slayer: 50%", " Vanguard: LOOTED",
		)
		val entries = assertNotNullEntries(MineshaftCorpseWidget.parse(tab))
		assertEquals(3, entries.size)
		assertEquals(mapOf(FrozenCorpseType.LAPIS to 2, FrozenCorpseType.UMBER to 1), MineshaftCorpseWidget.totalCounts(entries))
		assertEquals(mapOf(FrozenCorpseType.LAPIS to 1, FrozenCorpseType.UMBER to 1), MineshaftCorpseWidget.openCounts(entries))
		assertTrue(assertNotNullEntries(MineshaftCorpseRule.parse("lapis 2, umber 1").rule).matches(MineshaftCorpseWidget.totalCounts(entries)))
	}

	@Test
	fun `the corpse widget knows every type, skips unknown ones and may be missing or empty`() {
		val entries = assertNotNullEntries(
			MineshaftCorpseWidget.parse(listOf("  Frozen Corpses:  ", " Tungsten: NOT LOOTED", " Vanguard: LOOTED", " Gold: NOT LOOTED")),
		)
		assertEquals(listOf(FrozenCorpseType.TUNGSTEN, FrozenCorpseType.VANGUARD, null), entries.map { it.type })
		assertEquals(listOf(false, true, false), entries.map { it.looted })
		assertEquals(mapOf(FrozenCorpseType.TUNGSTEN to 1, FrozenCorpseType.VANGUARD to 1), MineshaftCorpseWidget.totalCounts(entries))
		assertNull(MineshaftCorpseWidget.parse(listOf("Commissions:", " Lapis: NOT LOOTED")))
		assertEquals(emptyList(), MineshaftCorpseWidget.parse(listOf("Frozen Corpses:", "Pity:", " Lapis: LOOTED")))
	}

	// ── Chat lines ───────────────────────────────────────────────────────────

	private fun event(raw: String) = MineshaftChat.partyEvent(MineshaftChat.normalize(raw), "Me")

	@Test
	fun `invite answers are read with and without ranks`() {
		assertEquals(MineshaftPartyEvent.Invited("kittencoasi"), event("§a[VIP§r§6+§r§a] Me §r§einvited §r§a[VIP] kittencoasi §r§eto the party! They have §r§c60 §r§eseconds to accept."))
		assertEquals(MineshaftPartyEvent.Invited("GeorgeTurban"), event("Me invited GeorgeTurban to the party! They have 60 seconds to accept."))
		assertNull(event("[MVP+] Lead invited [VIP] kittencoasi to the party! They have 60 seconds to accept."), "someone else's invite")
		assertNull(event("[MVP+] Faker: Me invited x to the party! They have 60 seconds to accept."))
		assertEquals(MineshaftPartyEvent.InviteExpired("kittencoasi"), event("§eThe party invite to §r§a[VIP] kittencoasi §r§ehas expired."))
		assertEquals(MineshaftPartyEvent.InviteFailed(MineshaftInviteFailure.UNKNOWN_NAME), event("§cCouldn't find a player with that name!"))
		assertEquals(MineshaftPartyEvent.InviteFailed(MineshaftInviteFailure.OFFLINE), event("§cYou cannot invite that player since they're not online."))
	}

	@Test
	fun `joins, leaves, warps and arrivals are read`() {
		assertEquals(MineshaftPartyEvent.Joined("kittencoasi"), event("§a[VIP] kittencoasi §r§ejoined the party."))
		assertEquals(MineshaftPartyEvent.Joined("GeorgeTurban"), event("§7GeorgeTurban §r§ejoined the party."))
		assertEquals(MineshaftPartyEvent.Left("kittencoasi"), event("§a[VIP] kittencoasi §r§ehas left the party."))
		assertEquals(MineshaftPartyEvent.Left("Mate"), event("Kicked [VIP] Mate because they were offline."))
		assertEquals(MineshaftPartyEvent.Warped(1), event("§eSkyBlock Party Warp §r§7(1 player)"))
		assertEquals(MineshaftPartyEvent.Warped(3), event("SkyBlock Party Warp (3 players)"))
		assertEquals(MineshaftPartyEvent.InShaft("kittencoasi"), event("§a⚔ §r§a[VIP] kittencoasi§r§f §r§awarped to your instance"))
		assertEquals(MineshaftPartyEvent.InShaft("kittencoasi"), event("§b ⛏ §r§7§r§akittencoasi §r§7entered the mineshaft§r§7!"))
		assertEquals(MineshaftPartyEvent.InShaft("GeorgeTurban"), event("✔ GeorgeTurban warped to your server"))
		assertNull(event("⛏ Me entered the mineshaft!"), "the player's own arrival")
		assertNull(event("[MVP+] Faker: kittencoasi warped to your instance"))
		assertNull(event("Party > [VIP] kittencoasi: [VIP] x joined the party."))
		assertNull(event("Party > [VIP] kittencoasi: Entered a Topaz 1 mineshaft!"))
		assertNull(event("[VIP+] Me entered Glacite Mineshafts!"))
	}

	@Test
	fun `warp cooldown and cave-in are read from formatted lines`() {
		assertEquals(MineshaftWarpFailure.COOLDOWN, MineshaftChat.warpFailure(MineshaftChat.normalize("§cPlease wait 5 seconds between SkyBlock warps!")))
		assertNull(MineshaftChat.warpFailure("Party > [VIP] X: Please wait 5 seconds between SkyBlock warps!"))
		assertTrue(MineshaftChat.isCaveIn(MineshaftChat.normalize("§7§oThe mineshaft entrance has caved in... it doesn't look like anyone else will be able to get in here.")))
	}

	// ── Invite and warp flow ─────────────────────────────────────────────────

	private val start = 1_000_000L
	private val delay = 3_500L
	private val window = 55_000L
	private val t0 = start + delay

	/** One mineshaft visit fed like MineshaftAutoWarpFeature does: chat into tracker and flow, ticks into commands. */
	private inner class Visit(
		names: List<String>,
		vararg partyLines: String,
		foreignOwner: String? = null,
		private val timeoutMs: Long = 60_000L,
	) {
		val party = MineshaftPartyTracker { "Me" }.apply { partyLines.forEach(::onMessage) }
		val flow = MineshaftWarpFlow().apply { enter(start, foreignOwner, names) }
		val chat = mutableListOf<String>()

		fun hear(now: Long, raw: String) {
			val line = MineshaftChat.normalize(raw)
			party.onMessage(line)
			if (MineshaftChat.isCaveIn(line)) {
				flow.caveIn = true
				return
			}
			MineshaftChat.warpFailure(line)?.let { flow.onWarpFailure(it, now, party) }
			MineshaftChat.partyEvent(line, "Me")?.let { event -> flow.onPartyEvent(event, now)?.let(chat::add) }
		}

		fun tick(now: Long, ruleMatched: Boolean = true): Command? {
			chat += flow.expireInvites(now, timeoutMs, window)
			return flow.next(now, delay, window, ruleMatched, party)?.also { flow.onSent(it, now, party) }
		}

		/** Every command while ticking each 50 ms over [from]..[to]. */
		fun run(from: Long, to: Long): List<Command> = (from..to step 50L).mapNotNull { tick(it) }

		fun state(name: String): InviteState = flow.invitees.first { it.name == name }.state
	}

	private val alone = "You are not in a party."
	private val leaderOfA = arrayOf("Party Members (2)", "Party Leader: [VIP+] Me ●", "Party Members: [VIP] A ●")

	@Test
	fun `alone, a match invites every listed player once, a second apart, after the delay`() {
		val visit = Visit(listOf("kittencoasi", "Friend2"), alone)
		assertNull(visit.tick(t0 - 1))
		assertEquals(Command.invite("kittencoasi"), visit.tick(t0))
		assertEquals("party invite kittencoasi", Command.invite("kittencoasi").text)
		assertEquals(listOf(Command.invite("Friend2")), visit.run(t0 + 50, t0 + 1_000))
		assertEquals(emptyList(), visit.run(t0 + 1_050, t0 + 10_000), "nobody joined, so nothing to warp")
		assertEquals(InviteState.INVITED, visit.state("Friend2"))
	}

	@Test
	fun `no invites without a match, in someone else's shaft or after the cave-in`() {
		assertEquals(emptyList(), Visit(listOf("A"), alone).let { v -> (t0..start + window step 50L).mapNotNull { v.tick(it, ruleMatched = false) } })
		assertEquals(emptyList(), Visit(listOf("A"), alone, foreignOwner = "Lead").run(start, start + window))
		val cavedIn = Visit(listOf("A"), alone).apply { hear(start + 1_000, "The mineshaft entrance has caved in... it doesn't look like anyone else will be able to get in here.") }
		assertEquals(emptyList(), cavedIn.run(start, start + window))
	}

	@Test
	fun `each joiner is warped, 5 s after the last warp, and arrivals need no warp`() {
		val visit = Visit(listOf("A", "B"), alone)
		assertEquals(listOf(Command.invite("A"), Command.invite("B")), visit.run(t0, t0 + 1_000))
		visit.hear(t0 + 2_000, "[VIP] A joined the party.")
		assertTrue(visit.party.isLocalLeader, "the first joiner makes the player leader")
		assertEquals(Command.PARTY_WARP, visit.tick(t0 + 2_000))
		visit.hear(t0 + 2_200, "SkyBlock Party Warp (1 player)")
		visit.hear(t0 + 2_200, "⚔ [VIP] A warped to your instance")
		visit.hear(t0 + 2_300, " ⛏ A entered the mineshaft!")
		visit.hear(t0 + 3_000, "[MVP+] B joined the party.")
		val warpB = t0 + 2_000 + MineshaftWarpFlow.WARP_SPACING_MS
		assertEquals(emptyList(), visit.run(t0 + 2_050, warpB - 50), "Hypixel allows one warp per 5 s")
		assertEquals(Command.PARTY_WARP, visit.tick(warpB))
		visit.hear(warpB + 200, "⚔ [MVP+] B warped to your instance")
		assertEquals(emptyList(), visit.run(warpB + 50, start + window), "everyone is in")
		assertEquals(3, visit.flow.playersInShaft)
		assertEquals(listOf(InviteState.IN_SHAFT, InviteState.IN_SHAFT), listOf(visit.state("A"), visit.state("B")))
		assertEquals(emptyList(), visit.chat)
	}

	@Test
	fun `a warp cooldown refusal warps again 5 s later`() {
		val visit = Visit(listOf("A"), *leaderOfA)
		assertEquals(Command.PARTY_WARP, visit.tick(t0))
		assertEquals(InviteState.IN_PARTY, visit.state("A"), "a member is warped, not invited")
		visit.hear(t0 + 300, "Please wait 5 seconds between SkyBlock warps!")
		val retry = t0 + 300 + MineshaftWarpFlow.WARP_SPACING_MS
		assertEquals(emptyList(), visit.run(t0 + 350, retry - 50))
		assertEquals(Command.PARTY_WARP, visit.tick(retry))
		assertEquals(emptyList(), visit.run(retry + 50, start + window), "the retry went through")
	}

	@Test
	fun `members already in the party are warped as before and the others invited`() {
		val visit = Visit(listOf("A", "B"), *leaderOfA)
		assertEquals(listOf(Command.invite("B"), Command.PARTY_WARP), visit.run(t0, t0 + 900))
		assertEquals(InviteState.IN_PARTY, visit.state("A"))
		assertEquals(InviteState.INVITED, visit.state("B"))
	}

	@Test
	fun `a party member asks for lead before inviting, an unknown party is listed first`() {
		val member = Visit(listOf("B"), "You have joined [MVP+] Lead's party!")
		assertEquals(Command.REQUEST_LEAD, member.tick(t0))
		member.hear(t0 + 1_000, "The party was transferred to [VIP] Me by [MVP+] Lead")
		assertEquals(listOf(Command.invite("B"), Command.PARTY_WARP), member.run(t0 + 1_000, t0 + 1_500))

		val unknown = Visit(listOf("B"))
		assertEquals(Command.PARTY_LIST, unknown.tick(t0))
		unknown.hear(t0 + 200, "You are not currently in a party.")
		assertEquals(Command.invite("B"), unknown.tick(t0 + 250))
	}

	@Test
	fun `refused invites name the player once, oldest first, and are not retried`() {
		val visit = Visit(listOf("Ghost", "Off", "Good"), alone)
		assertEquals(Command.invite("Ghost"), visit.tick(t0))
		assertEquals(Command.invite("Off"), visit.tick(t0 + 1_000))
		visit.hear(t0 + 1_200, "Couldn't find a player with that name!")
		visit.hear(t0 + 1_300, "You cannot invite that player since they're not online.")
		assertEquals(Command.invite("Good"), visit.tick(t0 + 2_000))
		visit.hear(t0 + 2_100, "[VIP+] Me invited [VIP] Good to the party! They have 60 seconds to accept.")
		visit.hear(t0 + 2_200, "You cannot invite that player since they're not online.")
		assertEquals(listOf("Could not invite Ghost: no player with that name.", "Could not invite Off: not online."), visit.chat)
		assertEquals(listOf(InviteState.UNKNOWN_NAME, InviteState.OFFLINE, InviteState.INVITED), listOf("Ghost", "Off", "Good").map(visit::state))
		assertEquals(emptyList(), visit.run(t0 + 2_050, t0 + 20_000))
	}

	@Test
	fun `a player who does not join is given up once, the others are still warped`() {
		val visit = Visit(listOf("A", "B"), alone, timeoutMs = 20_000L)
		visit.run(t0, t0 + 1_000)
		visit.hear(t0 + 5_000, "[VIP] A joined the party.")
		assertEquals(Command.PARTY_WARP, visit.tick(t0 + 5_000))
		assertEquals(emptyList(), visit.run(t0 + 5_050, start + window + 5_000))
		assertEquals(listOf("B did not join within 20s, giving up."), visit.chat)
		assertEquals(InviteState.GAVE_UP, visit.state("B"))
	}

	@Test
	fun `an expired invite is given up once`() {
		val visit = Visit(listOf("A"), alone, timeoutMs = 20_000L)
		visit.tick(t0)
		visit.hear(t0 + 10_000, "The party invite to [VIP] A has expired.")
		visit.run(t0 + 10_000, start + window + 1_000)
		assertEquals(listOf("A did not accept the invite, giving up."), visit.chat)
	}

	@Test
	fun `the cave-in and the window end give up open invites and stop the warps`() {
		val cave = Visit(listOf("A"), alone)
		cave.tick(t0)
		cave.hear(t0 + 10_000, "The mineshaft entrance has caved in... it doesn't look like anyone else will be able to get in here.")
		assertNull(cave.tick(t0 + 10_050))
		cave.hear(t0 + 10_500, "[VIP] A joined the party.")
		assertEquals(emptyList(), cave.run(t0 + 10_500, start + window))
		assertEquals(listOf("A did not join before the shaft caved in, giving up."), cave.chat)
		assertEquals(InviteState.JOINED, cave.state("A"), "joined too late, not warped")

		val late = Visit(listOf("A"), alone)
		late.tick(t0)
		assertNull(late.tick(start + window + 1))
		assertEquals(listOf("A did not join before the warp window ended, giving up."), late.chat)
	}

	@Test
	fun `a full shaft gets no invites and no warps`() {
		val visit = Visit(
			listOf("D"),
			"Party Members (4)", "Party Leader: [VIP+] Me ●", "Party Members: [VIP] A ● [VIP] B ● [VIP] C ●",
		)
		listOf("A", "B", "C").forEach { visit.hear(start + 1_000, "⚔ [VIP] $it warped to your instance") }
		assertTrue(visit.flow.shaftFull)
		assertEquals(emptyList(), visit.run(start, start + window))
		assertEquals(InviteState.PENDING, visit.state("D"))
	}

	@Test
	fun `without invite names a later joiner is not warped, as before`() {
		val visit = Visit(emptyList(), *leaderOfA)
		assertEquals(Command.PARTY_WARP, visit.tick(t0))
		visit.hear(t0 + 2_000, "[VIP] B joined the party.")
		assertEquals(emptyList(), visit.run(t0 + 50, start + window))
		assertTrue(visit.flow.finished(t0 + 50, window))
	}

	private fun <T> assertNotNullEntries(value: T?): T = kotlin.test.assertNotNull(value)
}
