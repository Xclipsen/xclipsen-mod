package de.xclipsen.ircbridge.hideonleaf

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.debug.DebugUploadFormat
import de.xclipsen.ircbridge.debug.DebugUploadQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HideonleafDebugUploadTest {
	@Test
	fun `player chat in a RESP line is redacted, server messages stay`() {
		assertEquals(
			"RESP click#3(hop) +2t chat: [chat]",
			DebugUploadFormat.redact("RESP click#3(hop) +2t chat: [MVP+] Someone: hello there"),
		)
		for (text in listOf("From [VIP] Friend: hi", "To Friend: hi", "Party > [MVP+] A: go", "Guild > A: x", "Co-op > A: x", "Officer > A: x", "From Friend hi")) {
			assertEquals("RESP click#1(ether) +1t chat: [chat]", DebugUploadFormat.redact("RESP click#1(ether) +1t chat: $text"), text)
		}
		val server = "RESP click#4(ether) +3t chat: There are blocks in the way!"
		assertEquals(server, DebugUploadFormat.redact(server))
		val bar = "RESP click#4(ether) +3t bar: Mana: 100/200"
		assertEquals(bar, DebugUploadFormat.redact(bar), "action bar text is not chat")
	}

	@Test
	fun `player chat in an HLTEL teleport line is redacted, the rest of the line stays`() {
		val prefix = "TP#7 ETHER/hop +3t ping=80ms ground=minecraft:grass_block fell=no shortened=no chat="
		assertEquals("$prefix\"+2t [chat]\"", DebugUploadFormat.redact("$prefix\"+2t Someone: \"quoted\" text\""))
		assertEquals("$prefix\"+2t [chat]\" note=bot stopped", DebugUploadFormat.redact("$prefix\"+2t Party > A: hi\" note=bot stopped"))
		val server = "$prefix\"+1t There are blocks in the way!\" note=bot stopped"
		assertEquals(server, DebugUploadFormat.redact(server))
		assertEquals("${prefix}-", DebugUploadFormat.redact("${prefix}-"))
	}

	@Test
	fun `lines carry the time and tag, lose control characters and IPs and are capped`() {
		assertEquals(
			"12:00:01.250 [HLDBG t=42] a b connected to [ip] at (1.50,70.00,3.25)",
			DebugUploadFormat.line("12:00:01.250", "HLDBG", 42, "a\nb connected to 192.168.1.20:25565 at (1.50,70.00,3.25)"),
		)
		assertEquals(DebugUploadFormat.MAX_LINE_LENGTH, DebugUploadFormat.line("t", "HLTEL", 1, "x".repeat(5000)).length)
		assertTrue(DebugUploadFormat.line("t", "HLDBG", 1, "RESP click#1(hop) +1t chat: A: secret").endsWith("chat: [chat]"))
	}

	@Test
	fun `queue drops the oldest lines past its limit and reports them once`() {
		val queue = DebugUploadQueue(5)
		for (index in 1..8) queue.add("line $index")
		assertEquals(6, queue.size, "five lines plus the drop marker")
		assertEquals(listOf("… 3 lines dropped", "line 4", "line 5"), queue.take(3))
		assertEquals(listOf("line 6", "line 7", "line 8"), queue.take(10))
		assertEquals(emptyList(), queue.take(10))
		assertEquals(3L, queue.droppedTotal)
	}

	@Test
	fun `queue hands out chunks of at most the chunk size in order`() {
		val queue = DebugUploadQueue(HideonleafDebugUpload.MAX_QUEUED_LINES)
		repeat(2500) { queue.add("l$it") }
		val first = queue.take(HideonleafDebugUpload.CHUNK_LINES)
		val second = queue.take(HideonleafDebugUpload.CHUNK_LINES)
		val third = queue.take(HideonleafDebugUpload.CHUNK_LINES)
		assertEquals(listOf(1000, 1000, 500), listOf(first.size, second.size, third.size))
		assertEquals("l0", first.first())
		assertEquals("l1000", second.first())
		assertEquals("l2499", third.last())
		assertEquals(0, queue.size)
	}

	@Test
	fun `payload has the backend contract's fields`() {
		val withSpawn = JsonParser.parseString(
			DebugUploadFormat.payloadJson("abcdef0123456789", 3, "1.4.3", listOf("12:00:00.000 [HLDBG t=1] a=b <x>"), listOf("1,70,-3")),
		).asJsonObject
		assertEquals(setOf("session", "seq", "modVersion", "lines", "spawnPoints"), withSpawn.keySet())
		assertEquals("abcdef0123456789", withSpawn["session"].asString)
		assertEquals(3, withSpawn["seq"].asInt)
		assertEquals("1.4.3", withSpawn["modVersion"].asString)
		assertEquals("12:00:00.000 [HLDBG t=1] a=b <x>", withSpawn["lines"].asJsonArray.single().asString)
		assertEquals("1,70,-3", withSpawn["spawnPoints"].asJsonArray.single().asString)

		val json = DebugUploadFormat.payloadJson("abcdef0123456789", 4, "1.4.3", emptyList(), null)
		assertFalse(json.contains("\\u003d"), "no HTML escaping blows up the body")
		val withoutSpawn = JsonParser.parseString(json).asJsonObject
		assertEquals(setOf("session", "seq", "modVersion", "lines"), withoutSpawn.keySet())
		assertEquals(0, withoutSpawn["lines"].asJsonArray.size())
	}

	@Test
	fun `session id and spawn points match the backend limits`() {
		assertTrue(Regex("[A-Za-z0-9_-]{8,40}").matches(HideonleafDebugUpload.sessionId))
		assertEquals(listOf("1,70,-3", "-200,80,40"), HideonleafDebugUpload.spawnPoints(listOf("1,70,-3", "bad", null, "-200, 80, 40", "1,2")))
		assertEquals(HideonleafDebugUpload.MAX_SPAWN_POINTS, HideonleafDebugUpload.spawnPoints(List(1500) { "$it,70,0" }).size)
	}

	@Test
	fun `an account change drops the old account's lines and starts a new session`() {
		val wasEnabled = HideonleafMacroOptions.moduleEnabled
		HideonleafMacroOptions.moduleEnabled = true
		try {
			HideonleafDebugUpload.onAccountChanged()
			HideonleafDebugUpload.capture("HLDBG", 1, "line under the old account")
			HideonleafDebugUpload.capture("HLTEL", 2, "another one")
			assertTrue(HideonleafDebugUpload.statusLines()[1].startsWith("queued=2/"))
			val oldSession = HideonleafDebugUpload.sessionId
			HideonleafDebugUpload.onAccountChanged()
			assertTrue(HideonleafDebugUpload.statusLines()[1].startsWith("queued=0/"))
			assertTrue(HideonleafDebugUpload.statusLines()[2].contains("nextSeq=1"))
			assertTrue(oldSession != HideonleafDebugUpload.sessionId)
			assertTrue(Regex("[A-Za-z0-9_-]{8,40}").matches(HideonleafDebugUpload.sessionId))
		} finally {
			HideonleafMacroOptions.moduleEnabled = wasEnabled
			HideonleafDebugUpload.onAccountChanged()
		}
	}
}
