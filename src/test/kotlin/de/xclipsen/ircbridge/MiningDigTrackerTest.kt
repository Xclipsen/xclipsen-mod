package de.xclipsen.ircbridge

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.debug.DebugUploadFormat
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MiningDigTrackerTest {
	private val lines = ArrayList<String>()
	private val tracker = MiningDigTracker { lines += it }

	private fun pos(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x, y, z)

	private fun start(
		pos: Long,
		tick: Long,
		block: String = "gray_wool",
		family: String = "mithril",
		strength: Int? = 500,
		predicted: Int? = 5,
		seq: Int = 1,
		instabreak: Boolean = false,
		ok: Boolean = false,
		perTick: Float = 0.001f,
	) = tracker.start(
		DigStart(pos, "north", block, 4242, family, strength, 3000.0, predicted, perTick, 80, seq, instabreak, ok),
		tick,
		tick * 50,
	)

	private fun sum(id: Int): String = lines.single { it.startsWith("SUM #$id ") }

	@Test
	fun `a dig the server breaks is summarised with its stages, break and the gap to the next dig`() {
		val a = pos(10, 64, -3)
		val b = pos(11, 64, -3)
		start(a, 100)
		tracker.serverStage(a, 0, 77, true, 101, 5050)
		tracker.serverStage(a, 0, 77, true, 102, 5100)
		tracker.serverStage(a, 9, 77, true, 104, 5200)
		tracker.serverBlock(a, "gray_wool", "mithril", "bedrock", "single", 105, 5260, 0.004f)
		tracker.abortSent(a, 0.006f, 110)
		start(b, 110)
		tracker.tick(130)
		assertEquals(
			"DIG#1 start pos=10,64,-3 face=north block=gray_wool state=4242 family=mithril strength=500 speed=3000 predicted=5t " +
				"clientPerTick=0.0010 (1000t) instabreak=no seq=1 ping=80 sincePrevBreak=- resumed=-",
			lines.first(),
		)
		assertEquals(2, lines.count { it.startsWith("SRV stage dig=#1") }, "repeated stages are written once")
		assertTrue(lines.contains("SRV block dig=#1 rel=self pos=10,64,-3 old=gray_wool new=bedrock src=single +5t/260ms"))
		assertEquals(
			"SUM #1 pos=10,64,-3 block=gray_wool family=mithril strength=500 speed=3000 predicted=5t end=server clientPerTick=0.0010 " +
				"full=- clientBreak=- stages=+1t(0)..+4t(9) srvBreak=+5t/260ms(bedrock) clientProgressAtSrv=0.0040 ack=- seq=- " +
				"abort=+10t(p0.0060) ping=80 sincePrevBreak=- resumed=- mispredict=no spread=0",
			sum(1),
		)
		assertTrue(lines.any { it.startsWith("DIG#2 start") && it.contains("sincePrevBreak=5t") })
		assertFalse(lines.any { it.startsWith("SUM #2 ") }, "the open dig is not summarised yet")
	}

	@Test
	fun `a pingless instabreak confirmed by the server ends as a client break`() {
		val a = pos(0, 40, 0)
		start(a, 200, block = "stone", family = "hard_stone", strength = 50, predicted = 1, seq = 5, instabreak = true, ok = true, perTick = 1.5f)
		tracker.serverBlock(a, "air", "air", "air", "single", 202, 10_110, Float.NaN)
		tracker.ack(5, 202, 10_120)
		tracker.tick(230)
		assertTrue(lines.first().contains("instabreak=ok seq=5"))
		assertTrue(lines.contains("SRV ack dig=#1 seq=5 breakSeq=5 +2t/120ms"))
		val summary = sum(1)
		assertTrue(summary.contains(" end=client "), summary)
		assertTrue(summary.contains(" full=+0t clientBreak=+0t(ok) "), summary)
		assertTrue(summary.contains(" srvBreak=+2t/110ms(air) "), summary)
		assertTrue(summary.contains(" ack=+2t/120ms seq=5 "), summary)
		assertEquals(listOf("hard_stone: 1 digs (1 broken, 0 aborted, 0 resumed), predicted 1.0t (n=1), server break 2.0t (n=1), " +
			"client break 0.0t (n=1), pingless 1, mispredicts 0, gap - (n=0), observed-predicted chained - (n=0) cold -1.0t (n=1)"),
			tracker.summary.lines())
	}

	@Test
	fun `a client break the server reverts is a misprediction`() {
		val a = pos(5, 70, 5)
		start(a, 300, seq = 8)
		assertTrue(tracker.isDigging(a))
		assertTrue(tracker.clientBreak(a, ok = true, tick = 305))
		tracker.stopSent(a, 9, 305)
		assertFalse(tracker.isDigging(a))
		assertTrue(lines.contains("DIG#1 full +5t seq=9 clientBreak=ok"))
		tracker.restore(a, "air", "gray_wool", 307)
		tracker.tick(340)
		val summary = sum(1)
		assertTrue(summary.contains(" end=mispredict "), summary)
		assertTrue(summary.contains(" mispredict=yes "), summary)
		assertTrue(tracker.summary.lines().single().contains("mispredicts 1"))
	}

	@Test
	fun `the server putting the block back without a break also counts as a misprediction, a later regeneration does not`() {
		val a = pos(1, 1, 1)
		start(a, 0)
		tracker.clientBreak(a, ok = true, tick = 3)
		tracker.stopSent(a, 2, 3)
		tracker.serverBlock(a, "air", "air", "gray_wool", "single", 5, 250, Float.NaN)
		tracker.tick(40)
		assertTrue(sum(1).contains(" mispredict=yes "))

		val b = pos(2, 1, 1)
		start(b, 100)
		tracker.clientBreak(b, ok = true, tick = 101)
		tracker.stopSent(b, 3, 101)
		tracker.serverBlock(b, "air", "air", "bedrock", "single", 103, 5150, Float.NaN)
		tracker.serverBlock(b, "bedrock", "bedrock", "gray_wool", "section", 110, 5500, Float.NaN)
		tracker.tick(140)
		assertTrue(sum(2).contains(" mispredict=no "), sum(2))
		assertTrue(sum(2).contains(" end=client "), sum(2))
	}

	@Test
	fun `aborted progress on a block is reported when the block is dug again`() {
		val a = pos(3, 60, 3)
		start(a, 400)
		tracker.serverStage(a, 3, 1, false, 402, 20_100)
		tracker.abortSent(a, 0.1f, 403)
		start(a, 420)
		assertTrue(lines.any { it.startsWith("DIG#2 start") && it.endsWith("resumed=17t/stage3/p0.1000") }, lines.joinToString("\n"))
		tracker.tick(460)
		assertTrue(sum(1).contains(" end=stop "), sum(1))
	}

	@Test
	fun `a switch to another block marks the aborted dig as switched`() {
		val a = pos(0, 0, 0)
		start(a, 10)
		tracker.abortSent(a, 0.2f, 15)
		start(pos(0, 0, 1), 15)
		tracker.tick(50)
		assertTrue(sum(1).contains(" end=switch "), sum(1))
	}

	@Test
	fun `spread counts same-family blocks within two blocks the server changed around the break`() {
		val a = pos(0, 64, 0)
		start(a, 0)
		tracker.serverBlock(pos(1, 64, 0), "gray_wool", "mithril", "bedrock", "section", 5, 250, Float.NaN)
		tracker.serverBlock(a, "gray_wool", "mithril", "bedrock", "section", 5, 250, 0.01f)
		tracker.serverBlock(pos(0, 65, 2), "prismarine", "mithril", "bedrock", "section", 6, 300, Float.NaN)
		tracker.serverBlock(pos(-1, 64, 0), "stone", "hard_stone", "air", "section", 5, 250, Float.NaN)
		tracker.serverBlock(pos(0, 64, -2), "gray_wool", "mithril", "bedrock", "section", 15, 750, Float.NaN)
		tracker.serverBlock(pos(3, 64, 0), "gray_wool", "mithril", "bedrock", "section", 5, 250, Float.NaN)
		tracker.tick(40)
		assertTrue(sum(1).endsWith(" spread=2[1,0,0;0,1,2]"), sum(1))
		assertTrue(lines.contains("SRV block dig=#1 rel=east pos=1,64,0 old=gray_wool new=bedrock src=section +5t/250ms"))
		assertTrue(lines.contains("SRV block dig=#1 rel=west pos=-1,64,0 old=stone new=air src=section +5t/250ms"))
		assertFalse(lines.any { it.contains("pos=0,65,2") }, "only the six face neighbours get their own line")
	}

	@Test
	fun `the summary aggregates per family with chained and cold carry-over deltas`() {
		val summary = MiningDiagSummary()
		fun record(family: String, predicted: Int?, server: Long?, gap: Long?, resumed: Boolean = false) = summary.add(
			MiningDiagSummary.Record(family, predicted, server, null, false, false, server != null, server == null, gap, resumed),
		)
		record("mithril", 6, 5, 1)
		record("mithril", 6, 4, 2)
		record("mithril", 6, 7, null)
		record("mithril", 6, null, 3)
		record("mithril", 6, 2, 1, resumed = true)
		record("tungsten", 40, 41, 50)
		assertEquals(6, summary.total)
		assertEquals(
			listOf(
				"mithril: 5 digs (4 broken, 1 aborted, 1 resumed), predicted 6.0t (n=5), server break 4.5t (n=4), client break - (n=0), " +
					"pingless 0, mispredicts 0, gap 1.8t (n=4), observed-predicted chained -1.5t (n=2) cold +1.0t (n=1)",
				"tungsten: 1 digs (1 broken, 0 aborted, 0 resumed), predicted 40.0t (n=1), server break 41.0t (n=1), client break - (n=0), " +
					"pingless 0, mispredicts 0, gap - (n=0), observed-predicted chained - (n=0) cold +1.0t (n=1)",
			),
			summary.lines(),
		)
		summary.clear()
		assertEquals(emptyList(), summary.lines())
	}

	@Test
	fun `state stays bounded and a world change forgets every position`() {
		for (index in 0 until 40) start(pos(index, 0, 0), index.toLong())
		assertTrue(tracker.pendingDigs <= MiningDigTracker.MAX_DIGS)
		assertTrue(lines.count { it.startsWith("SUM ") } >= 40 - MiningDigTracker.MAX_DIGS)
		tracker.finishAll(100)
		assertEquals(40, lines.count { it.startsWith("SUM ") }, "every dig is summarised exactly once")
		assertFalse(tracker.hasTracked)
		assertFalse(tracker.isTracked(pos(39, 0, 0)))
		assertEquals(40, tracker.summary.total)
	}

	@Test
	fun `packets for untracked positions write nothing`() {
		tracker.serverStage(pos(9, 9, 9), 3, 1, false, 1, 50)
		tracker.ack(4, 1, 50)
		tracker.restore(pos(9, 9, 9), "air", "stone", 1)
		tracker.stopSent(pos(9, 9, 9), 4, 1)
		assertEquals(listOf("SEND stop pos=9,9,9 seq=4 dig=-"), lines)
	}

	@Test
	fun `neighbour names follow the axes`() {
		val center = pos(0, 0, 0)
		assertEquals("up", MiningDigTracker.neighbourName(center, pos(0, 1, 0)))
		assertEquals("down", MiningDigTracker.neighbourName(center, pos(0, -1, 0)))
		assertEquals("north", MiningDigTracker.neighbourName(center, pos(0, 0, -1)))
		assertEquals("south", MiningDigTracker.neighbourName(center, pos(0, 0, 1)))
		assertEquals("west", MiningDigTracker.neighbourName(center, pos(-1, 0, 0)))
		assertEquals("east", MiningDigTracker.neighbourName(center, pos(1, 0, 0)))
		assertNull(MiningDigTracker.neighbourName(center, pos(1, 1, 0)))
		assertNull(MiningDigTracker.neighbourName(center, center))
	}

	@Test
	fun `mining chat lines are classified and player chat is redacted by the upload format`() {
		assertEquals("ability", MiningDiagText.chatKind("You used your Mining Speed Boost Pickaxe Ability!"))
		assertEquals("ability", MiningDiagText.chatKind("Pickobulus is now available!"))
		assertEquals("ability", MiningDiagText.chatKind("Your Mining Speed Boost has expired!"))
		assertEquals("mineshaft", MiningDiagText.chatKind("WOW! You found a Glacite Mineshaft portal!"))
		assertEquals("inventory", MiningDiagText.chatKind("Your inventory is full!"))
		assertEquals("gourmand", MiningDiagText.chatKind("MITHRIL GOURMAND! +5% Mining Speed"))
		assertNull(MiningDiagText.chatKind("You have joined the party."))

		val server = MiningDiagText.chatLine("mineshaft", "§aWOW! You found a §bGlacite Mineshaft§a portal!")
		assertEquals("CHAT kind=mineshaft chat=\"WOW! You found a Glacite Mineshaft portal!\"", server)
		assertEquals("t [MNDBG t=7] $server", DebugUploadFormat.line("t", "MNDBG", 7, server))
		val player = MiningDiagText.chatLine("mineshaft", "Party > [MVP+] Someone: \"mineshaft\" anyone?")
		assertEquals("t [MNDBG t=7] CHAT kind=mineshaft chat=\"[chat]\"", DebugUploadFormat.line("t", "MNDBG", 7, player))
		assertEquals("\"Titanium Drill DR-X555 'x'\"", MiningDiagText.quote("§6Titanium Drill DR-X555 \"x\""))
	}

	@Test
	fun `the mining payload carries exactly the backend contract's fields`() {
		val json = DebugUploadFormat.payloadJson("abcdef0123456789", 1, "1.5.0", listOf("12:00:00.000 [MNDBG t=1] CTX reason=enable"), null)
		assertEquals(setOf("session", "seq", "modVersion", "lines"), JsonParser.parseString(json).asJsonObject.keySet())
	}
}
