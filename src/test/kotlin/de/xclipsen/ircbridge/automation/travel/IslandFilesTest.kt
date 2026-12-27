package de.xclipsen.ircbridge.automation.travel

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The maps of the islands come from the backend, once a day at most, and nothing it says or does not say does harm. */
class IslandFilesTest {
	private val folder: Path = Files.createTempDirectory("xclipsen-islands")
	private val asked = CopyOnWriteArrayList<String>()
	private var list: () -> ByteArray = { "{\"version\":1,\"islands\":[]}".toByteArray() }
	private var file: () -> ByteArray = { ByteArray(0) }
	private var status = 200
	private var now = 1_800_000_000_000L
	private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
		createContext("/") { exchange ->
			asked.add("${exchange.requestURI} ${exchange.requestHeaders.keys.sorted()}")
			val answer = if (exchange.requestURI.path.endsWith("manifest")) list() else file()
			exchange.sendResponseHeaders(status, answer.size.toLong().let { if (it == 0L) -1 else it })
			runCatching { exchange.responseBody.use { it.write(answer) } }
		}
		start()
	}
	private val files = files()

	private fun files() = IslandFiles(folder.resolve("islands"), "http://127.0.0.1:${server.address.port}") { now }

	@AfterTest
	fun close() {
		files.shutdown()
		server.stop(0)
		folder.toFile().deleteRecursively()
	}

	private fun chunk(height: Int, chunkX: Int = 0): IslandMap.Known {
		val grid = WalkGrid.floor(x0 = 0, x1 = 47, z0 = 0, z1 = 15).box(3, 100, 3, 6, 99 + height, 6)
		return IslandMap.Known(ChunkStands.read(grid, chunkX, 0, 90, 120), longArrayOf())
	}

	private fun sum(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

	private fun offer(bytes: ByteArray, sum: String = sum(bytes), size: Int = bytes.size) {
		list = { "{\"version\":1,\"islands\":[{\"id\":\"rift\",\"sha256\":\"${"0".repeat(64)}\",\"size\":5,\"builtAt\":\"2026-12-27\"},{\"id\":\"hub\",\"sha256\":\"$sum\",\"size\":$size,\"builtAt\":\"2026-12-27\"}]}".toByteArray() }
		file = { bytes }
	}

	private fun stored(): List<String> = folder.resolve("islands").toFile().list().orEmpty().sorted()

	private fun height(known: List<IslandMap.Known>?): Int = assertNotNull(known).single().stands.let { stands -> stands.y(stands.find(4 * 16 + 4, 100).let { if (it >= 0) it else stands.from(4 * 16 + 4) }) }

	@Test
	fun `a map is fetched once, kept, and asked for again a day later`() {
		assertTrue(files.read("hub").ofBackend.isEmpty())
		offer(IslandFile.write(listOf(chunk(2))))
		assertEquals(102, height(files.renew("hub")))
		assertEquals(102, height(files.read("hub").ofBackend))
		assertEquals(listOf("hub.island"), stored())
		assertEquals(2, asked.size)

		// Not again on the same day, not even after a restart.
		assertNull(files.renew("hub"))
		assertNull(files().renew("hub"))
		assertEquals(2, asked.size)

		// It is still the newest: the list is all that is asked for.
		now += IslandFiles.ASK_MILLIS + 1
		assertNull(files().renew("hub"))
		assertEquals(3, asked.size)
		assertNull(files().renew("hub"))
		assertEquals(3, asked.size)

		now += IslandFiles.ASK_MILLIS + 1
		offer(IslandFile.write(listOf(chunk(3))))
		assertEquals(103, height(files.renew("hub")))
		assertEquals(103, height(files.read("hub").ofBackend))
		// Which island, and nothing about who asks.
		for (request in asked) assertTrue(Regex("/api/islands/(manifest\\?version=1|file\\?version=1&id=hub&sha256=[0-9a-f]{64}) \\[Connection, Content-length, Host, Http2-settings, Upgrade, User-agent]").matches(request), request)
	}

	@Test
	fun `nothing wrong is kept, and the backend is left alone after it`() {
		val good = IslandFile.write(listOf(chunk(2)))
		fun refuses(what: String) {
			val before = asked.size
			assertNull(files.renew("hub"), what)
			assertTrue(asked.size > before, what)
			assertTrue(stored().isEmpty(), "$what: ${stored()}")
			val after = asked.size
			assertNull(files.renew("hub"))
			assertNull(files.renew("rift"))
			assertEquals(after, asked.size, "$what: no rest")
			now += 2 * IslandFiles.ASK_MILLIS
		}
		offer(good, sum = "1".repeat(64))
		refuses("another sum")
		offer(good, size = good.size - 1)
		refuses("longer than it said")
		offer(good, size = good.size + 1)
		refuses("shorter than it said")
		offer(good, size = IslandFile.MOST_BYTES + 1)
		refuses("too large")
		offer(good, sum = "../../x")
		refuses("no sum")
		offer("not an island".toByteArray())
		refuses("no island")
		list = { "<html>".toByteArray() }
		refuses("no list")
		list = { ByteArray(200_000) { ' '.code.toByte() } }
		refuses("a list without an end")
		status = 500
		refuses("an error")
		status = 200
		offer(good)
		assertEquals(102, height(files.renew("hub")))
	}

	@Test
	fun `it goes without a backend`() {
		server.stop(0)
		assertNull(files.renew("hub"))
		assertTrue(files.read("hub").ofBackend.isEmpty())
	}

	@Test
	fun `what looked otherwise here is kept beside the map until that is a newer one`() {
		val theirs = listOf(chunk(2), chunk(2, chunkX = 1))
		assertTrue(files.save("hub", theirs, theirs, emptyList()).isEmpty())
		assertTrue(stored().isEmpty(), "nothing is otherwise")

		val seen = files.save("hub", listOf(chunk(4), theirs[1]), theirs, emptyList())
		assertEquals(104, height(seen))
		assertEquals(104, height(files.read("hub").seen))
		assertEquals(listOf("hub.seen"), stored())
		// It looks again as everybody has it.
		assertTrue(files.save("hub", listOf(theirs[0]), theirs, seen).isEmpty())
		assertTrue(stored().isEmpty())

		files.save("hub", listOf(chunk(4)), theirs, emptyList())
		offer(IslandFile.write(theirs))
		assertNotNull(files.renew("hub"))
		assertEquals(listOf("hub.island"), stored())
	}

	@Test
	fun `a damaged file is thrown away`() {
		files.save("hub", listOf(chunk(4)), emptyList(), emptyList())
		val seen = folder.resolve("islands/hub.seen")
		Files.write(seen, Files.readAllBytes(seen).also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
		assertTrue(files.read("hub").seen.isEmpty())
		assertFalse(Files.exists(seen))
	}
}
